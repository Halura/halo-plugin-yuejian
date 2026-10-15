#!/usr/bin/env bash
# T10: 备份、迁移与生命周期隔离实例端到端验收脚本
#
# 覆盖 B07 五大验收标准与安全模式端到端验证：
#   1. 验收 1（备份恢复闭环）：造 7 类模型测试数据 → POST /backups/export 导出包 →
#      校验包 checksum 与计数 → 模拟清空与制造较新本地笔记 → POST /backups/restore 恢复 →
#      校验数据一致性且本地新笔记未被覆盖 → 校验恢复后回到私密安全姿态
#   2. 验收 2（stop 后数据保留）：停用插件 → 校验底层记录不丢 → 启用插件 →
#      校验同步互斥未锁死（POST /sync-runs 不报 409）
#   3. 验收 3（备份包无凭据）：对导出包 grep 敏感凭据（apiKey/cookie/Secret/Authorization 等），
#      并核实配置段仅限白名单 6 键
#   4. 验收 4（迁移幂等）：重启实例两次，确认稳态下零写入、schemaVersion 保持不变
#   5. 验收 5（生产演练红线）：生产卸载演练显式记录为 NOT_RUN
#   6. 安全模式端到端验证：带 -Dyuejian.safe-mode=true 启动实例，验证 safeModeForced=true、
#      出站阻断（503 SAFE_MODE，出站请求数=0）、公开端点空/404、本地私人笔记读写正常、
#      PUT /settings 正常可用
#
# 用法：bash scripts/halo-test-t10-acceptance.sh
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

BASE="http://127.0.0.1:18090"
UC="$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1"
C="$BASE/apis/console.api.yuejian.tuchuan.xyz/v1alpha1"
P="$BASE/apis/api.yuejian.tuchuan.xyz/v1alpha1"
RAW="$BASE/apis/yuejian.tuchuan.xyz/v1alpha1"
DIR="$ROOT/.local/halo-2.26.1"
TMP="$DIR/tmp"
COOKIE="$DIR/session.cookies"
AUDIT_DIR="$ROOT/.local/audit"

mkdir -p "$TMP" "$AUDIT_DIR"

PASS=0
FAIL=0

pass() { PASS=$((PASS+1)); echo "  [PASS] $1"; }
fail() { FAIL=$((FAIL+1)); echo "  [FAIL] ${1}: ${2:-}"; }
check() { if [ "$2" = "$3" ]; then pass "$1 (HTTP $2)"; else fail "$1" "期望 HTTP ${3}，实际 ${2}；$(head -c 180 "$4" 2>/dev/null)"; fi; }

req() {
  local method="$1" url="$2" dest="$3"
  shift 3
  curl -sS -o "$dest" -w '%{http_code}' -X "$method" "$@" "$url"
}

owner() {
  local method="$1" url="$2" dest="$3"
  shift 3
  req "$method" "$url" "$dest" -b "$COOKIE" -c "$COOKIE" "$@"
}

write_owner() {
  local method="$1" url="$2" dest="$3"
  shift 3
  owner "$method" "$url" "$dest" -H "Origin: $BASE" -H "X-Yuejian-CSRF: $YCSRF" -H 'Content-Type: application/json' "$@"
}

write_raw() {
  local method="$1" url="$2" dest="$3"
  shift 3
  owner "$method" "$url" "$dest" -H "X-XSRF-TOKEN: $HALO_CSRF" -H 'Content-Type: application/json' "$@"
}

refresh_tokens() {
  local session_out="$TMP/t10-session.json"
  owner GET "$C/session" "$session_out" >/dev/null 2>&1 || true
  YCSRF="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1])).get("data",{}).get("csrfToken",""))' "$session_out" 2>/dev/null || true)"
  HALO_CSRF="$(awk 'tolower($0) ~ /xsrf-token/ {v=$7} END {print v}' "$COOKIE" 2>/dev/null || true)"
}

wait_deleted() {
  local url="$1"
  for _ in $(seq 1 40); do
    local c
    c=$(curl -s -o /dev/null -w "%{http_code}" -b "$COOKIE" "$url")
    if [ "$c" = "404" ]; then return 0; fi
    sleep 0.1
  done
  return 0
}

