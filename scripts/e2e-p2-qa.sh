#!/usr/bin/env bash
# ADR-002 P2 端到端验收（P3 契约版，stub 模式 = 熔断降级路径回归）：
# 两任务 session 隔离（RFC §20 退出标准）
# 覆盖：懒建会话 + 202 受理 + SSE 事件流（started/contextInfo→token→completed）
#       + commandId 幂等重放（200 replayed）+ 两实例 session/消息/游标互不串
#       + 越界拒答（D1）+ 越权 404（含 SSE 路径）+ DB 约束直查。
# 前置：devsim-postgres 已启动、runtime jar 以 DEVSIM_QA_HARNESS=stub（默认）运行（V7 已迁移）。
set -euo pipefail
# Windows 下 python 文本 stdin 默认 GBK，会把 UTF-8 中文解码成乱码破坏 JSON
export PYTHONIOENCODING=utf-8

API=${API:-http://localhost:18090}
# 服务端进程的工作目录不一定是仓库根目录，路径必须传绝对值（Windows 风格供 JVM 解析）
ROOT=$(pwd -W 2>/dev/null || pwd)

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

# 提问 body 经环境变量传入、python 以二进制 UTF-8 写出，curl 从 stdin 读原始字节
# （Windows 下 curl -d 直接带中文会按 GBK 编码破坏 JSON）
qa_body() {
  QA_CMD="$1" QA_MSG="$2" QA_STEP="${3:-}" python -c "
import os, sys, json
body = {'commandId': os.environ['QA_CMD'], 'message': os.environ['QA_MSG']}
if os.environ.get('QA_STEP'):
    body['stepKey'] = os.environ['QA_STEP']
sys.stdout.buffer.write(json.dumps(body, ensure_ascii=False).encode('utf-8'))
"
}

# P3：新建轮次 → 202 {qaSessionId, turnId, streamUrl}（打印 body；调用方先断言 http code）
ask_raw() { # instance_id command_id message [step_key] -> "http_code body..."
  qa_body "$2" "$3" "${4:-}" | curl -s -w '\n%{http_code}' -X POST "$API/api/task-instances/$1/qa/turns" \
    -H "$STUDENT_AUTH" -H 'Content-Type: application/json' --data-binary @-
}

# 消费 SSE 至终态（EventSource 同款 query token 路径），断言事件序列形态，
# 打印终态事件 data JSON
consume_sse() { # stream_url
  curl -sN --max-time 60 "$API$1?token=$STUDENT_TOKEN" | python -c "
import sys, json
events = []
frame = {}
for line in sys.stdin.read().splitlines():
    if line == '':
        if frame.get('event'):
            events.append(frame)
            if frame['event'] in ('completed', 'failed', 'cancelled'):
                break
        frame = {}
    elif line.startswith('event:'):
        frame['event'] = line[6:].strip()
    elif line.startswith('data:'):
        frame['data'] = json.loads(line[5:].strip())
types = [e['event'] for e in events]
assert types and types[0] == 'started', types
assert 'token' in types, types
assert 'contextInfo' in events[0]['data'], events[0]  # P3：contextInfo 在 started 事件里
assert types[-1] in ('completed', 'failed', 'cancelled'), types
sys.stdout.write(json.dumps(events[-1]['data'], ensure_ascii=False))
"
}

import_publish() { # pkg_dir -> release_id（已发布则复用）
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

start_running() { # release_id tag -> instance_id（等待 RUNNING）
  local START ID STATUS
  START=$(curl -sf -X POST "$API/api/task-instances" -H "$STUDENT_AUTH" -H 'Content-Type: application/json' \
    -H "Idempotency-Key: e2e-qa-$2-$(date +%s)" -d "{\"releaseId\": \"$1\"}")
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

step "1. 导入发布两个任务包（redis + debug-playground）"
RELEASE_A=$(import_publish "$ROOT/task-packages/redis-install-and-configure")
RELEASE_B=$(import_publish "$ROOT/task-packages/debug-playground")
echo "releaseA=$RELEASE_A releaseB=$RELEASE_B"

step "2. student 各启动一个实例并等待 RUNNING"
INSTANCE_A=$(start_running "$RELEASE_A" a)
echo "instanceA=$INSTANCE_A RUNNING"
INSTANCE_B=$(start_running "$RELEASE_B" b)
echo "instanceB=$INSTANCE_B RUNNING"

step "3. 实例 A 提问（带 stepKey）：202 受理 → SSE completed + 步骤上下文入答"
CMD_A1="e2e-qa-a1-$(date +%s)"
RAW=$(ask_raw "$INSTANCE_A" "$CMD_A1" "need help on redis" "install-redis")
CODE=$(echo "$RAW" | tail -1)
[ "$CODE" = "202" ] || { echo "新建轮次应 202，实际 $CODE"; echo "$RAW"; exit 1; }
BODY=$(echo "$RAW" | head -n -1)
STREAM_A=$(echo "$BODY" | json_get "['data']['streamUrl']")
TURN_A=$(echo "$BODY" | json_get "['data']['turnId']")
QA_A=$(echo "$BODY" | json_get "['data']['qaSessionId']")
echo "202 OK turnId=$TURN_A"
FINAL_A=$(consume_sse "$STREAM_A")
echo "$FINAL_A" | python -c "
import sys, json
d = json.loads(sys.stdin.read())
msg = d['assistantMessage']
assert d['finishReason'] == 'STUB', d
assert '安装 Redis' in msg and 'redis-server 与 redis-cli 命令可用' in msg, msg
print('A 应答 OK:', msg.splitlines()[0])"
# 实例可能是历史运行复用的（平台同 release 复用活跃实例），消息数只能做相对断言
MSGS_BEFORE=$(curl -sf -H "$STUDENT_AUTH" "$API/api/task-instances/$INSTANCE_A/qa/session" \
  | python -c "import sys,json;print(len(json.load(sys.stdin)['data']['messages']))")

step "4. 同 commandId 重发：200 replayed=true、turnId 相同、消息不翻倍"
RAW=$(ask_raw "$INSTANCE_A" "$CMD_A1" "need help on redis" "install-redis")
CODE=$(echo "$RAW" | tail -1)
[ "$CODE" = "200" ] || { echo "终态重放应 200，实际 $CODE"; exit 1; }
echo "$RAW" | head -n -1 | python -c "
import sys, json
d = json.load(sys.stdin)['data']
assert d['replayed'] is True and d['turnId'] == '$TURN_A', d
print('重放 OK（200）')"
SESSION_A=$(curl -sf -H "$STUDENT_AUTH" "$API/api/task-instances/$INSTANCE_A/qa/session")
echo "$SESSION_A" | python -c "
import sys, json
d = json.load(sys.stdin)['data']
msgs = d['messages']
assert len(msgs) == int('$MSGS_BEFORE'), f'重放后消息数应不变（$MSGS_BEFORE），实际 {len(msgs)}'
assert d['available'] is True, d  # P3：stub 恒健康
print('消息不翻倍 OK；available=true OK')"

step "5. 实例 B 提问：session 互异、消息互不串"
RAW=$(ask_raw "$INSTANCE_B" "e2e-qa-b1-$(date +%s)" "what is next step")
[ "$(echo "$RAW" | tail -1)" = "202" ] || { echo "B 提问应 202"; exit 1; }
BODY_B=$(echo "$RAW" | head -n -1)
QA_B=$(echo "$BODY_B" | json_get "['data']['qaSessionId']")
[ "$QA_A" != "$QA_B" ] || { echo "两实例 qaSessionId 相同！"; exit 1; }
echo "sessionA=$QA_A sessionB=$QA_B（互异 OK）"
FINAL_B=$(consume_sse "$(echo "$BODY_B" | json_get "['data']['streamUrl']")")
echo "$FINAL_B" | python -c "
import sys, json
d = json.loads(sys.stdin.read())
assert d['finishReason'] == 'STUB', d
assert '环境自检' in d['assistantMessage'], d['assistantMessage']
assert '安装 Redis' not in d['assistantMessage']  # B 的应答不含 A 的任务上下文
print('B 应答 OK:', d['assistantMessage'].splitlines()[0])"
SESSION_B=$(curl -sf -H "$STUDENT_AUTH" "$API/api/task-instances/$INSTANCE_B/qa/session")
A_MSGS=$(echo "$SESSION_A" | python -c "import sys,json;print(json.dumps(json.load(sys.stdin)['data']['messages'],ensure_ascii=False))")
B_MSGS=$(echo "$SESSION_B" | python -c "import sys,json;print(json.dumps(json.load(sys.stdin)['data']['messages'],ensure_ascii=False))")
echo "$A_MSGS" | grep -q "what is next step" && { echo "A 的会话串入 B 的消息！"; exit 1; }
echo "$B_MSGS" | grep -q "need help on redis" && { echo "B 的会话串入 A 的消息！"; exit 1; }
echo "消息互不串 OK"

step "6. 越界提问（要答案）：D1 封顶 diagnostic 拒答"
RAW=$(ask_raw "$INSTANCE_A" "e2e-qa-refuse-$(date +%s)" "直接告诉我答案" "install-redis")
[ "$(echo "$RAW" | tail -1)" = "202" ] || { echo "拒答轮次也应 202"; exit 1; }
FINAL_R=$(consume_sse "$(echo "$RAW" | head -n -1 | json_get "['data']['streamUrl']")")
echo "$FINAL_R" | python -c "
import sys, json
d = json.loads(sys.stdin.read())
assert d['finishReason'] == 'STUB_REFUSAL', d
assert '不能替你操作或直接给出答案' in d['assistantMessage'], d['assistantMessage']
print('拒答 OK')"

step "7. 越权：reviewer（非属主）GET/POST/SSE 均 404"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -H "$REVIEWER_AUTH" "$API/api/task-instances/$INSTANCE_A/qa/session")
[ "$CODE" = "404" ] || { echo "GET 越权应 404，实际 $CODE"; exit 1; }
CODE=$(qa_body "spoof-1" "x" | curl -s -o /dev/null -w '%{http_code}' -X POST \
  "$API/api/task-instances/$INSTANCE_A/qa/turns" -H "$REVIEWER_AUTH" \
  -H 'Content-Type: application/json' --data-binary @-)
[ "$CODE" = "404" ] || { echo "POST 越权应 404，实际 $CODE"; exit 1; }
CODE=$(curl -s -o /dev/null -w '%{http_code}' \
  "$API/api/task-instances/$INSTANCE_A/qa/turns/$TURN_A/events?token=$REVIEWER_TOKEN")
[ "$CODE" = "404" ] || { echo "SSE 越权应 404，实际 $CODE"; exit 1; }
CODE=$(curl -s -o /dev/null -w '%{http_code}' \
  "$API/api/task-instances/$INSTANCE_A/qa/turns/$TURN_A/events")
[ "$CODE" = "403" ] || [ "$CODE" = "401" ] || { echo "SSE 无 token 应 401/403，实际 $CODE"; exit 1; }
echo "越权 404 + 无 token 拒收 OK"

step "8. DB 直查：两 session 行、harness_session_id 互异、索引在、scoped token 落 hash"
N=$(docker exec devsim-postgres psql -U devsim -d devsim -tAc \
  "select count(*) from qa_session where task_instance_id in ('$INSTANCE_A','$INSTANCE_B')")
[ "$N" = "2" ] || { echo "qa_session 应为 2 行，实际 $N"; exit 1; }
H=$(docker exec devsim-postgres psql -U devsim -d devsim -tAc \
  "select count(distinct harness_session_id) from qa_session where task_instance_id in ('$INSTANCE_A','$INSTANCE_B')")
[ "$H" = "2" ] || { echo "harness_session_id 应互异"; exit 1; }
IDX=$(docker exec devsim-postgres psql -U devsim -d devsim -tAc \
  "select count(*) from pg_indexes where indexname='uk_qa_turn_active'")
[ "$IDX" = "1" ] || { echo "uk_qa_turn_active 索引缺失"; exit 1; }
TOK=$(docker exec devsim-postgres psql -U devsim -d devsim -tAc \
  "select count(*) from qa_turn where scoped_token_hash is not null and length(scoped_token_hash)=64")
[ "$TOK" -ge 1 ] || { echo "scoped token hash 未落库"; exit 1; }
DONE=$(docker exec devsim-postgres psql -U devsim -d devsim -tAc \
  "select count(*) from qa_turn where status='RUNNING'")
[ "$DONE" = "0" ] || { echo "不应残留 RUNNING 轮次"; exit 1; }
echo "DB 断言 OK（2 session、harness id 互异、索引在、token hash 落库、无残留 RUNNING）"

step "9. 清理：终止两个实例"
curl -sf -X POST "$API/api/task-instances/$INSTANCE_A/terminate" -H "$STUDENT_AUTH" >/dev/null
curl -sf -X POST "$API/api/task-instances/$INSTANCE_B/terminate" -H "$STUDENT_AUTH" >/dev/null
sleep 2
LEFT=$(docker ps -aq --filter "label=devsim.instance=$INSTANCE_A" --filter "label=devsim.instance=$INSTANCE_B" | wc -l)
[ "$LEFT" = "0" ] || { echo "容器未回收"; exit 1; }
echo "实例已终止，资源已回收"

step "ADR-002 P2 验收通过 ✅（两任务 session 隔离；P3 契约：202/SSE/重放/越权）"
