#!/usr/bin/env bash
# ADR-002 P1 端到端验收：Redis 示例可重建关键操作时间线（RFC §20 退出标准）
# 覆盖：shell hook 采集（UNTRUSTED）+ 入库前脱敏 + UI 事件幂等 + check/lifecycle 平台事件
#       + 单调 cursor 时间线 + 越权 404。
# 前置：devsim-postgres 已启动、runtime jar 已运行（V5 迁移已执行）。
# 本脚本会重建 simulator/java-dev:21 镜像（hook 注入）。
set -euo pipefail
# Windows 下 python 文本 stdin 默认 GBK，会把 UTF-8 中文解码成乱码破坏 JSON
export PYTHONIOENCODING=utf-8

API=${API:-http://localhost:18090}
# 服务端进程的工作目录不一定是仓库根目录，路径必须传绝对值（Windows 风格供 JVM 解析）
PKG_DIR=${PKG_DIR:-$(pwd -W 2>/dev/null || pwd)/task-packages/redis-install-and-configure}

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

step "0. 重建 workspace 镜像（内置 activity hook）"
if ! docker build -q -t simulator/java-dev:21 deploy/images/java-dev >/dev/null 2>&1; then
  # registry 拉取 base 失败（镜像站抖动）时回退：基于本地既有 java-dev 镜像叠加 hook 层，
  # 结果与全量构建等价（base 层内容不变，仅新增 hook 文件与两个 source 行）。
  echo "全量构建失败（registry 网络），回退为本地镜像叠加 hook 层"
  docker images -q simulator/java-dev:21 | grep -q . || { echo "本地无 java-dev 镜像可回退"; exit 1; }
  TMPBUILD=$(mktemp -d)
  cp deploy/images/java-dev/activity-hook.sh "$TMPBUILD/"
  cat > "$TMPBUILD/Dockerfile" <<'EOF'
FROM simulator/java-dev:21
COPY activity-hook.sh /etc/devsim/activity-hook.sh
RUN echo 'source /etc/devsim/activity-hook.sh' > /etc/profile.d/devsim-activity.sh \
    && echo 'source /etc/devsim/activity-hook.sh' >> /etc/bash.bashrc \
    && mkdir -p /var/log/devsim-activity
EOF
  docker build -q -t simulator/java-dev:21 "$TMPBUILD" >/dev/null
  rm -rf "$TMPBUILD"
fi
echo "image ready"

step "1. 导入示例任务包 + 评审发布"
IMPORT=$(curl -sf -X POST "$API/api/admin/task-packages/import" -H "$AUTHOR_AUTH" \
  -H 'Content-Type: application/json' -d "{\"dir\": \"$PKG_DIR\"}")
RELEASE_ID=$(echo "$IMPORT" | json_get "['data']['releaseId']")
REL_STATUS=$(echo "$IMPORT" | json_get "['data']['status']")
echo "releaseId=$RELEASE_ID status=$REL_STATUS"
case "$REL_STATUS" in
  PUBLISHED|DEPRECATED) echo "已有发布版本，直接复用" ;;
  DRAFT)
    curl -sf -X POST "$API/api/admin/releases/$RELEASE_ID/submit" -H "$AUTHOR_AUTH" >/dev/null
    curl -sf -X POST "$API/api/admin/releases/$RELEASE_ID/approve" -H "$REVIEWER_AUTH" >/dev/null
    echo "DRAFT → submit → approve 完成" ;;
  TESTED)
    curl -sf -X POST "$API/api/admin/releases/$RELEASE_ID/approve" -H "$REVIEWER_AUTH" >/dev/null
    echo "TESTED → approve 完成" ;;
  *) echo "意外的 release 状态: $REL_STATUS"; exit 1 ;;
esac

step "2. 启动实例并等待 RUNNING（应产生 sandbox.started 平台事件）"
START=$(curl -sf -X POST "$API/api/task-instances" -H "$STUDENT_AUTH" -H 'Content-Type: application/json' \
  -H "Idempotency-Key: e2e-act-$(date +%s)" -d "{\"releaseId\": \"$RELEASE_ID\"}")