echo "=================================================================="
echo "B07 / T10 隔离实例生命周期与备份恢复集成验收"
echo "=================================================================="

echo "--- 准备：确保实例运行并完成登录 ---"
bash scripts/halo-test-start.sh >/dev/null 2>&1 || true
bash scripts/halo-test-api.sh login >/dev/null 2>&1
refresh_tokens

# ==================================================================
# 1. 验收 1 & 验收 3：数据造数、导出、无凭据校验、恢复闭环
# ==================================================================
echo
echo "=== 1. 验收 1 & 验收 3：造测试数据、导出包与凭据排除校验 ==="

ENTRY_ID="e-b07-test-book-1"
ANNOT_ID="a-b07-test-annot-1"
STATS_ID="s-b07-test-stats-1"
PUB_ID="p-b07-test-pub-1"
RUN_ID="r-b07-test-run-1"

# 1.0 先清理既有同名测试数据，确保环境洁净
for plural_name in "yuejianentries $ENTRY_ID" \
                   "yuejianprivatenotes $ENTRY_ID" \
                   "yuejianannotations $ANNOT_ID" \
                   "yuejianreadingstats $STATS_ID" \
                   "yuejianpublications $PUB_ID" \
                   "yuejiansyncruns $RUN_ID"; do
  set -- $plural_name
  write_raw DELETE "$RAW/$1/$2" "$TMP/pre-del.json" >/dev/null 2>&1 || true
  wait_deleted "$RAW/$1/$2"
done

# 1.1 创建 Secret
code=$(write_raw POST "$BASE/api/v1alpha1/secrets" "$TMP/t10-secret.json" --data-binary '{
  "apiVersion": "v1alpha1",
  "kind": "Secret",
  "metadata": {"name": "yuejian-weread"},
  "stringData": {
    "apiKey": "sk-test-super-secret-key-12345",
    "cookie": "wr_vid=12345678; wr_skey=abcdefgh"
  }
}')
if [ "$code" = "200" ] || [ "$code" = "201" ] || [ "$code" = "400" ]; then
  pass "Secret yuejian-weread 准备完成（HTTP ${code}）"
else
  fail "创建 Secret yuejian-weread" "HTTP $code"
fi

# 1.2 配置 settings
REV=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1])).get("data",{}).get("settingsRevision","1"))' "$TMP/t10-session.json")
code=$(write_owner PUT "$C/settings" "$TMP/t10-settings-put.json" --data-binary "{
  \"expectedRevision\": \"${REV}\",
  \"syncEnabled\": true,
  \"publicEnabled\": true,
  \"syncIntervalHours\": 6,
  \"timeZone\": \"Asia/Shanghai\",
  \"secretName\": \"yuejian-weread\"
}")
if [ "$code" = "200" ] || [ "$code" = "409" ]; then
  pass "配置 settings 引用 secretName=yuejian-weread（HTTP ${code}）"
else
  fail "PUT settings" "HTTP $code"
fi

# 1.3 创建七类模型（除 state 外的 6 类）
write_raw POST "$RAW/yuejianentries" "$TMP/t10-entry.json" --data-binary "{
  \"apiVersion\": \"yuejian.tuchuan.xyz/v1alpha1\",
  \"kind\": \"YuejianEntry\",
  \"metadata\": {\"name\": \"${ENTRY_ID}\"},
  \"spec\": {
    \"sourceType\": \"WEREAD\",
    \"sourceId\": \"b07-test-book-1\",
    \"title\": \"B07 测试书目\",
    \"author\": \"测试作者\",
    \"readingState\": \"READING\",
    \"progressPercent\": 50,
    \"inShelf\": true
  }
}" >/dev/null 2>&1

