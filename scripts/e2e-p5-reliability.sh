#!/usr/bin/env bash
# ADR-002 P5 可靠性端到端验收（RFC §20）：
#   (a) runtime 崩溃重启 → RUNNING 轮次启动恢复重挂 sidecar 流（Last-Event-ID=0 全量回放）
#       → COMPLETED（非 QA_TURN_LOST）+ assistantMessage 落库 + SSE 缓冲可重放
#   (b) qa-agent 停机 → 中轮次 failed/QA_HARNESS_DISCONNECTED → 同卷重启
#       → health.restoredSessions≥1 → 新提问正常 → JSONL 历史完整
#   (c) 限流：会话窗 4/min → 第 5 问 429 QA_RATE_LIMITED + details.retryAfterSeconds
#   (d) 熔断：qa-agent 停机 3 连败开断 → 第 4 问走 stub 静态 hints（model_provider=stub，
#       session.available 保持 true）→ 恢复 + cooldown → 半开试探成功回 http
#   (e) 超时清扫：SQL 构造孤儿 RUNNING（超龄 + 缓冲终态）→ QA_TURN_TIMEOUT 落库
#       + cancel 透传无害。说明：清扫器跳过活缓冲是设计（活慢轮次由 sidecar 自身
#       turn 超时兜底），孤儿 RUNNING 才是清扫器职责，故用 SQL 确定性构造。
# 前置：devsim-postgres 已启动、qa-agent 镜像已构建、runtime jar 已打包（P5 代码）。
# 说明：本脚本自管 runtime 生命周期（专用端口 18092，http harness，限流/熔断/清扫
#       全部调小以快速触发）——场景 (a) 需要中途强杀 runtime 进程模拟崩溃；
#       退出时清理（终止实例 + 杀 runtime + qa-agent 恢复默认 delay=0）。
set -euo pipefail
export PYTHONIOENCODING=utf-8
export MSYS_NO_PATHCONV=1  # docker exec 路径不被 Git Bash 改写

ROOT_UNIX=$(pwd)
ROOT_WIN=$(pwd -W 2>/dev/null || pwd)
API=http://localhost:18092
SIDECAR=http://127.0.0.1:18091
COMPOSE="docker compose -f $ROOT_WIN/deploy/docker-compose.yml"
RUNTIME_LOG="$ROOT_UNIX/.e2e-p5-runtime.log"

step() { echo; echo "=== $* ==="; }
json_get() { python -c "import sys,json;d=json.load(sys.stdin);print(eval(\"d\"+sys.argv[1]))" "$1"; }
psql() { docker exec devsim-postgres psql -U devsim -d devsim -tAc "$1"; }

# ---- runtime 生命周期（自管，18092） ----
start_runtime() {
  (cd "$ROOT_UNIX/runtime" && exec env \
    DEVSIM_PORT=18092 \
    DEVSIM_QA_HARNESS=http \
    DEVSIM_QA_HARNESS_URL=http://localhost:18091 \
    DEVSIM_QA_GATEWAY_BASE_URL=http://host.docker.internal:18092 \
    DEVSIM_QA_TURN_TIMEOUT=20s \
    DEVSIM_QA_SWEEP_INTERVAL_MS=5000 \
    DEVSIM_QA_RATE_LIMIT_USER=30 \
    DEVSIM_QA_RATE_LIMIT_SESSION=4 \
    DEVSIM_QA_BREAKER_COOLDOWN_MS=5000 \
    DEVSIM_MAX_ACTIVE_INSTANCES_PER_USER=10 \
    java -jar target/devsim-runtime.jar > "$RUNTIME_LOG" 2>&1) &
  for i in $(seq 1 90); do
    if curl -sf -X POST "$API/api/auth/login" -H 'Content-Type: application/json' \
        -d '{"username":"student","password":"student123"}' >/dev/null 2>&1; then
      return 0
    fi
    sleep 1
  done
  echo "runtime 未就绪（90s）"; tail -40 "$RUNTIME_LOG"; exit 1
}

