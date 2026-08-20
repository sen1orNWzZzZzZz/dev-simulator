#!/usr/bin/env bash
# M2-4 评审流验证：import→DRAFT → submit→自动校验 → approve→PUBLISHED →
# reject 路径（新版本驳回+重导入复位）→ 目录可见性 → DRAFT 不可启动
set -euo pipefail
# Windows 下 python 文本 stdin 默认 GBK，会把 UTF-8 中文解码成乱码破坏 JSON
export PYTHONIOENCODING=utf-8
API=${API:-http://localhost:18090}
PKG_DIR=${PKG_DIR:-$(pwd -W 2>/dev/null || pwd)/task-packages/redis-install-and-configure}
# 每次运行用唯一版本号，保证脚本幂等可重跑
SUFFIX=$(date +%s)
VB="1.1.$SUFFIX"
VC="1.2.$SUFFIX"

json_get() { python -c "import sys,json;print(eval('json.load(sys.stdin)'+sys.argv[1]))" "$1"; }
login() { curl -sf -X POST "$API/api/auth/login" -H 'Content-Type: application/json' \
  -d "{\"username\": \"$1\", \"password\": \"$2\"}" | json_get "['data']['token']"; }
AUTHOR="Authorization: Bearer $(login author author123)"
REVIEWER="Authorization: Bearer $(login reviewer reviewer123)"
STUDENT="Authorization: Bearer $(login student student123)"

step() { echo; echo "=== $* ==="; }

step "1. 新版本 $VB 导入 → DRAFT 候选"
TMP_PKG=$(mktemp -d)
cp -r "$PKG_DIR/." "$TMP_PKG/"
sed -i "s/version: 1.0.0/version: $VB/" "$TMP_PKG/task.yaml"
IMP=$(curl -sf -X POST "$API/api/admin/task-packages/import" -H "$AUTHOR" -H 'Content-Type: application/json' \
  -d "{\"dir\": \"$(echo "$TMP_PKG" | sed 's|/tmp|C:/Users/22318/AppData/Local/Temp|' 2>/dev/null || echo "$TMP_PKG")\"}")
echo "$IMP" | head -c 300; echo
RID=$(echo "$IMP" | json_get "['data']['releaseId']")
[ "$(echo "$IMP" | json_get "['data']['status']")" = "DRAFT" ] || { echo "导入未落 DRAFT"; exit 1; }

step "2. DRAFT 不可启动（学生 409）"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$API/api/task-instances" -H "$STUDENT" \
  -H 'Content-Type: application/json' -d "{\"releaseId\": \"$RID\"}")
[ "$CODE" = "409" ] || { echo "期望 409 实际 $CODE"; exit 1; }
echo "DRAFT 启动被拒 (409)"

step "3. 作者 submit → 自动校验 → TESTED"
SUB=$(curl -sf -X POST "$API/api/admin/releases/$RID/submit" -H "$AUTHOR")
[ "$(echo "$SUB" | json_get "['data']['status']")" = "TESTED" ] || { echo "$SUB"; exit 1; }
echo "TESTED"

step "4. 作者越权 approve（403）"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$API/api/admin/releases/$RID/approve" -H "$AUTHOR")
[ "$CODE" = "403" ] || { echo "期望 403 实际 $CODE"; exit 1; }
echo "author approve 被拒 (403)"

step "5. 审核员 approve → PUBLISHED，目录出现 $VB"
APR=$(curl -sf -X POST "$API/api/admin/releases/$RID/approve" -H "$REVIEWER")
[ "$(echo "$APR" | json_get "['data']['status']")" = "PUBLISHED" ] || { echo "$APR"; exit 1; }
curl -sf "$API/api/tasks" | python -c "
import sys,json
d=json.load(sys.stdin)['data']
assert any(t['version']=='$VB' for t in d), d
print('catalog 含 $VB')"

step "6. 新版本 $VC 走驳回路径"
TMP_PKG2=$(mktemp -d)
cp -r "$PKG_DIR/." "$TMP_PKG2/"
sed -i "s/version: 1.0.0/version: $VC/" "$TMP_PKG2/task.yaml"
IMP2=$(curl -sf -X POST "$API/api/admin/task-packages/import" -H "$AUTHOR" -H 'Content-Type: application/json' \
  -d "{\"dir\": \"$(echo "$TMP_PKG2" | sed 's|/tmp|C:/Users/22318/AppData/Local/Temp|' 2>/dev/null || echo "$TMP_PKG2")\"}")
RID2=$(echo "$IMP2" | json_get "['data']['releaseId']")
curl -sf -X POST "$API/api/admin/releases/$RID2/submit" -H "$AUTHOR" >/dev/null
# 驳回无理由 → 400
CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$API/api/admin/releases/$RID2/reject" -H "$REVIEWER" \
  -H 'Content-Type: application/json' -d '{"reason":"  "}')
[ "$CODE" = "400" ] || { echo "无理由驳回期望 400 实际 $CODE"; exit 1; }
# 驳回理由用 ASCII：Windows 控制台 curl 会把中文按 GBK 编码，破坏 JSON body
REJ=$(curl -sf -X POST "$API/api/admin/releases/$RID2/reject" -H "$REVIEWER" \
  -H 'Content-Type: application/json' -d '{"reason":"demo rejection"}')
[ "$(echo "$REJ" | json_get "['data']['status']")" = "REJECTED" ] || { echo "$REJ"; exit 1; }
echo "$VC REJECTED"

step "7. 同内容重导入 → 复位 DRAFT（可再次提交）"
IMP3=$(curl -sf -X POST "$API/api/admin/task-packages/import" -H "$AUTHOR" -H 'Content-Type: application/json' \
  -d "{\"dir\": \"$(echo "$TMP_PKG2" | sed 's|/tmp|C:/Users/22318/AppData/Local/Temp|' 2>/dev/null || echo "$TMP_PKG2")\"}")
[ "$(echo "$IMP3" | json_get "['data']['reusedExisting']")" = "True" ] || { echo "$IMP3"; exit 1; }
[ "$(echo "$IMP3" | json_get "['data']['status']")" = "DRAFT" ] || { echo "$IMP3"; exit 1; }
echo "重导入复位 DRAFT (reused)"

step "8. review-detail：diff / 风险 / 评审记录"
# 直接管道给 python：响应内含转义序列，经 shell 变量 + echo 会被重解释
curl -sf "$API/api/admin/releases/$RID/review-detail" -H "$REVIEWER" | python -c "
import sys,json
d=json.load(sys.stdin)['data']
prev=d['previousRelease']
assert prev is not None and prev['version']!=d['release']['version'], prev
actions=[r['action'] for r in d['records']]
assert actions==['IMPORT','SUBMIT','AUTO_TEST_PASS','APPROVE'], actions
assert d['latestReportJson'], 'missing validation report'
print('review-detail OK: prev=%s, records: %s' % (prev['version'], ','.join(actions)))"

rm -rf "$TMP_PKG" "$TMP_PKG2"
echo; echo "=== M2-4 评审流验证通过 ✅ ==="