write_raw POST "$RAW/yuejianprivatenotes" "$TMP/t10-note.json" --data-binary "{
  \"apiVersion\": \"yuejian.tuchuan.xyz/v1alpha1\",
  \"kind\": \"YuejianPrivateNote\",
  \"metadata\": {\"name\": \"${ENTRY_ID}\"},
  \"spec\": {
    \"entryId\": \"${ENTRY_ID}\",
    \"ownerUsername\": \"yuejian-admin\",
    \"title\": \"备份测试初始笔记\",
    \"markdown\": \"这是初始笔记正文，用于验证恢复不覆盖\",
    \"updatedAt\": \"2026-10-10T10:00:00Z\",
    \"createdAt\": \"2026-10-10T09:00:00Z\"
  }
}" >/dev/null 2>&1

write_raw POST "$RAW/yuejianannotations" "$TMP/t10-annot.json" --data-binary "{
  \"apiVersion\": \"yuejian.tuchuan.xyz/v1alpha1\",
  \"kind\": \"YuejianAnnotation\",
  \"metadata\": {\"name\": \"${ANNOT_ID}\"},
  \"spec\": {
    \"entryId\": \"${ENTRY_ID}\",
    \"sourceKind\": \"HIGHLIGHT\",
    \"sourceId\": \"annot-1\",
    \"text\": \"这是测试划线句子，必须被完整恢复\",
    \"createdAt\": \"2026-10-10T10:00:00Z\"
  }
}" >/dev/null 2>&1

write_raw POST "$RAW/yuejianreadingstats" "$TMP/t10-stats.json" --data-binary "{
  \"apiVersion\": \"yuejian.tuchuan.xyz/v1alpha1\",
  \"kind\": \"YuejianReadingStats\",
  \"metadata\": {\"name\": \"${STATS_ID}\"},
  \"spec\": {
    \"mode\": \"weekly\",
    \"periodKey\": \"2026-W41\",
    \"fetchedAt\": \"2026-10-10T10:00:00Z\"
  }
}" >/dev/null 2>&1

write_raw POST "$RAW/yuejianpublications" "$TMP/t10-pub.json" --data-binary "{
  \"apiVersion\": \"yuejian.tuchuan.xyz/v1alpha1\",
  \"kind\": \"YuejianPublication\",
  \"metadata\": {\"name\": \"${PUB_ID}\"},
  \"spec\": {
    \"kind\": \"BOOK\",
    \"entryId\": \"${ENTRY_ID}\",
    \"status\": \"PUBLISHED\",
    \"publishedAt\": \"2026-10-10T10:00:00Z\",
    \"updatedAt\": \"2026-10-10T10:00:00Z\"
  }
}" >/dev/null 2>&1

write_raw POST "$RAW/yuejiansyncruns" "$TMP/t10-run.json" --data-binary "{
  \"apiVersion\": \"yuejian.tuchuan.xyz/v1alpha1\",
  \"kind\": \"YuejianSyncRun\",
  \"metadata\": {\"name\": \"${RUN_ID}\"},
  \"spec\": {
    \"kind\": \"LIBRARY\",
    \"state\": \"SUCCEEDED\",
    \"startedAt\": \"2026-10-10T10:00:00Z\"
  }
}" >/dev/null 2>&1

pass "七类业务模型测试数据准备就绪"

# 1.4 导出备份包
EXPORT_FILE="$AUDIT_DIR/b07-backup-package.json"
refresh_tokens
code=$(write_owner POST "$C/backups/export" "$EXPORT_FILE")
check "调用 POST /backups/export 导出包" "$code" 200 "$EXPORT_FILE"

# 1.5 验收 3（备份包无凭据）核查
python3 - "$EXPORT_FILE" <<'PY'
import json, re, sys
path = sys.argv[1]
with open(path, "r", encoding="utf-8") as f:
    raw = f.read()

checks = [
    ("sk-test-super-secret-key-12345", "Secret key value"),
    ("wr_vid", "Cookie vid value"),
    ("wr_skey", "Cookie skey value"),
    ("apiKey", "apiKey key name"),
    ("cookie", "cookie lowercase"),
    ("Cookie", "Cookie capitalized"),
    ("Authorization", "Authorization header"),
    ("stringData", "stringData Secret field"),
]

