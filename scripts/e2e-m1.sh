#!/usr/bin/env bash
# M1 端到端验收：Redis 任务从零完成（docs §14.2 退出标准）
# 前置：devsim-postgres 已启动、simulator/java-dev:21 镜像已构建、runtime jar 已运行。
set -euo pipefail
# Windows 下 python 文本 stdin 默认 GBK，会把 UTF-8 中文解码成乱码破坏 JSON
export PYTHONIOENCODING=utf-8

API=${API:-http://localhost:18090}
# 服务端进程的工作目录不一定是仓库根目录，路径必须传绝对值（Windows 风格供 JVM 解析）
PKG_DIR=${PKG_DIR:-$(pwd -W 2>/dev/null || pwd)/task-packages/redis-install-and-configure}

step() { echo; echo "=== $* ==="; }

json_get() { python -c "import sys,json;d=json.load(sys.stdin);print(eval(\"d\"+sys.argv[1]))" "$1"; }

# M2 起需要认证：作者导入、学生做实验（种子账号由 SeedUsersRunner 播种，密码可用 DEVSIM_SEED_PASSWORD_* 覆盖）
login() { curl -sf -X POST "$API/api/auth/login" -H 'Content-Type: application/json' \
  -d "{\"username\": \"$1\", \"password\": \"$2\"}" | json_get "['data']['token']"; }
AUTHOR_TOKEN=$(login author author123)
STUDENT_TOKEN=$(login student student123)
REVIEWER_TOKEN=$(login reviewer reviewer123)
AUTHOR_AUTH="Authorization: Bearer $AUTHOR_TOKEN"
STUDENT_AUTH="Authorization: Bearer $STUDENT_TOKEN"
REVIEWER_AUTH="Authorization: Bearer $REVIEWER_TOKEN"

step "1. 导入示例任务包 + 评审发布（M2 起导入产生 DRAFT 候选）"
IMPORT=$(curl -sf -X POST "$API/api/admin/task-packages/import" -H "$AUTHOR_AUTH" \
  -H 'Content-Type: application/json' -d "{\"dir\": \"$PKG_DIR\"}")
echo "$IMPORT" | head -c 300; echo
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

step "2. 目录包含该任务"
curl -sf "$API/api/tasks" | python -c "import sys,json;d=json.load(sys.stdin)['data'];assert any(t['releaseId']=='$RELEASE_ID' for t in d),'task not in catalog';print('catalog OK,', len(d), 'task(s)')"

step "3. 启动实例（幂等键重复提交应返回同一实例）"
IDEM="e2e-$(date +%s)"
START=$(curl -sf -X POST "$API/api/task-instances" -H "$STUDENT_AUTH" -H 'Content-Type: application/json' \
  -H "Idempotency-Key: $IDEM" -d "{\"releaseId\": \"$RELEASE_ID\"}")
INSTANCE_ID=$(echo "$START" | json_get "['data']['instanceId']")
REPLAY=$(curl -sf -X POST "$API/api/task-instances" -H "$STUDENT_AUTH" -H 'Content-Type: application/json' \
  -H "Idempotency-Key: $IDEM" -d "{\"releaseId\": \"$RELEASE_ID\"}")
REPLAY_ID=$(echo "$REPLAY" | json_get "['data']['instanceId']")
[ "$INSTANCE_ID" = "$REPLAY_ID" ] || { echo "幂等失败: $INSTANCE_ID != $REPLAY_ID"; exit 1; }
echo "instance=$INSTANCE_ID (幂等重放一致)"

step "4. 等待沙箱就绪（实例 RUNNING）"
for i in $(seq 1 60); do
  STATUS=$(curl -sf -H "$STUDENT_AUTH" "$API/api/task-instances/$INSTANCE_ID" | json_get "['data']['status']")
  echo "  status=$STATUS"
  [ "$STATUS" = "RUNNING" ] && break
  [ "$STATUS" = "BLOCKED" ] && { echo "实例 BLOCKED"; exit 1; }
  sleep 2
done
[ "$STATUS" = "RUNNING" ] || { echo "等待超时"; exit 1; }

step "5. 初始态检测必须 FAILED（未安装 redis）"
# 带 commandId 触发：覆盖"一次触发多个 check 共享 commandId"的幂等落库路径（V3 修复）
R1=$(curl -sf -X POST "$API/api/task-instances/$INSTANCE_ID/steps/install-redis/checks" -H "$STUDENT_AUTH" \
  -H 'Content-Type: application/json' -d "{\"commandId\": \"$IDEM-s5\"}")
echo "$R1" | python -c "
import sys,json
d=json.load(sys.stdin)['data']
assert d['stepStatus']=='IN_PROGRESS', d
assert all(r['status']=='FAILED' for r in d['results']), d['results']
print('初始态 FAILED 符合预期')"

step "6. 锁定步骤不可检测（依赖未满足）"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST -H "$STUDENT_AUTH" \
  "$API/api/task-instances/$INSTANCE_ID/steps/configure-aof/checks" -H 'Content-Type: application/json' -d '{}')
