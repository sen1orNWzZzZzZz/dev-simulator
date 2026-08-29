#!/usr/bin/env bash
# ADR-002 P3 端到端验收（RFC §20）：qa-agent sidecar 全链路
# 覆盖：202+SSE 流式 / 幂等重放 200 / 进行中 409 + cancel / qa_tool_audit（全 ALLOW）
#       + /internal 端点 scoped-only / 容器只读姿态 / 两 session 隔离（sidecar 侧）
#       + sidecar 故障降级（failed 事件 + 主链路不波及 + available 标志）。
# 前置：runtime 以 DEVSIM_QA_HARNESS=http 运行（V7 已迁移）、devsim-postgres 已启动。
# 说明：本脚本以慢速模式（QA_AGENT_TOKEN_DELAY_MS=300）重启 qa-agent 以确定性验证 cancel；
#       结束后恢复默认（delay=0）重启。
set -euo pipefail
export PYTHONIOENCODING=utf-8

API=${API:-http://localhost:18090}
ROOT=$(pwd -W 2>/dev/null || pwd)
export MSYS_NO_PATHCONV=1  # docker exec 路径不被 Git Bash 改写

step() { echo; echo "=== $* ==="; }

json_get() { python -c "import sys,json;d=json.load(sys.stdin);print(eval(\"d\"+sys.argv[1]))" "$1"; }

login() { curl -sf -X POST "$API/api/auth/login" -H 'Content-Type: application/json' \
  -d "{\"username\": \"$1\", \"password\": \"$2\"}" | json_get "['data']['token']"; }
AUTHOR_TOKEN=$(login author author123)
STUDENT_TOKEN=$(login student student123)
REVIEWER_TOKEN=$(login reviewer reviewer123)
AUTHOR_AUTH="Authorization: Bearer $AUTHOR_TOKEN"
STUDENT_AUTH="Authorization: Bearer $STUDENT_TOKEN"
REVIEWER_AUTH="Authorization: Bearer $REVIEWER_TOKEN"

qa_body() {
  QA_CMD="$1" QA_MSG="$2" QA_STEP="${3:-}" python -c "
import os, sys, json
body = {'commandId': os.environ['QA_CMD'], 'message': os.environ['QA_MSG']}
if os.environ.get('QA_STEP'):
    body['stepKey'] = os.environ['QA_STEP']
sys.stdout.buffer.write(json.dumps(body, ensure_ascii=False).encode('utf-8'))
"
}

ask_raw() { # instance_id command_id message [step_key] -> "body...\nhttp_code"
  qa_body "$2" "$3" "${4:-}" | curl -s -w '\n%{http_code}' -X POST "$API/api/task-instances/$1/qa/turns" \
    -H "$STUDENT_AUTH" -H 'Content-Type: application/json' --data-binary @-
}

# 消费 SSE 至终态；无 out_file 时打到 stdout（调用方捕获），有则写文件（后台用）
consume_sse_raw() { # stream_url [out_file]
  if [ $# -ge 2 ]; then
    curl -sN --max-time 90 "$API$1?token=$STUDENT_TOKEN" > "$2"
  else
    curl -sN --max-time 90 "$API$1?token=$STUDENT_TOKEN"
  fi
}

import_publish() {
  local IMPORT RELEASE_ID REL_STATUS
  IMPORT=$(curl -sf -X POST "$API/api/admin/task-packages/import" -H "$AUTHOR_AUTH" \
    -H 'Content-Type: application/json' -d "{\"dir\": \"$1\"}")
  RELEASE_ID=$(echo "$IMPORT" | json_get "['data']['releaseId']")
  REL_STATUS=$(echo "$IMPORT" | json_get "['data']['status']")
  case "$REL_STATUS" in
    PUBLISHED|DEPRECATED) ;;
    DRAFT)
      curl -sf -X POST "$API/api/admin/releases/$RELEASE_ID/submit" -H "$AUTHOR_AUTH" >/dev/null
      curl -sf -X POST "$API/api/admin/releases/$RELEASE_ID/approve" -H "$REVIEWER_AUTH" >/dev/null ;;
    TESTED)
      curl -sf -X POST "$API/api/admin/releases/$RELEASE_ID/approve" -H "$REVIEWER_AUTH" >/dev/null ;;
    *) echo "意外的 release 状态: $REL_STATUS"; exit 1 ;;
  esac
  echo "$RELEASE_ID"
}