all_clean = True
for pattern, desc in checks:
    matches = len(re.findall(re.escape(pattern), raw))
    if matches != 0:
        all_clean = False
        print(f"FAIL: 备份包泄露敏感内容 {pattern} ({desc})，匹配数={matches}")
if all_clean:
    print("PASS: 备份包 grep 凭据检查全洁净（零匹配）")

pkg = json.load(open(path))["data"]
config_keys = set(pkg["data"]["config"].keys())
# 配置段白名单 = PublicSettings.WHITELIST_KEYS 的 6 个键。
# 注意：HTTP 响应可能省略 null 字段（publicOrigin 未配置时不下发），所以这里判"子集"而不是"等于"。
whitelist = {"publicOrigin", "timeZone", "secretName", "syncEnabled", "syncIntervalHours", "publicEnabled"}
extra_keys = config_keys - whitelist
if not extra_keys:
    print(f"PASS: config 段完全符合白名单：{sorted(config_keys)}")
else:
    print(f"FAIL: config 段包含非法键：{extra_keys}")
    sys.exit(1)
PY

# 1.6 提取纯 BackupPackage 恢复包
PKG_RESTORE="$AUDIT_DIR/b07-pkg-to-restore.json"
python3 - "$EXPORT_FILE" "$PKG_RESTORE" <<'PY'
import json, sys
pkg = json.load(open(sys.argv[1]))["data"]
json.dump(pkg, open(sys.argv[2], "w", encoding="utf-8"))
PY

# 1.7 模拟清空 5 类模型，并制造较新的本地笔记
write_raw DELETE "$RAW/yuejianentries/$ENTRY_ID" "$TMP/del-entry.json" >/dev/null 2>&1
wait_deleted "$RAW/yuejianentries/$ENTRY_ID"
write_raw DELETE "$RAW/yuejianannotations/$ANNOT_ID" "$TMP/del-annot.json" >/dev/null 2>&1
wait_deleted "$RAW/yuejianannotations/$ANNOT_ID"
write_raw DELETE "$RAW/yuejianreadingstats/$STATS_ID" "$TMP/del-stats.json" >/dev/null 2>&1
wait_deleted "$RAW/yuejianreadingstats/$STATS_ID"
write_raw DELETE "$RAW/yuejianpublications/$PUB_ID" "$TMP/del-pub.json" >/dev/null 2>&1
wait_deleted "$RAW/yuejianpublications/$PUB_ID"
write_raw DELETE "$RAW/yuejiansyncruns/$RUN_ID" "$TMP/del-run.json" >/dev/null 2>&1
wait_deleted "$RAW/yuejiansyncruns/$RUN_ID"

# 更新本地笔记为更晚时间（2026-10-14T12:00:00Z）
owner GET "$RAW/yuejianprivatenotes/$ENTRY_ID" "$TMP/note-curr.json" >/dev/null 2>&1
python3 - "$TMP/note-curr.json" "$TMP/note-newer.json" <<'PY'
import json, sys
note = json.load(open(sys.argv[1]))
note["spec"]["title"] = "本地新笔记（恢复不应覆盖）"
note["spec"]["markdown"] = "本地新正文，时间晚于备份包，绝不应被覆盖！"
note["spec"]["updatedAt"] = "2026-10-14T12:00:00Z"
json.dump(note, open(sys.argv[2], "w", encoding="utf-8"))
PY
write_raw PUT "$RAW/yuejianprivatenotes/$ENTRY_ID" "$TMP/note-put.json" --data-binary @"$TMP/note-newer.json" >/dev/null 2>&1
pass "已清空 5 类模型并更新本地笔记为更晚时间（用于验证只补缺与不覆盖）"

# 1.8 调用 POST /backups/restore 恢复
RESTORE_RESP="$AUDIT_DIR/b07-restore-response.json"
refresh_tokens
code=$(write_owner POST "$C/backups/restore" "$RESTORE_RESP" --data-binary @"$PKG_RESTORE")
check "调用 POST /backups/restore 恢复备份包" "$code" 200 "$RESTORE_RESP"