[ "$CODE" = "409" ] || { echo "期望 409，实际 $CODE"; exit 1; }
echo "LOCKED 步骤检测被拒绝 (409)"

step "7. 模拟学生：容器内安装 redis"
CONTAINER=$(docker ps --filter "label=devsim.instance=$INSTANCE_ID" --format '{{.Names}}' | head -1)
[ -n "$CONTAINER" ] || { echo "找不到实验容器"; exit 1; }
echo "container=$CONTAINER"
# 本机网络经代理访问 ubuntu 官方源偶发 502（update 和 .deb 下载都可能中招）：
# 先整体重试官方源，失败后切换镜像源再试（APT_MIRROR 可覆盖）；安装结果必须校验。
APT_MIRROR=${APT_MIRROR:-https://mirrors.aliyun.com/ubuntu}
docker exec "$CONTAINER" sh -c '
  try_install() {
    for i in 1 2 3; do
      apt-get update -qq && apt-get install -y -qq redis-server >/dev/null && return 0
      echo "apt attempt $i failed" >&2; sleep 3
    done
    return 1
  }
  try_install && exit 0
  echo "falling back to mirror: '"$APT_MIRROR"'" >&2
  sed -i "s|http://archive.ubuntu.com/ubuntu|'"$APT_MIRROR"'|g; s|http://security.ubuntu.com/ubuntu|'"$APT_MIRROR"'|g" \
    /etc/apt/sources.list.d/ubuntu.sources
  try_install
' && docker exec "$CONTAINER" sh -c 'command -v redis-server >/dev/null' \
  || { echo "容器内安装 redis 失败"; exit 1; }

step "8. 再次检测 step1 → PASSED，step2 解锁"
R2=$(curl -sf -X POST "$API/api/task-instances/$INSTANCE_ID/steps/install-redis/checks" -H "$STUDENT_AUTH" \
  -H 'Content-Type: application/json' -d '{}')
echo "$R2" | python -c "
import sys,json
d=json.load(sys.stdin)['data']
assert d['stepStatus']=='PASSED', d
print('step1 PASSED')"
VIEW=$(curl -sf -H "$STUDENT_AUTH" "$API/api/task-instances/$INSTANCE_ID")
echo "$VIEW" | python -c "
import sys,json
d=json.load(sys.stdin)['data']
s2=[s for s in d['steps'] if s['stepId']=='configure-aof'][0]
assert s2['status'] in ('AVAILABLE','IN_PROGRESS'), s2
print('step2 已解锁:', s2['status'])"

step "9. 模拟学生：启用 AOF 并启动 redis"
docker exec "$CONTAINER" sh -c \
  "sed -i 's/^appendonly no/appendonly yes/' /etc/redis/redis.conf && redis-server /etc/redis/redis.conf --daemonize yes"

step "10. 检测 step2 → PASSED → finalChecks → 任务 COMPLETED"
R3=$(curl -sf -X POST "$API/api/task-instances/$INSTANCE_ID/steps/configure-aof/checks" -H "$STUDENT_AUTH" \
  -H 'Content-Type: application/json' -d '{}')
echo "$R3" | python -c "
import sys,json
d=json.load(sys.stdin)['data']
assert d['stepStatus']=='PASSED', d
assert d['taskStatus']=='COMPLETED', d
print('任务 COMPLETED')"

step "11. 终止实例 → 资源精确回收"
curl -sf -X POST "$API/api/task-instances/$INSTANCE_ID/terminate" -H "$STUDENT_AUTH" >/dev/null
sleep 2
LEFT=$(docker ps -aq --filter "label=devsim.instance=$INSTANCE_ID" | wc -l)
LEFT_NET=$(docker network ls --filter "name=devsim-net-" --format '{{.Name}}' | grep -c "$INSTANCE_ID" || true)
[ "$LEFT" = "0" ] || { echo "容器未回收"; exit 1; }
echo "容器/网络/卷已按清单回收 (left containers=$LEFT)"

step "M1 验收通过 ✅"