kill_runtime() { # 强杀（taskkill /F == 崩溃语义：无 shutdown hook，TX-B 必缺）
  # MSYS_NO_PATHCONV=1 下 /PID 原样透传；//PID 反而不被 taskkill 识别
  local WPID
  WPID=$(netstat -ano | grep 'LISTENING' | grep ':18092' | awk '{print $NF}' | head -1)
  [ -n "$WPID" ] && taskkill /PID "$WPID" /F >/dev/null 2>&1 || true
  for i in $(seq 1 20); do
    netstat -ano | grep 'LISTENING' | grep -q ':18092' || return 0
    sleep 1
  done
  echo "runtime 未能停止"; exit 1
}

qa_restart() { # delay_ms —— env 变化触发 compose 重建容器（命名卷不变）
  QA_AGENT_TOKEN_DELAY_MS=${1:-0} $COMPOSE up -d qa-agent >/dev/null
  local OK=""
  for i in $(seq 1 30); do
    OK=$(curl -s $SIDECAR/health | json_get "['ok']" 2>/dev/null || echo "False")
    [ "$OK" = "True" ] && return 0
    sleep 1
  done
  echo "qa-agent 未就绪"; exit 1
}

wait_active_turns() { # min_count —— 确认轮次已在 sidecar 受理（杀进程时机的确定性依据）
  local N
  for i in $(seq 1 15); do
    N=$(curl -s $SIDECAR/health | json_get "['activeTurns']" 2>/dev/null || echo 0)
    [ "$N" -ge "$1" ] 2>/dev/null && return 0
    sleep 1
  done
  echo "sidecar 未见活动轮次（≥$1）"; exit 1
}

wait_turn_status() { # turn_id expected timeout_s
  local S=""
  for i in $(seq 1 "$3"); do
    S=$(psql "select status from qa_turn where id='$1'")
    [ "$S" = "$2" ] && return 0
    sleep 1
  done
  echo "轮次 $1 未在 $3s 内到 $2（当前 $S）"; exit 1
}

login() { curl -sf -X POST "$API/api/auth/login" -H 'Content-Type: application/json' \
  -d "{\"username\": \"$1\", \"password\": \"$2\"}" | json_get "['data']['token']"; }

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