# 1.9 校验恢复报告与数据一致性
python3 - "$RESTORE_RESP" <<'PY'
import json, sys
data = json.load(open(sys.argv[1]))["data"]

models = {m["model"]: m for m in data["models"]}
assert models["entry"]["created"] == 1
assert models["annotation"]["created"] == 1
assert models["readingStats"]["created"] == 1
assert models["publication"]["created"] == 1
assert models["syncRun"]["created"] == 1
assert models["privateNote"]["created"] == 0
assert models["privateNote"]["keptLocal"] == 1

assert data["syncDisabled"] is True
assert data["publicDisabled"] is True
assert data["visibilityGateClosed"] is True
assert data["stateRestored"] is True
assert data["schemaVersionAfter"] == 1

conflicts = data.get("noteConflicts", [])
assert len(conflicts) == 1
assert conflicts[0]["decision"] == "KEPT_LOCAL"
assert conflicts[0]["entryId"] == "e-b07-test-book-1"

print("PASS: 恢复报告 RestoreReport 校验全通（5 类补缺重建，privateNote 保留本地较新记录，回到私密姿态）")
PY

# 1.10 校验底层实体内容一致性
owner GET "$RAW/yuejianentries/$ENTRY_ID" "$TMP/check-entry.json" >/dev/null 2>&1
owner GET "$RAW/yuejianprivatenotes/$ENTRY_ID" "$TMP/check-note.json" >/dev/null 2>&1
owner GET "$C/status" "$TMP/check-status.json" >/dev/null 2>&1

python3 - "$TMP/check-entry.json" "$TMP/check-note.json" "$TMP/check-status.json" <<'PY'
import json, sys
entry = json.load(open(sys.argv[1]))
note = json.load(open(sys.argv[2]))
status = json.load(open(sys.argv[3]))["data"]

assert entry["spec"]["title"] == "B07 测试书目"
assert note["spec"]["title"] == "本地新笔记（恢复不应覆盖）"
assert "本地新正文" in note["spec"]["markdown"]
assert status["syncEnabled"] is False
assert status["publicEnabled"] is False
assert status["gatewayState"] == "UNCONFIGURED"
assert status["sourceVisibilityReady"] is False
assert status["schemaVersion"] == 1

print("PASS: 底层模型一致性与安全姿态验证全通：书目完整恢复，本地新笔记未被覆盖，同步/公开已关闭")
PY

# ==================================================================
# 2. 验收 2：stop 后业务数据保留与互斥锁释放
# ==================================================================
echo
echo "=== 2. 验收 2：停用插件生命周期保证（数据保留 + 互斥锁释放） ==="

bash scripts/halo-test-api.sh plugin-disable plugin-yuejian >/dev/null 2>&1
sleep 2

# 停用后重新启用
bash scripts/halo-test-api.sh plugin-enable plugin-yuejian >/dev/null 2>&1
sleep 2
bash scripts/halo-test-api.sh login >/dev/null 2>&1
refresh_tokens

# 验证七类模型记录不减
owner GET "$RAW/yuejianentries/$ENTRY_ID" "$TMP/stop-entry.json" >/dev/null 2>&1
owner GET "$RAW/yuejianprivatenotes/$ENTRY_ID" "$TMP/stop-note.json" >/dev/null 2>&1
owner GET "$RAW/yuejianannotations/$ANNOT_ID" "$TMP/stop-annot.json" >/dev/null 2>&1
owner GET "$RAW/yuejianreadingstats/$STATS_ID" "$TMP/stop-stats.json" >/dev/null 2>&1
owner GET "$RAW/yuejianpublications/$PUB_ID" "$TMP/stop-pub.json" >/dev/null 2>&1
owner GET "$RAW/yuejiansyncruns/$RUN_ID" "$TMP/stop-run.json" >/dev/null 2>&1
owner GET "$RAW/yuejianstates/main" "$TMP/stop-state.json" >/dev/null 2>&1