INSTANCE_ID=$(echo "$START" | json_get "['data']['instanceId']")
echo "instance=$INSTANCE_ID"
STATUS=""
for i in $(seq 1 60); do
  STATUS=$(curl -sf -H "$STUDENT_AUTH" "$API/api/task-instances/$INSTANCE_ID" | json_get "['data']['status']")
  [ "$STATUS" = "RUNNING" ] && break
  [ "$STATUS" = "BLOCKED" ] && { echo "实例 BLOCKED"; exit 1; }
  sleep 2
done
[ "$STATUS" = "RUNNING" ] || { echo "等待超时"; exit 1; }
echo "instance RUNNING"

step "3. 模拟终端操作：bash 登录交互 shell 注入命令（含一条秘密命令）"
CONTAINER=$(docker ps --filter "label=devsim.instance=$INSTANCE_ID" --format '{{.Names}}' | head -1)
[ -n "$CONTAINER" ] || { echo "找不到实验容器"; exit 1; }
echo "container=$CONTAINER"
# -i 强制交互式：profile.d/bash.bashrc 的 hook 生效；逐行回车模拟真实输入
printf 'redis-cli --version\npwd\nexport TOKEN=supersecret\n' | docker exec -i "$CONTAINER" bash -li >/dev/null 2>&1

step "4. 等待采集器两轮轮询（默认 5s 间隔）"
sleep 12