consume_sse_raw() { # stream_url [out_file]
  if [ $# -ge 2 ]; then
    curl -sN --max-time 90 "$API$1?token=$STUDENT_TOKEN" > "$2"
  else
    curl -sN --max-time 90 "$API$1?token=$STUDENT_TOKEN"
  fi
}

# 断言 SSE：首 started / 尾 completed / 无 failed|cancelled；EXPECT 非空时断言应答包含之
assert_sse_completed() { # sse_text [expected_substr]
  SSE_IN="$1" EXPECT="${2:-}" python -c "
import sys, os, json
events, frame = [], {}
for line in os.environ['SSE_IN'].splitlines() + ['']:  # 末尾补空行冲刷最后一帧
    if line == '':
        if frame.get('event'):
            events.append(frame)
        frame = {}
    elif line.startswith('event:'):
        frame['event'] = line[6:].strip()
    elif line.startswith('data:'):
        frame['data'] = json.loads(line[5:].strip())
types = [e['event'] for e in events]
assert types and types[0] == 'started' and types[-1] == 'completed', types
assert 'failed' not in types and 'cancelled' not in types, types
exp = os.environ['EXPECT']
if exp:
    assert exp in events[-1]['data']['assistantMessage'], events[-1]['data']['assistantMessage']
print('SSE completed OK（%d 事件）' % len(events))"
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
    -H "Idempotency-Key: e2e-p5-$2-$(date +%s)" -d "{\"releaseId\": \"$1\"}")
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

cleanup() {
  local RC=$?
  for id in ${INSTANCE_A:-} ${INSTANCE_B:-} ${INSTANCE_C:-} ${INSTANCE_D1:-} ${INSTANCE_D2:-} ${INSTANCE_E:-}; do
    [ -n "$id" ] && curl -sf -X POST "$API/api/task-instances/$id/terminate" -H "$STUDENT_AUTH" >/dev/null 2>&1 || true
  done
  kill_runtime 2>/dev/null || true
  QA_AGENT_TOKEN_DELAY_MS=0 $COMPOSE up -d qa-agent >/dev/null 2>&1 || true
  rm -f .e2e-p5-sse-$$.txt
  if [ $RC -ne 0 ] && [ -f "$RUNTIME_LOG" ]; then
    echo; echo "--- runtime log 尾部（排障） ---"; tail -40 "$RUNTIME_LOG"
  fi
  rm -f "$RUNTIME_LOG"
}
trap cleanup EXIT

step "0. 前置：18092 空闲 + jar/镜像就绪 + qa-agent 慢速模式 + 清空会话卷"
netstat -ano | grep 'LISTENING' | grep -q ':18092' && { echo "18092 被占用（请先停掉占用进程）"; exit 1; }
[ -f "$ROOT_UNIX/runtime/target/devsim-runtime.jar" ] || { echo "jar 未打包"; exit 1; }
docker image inspect devsim-qa-agent:local >/dev/null || { echo "qa-agent 镜像未构建"; exit 1; }
rm -f "$RUNTIME_LOG"
qa_restart 800
docker exec devsim-qa-agent sh -c 'rm -f /var/lib/qa-agent/*.jsonl' || true
echo "qa-agent healthy（delay=800ms），会话卷已清空"

step "1. 启动自管 runtime（http harness + 小限流/熔断/清扫参数）+ 登录 + 导入发布"
start_runtime
AUTHOR_TOKEN=$(login author author123)
STUDENT_TOKEN=$(login student student123)
REVIEWER_TOKEN=$(login reviewer reviewer123)
AUTHOR_AUTH="Authorization: Bearer $AUTHOR_TOKEN"
STUDENT_AUTH="Authorization: Bearer $STUDENT_TOKEN"
REVIEWER_AUTH="Authorization: Bearer $REVIEWER_TOKEN"
RELEASE_A=$(import_publish "$ROOT_WIN/task-packages/redis-install-and-configure")
RELEASE_B=$(import_publish "$ROOT_WIN/task-packages/debug-playground")
echo "releaseA=$RELEASE_A releaseB=$RELEASE_B"

step "2. (a) runtime 崩溃重启：中轮次强杀 → 启动恢复重挂 → COMPLETED（非 LOST）+ 应答落库"
INSTANCE_A=$(start_running "$RELEASE_A" a)
RAW=$(ask_raw "$INSTANCE_A" "e2e-p5-a1-$(date +%s)" "p5 alpha redis help" "install-redis")
[ "$(echo "$RAW" | tail -1)" = "202" ] || { echo "(a) 提问应 202"; echo "$RAW"; exit 1; }
BODY=$(echo "$RAW" | head -n -1)
TURN_A=$(echo "$BODY" | json_get "['data']['turnId']")
STREAM_A=$(echo "$BODY" | json_get "['data']['streamUrl']")
QA_A=$(echo "$BODY" | json_get "['data']['qaSessionId']")
[ "$(psql "select status from qa_turn where id='$TURN_A'")" = "RUNNING" ] || { echo "TX-A 后应 RUNNING"; exit 1; }
wait_active_turns 1  # 确认 sidecar 已受理（否则杀掉 runtime 后恢复只能 404→LOST）
kill_runtime
echo "runtime 已强杀（turn=$TURN_A 在 sidecar 继续跑）"
start_runtime
wait_turn_status "$TURN_A" COMPLETED 60
psql "select assistant_message like '%安装 Redis%' and error_code is null from qa_turn where id='$TURN_A'" | grep -q '^t$' \
  || { echo "(a) 应答未正确落库"; psql "select status, error_code, left(coalesce(assistant_message,''),50) from qa_turn where id='$TURN_A'"; exit 1; }
echo "(a) 恢复 OK：重启后 RUNNING 轮次重挂续跑至 COMPLETED，assistantMessage 落库（非 QA_TURN_LOST）"
SSE_A=$(consume_sse_raw "$STREAM_A")
assert_sse_completed "$SSE_A" "安装 Redis"

step "3. (b) qa-agent 停机：中轮次 failed/QA_HARNESS_DISCONNECTED → 同卷重启 → restoredSessions≥1 → 新提问正常"
# 注意：start 按 (user, release) 复用活跃实例——B 必须用不同 release 才是独立实例/会话
INSTANCE_B=$(start_running "$RELEASE_B" b)
RAW=$(ask_raw "$INSTANCE_B" "e2e-p5-b1-$(date +%s)" "p5 bravo first") || RAW=""
[ "$(echo "$RAW" | tail -1)" = "202" ] || { echo "(b) 提问应 202"; exit 1; }
BODY=$(echo "$RAW" | head -n -1)
TURN_B=$(echo "$BODY" | json_get "['data']['turnId']")
STREAM_B=$(echo "$BODY" | json_get "['data']['streamUrl']")
QA_B=$(echo "$BODY" | json_get "['data']['qaSessionId']")
SSE_B_FILE=".e2e-p5-sse-$$.txt"
consume_sse_raw "$STREAM_B" "$SSE_B_FILE" &
SSE_PID=$!
wait_active_turns 1
$COMPOSE stop qa-agent >/dev/null
wait $SSE_PID || true
grep -qE "^event: ?failed" "$SSE_B_FILE" && grep -q "QA_HARNESS_DISCONNECTED" "$SSE_B_FILE" \
  || { echo "(b) 应收到 failed/QA_HARNESS_DISCONNECTED"; cat "$SSE_B_FILE"; exit 1; }
[ "$(psql "select status || '|' || error_code from qa_turn where id='$TURN_B'")" = "FAILED|QA_HARNESS_DISCONNECTED" ] \
  || { echo "(b) DB 应 FAILED|QA_HARNESS_DISCONNECTED"; exit 1; }
rm -f "$SSE_B_FILE"
echo "(b) 断流语义 OK（failed 事件 + DB FAILED|QA_HARNESS_DISCONNECTED）"
qa_restart 800
RESTORED=$(curl -s $SIDECAR/health | json_get "['restoredSessions']")
[ "$RESTORED" -ge 1 ] || { echo "(b) restoredSessions 应 ≥1，实际 $RESTORED"; exit 1; }
RAW=$(ask_raw "$INSTANCE_B" "e2e-p5-b2-$(date +%s)" "p5 bravo second")
[ "$(echo "$RAW" | tail -1)" = "202" ] || { echo "(b) 重启后提问应 202"; exit 1; }
TURN_B2=$(echo "$RAW" | head -n -1 | json_get "['data']['turnId']")
wait_turn_status "$TURN_B2" COMPLETED 60
# JSONL 文件名是 harnessSessionId（D2：独立于 API 返回的 qaSessionId 的随机 UUID）
HSID_A=$(psql "select harness_session_id from qa_session where id='$QA_A'")
HSID_B=$(psql "select harness_session_id from qa_session where id='$QA_B'")
docker exec devsim-qa-agent cat "/var/lib/qa-agent/$HSID_A.jsonl" | grep -q "p5 alpha redis help" \
  || { echo "(b) A 的 JSONL 历史丢失"; exit 1; }
docker exec devsim-qa-agent cat "/var/lib/qa-agent/$HSID_B.jsonl" | python -c "
import sys, json
recs = [json.loads(l) for l in sys.stdin if l.strip()]
assert any(r.get('status') == 'completed' and r.get('userMessage') == 'p5 bravo second' for r in recs), recs
print('(b) 恢复 OK（restoredSessions=$RESTORED，同卷 JSONL 历史完整，新提问 completed 已 journal）')"

step "4. (c) 限流：qa-agent 转快速模式，会话窗 4/min → 第 5 问 429 + retryAfterSeconds"
qa_restart 0
# C 要独立会话：先终止 A（同 release 复用），再开 redis 新实例
curl -sf -X POST "$API/api/task-instances/$INSTANCE_A/terminate" -H "$STUDENT_AUTH" >/dev/null
INSTANCE_C=$(start_running "$RELEASE_A" c)
for N in 1 2 3 4; do
  RAW=$(ask_raw "$INSTANCE_C" "e2e-p5-c$N-$(date +%s)" "p5 charlie $N" "install-redis")
  [ "$(echo "$RAW" | tail -1)" = "202" ] || { echo "(c) 第 $N 问应 202"; echo "$RAW"; exit 1; }
  wait_turn_status "$(echo "$RAW" | head -n -1 | json_get "['data']['turnId']")" COMPLETED 60
done
RAW=$(ask_raw "$INSTANCE_C" "e2e-p5-c5-$(date +%s)" "p5 charlie five" "install-redis")
[ "$(echo "$RAW" | tail -1)" = "429" ] || { echo "(c) 第 5 问应 429，实际 $(echo "$RAW" | tail -1)"; exit 1; }
echo "$RAW" | head -n -1 | python -c "
import sys, json
d = json.load(sys.stdin)
assert d['error']['code'] == 'QA_RATE_LIMITED', d
ra = d['error']['details']['retryAfterSeconds']
assert 1 <= ra <= 60, d
print('(c) 限流 OK（429 QA_RATE_LIMITED，retryAfterSeconds=%d）' % ra)"

# 限流器是纯内存实现：重启 runtime 清零计数（比等 60s 滑窗快，且顺带验证
# 无 RUNNING 轮次时启动恢复 no-op）。token 落库（12h TTL），重启后仍有效。
kill_runtime
start_runtime

step "5. (d) 熔断：停机 3 连败开断 → stub 静态 hints（available 仍 true）→ 恢复后回 http"
$COMPOSE stop qa-agent >/dev/null
sleep 1
# 3 连败（分散到 B/C 两个会话规避会话级限流，熔断器按连接类失败全局计数）
for TGT in "$INSTANCE_B d1" "$INSTANCE_C d2" "$INSTANCE_B d3"; do
  set -- $TGT
  RAW=$(ask_raw "$1" "e2e-p5-$2-$(date +%s)" "p5 delta $2") || RAW=""
  [ "$(echo "$RAW" | tail -1)" = "202" ] || { echo "(d) 故障期提问仍应 202（失败走事件流）"; exit 1; }
  SSE_F=$(consume_sse_raw "$(echo "$RAW" | head -n -1 | json_get "['data']['streamUrl']")")
  echo "$SSE_F" | grep -qE "^event: ?failed" && echo "$SSE_F" | grep -q "QA_UNAVAILABLE" \
    || { echo "(d) 应收到 failed/QA_UNAVAILABLE"; echo "$SSE_F"; exit 1; }
done
echo "(d) 3 连败完成（failed/QA_UNAVAILABLE × 3）"
AV=$(curl -sf -H "$STUDENT_AUTH" "$API/api/task-instances/$INSTANCE_C/qa/session" | json_get "['data']['available']")
[ "$AV" = "True" ] || { echo "(d) 熔断开断期 available 应保持 true（静态 hints 即服务），实际 $AV"; exit 1; }
RAW=$(ask_raw "$INSTANCE_C" "e2e-p5-d4-$(date +%s)" "p5 delta four")
[ "$(echo "$RAW" | tail -1)" = "202" ] || { echo "(d) 开断后提问应 202（走 stub）"; exit 1; }
TURN_STUB=$(echo "$RAW" | head -n -1 | json_get "['data']['turnId']")
wait_turn_status "$TURN_STUB" COMPLETED 30
[ "$(psql "select model_provider from qa_turn where id='$TURN_STUB'")" = "stub" ] \
  || { echo "(d) 降级轮次 model_provider 应落 stub"; exit 1; }
echo "(d) 熔断降级 OK（开断 → stub 静态 hints，model_provider=stub 可审计，available=true）"
qa_restart 0
sleep 6  # cooldown=5s 后半开试探
RAW=$(ask_raw "$INSTANCE_C" "e2e-p5-d5-$(date +%s)" "p5 delta five")
[ "$(echo "$RAW" | tail -1)" = "202" ] || { echo "(d) 恢复后提问应 202"; exit 1; }
TURN_BACK=$(echo "$RAW" | head -n -1 | json_get "['data']['turnId']")
wait_turn_status "$TURN_BACK" COMPLETED 60
[ "$(psql "select model_provider from qa_turn where id='$TURN_BACK'")" = "qa-agent-sidecar" ] \
  || { echo "(d) 恢复后轮次应回 http harness"; exit 1; }
echo "(d) 半开恢复 OK（cooldown 后真实轮次试探成功，熔断闭合回 http）"

step "6. (e) 超时清扫：SQL 构造孤儿 RUNNING（超龄+缓冲终态）→ QA_TURN_TIMEOUT 落库"
INSTANCE_E=$INSTANCE_B  # 复用 B（会话窗内 ≤4 问，不触限流）
RAW=$(ask_raw "$INSTANCE_E" "e2e-p5-e1-$(date +%s)" "p5 echo one")
[ "$(echo "$RAW" | tail -1)" = "202" ] || { echo "(e) 提问应 202"; exit 1; }
TURN_E=$(echo "$RAW" | head -n -1 | json_get "['data']['turnId']")
wait_turn_status "$TURN_E" COMPLETED 60
# 构造孤儿：状态拨回 RUNNING + created_at 拨老（模拟 runner 线程横死/事件缓冲已终态的残余）
psql "update qa_turn set status='RUNNING', completed_at=null, error_code=null, created_at=now()-interval '10 minutes' where id='$TURN_E'" >/dev/null
wait_turn_status "$TURN_E" FAILED 20
[ "$(psql "select error_code from qa_turn where id='$TURN_E'")" = "QA_TURN_TIMEOUT" ] \
  || { echo "(e) error_code 应 QA_TURN_TIMEOUT"; exit 1; }
echo "(e) 清扫 OK（孤儿 RUNNING → FAILED|QA_TURN_TIMEOUT，cancel 透传无害）"

step "7. 清理：终止实例 + 杀自管 runtime + qa-agent 恢复默认"
for id in $INSTANCE_B $INSTANCE_C $INSTANCE_E; do
  curl -sf -X POST "$API/api/task-instances/$id/terminate" -H "$STUDENT_AUTH" >/dev/null || true
done
sleep 2
LEFT=$(docker ps -aq $(printf -- '--filter label=devsim.instance=%s ' $INSTANCE_B $INSTANCE_C $INSTANCE_E | sort -u) | wc -l)
[ "$LEFT" = "0" ] || { echo "容器未回收（剩 $LEFT）"; exit 1; }
kill_runtime
qa_restart 0
trap - EXIT
rm -f "$RUNTIME_LOG"
echo "实例已回收；自管 runtime 已停；qa-agent 恢复默认（delay=0）"

step "ADR-002 P5 验收通过 ✅（崩溃恢复 + sidecar 持久恢复 + 限流 + 熔断降级 + 超时清扫）"