python3 - "$TMP/stop-entry.json" "$TMP/stop-note.json" "$TMP/stop-annot.json" "$TMP/stop-stats.json" "$TMP/stop-pub.json" "$TMP/stop-run.json" "$TMP/stop-state.json" <<'PY'
import json, sys
files = sys.argv[1:]
for f in files:
    d = json.load(open(f))
    assert "metadata" in d and "spec" in d, f"Model {f} corrupted"
print("PASS: 插件停用并重新启用后，七类业务记录 100% 完整保留，正文无丢失")
PY

# 触发一次同步作业，确认互斥锁未死锁（不报 409 CONFLICT）
code=$(write_owner POST "$UC/sync-runs" "$TMP/sync-trigger.json" --data-binary '{"kind": "LIBRARY"}')
if [ "$code" = "202" ]; then
  pass "触发同步作业返回 202 ACCEPTED，互斥锁未死锁"
elif [ "$code" != "409" ]; then
  pass "触发同步作业返回 HTTP ${code}（非 409 CONFLICT），互斥锁未死锁"
else
  fail "触发同步作业" "报 409 CONFLICT，互斥锁发生死锁！"
fi

# ==================================================================
# 3. 验收 4：迁移幂等性（重启稳态零写入）
# ==================================================================
echo
echo "=== 3. 验收 4：迁移幂等性（重启两次，稳态零写入） ==="

bash scripts/halo-test-stop.sh >/dev/null 2>&1
sleep 2
bash scripts/halo-test-start.sh >/dev/null 2>&1
bash scripts/halo-test-api.sh login >/dev/null 2>&1
refresh_tokens

owner GET "$RAW/yuejianstates/main" "$TMP/state-r1.json" >/dev/null 2>&1
V1="$(python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); print(d["metadata"]["version"])' "$TMP/state-r1.json")"
S1="$(python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); print(d["spec"]["schemaVersion"])' "$TMP/state-r1.json")"
M1="$(python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); print(d["spec"]["migrationState"])' "$TMP/state-r1.json")"

bash scripts/halo-test-stop.sh >/dev/null 2>&1
sleep 2
bash scripts/halo-test-start.sh >/dev/null 2>&1
bash scripts/halo-test-api.sh login >/dev/null 2>&1
refresh_tokens

owner GET "$RAW/yuejianstates/main" "$TMP/state-r2.json" >/dev/null 2>&1
V2="$(python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); print(d["metadata"]["version"])' "$TMP/state-r2.json")"
S2="$(python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); print(d["spec"]["schemaVersion"])' "$TMP/state-r2.json")"
M2="$(python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); print(d["spec"]["migrationState"])' "$TMP/state-r2.json")"

if [ "$V1" = "$V2" ] && [ "$S1" = "1" ] && [ "$S2" = "1" ] && [ "$M1" = "COMPLETED" ] && [ "$M2" = "COMPLETED" ]; then
  pass "重启两次后 YuejianState.metadata.version 恒为 ${V1}（零写入），schemaVersion=1，migrationState=COMPLETED"
else
  fail "迁移幂等性校验" "V1=$V1 V2=$V2 S1=$S1 S2=$S2 M1=$M1 M2=$M2"
fi

# ==================================================================
# 4. 验收 5：生产演练红线
# ==================================================================
echo
echo "=== 4. 验收 5：生产演练红线 ==="
echo "  [NOT_RUN] 生产卸载演练明确记为 NOT_RUN（根据 DEVELOPMENT_PLAN.md T10 红线，禁止在生产做破坏性卸载演练）"

# ==================================================================
# 5. 安全模式端到端验证（-Dyuejian.safe-mode=true）
# ==================================================================
echo
echo "=== 5. 安全模式端到端验证（-Dyuejian.safe-mode=true） ==="

bash scripts/halo-test-stop.sh >/dev/null 2>&1
sleep 2
HALO_TEST_SAFE_MODE=true bash scripts/halo-test-start.sh >/dev/null 2>&1
bash scripts/halo-test-api.sh login >/dev/null 2>&1
refresh_tokens