step "5. 时间线断言：shell 命令成对出现、trust=UNTRUSTED、脱敏生效"
TL=$(curl -sf -H "$STUDENT_AUTH" "$API/api/task-instances/$INSTANCE_ID/activity")
echo "$TL" | python -c "
import sys, json
events = json.load(sys.stdin)['data']
started = [e for e in events if e['eventType'] == 'terminal.command.started']
completed = [e for e in events if e['eventType'] == 'terminal.command.completed']
cmds = []
for e in started:
    assert e['trust'] == 'UNTRUSTED', e
    p = json.loads(e['payloadJson'])
    cmds.append(p.get('command') or f\"sensitive:{p.get('commandCategory')}\")
assert any('redis-cli --version' in c for c in cmds), cmds
assert any(c == 'pwd' for c in cmds), cmds
redacted = [json.loads(e['payloadJson']) for e in started
            if json.loads(e['payloadJson']).get('sensitive')]
assert len(redacted) == 1 and redacted[0]['commandCategory'] == 'export' and redacted[0]['digest'], redacted
# started/completed 成对：每条 completed 的 cmdId 都能对上一条 started 的 eventId
started_ids = {e['eventId'] for e in started}
for e in completed:
    p = json.loads(e['payloadJson'])
    assert isinstance(p.get('exitCode'), int), e
    assert p.get('cmdId') in started_ids, ('孤立 completed', e)
# 注：redis-cli 此时尚未安装（第一步任务），其退出码为 127——不断言全 0
print('shell 事件 OK:', cmds)
cursors = [e['cursor'] for e in events]
assert cursors == sorted(cursors), 'cursor 必须单调递增'
print('cursor 单调递增 OK,', len(events), 'events')"
# 明文秘密绝不能出现在 API 响应里
echo "$TL" | grep -q "supersecret" && { echo "秘密明文泄露（API）"; exit 1; }
# 也不能出现在库里（全表扫描）
LEAK=$(docker exec devsim-postgres psql -U devsim -d devsim -tAc \
  "select count(*) from task_activity_event where payload_json::text like '%supersecret%'")
[ "$LEAK" = "0" ] || { echo "秘密明文泄露（DB, $LEAK 行）"; exit 1; }
echo "脱敏 OK（API 与 DB 均无明文）"

step "6. UI 事件：step.selected 上报 + 同 eventId 重复不翻倍"
EVT_ID="e2e-step-sel-$(date +%s)"
curl -sf -X POST "$API/api/task-instances/$INSTANCE_ID/activity" -H "$STUDENT_AUTH" \
  -H 'Content-Type: application/json' \
  -d "{\"eventType\": \"step.selected\", \"stepKey\": \"install-redis\", \"eventId\": \"$EVT_ID\"}" >/dev/null
curl -sf -X POST "$API/api/task-instances/$INSTANCE_ID/activity" -H "$STUDENT_AUTH" \
  -H 'Content-Type: application/json' \
  -d "{\"eventType\": \"step.selected\", \"stepKey\": \"install-redis\", \"eventId\": \"$EVT_ID\"}" >/dev/null
TL=$(curl -sf -H "$STUDENT_AUTH" "$API/api/task-instances/$INSTANCE_ID/activity")
echo "$TL" | python -c "
import sys, json
events = json.load(sys.stdin)['data']
sel = [e for e in events if e['eventType'] == 'step.selected']
assert len(sel) == 1, f'重复 eventId 产生了 {len(sel)} 条事件'
assert sel[0]['trust'] == 'USER_REPORTED' and sel[0]['source'] == 'UI', sel[0]
assert sel[0]['stepKey'] == 'install-redis', sel[0]
print('step.selected 幂等 OK')"
# 类型白名单：非法 eventType → 400
CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$API/api/task-instances/$INSTANCE_ID/activity" \
  -H "$STUDENT_AUTH" -H 'Content-Type: application/json' \
  -d "{\"eventType\": \"terminal.command.started\", \"eventId\": \"spoof-1\"}")
[ "$CODE" = "400" ] || { echo "伪造平台事件应 400，实际 $CODE"; exit 1; }
echo "事件类型白名单 OK（UI 不能伪造 terminal.* 事件）"

step "7. 检测 + 续期：平台事件落时间线（check.requested/completed、sandbox.renewed）"
curl -sf -X POST "$API/api/task-instances/$INSTANCE_ID/steps/install-redis/checks" -H "$STUDENT_AUTH" \
  -H 'Content-Type: application/json' -d "{\"commandId\": \"e2e-act-$(date +%s)\"}" >/dev/null
curl -sf -X POST "$API/api/task-instances/$INSTANCE_ID/renew" -H "$STUDENT_AUTH" \
  -H 'Content-Type: application/json' -d '{"minutes": 15}' >/dev/null
TL=$(curl -sf -H "$STUDENT_AUTH" "$API/api/task-instances/$INSTANCE_ID/activity")
echo "$TL" | python -c "
import sys, json
events = json.load(sys.stdin)['data']
types = [e['eventType'] for e in events]
for expected in ('sandbox.started', 'check.requested', 'check.completed', 'sandbox.renewed'):
    assert expected in types, (expected, types)
req = [e for e in events if e['eventType'] == 'check.requested'][0]
done = [e for e in events if e['eventType'] == 'check.completed'][0]
assert req['trust'] == 'PLATFORM' and done['trust'] == 'PLATFORM'
p = json.loads(done['payloadJson'])
assert p['status'] == 'FAILED', p  # redis 未安装，初始态必须 FAILED
assert req['stepKey'] == 'install-redis' and done['stepKey'] == 'install-redis'
cursors = [e['cursor'] for e in events]
assert cursors == sorted(cursors)
print('平台事件 OK:', types)
print('=== Redis 示例操作时间线可重建（退出标准达成）===')"

step "8. 越权：reviewer（非属主非观察角色）读写均 404"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -H "$REVIEWER_AUTH" "$API/api/task-instances/$INSTANCE_ID/activity")
[ "$CODE" = "404" ] || { echo "GET 越权应 404，实际 $CODE"; exit 1; }
CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$API/api/task-instances/$INSTANCE_ID/activity" \
  -H "$REVIEWER_AUTH" -H 'Content-Type: application/json' \
  -d "{\"eventType\": \"step.selected\", \"stepKey\": \"install-redis\", \"eventId\": \"x\"}")
[ "$CODE" = "404" ] || { echo "POST 越权应 404，实际 $CODE"; exit 1; }
echo "越权 404 OK"

step "9. 清理：终止实例"
curl -sf -X POST "$API/api/task-instances/$INSTANCE_ID/terminate" -H "$STUDENT_AUTH" >/dev/null
sleep 2
LEFT=$(docker ps -aq --filter "label=devsim.instance=$INSTANCE_ID" | wc -l)
[ "$LEFT" = "0" ] || { echo "容器未回收"; exit 1; }
echo "实例已终止，资源已回收"

step "ADR-002 P1 验收通过 ✅"