start_running() {
  local START ID STATUS
  START=$(curl -sf -X POST "$API/api/task-instances" -H "$STUDENT_AUTH" -H 'Content-Type: application/json' \
    -H "Idempotency-Key: e2e-p3-$2-$(date +%s)" -d "{\"releaseId\": \"$1\"}")
  ID=$(echo "$START" | json_get "['data']['instanceId']")
  STATUS=""
  for i in $(seq 1 60); do
    STATUS=$(curl -sf -H "$STUDENT_AUTH" "$API/api/task-instances/$ID" | json_get "['data']['status']")
    [ "$STATUS" = "RUNNING" ] && break
    [ "$STATUS" = "BLOCKED" ] && { echo "实例 BLOCKED"; exit 1; }
    sleep 2
  done
  [ "$STATUS" = "RUNNING" ] || { echo "等待超时"; exit 1; }
  echo "$ID"
}

cleanup_instances() {
  for id in ${INSTANCE_A:-} ${INSTANCE_B:-}; do
    [ -n "$id" ] && curl -sf -X POST "$API/api/task-instances/$id/terminate" -H "$STUDENT_AUTH" >/dev/null || true
  done
}
trap cleanup_instances EXIT

step "0. qa-agent 慢速模式重启 + health 轮询（cancel 确定性窗口）"
QA_AGENT_TOKEN_DELAY_MS=800 docker compose -f "$ROOT/deploy/docker-compose.yml" up -d qa-agent >/dev/null
for i in $(seq 1 30); do
  OK=$(curl -s http://127.0.0.1:18091/health | json_get "['ok']" 2>/dev/null || echo "False")
  [ "$OK" = "True" ] && break
  sleep 1
done
[ "$OK" = "True" ] || { echo "qa-agent 未就绪"; exit 1; }
# 清空会话卷（历史 smoke/e2e 残留不影响隔离计数）
MSYS_NO_PATHCONV=1 docker exec devsim-qa-agent sh -c 'rm -f /var/lib/qa-agent/*.jsonl' || true
echo "qa-agent healthy（delay=800ms）"
# runtime 必须处于 http 模式：session view 的 available 应为 true 且后续审计断言会兜底
PROBE=$(curl -sf -H "$STUDENT_AUTH" "$API/api/tasks" >/dev/null && echo ok)
[ "$PROBE" = "ok" ] || { echo "runtime 不可用"; exit 1; }

step "1. 导入发布两个任务包 + student 各启动一个实例"
RELEASE_A=$(import_publish "$ROOT/task-packages/redis-install-and-configure")
RELEASE_B=$(import_publish "$ROOT/task-packages/debug-playground")
INSTANCE_A=$(start_running "$RELEASE_A" a)
INSTANCE_B=$(start_running "$RELEASE_B" b)
echo "instanceA=$INSTANCE_A instanceB=$INSTANCE_B"

step "2. A 提问：202 形态 + SSE started→token*→completed + 应答含任务上下文"
CMD_A1="e2e-p3-a1-$(date +%s)"
RAW=$(ask_raw "$INSTANCE_A" "$CMD_A1" "need help on redis" "install-redis")
CODE=$(echo "$RAW" | tail -1)
BODY=$(echo "$RAW" | head -n -1)
[ "$CODE" = "202" ] || { echo "应 202，实际 $CODE"; echo "$BODY"; exit 1; }
STREAM_A=$(echo "$BODY" | json_get "['data']['streamUrl']")
TURN_A=$(echo "$BODY" | json_get "['data']['turnId']")
QA_A=$(echo "$BODY" | json_get "['data']['qaSessionId']")
SSE_A=$(consume_sse_raw "$STREAM_A")
echo "$SSE_A" | python -c "
import sys, json
events, frame = [], {}
lines = sys.stdin.read().splitlines()
for line in lines + ['']:  # 末尾补空行冲刷最后一帧（\$() 会吞掉结尾空行）
    if line == '':
        if frame.get('event'):
            events.append(frame)
        frame = {}
    elif line.startswith('event:'):
        frame['event'] = line[6:].strip()
    elif line.startswith('data:'):
        frame['data'] = json.loads(line[5:].strip())
types = [e['event'] for e in events]
assert types[0] == 'started' and types[-1] == 'completed', types
assert types.count('token') >= 1, types
assert 'contextInfo' in events[0]['data'], events[0]
final = events[-1]['data']
assert '安装 Redis' in final['assistantMessage'], final['assistantMessage']
assert final['finishReason'] == 'STUB', final
print('SSE 序列 OK（%d 事件），应答 OK' % len(events))"

step "3. 同 commandId 重发：200 replayed=true 同 turnId"
RAW=$(ask_raw "$INSTANCE_A" "$CMD_A1" "need help on redis" "install-redis")
CODE=$(echo "$RAW" | tail -1)
[ "$CODE" = "200" ] || { echo "终态重放应 200，实际 $CODE"; exit 1; }
echo "$RAW" | head -n -1 | python -c "
import sys, json
d = json.load(sys.stdin)['data']
assert d['replayed'] is True and d['turnId'] == '$TURN_A', d
print('重放 OK（200）')"

step "4. 慢速轮次：进行中第二问 409 → cancel → SSE cancelled + DB CANCELLED"
CMD_SLOW="e2e-p3-slow-$(date +%s)"
# 本步骤有后台 SSE curl 并行：Windows Git Bash 下前台 curl 的 $() 捕获偶发写错误（23），
# 捕获一律 || 兜底——紧随其后的断言才是真正的检查
RAW=$(ask_raw "$INSTANCE_A" "$CMD_SLOW" "讲一讲这个步骤的排查思路" "install-redis") || RAW=""
[ "$(echo "$RAW" | tail -1)" = "202" ] || { echo "慢速轮次应 202"; exit 1; }
BODY_SLOW=$(echo "$RAW" | head -n -1)
TURN_SLOW=$(echo "$BODY_SLOW" | json_get "['data']['turnId']")
STREAM_SLOW=$(echo "$BODY_SLOW" | json_get "['data']['streamUrl']")
SSE_SLOW_FILE=$(mktemp)
consume_sse_raw "$STREAM_SLOW" "$SSE_SLOW_FILE" &
SSE_PID=$!
sleep 2  # 让轮次进入 token 流（delay=800ms × 多段 ≈ 4.5s，窗口充足）
# 冲突探测不经管道（pipefail + python SIGPIPE 在 Windows Git Bash 下假阳性）；
# 临时文件用仓库相对路径（Git Bash /tmp 是虚拟路径，Windows curl 打不开）
CONFLICT_BODY_FILE=".e2e-p3-body-$$.json"
CONFLICT_RESP_FILE=".e2e-p3-resp-$$.json"
qa_body "e2e-p3-conflict-$(date +%s)" "再来一个问题" "install-redis" > "$CONFLICT_BODY_FILE"
CODE=$(curl -s -o "$CONFLICT_RESP_FILE" -w '%{http_code}' \
  -X POST "$API/api/task-instances/$INSTANCE_A/qa/turns" -H "$STUDENT_AUTH" \
  -H 'Content-Type: application/json' --data-binary @"$CONFLICT_BODY_FILE") || CODE=""
rm -f "$CONFLICT_BODY_FILE" "$CONFLICT_RESP_FILE"
[ "$CODE" = "409" ] || { echo "进行中第二问应 409，实际 $CODE"; exit 1; }
echo "409 OK"
CANCEL=$(curl -s -X POST "$API/api/task-instances/$INSTANCE_A/qa/turns/$TURN_SLOW/cancel" -H "$STUDENT_AUTH") || CANCEL=""
echo "$CANCEL" | python -c "
import sys, json
d = json.load(sys.stdin)['data']
assert d['turnId'] == '$TURN_SLOW' and d['status'] == 'CANCELLED', d
print('cancel 200 OK')"
wait $SSE_PID || true
grep -qE "^event: ?cancelled" "$SSE_SLOW_FILE" || { echo "SSE 应收到 cancelled"; cat "$SSE_SLOW_FILE"; exit 1; }
DB_STATUS=$(docker exec devsim-postgres psql -U devsim -d devsim -tAc \
  "select status from qa_turn where id='$TURN_SLOW'")
[ "$DB_STATUS" = "CANCELLED" ] || { echo "DB 应 CANCELLED，实际 $DB_STATUS"; exit 1; }
echo "SSE cancelled + DB CANCELLED OK"

step "5. qa_tool_audit：B 首轮（无操作/无检查 → 触发两只读工具）且全 ALLOW"
RAW=$(ask_raw "$INSTANCE_B" "e2e-p3-b1-$(date +%s)" "what is next step")
[ "$(echo "$RAW" | tail -1)" = "202" ] || { echo "B 提问应 202"; exit 1; }
BODY_B=$(echo "$RAW" | head -n -1)
QA_B=$(echo "$BODY_B" | json_get "['data']['qaSessionId']")
[ "$QA_A" != "$QA_B" ] || { echo "两实例 qaSessionId 相同！"; exit 1; }
SSE_B=$(consume_sse_raw "$(echo "$BODY_B" | json_get "['data']['streamUrl']")")
echo "$SSE_B" | grep -qE "^event: ?tool-summary" || { echo "B 流应有 tool-summary（网关同刻发）"; echo "$SSE_B"; exit 1; }
AUDIT=$(docker exec devsim-postgres psql -U devsim -d devsim -tAc \
  "select count(*), count(*) filter (where decision='ALLOW') from qa_tool_audit")
TOTAL=$(echo "$AUDIT" | cut -d'|' -f1)
ALLOWED=$(echo "$AUDIT" | cut -d'|' -f2)
[ "$TOTAL" -ge 2 ] && [ "$TOTAL" = "$ALLOWED" ] \
  || { echo "审计应 ≥2 且全 ALLOW，实际 $AUDIT"; exit 1; }
echo "qa_tool_audit OK（$TOTAL 行全 ALLOW）+ tool-summary 事件 OK"

step "6. /internal 端点守卫：随机 bearer / user token 均 401"
GUARD_RESP=".e2e-p3-guard-$$.json"  # 不用 -o /dev/null（$() 捕获下 Windows curl 偶发写错误 23）
for TOK in "random-scoped-token" "$STUDENT_TOKEN"; do
  CODE=$(curl -s -o "$GUARD_RESP" -w '%{http_code}' -X POST \
    "$API/internal/qa-context/tools/get_task_context" \
    -H "Authorization: Bearer $TOK" -H 'Content-Type: application/json' -d '{}') || CODE=""
  [ "$CODE" = "401" ] || { echo "应 401，实际 $CODE（token=$TOK）"; rm -f "$GUARD_RESP"; exit 1; }
done
rm -f "$GUARD_RESP"
echo "scoped-only 401 OK"

step "7. 只读证明：容器加固 + 工具清单恰三只读"
docker inspect devsim-qa-agent | python -c "
import sys, json
c = json.load(sys.stdin)[0]
hc = c['HostConfig']
assert hc.get('ReadonlyRootfs') is True, 'ReadonlyRootfs'
assert 'ALL' in (hc.get('CapDrop') or []), 'CapDrop'
assert hc.get('SecurityOpt') and any('no-new-privileges' in s for s in hc['SecurityOpt']), 'NNP'
srcs = [m.get('Source', '') for m in c['Mounts']]
assert not any('docker.sock' in s for s in srcs), 'docker.sock 挂载'
nets = list(c['NetworkSettings']['Networks'].keys())
assert all(not n.startswith('devsim-instance') for n in nets), nets
print('容器加固 OK：readonly rootfs + cap_drop ALL + no-new-privileges + 无 docker.sock + 非实例网络')"
curl -sf http://127.0.0.1:18091/v1/tools | python -c "
import sys, json
tools = json.load(sys.stdin)['tools']
assert [t['name'] for t in tools] == ['get_task_context', 'get_recent_operations', 'get_check_evidence'], tools
assert all(t['readonly'] for t in tools), tools
print('工具清单 OK（恰三只读）')"

step "8. 隔离：sidecar 会话卷恰 2 个 harnessSessionId 文件 + B 应答不含 A 上下文"
FILES=$(MSYS_NO_PATHCONV=1 docker exec devsim-qa-agent ls /var/lib/qa-agent | grep -c '.jsonl$')
[ "$FILES" = "2" ] || { echo "会话卷应恰 2 文件，实际 $FILES"; exit 1; }
echo "$SSE_B" | python -c "
import sys, json
for line in sys.stdin.read().splitlines():
    if line.startswith('data:') and 'assistantMessage' in line:
        d = json.loads(line[5:].strip())
        assert '环境自检' in d['assistantMessage'], d['assistantMessage']
        assert '安装 Redis' not in d['assistantMessage'], d['assistantMessage']
print('sidecar 侧隔离 OK（2 会话文件；B 应答无 A 上下文）')"

step "9. 故障语义：stop qa-agent → SSE failed + 主链路可用 + available=false；重启恢复"
docker compose -f "$ROOT/deploy/docker-compose.yml" stop qa-agent >/dev/null
sleep 2
AV=$(curl -sf -H "$STUDENT_AUTH" "$API/api/task-instances/$INSTANCE_B/qa/session" | json_get "['data']['available']")
[ "$AV" = "False" ] || { echo "sidecar 停后 available 应 false，实际 $AV"; exit 1; }
RAW=$(ask_raw "$INSTANCE_B" "e2e-p3-fail-$(date +%s)" "still there?")
[ "$(echo "$RAW" | tail -1)" = "202" ] || { echo "故障期提问仍应 202（失败走事件流）"; exit 1; }
SSE_F=$(consume_sse_raw "$(echo "$RAW" | head -n -1 | json_get "['data']['streamUrl']")")
echo "$SSE_F" | grep -qE "^event: ?failed" || { echo "应收到 failed 事件"; echo "$SSE_F"; exit 1; }
curl -sf -H "$STUDENT_AUTH" "$API/api/task-instances/$INSTANCE_B" >/dev/null  # 主链路不波及
echo "故障降级 OK（failed 事件 + available=false + 实例查询正常）"
docker compose -f "$ROOT/deploy/docker-compose.yml" up -d qa-agent >/dev/null
for i in $(seq 1 30); do
  OK=$(curl -s http://127.0.0.1:18091/health | json_get "['ok']" 2>/dev/null || echo "False")
  [ "$OK" = "True" ] && break
  sleep 1
done
AV=$(curl -sf -H "$STUDENT_AUTH" "$API/api/task-instances/$INSTANCE_B/qa/session" | json_get "['data']['available']")
[ "$AV" = "True" ] || { echo "重启后 available 应恢复 true"; exit 1; }
echo "重启恢复 OK"

step "10. 清理：终止实例 + qa-agent 恢复默认模式"
cleanup_instances
sleep 2
LEFT=$(docker ps -aq --filter "label=devsim.instance=$INSTANCE_A" --filter "label=devsim.instance=$INSTANCE_B" | wc -l)
[ "$LEFT" = "0" ] || { echo "容器未回收"; exit 1; }
docker compose -f "$ROOT/deploy/docker-compose.yml" up -d qa-agent >/dev/null  # delay 回 0
trap - EXIT
echo "实例已回收；qa-agent 已恢复默认（delay=0）"

step "ADR-002 P3 验收通过 ✅（sidecar 全链路 + 只读证明 + 故障降级）"