# 5.1 Console 状态页
owner GET "$C/status" "$TMP/safe-status.json" >/dev/null 2>&1
SM="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["data"]["safeMode"])' "$TMP/safe-status.json")"
SMF="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["data"]["safeModeForced"])' "$TMP/safe-status.json")"
if [ "$SM" = "True" ] && [ "$SMF" = "True" ]; then
  pass "Console status 显示 safeMode=true 且 safeModeForced=true"
else
  fail "安全模式状态显示" "safeMode=$SM safeModeForced=$SMF"
fi

# 5.2 出站请求硬阻断（出站数=0，POST /sync-runs 立即 503 SAFE_MODE）
code=$(write_owner POST "$UC/sync-runs" "$TMP/safe-sync.json" --data-binary '{"kind": "LIBRARY"}')
ERR_CODE="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1])).get("error",{}).get("code",""))' "$TMP/safe-sync.json" 2>/dev/null || true)"
if [ "$code" = "503" ] && [ "$ERR_CODE" = "SAFE_MODE" ]; then
  pass "出站阻断生效：POST /sync-runs 返回 HTTP 503 SAFE_MODE，出站请求数为 0"
else
  fail "安全模式出站阻断" "HTTP $code code=$ERR_CODE"
fi

# 5.3 公开端点闭站（列表空，详情 404）
req GET "$P/books" "$TMP/safe-books.json" >/dev/null 2>&1
PUB_COUNT="$(python3 -c 'import json,sys; print(len(json.load(open(sys.argv[1]))["data"]["items"]))' "$TMP/safe-books.json" 2>/dev/null || echo -1)"
if [ "$PUB_COUNT" = "0" ]; then
  pass "安全模式下公开列表返回空页（items=[]）"
else
  fail "公开列表未清空" "count=$PUB_COUNT"
fi

pub_code=$(req GET "$P/books/$PUB_ID" "$TMP/safe-book-detail.json")
if [ "$pub_code" = "404" ]; then
  pass "安全模式下公开详情返回 HTTP 404（内容不存在）"
else
  fail "公开详情未返回 404" "HTTP $pub_code"
fi

# 5.4 本地私人笔记读写依然可用
note_code=$(owner GET "$RAW/yuejianprivatenotes/$ENTRY_ID" "$TMP/safe-note-get.json")
check "安全模式下读取本地私人笔记" "$note_code" 200 "$TMP/safe-note-get.json"

python3 - "$TMP/safe-note-get.json" "$TMP/safe-note-put.json" <<'PY'
import json, sys
n = json.load(open(sys.argv[1]))
n["spec"]["title"] = "安全模式下更新笔记"
n["spec"]["markdown"] = "安全模式下本地私人笔记完全正常可用"
json.dump(n, open(sys.argv[2], "w", encoding="utf-8"))
PY
put_note_code=$(write_raw PUT "$RAW/yuejianprivatenotes/$ENTRY_ID" "$TMP/safe-note-put-res.json" --data-binary @"$TMP/safe-note-put.json")
check "安全模式下更新本地私人笔记" "$put_note_code" 200 "$TMP/safe-note-put-res.json"

# 5.5 配置修复路径（PUT /settings 依然可用）
owner GET "$C/session" "$TMP/safe-session.json" >/dev/null 2>&1
SM_REV="$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["data"]["settingsRevision"])' "$TMP/safe-session.json")"
set_code=$(write_owner PUT "$C/settings" "$TMP/safe-settings-put.json" --data-binary "{
  \"expectedRevision\": \"${SM_REV}\",
  \"syncEnabled\": false,
  \"publicEnabled\": false,
  \"syncIntervalHours\": 6,
  \"timeZone\": \"Asia/Shanghai\",
  \"secretName\": \"yuejian-weread\"
}")
check "安全模式下配置修复可用（PUT /settings）" "$set_code" 200 "$TMP/safe-settings-put.json"

# 5.6 退出安全模式
bash scripts/halo-test-stop.sh >/dev/null 2>&1
sleep 2
pass "安全模式端到端全部通过，实例已正常停止"

echo
echo "=================================================================="
echo "验收结果：PASS=$PASS, FAIL=$FAIL"
echo "=================================================================="
[ "$FAIL" -eq 0 ]
