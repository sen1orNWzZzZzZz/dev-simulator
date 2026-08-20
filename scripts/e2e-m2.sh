#!/usr/bin/env bash
# M2 端到端验收：评审发布 + 租约 + 实例观察全链路（docs §14.2）
#   五角色登录 → author 导入(DRAFT) → 未发布不可启动(409) → submit(自动校验 TESTED)
#   → author approve 被拒(403) → reviewer approve(PUBLISHED) → student 启动 →
#   租约预警落库 → renew 单次封顶 60min → instructor 观察/强杀被拒(403) →
#   admin 强杀(审计事件+零残留) → deprecate → archive
# 每轮用时间戳派生独立 task id/版本，可重复执行（幂等）。
# 前置：devsim-postgres 已启动、simulator/java-dev:21 镜像已构建、runtime jar 已运行。
set -euo pipefail
# Windows 下 python 文本 stdin 默认 GBK，会把 UTF-8 中文解码成乱码破坏 JSON
export PYTHONIOENCODING=utf-8

API=${API:-http://localhost:18090}
SUFFIX=$(date +%s)
TASK_ID="lease-e2e-$SUFFIX"
REPO_UNIX=$(pwd)
PKG_DIR_UNIX="$REPO_UNIX/task-packages/.e2e-m2-$SUFFIX"
PKG_DIR=$(pwd -W 2>/dev/null || pwd)/task-packages/.e2e-m2-$SUFFIX

step() { echo; echo "=== $* ==="; }
json_get() { python -c "import sys,json;d=json.load(sys.stdin);print(eval(\"d\"+sys.argv[1]))" "$1"; }

cleanup() { rm -rf "$PKG_DIR_UNIX"; }
trap cleanup EXIT

# 基于 2min 租约验证包派生本轮独立任务（id/version/timeout=3m 给流程留余量）
mkdir -p "$PKG_DIR_UNIX"
sed -e "s/id: lease-timeout-test/id: $TASK_ID/" \
    -e "s/version: 1.0.0/version: 1.0.$SUFFIX/" \
    -e "s/timeout: 2m/timeout: 3m/" \
    task-packages/lease-timeout-test/task.yaml > "$PKG_DIR_UNIX/task.yaml"

step "0. 五角色登录"
login() { curl -sf -X POST "$API/api/auth/login" -H 'Content-Type: application/json' \
  -d "{\"username\": \"$1\", \"password\": \"$2\"}" | json_get "['data']['token']"; }
AUTHOR=$(login author author123)
STUDENT=$(login student student123)
REVIEWER=$(login reviewer reviewer123)
INSTRUCTOR=$(login instructor instructor123)
ADMIN=$(login admin admin123)
AUTHOR_AUTH="Authorization: Bearer $AUTHOR"
STUDENT_AUTH="Authorization: Bearer $STUDENT"
REVIEWER_AUTH="Authorization: Bearer $REVIEWER"
INSTRUCTOR_AUTH="Authorization: Bearer $INSTRUCTOR"
ADMIN_AUTH="Authorization: Bearer $ADMIN"
echo "五角色 token 获取成功"

step "1. author 导入任务包 → DRAFT 候选"
IMPORT=$(curl -sf -X POST "$API/api/admin/task-packages/import" -H "$AUTHOR_AUTH" \
  -H 'Content-Type: application/json' -d "{\"dir\": \"$PKG_DIR\"}")
RID=$(echo "$IMPORT" | json_get "['data']['releaseId']")
echo "$IMPORT" | python -c "
import sys,json
d=json.load(sys.stdin)['data']
assert d['status']=='DRAFT', d
assert d['reusedExisting']==False, d
print('导入为 DRAFT:', d['digest'][:16])"

step "2. 未发布版本不可启动（409）"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$API/api/task-instances" -H "$STUDENT_AUTH" \
  -H 'Content-Type: application/json' -d "{\"releaseId\": \"$RID\"}")
[ "$CODE" = "409" ] || { echo "期望 409，实际 $CODE"; exit 1; }
echo "DRAFT 启动被拒 (409)"

step "3. author 提交评审 → 自动校验通过 TESTED"
SUBMIT=$(curl -sf -X POST "$API/api/admin/releases/$RID/submit" -H "$AUTHOR_AUTH")
echo "$SUBMIT" | python -c "
import sys,json
d=json.load(sys.stdin)['data']
assert d['status']=='TESTED', d
print('submit → TESTED')"

step "4. author 尝试自审 → 403"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$API/api/admin/releases/$RID/approve" -H "$AUTHOR_AUTH")
[ "$CODE" = "403" ] || { echo "期望 403，实际 $CODE"; exit 1; }
echo "作者 approve 被拒 (403)"

step "5. reviewer 批准 → PUBLISHED"
APPROVE=$(curl -sf -X POST "$API/api/admin/releases/$RID/approve" -H "$REVIEWER_AUTH")
echo "$APPROVE" | python -c "
import sys,json
d=json.load(sys.stdin)['data']
assert d['status']=='PUBLISHED', d
print('approve → PUBLISHED')"

step "6. 目录包含该任务"
curl -sf "$API/api/tasks" | python -c "
import sys,json
d=json.load(sys.stdin)['data']
assert any(t['releaseId']=='$RID' for t in d), 'task not in catalog'
print('catalog OK')"

step "7. student 启动实例 → RUNNING"
START=$(curl -sf -X POST "$API/api/task-instances" -H "$STUDENT_AUTH" -H 'Content-Type: application/json' \
  -H "Idempotency-Key: e2e-m2-$SUFFIX" -d "{\"releaseId\": \"$RID\"}")
IID=$(echo "$START" | json_get "['data']['instanceId']")
for i in $(seq 1 60); do
  ST=$(curl -sf -H "$STUDENT_AUTH" "$API/api/task-instances/$IID" | json_get "['data']['status']")
  [ "$ST" = "RUNNING" ] && break
  [ "$ST" = "BLOCKED" ] && { echo "实例 BLOCKED"; exit 1; }
  sleep 2
done
[ "$ST" = "RUNNING" ] || { echo "等待超时: $ST"; exit 1; }
echo "instance=$IID RUNNING（租约 3m）"

step "8. 租约预警落库（lease_warning_sent + lease-warning 事件）"
for i in $(seq 1 9); do
  WARN=$(docker exec devsim-postgres psql -U devsim -d devsim -tAc \
    "select lease_warning_sent from task_instance where id='$IID'")
  [ "$WARN" = "t" ] && break; sleep 10
done
[ "$WARN" = "t" ] || { echo "预警标记未落库"; exit 1; }
EV=$(docker exec devsim-postgres psql -U devsim -d devsim -tAc \
  "select count(*) from outbox_event where aggregate_id='$IID' and event_type='lease-warning'")
[ "$EV" -ge 1 ] || { echo "lease-warning 事件缺失"; exit 1; }
echo "预警 OK（事件 $EV 条）"

step "9. renew 120min → 单次封顶 60min + 预警标记重置"
E1=$(curl -sf -H "$STUDENT_AUTH" "$API/api/task-instances/$IID" | json_get "['data']['expiresAt']")
RENEW=$(curl -sf -X POST "$API/api/task-instances/$IID/renew" -H "$STUDENT_AUTH" \
  -H 'Content-Type: application/json' -d '{"minutes": 120}')
E2=$(echo "$RENEW" | json_get "['data']['expiresAt']")
python -c "
from datetime import datetime
f=lambda s: datetime.fromisoformat(s.replace('Z','+00:00'))
d=(f('$E2')-f('$E1')).total_seconds()
assert 59*60 <= d <= 61*60, f'expected 60min cap, got {d/60:.1f}min'
print('续租封顶 60min OK')"
WARN2=$(docker exec devsim-postgres psql -U devsim -d devsim -tAc \
  "select lease_warning_sent from task_instance where id='$IID'")
[ "$WARN2" = "f" ] || { echo "续租后预警标记未重置"; exit 1; }
echo "预警标记已重置（续出预警窗口）"

step "10. instructor 观察实例（列表 + 详情时间线）"
curl -sf -H "$INSTRUCTOR_AUTH" "$API/api/admin/instances" | python -c "
import sys,json
d=json.load(sys.stdin)['data']
row=[r for r in d if r['instanceId']=='$IID'][0]
assert row['taskKey']=='$TASK_ID', row
print('instructor 列表可见:', row['taskKey'], row['status'])"
curl -sf -H "$INSTRUCTOR_AUTH" "$API/api/admin/instances/$IID" | python -c "
import sys,json
d=json.load(sys.stdin)['data']
tl=[e['eventType'] for e in d['timeline']]
assert 'lease-warning' in tl and 'sandbox-status' in tl, tl
print('详情时间线含 lease-warning ✓')"

step "11. instructor 强杀被拒(403) → admin 强杀（审计 + 零残留）"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST -H "$INSTRUCTOR_AUTH" \
  "$API/api/admin/instances/$IID/force-terminate")
[ "$CODE" = "403" ] || { echo "期望 403，实际 $CODE"; exit 1; }
FT=$(curl -sf -X POST -H "$ADMIN_AUTH" "$API/api/admin/instances/$IID/force-terminate")
echo "$FT" | python -c "
import sys,json
assert json.load(sys.stdin)['data']['status']=='TERMINATED'
print('admin 强杀 → TERMINATED')"
sleep 2
LEFT=$(docker ps -aq --filter "label=devsim.instance=$IID" | wc -l)
[ "$LEFT" = "0" ] || { echo "容器未回收"; exit 1; }
AUDIT=$(docker exec devsim-postgres psql -U devsim -d devsim -tAc \
  "select count(*) from outbox_event where aggregate_id='$IID' and event_type='admin-action'")
[ "$AUDIT" -ge 1 ] || { echo "admin-action 审计事件缺失"; exit 1; }
echo "容器零残留 + 审计事件落库"

step "12. reviewer 弃用 → 目录下架"
curl -sf -X POST -H "$REVIEWER_AUTH" "$API/api/admin/definitions/$TASK_ID/deprecate" >/dev/null
curl -sf "$API/api/tasks" | python -c "
import sys,json
d=json.load(sys.stdin)['data']
assert not any(t['releaseId']=='$RID' for t in d), 'deprecated task still in catalog'
print('DEPRECATED 后目录不再展示')"

step "13. admin 归档"
curl -sf -X POST -H "$ADMIN_AUTH" "$API/api/admin/definitions/$TASK_ID/archive" >/dev/null
curl -sf -H "$REVIEWER_AUTH" "$API/api/admin/definitions" | python -c "
import sys,json
d=json.load(sys.stdin)['data']
row=[r for r in d if r['taskKey']=='$TASK_ID'][0]
assert row['status']=='ARCHIVED', row
print('definition → ARCHIVED')"

step "14. 评审审计链完整（IMPORT→SUBMIT→AUTO_TEST_PASS→APPROVE→DEPRECATE→ARCHIVE）"
docker exec devsim-postgres psql -U devsim -d devsim -tAc \
  "select action from task_review where release_id='$RID' order by created_at" | python -c "
import sys
actions=[l.strip() for l in sys.stdin if l.strip()]
for need in ['IMPORT','SUBMIT','AUTO_TEST_PASS','APPROVE']:
    assert need in actions, (need, actions)
print('task_review 审计链:', ' → '.join(actions))"

step "M2 验收通过 ✅"
