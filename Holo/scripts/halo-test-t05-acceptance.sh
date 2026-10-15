#!/usr/bin/env bash
# T05 隔离实例验收：私人笔记五端点（列表/读取/写入/删除/导出）真实 HTTP 验收。
#
# 与 t02/t06 脚本并列：证明 §2.3/§4.2/§5.3 私人笔记边界真实生效——
# 私人正文永不公开（ownerGuard/csrfGuard/no-store）、乐观锁语义、HTML fail-closed、
# 导出逐字复制。全程只用 secrets.env 随机口令，不打印任何口令。
#
# 用法：bash scripts/halo-test-t05-acceptance.sh（实例需已运行；jar 已部署由外部保证，
#       本脚本不重复安装 jar——部署与重启由调用方完成）
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
# 实例目录可用 HALO_INSTANCE_DIR 覆盖（与 b08-t05-e2e.sh 同款）：本分支 worktree 里没有 .local。
INSTANCE_DIR="${HALO_INSTANCE_DIR:-$PROJECT_ROOT/.local/halo-2.26.1}"
SECRETS="$INSTANCE_DIR/secrets.env"
TMP_DIR="$INSTANCE_DIR/tmp"
COOKIES="$INSTANCE_DIR/session.cookies"

BASE="http://127.0.0.1:18090"
ORIGIN="$BASE"
CONSOLE_API="$BASE/apis/api.console.halo.run/v1alpha1"
RAW_API="$BASE/apis/yuejian.tuchuan.xyz/v1alpha1"
UC_API="$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1"
CONSOLE_YJ_API="$BASE/apis/console.api.yuejian.tuchuan.xyz/v1alpha1"

mkdir -p "$TMP_DIR"
[ -f "$SECRETS" ] || { echo "缺少 ${SECRETS}：请先运行 scripts/halo-test-start.sh 与 halo-test-setup.sh" >&2; exit 1; }
# shellcheck disable=SC1090
source "$SECRETS"

PASS=0
FAIL=0
pass() { PASS=$((PASS + 1)); printf 'PASS  %s\n' "$1"; }
fail() {
  FAIL=$((FAIL + 1))
  printf 'FAIL  %s\n      %s\n' "$1" "${2:-}"
}

check_code() {
  local expect="$1" desc="$2" actual="$3" body="${4:-}"
  if [ "$actual" = "$expect" ]; then
    pass "${desc}（HTTP ${actual}）"
  else
    fail "$desc" "期望 HTTP ${expect}，实际 $actual  body=$(head -c 200 "$body" 2>/dev/null)"
  fi
}

json_get() {
  python3 -c "import json,sys
try:
    d=json.load(open(sys.argv[1], encoding='utf-8'))
except Exception as e:
    print(''); sys.exit(0)
print($2)" "$1" 2>/dev/null
}

csrf_token_from_jar() { grep -i 'XSRF-TOKEN' "$1" | tail -1 | awk '{print $7}'; }

login_as() {
  local attempt
  for attempt in 1 2 3; do
    if login_as_once "$1" "$2" "$3"; then
      return 0
    fi
    if [ "$attempt" != "3" ]; then
      echo "      [login] $1 第 ${attempt} 次登录未成功（可能被 Halo 登录限速），20 秒后重试"
      sleep 20
    fi
  done
  return 1
}

login_as_once() {
  local user="$1" password="$2" jar="$3"
  local page="$TMP_DIR/login-$(basename "$jar").html"
  rm -f "$jar"
  curl -s -c "$jar" -o "$page" "$BASE/login"
  local csrf public_key enc code result location
  csrf="$(grep -oE 'name="_csrf" value="[^"]+"' "$page" | head -1 | sed -E 's/.*value="([^"]+)".*/\1/')"
  public_key="$(grep -oE 'const publicKey = "[^"]+"' "$page" | head -1 \
    | sed -E 's/const publicKey = "([^"]+)"/\1/' | sed 's/\\//g')"
  echo "$public_key" | base64 -d > "$TMP_DIR/login-pub.der"
  openssl rsa -pubin -inform DER -in "$TMP_DIR/login-pub.der" -out "$TMP_DIR/login-pub.pem" 2>/dev/null
  enc="$(printf '%s' "$password" | openssl pkeyutl -encrypt -pubin -inkey "$TMP_DIR/login-pub.pem" \
        -pkeyopt rsa_padding_mode:pkcs1 | base64 | tr -d '\n')"
  result="$(curl -s -o /dev/null -w '%{http_code} %{redirect_url}' -b "$jar" -c "$jar" -X POST "$BASE/login" \
        --data-urlencode "_csrf=$csrf" \
        --data-urlencode "username=$user" \
        --data-urlencode "password=$enc")"
  code="${result%% *}"
  location="${result#* }"
  [ "$code" = "302" ] && ! printf '%s' "$location" | grep -q '/login'
}

req() {
  local method="$1" url="$2" out="$3"
  shift 3
  curl -s -o "$out" -w '%{http_code}' -X "$method" -b "$COOKIES" -c "$COOKIES" "$@" "$url"
}

req_anon() {
  local method="$1" url="$2" out="$3"
  shift 3
  curl -s -o "$out" -w '%{http_code}' -X "$method" "$@" "$url"
}

# ---------------------------------------------------------------- 前置
echo "== T05 验收开始 =="
code="$(curl -s -o /dev/null -w '%{http_code}' "$BASE/actuator/health/readiness")"
check_code 200 "隔离实例就绪（${BASE}）" "$code"
if [ "$code" != "200" ]; then
  echo "实例未运行，终止。" >&2
  exit 1
fi

# 复用隔离实例已验证的主人会话，避免密集回归触发 Halo 登录限速。
existing_session="000"
if [ -f "$COOKIES" ]; then
  existing_session="$(curl -s -o /dev/null -w '%{http_code}' -b "$COOKIES" "$CONSOLE_YJ_API/session")"
fi
if [ "$existing_session" = "200" ]; then
  pass "复用隔离 Halo 已验证主人会话（未重复登录）"
elif login_as "$HALO_TEST_ADMIN_USER" "$HALO_TEST_ADMIN_PASSWORD" "$COOKIES"; then
  pass "超级管理员登录（RSA 口令加密流程）"
else
  fail "超级管理员登录" "未拿到非登录页 302；可能触发隔离 Halo 登录限速，后续未执行"
  exit 1
fi
HALO_CSRF="$(csrf_token_from_jar "$COOKIES")"

code="$(req GET "$CONSOLE_YJ_API/session" "$TMP_DIR/c-session.json")"
YCSRF="$(json_get "$TMP_DIR/c-session.json" "d['data']['csrfToken']")"
if [ "${#YCSRF}" = "64" ]; then
  pass "C/session 签发 CSRF token（64 位）"
else
  fail "C/session 签发 CSRF token" "长度=${#YCSRF}"
fi

# 幂等清理：删除上一轮残留的私人笔记（存在才删，404/409/428 都跳过）
RESIDUAL_ID="$(python3 -c "
import hashlib
print('e-' + hashlib.sha256('BOOK:t05-note-acceptance'.encode()).hexdigest())")"
code="$(req GET "$UC_API/private-notes/$RESIDUAL_ID" "$TMP_DIR/t05-residual.json")"
if [ "$(json_get "$TMP_DIR/t05-residual.json" "d['data']['exists']")" = "True" ]; then
  RESIDUAL_REV="$(json_get "$TMP_DIR/t05-residual.json" "d['data']['revision']")"
  code="$(curl -s -o /dev/null -w '%{http_code}' -X DELETE -b "$COOKIES" -c "$COOKIES" \
    -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" -H "If-Match: \"${RESIDUAL_REV}\"" \
    "$UC_API/private-notes/$RESIDUAL_ID")"
  echo "      [cleanup] 删除残留笔记 → HTTP $code"
  # 等一致性窗口：读回确认 exists=false 再继续（否则下轮步骤 1 读到残留）
  for i in 1 2 3 4 5; do
    code="$(req GET "$UC_API/private-notes/$RESIDUAL_ID" "$TMP_DIR/t05-residual2.json")"
    [ "$(json_get "$TMP_DIR/t05-residual2.json" "d['data']['exists']")" = "False" ] && break
    sleep 3
  done
fi

# 测试条目（t02 同款：稳定 ID 66 位；sourceType=BOOK；inShelf=true）
ENTRY_ID="$(python3 -c "
import hashlib
print('e-' + hashlib.sha256('BOOK:t05-note-acceptance'.encode()).hexdigest())")"
python3 - "$ENTRY_ID" "$TMP_DIR/t05-entry.json" <<'PY'
import json, sys
entry_id, path = sys.argv[1], sys.argv[2]
entry = {
    "apiVersion": "yuejian.tuchuan.xyz/v1alpha1",
    "kind": "YuejianEntry",
    "metadata": {"name": entry_id, "annotations": {}},
    "spec": {"sourceType": "BOOK", "sourceId": "t05-note-acceptance",
             "title": "私人笔记验收书", "author": "验收作者",
             "readingState": "READING", "progressPercent": 42, "inShelf": True},
}
json.dump(entry, open(path, "w", encoding="utf-8"), ensure_ascii=False)
PY
code="$(req POST "$RAW_API/yuejianentries" "$TMP_DIR/t05-entry-created.json" \
  -H 'Content-Type: application/json' -H "X-XSRF-TOKEN: $HALO_CSRF" \
  --data-binary @"$TMP_DIR/t05-entry.json")"
if [ "$code" = "201" ]; then
  pass "主人创建测试 YuejianEntry（HTTP 201）"
elif [ "$code" = "400" ] && grep -q '名称重复' "$TMP_DIR/t05-entry-created.json"; then
  pass "测试 YuejianEntry 已存在（400 名称重复，重复执行）"
elif [ "$code" = "409" ]; then
  pass "测试 YuejianEntry 已存在（409，重复执行）"
else
  fail "创建测试 YuejianEntry" "HTTP $code  body=$(head -c 200 "$TMP_DIR/t05-entry-created.json")"
fi

# --------------------------------------------- 1. 未创建读取：exists=false 骨架
code="$(req GET "$UC_API/private-notes/$ENTRY_ID" "$TMP_DIR/t05-get1.json")"
check_code 200 "GET 未创建笔记 → 200" "$code" "$TMP_DIR/t05-get1.json"
[ "$(json_get "$TMP_DIR/t05-get1.json" "d['data']['exists']")" = "False" ] \
  && pass "未创建读取 exists=false" \
  || fail "未创建读取 exists=false" "body=$(head -c 200 "$TMP_DIR/t05-get1.json")"
# Jackson 3 默认 NON_NULL：null revision 可能被省略或输出 null，两种都算契约行为
python3 - "$TMP_DIR/t05-get1.json" <<'PY2'
import json, sys
d = json.load(open(sys.argv[1], encoding="utf-8"))
rev = d.get("data", {}).get("revision", "OMITTED")
assert rev in (None, "OMITTED"), f"revision 应为 null/省略，实际 {rev!r}"
print("ok")
PY2
[ $? = 0 ] \
  && pass "未创建读取 revision 为 null（NON_NULL 省略也算过）" \
  || fail "未创建读取 revision=null" "body=$(head -c 200 "$TMP_DIR/t05-get1.json")"

# --------------------------------------------- 2. 创建：expectedRevision=null → 200
python3 - "$TMP_DIR/t05-put1.json" <<'PY'
import json, sys
body = {"title": "第一段笔记", "markdown": "# 标题一\n\n正文第一行。\n\n- 列表项\n", "expectedRevision": None}
json.dump(body, open(sys.argv[1], "w", encoding="utf-8"), ensure_ascii=False)
PY
code="$(req PUT "$UC_API/private-notes/$ENTRY_ID" "$TMP_DIR/t05-put1-resp.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  --data-binary @"$TMP_DIR/t05-put1.json")"
check_code 200 "PUT 创建（expectedRevision=null）→ 200" "$code" "$TMP_DIR/t05-put1-resp.json"
REV1="$(json_get "$TMP_DIR/t05-put1-resp.json" "d['data']['revision']")"
[ -n "$REV1" ] && [ "$REV1" != "None" ] \
  && pass "创建返回十进制 revision（${REV1}）" \
  || fail "创建返回十进制 revision" "body=$(head -c 200 "$TMP_DIR/t05-put1-resp.json")"

# --------------------------------------------- 3. 再次创建（expectedRevision=null）→ 409
code="$(req PUT "$UC_API/private-notes/$ENTRY_ID" "$TMP_DIR/t05-put2-resp.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  --data-binary @"$TMP_DIR/t05-put1.json")"
if [ "$code" = "409" ] && grep -q 'VERSION_CONFLICT\|已存在\|冲突' "$TMP_DIR/t05-put2-resp.json"; then
  pass "null 创建已存在笔记 → 409 冲突"
else
  fail "null 创建已存在笔记" "HTTP $code  body=$(head -c 200 "$TMP_DIR/t05-put2-resp.json")"
fi

# --------------------------------------------- 4. 条件更新：正确 revision → 200 + 新版本
python3 - "$TMP_DIR/t05-put3.json" <<'PY'
import json, sys
body = {"title": "第一段笔记", "markdown": "# 标题一\n\n更新后的正文。\n", "expectedRevision": None}
json.dump(body, open(sys.argv[1], "w", encoding="utf-8"), ensure_ascii=False)
PY
# 用 REV1 做条件更新（替换 expectedRevision）
python3 - "$TMP_DIR/t05-put3.json" "$REV1" "$TMP_DIR/t05-put3b.json" <<'PY'
import json, sys
body = json.load(open(sys.argv[1], encoding="utf-8"))
body["expectedRevision"] = sys.argv[2]
json.dump(body, open(sys.argv[3], "w", encoding="utf-8"), ensure_ascii=False)
PY

code="$(req PUT "$UC_API/private-notes/$ENTRY_ID" "$TMP_DIR/t05-put3-resp.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  --data-binary @"$TMP_DIR/t05-put3b.json")"
check_code 200 "PUT 条件更新（revision=${REV1}）→ 200" "$code" "$TMP_DIR/t05-put3-resp.json"
REV2="$(json_get "$TMP_DIR/t05-put3-resp.json" "d['data']['revision']")"
[ -n "$REV2" ] && [ "$REV2" != "$REV1" ] && [ "$REV2" != "None" ] \
  && pass "更新后 revision 前进（$REV1 → ${REV2}）" \
  || fail "更新后 revision 前进" "REV2=$REV2"

# --------------------------------------------- 5. 条件更新：旧 revision → 409
code="$(req PUT "$UC_API/private-notes/$ENTRY_ID" "$TMP_DIR/t05-put4-resp.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  --data-binary @"$TMP_DIR/t05-put3b.json")"
if [ "$code" = "409" ] && grep -q 'VERSION_CONFLICT\|已被其它请求' "$TMP_DIR/t05-put4-resp.json"; then
  pass "旧 revision 条件更新 → 409"
else
  fail "旧 revision 条件更新" "HTTP $code  body=$(head -c 200 "$TMP_DIR/t05-put4-resp.json")"
fi

# --------------------------------------------- 6. 缺 expectedRevision → 428
python3 - "$TMP_DIR/t05-put5.json" <<'PY'
import json, sys
body = {"title": "缺 revision", "markdown": "正文"}
json.dump(body, open(sys.argv[1], "w", encoding="utf-8"), ensure_ascii=False)
PY
code="$(req PUT "$UC_API/private-notes/$ENTRY_ID" "$TMP_DIR/t05-put5-resp.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  --data-binary @"$TMP_DIR/t05-put5.json")"
if [ "$code" = "428" ] && grep -q 'VERSION_REQUIRED\|缺少 expectedRevision' "$TMP_DIR/t05-put5-resp.json"; then
  pass "缺 expectedRevision → 428"
else
  fail "缺 expectedRevision" "HTTP $code  body=$(head -c 200 "$TMP_DIR/t05-put5-resp.json")"
fi

# --------------------------------------------- 7. HTML fail-closed → 400
python3 - "$TMP_DIR/t05-put6.json" <<'PY'
import json, sys
body = {"title": "带HTML", "markdown": "正文 <script>alert(1)</script> 尾部", "expectedRevision": None}
json.dump(body, open(sys.argv[1], "w", encoding="utf-8"), ensure_ascii=False)
PY
code="$(req PUT "$UC_API/private-notes/$ENTRY_ID" "$TMP_DIR/t05-put6-resp.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  --data-binary @"$TMP_DIR/t05-put6.json")"
if [ "$code" = "400" ] && grep -q 'VALIDATION_FAILED\|HTML' "$TMP_DIR/t05-put6-resp.json"; then
  pass "HTML 正文 fail-closed → 400（不落库）"
else
  fail "HTML 正文 fail-closed" "HTTP $code  body=$(head -c 200 "$TMP_DIR/t05-put6-resp.json")"
fi
# 确认未落库：revision 仍是 REV2
code="$(req GET "$UC_API/private-notes/$ENTRY_ID" "$TMP_DIR/t05-get-after-html.json")"
[ "$(json_get "$TMP_DIR/t05-get-after-html.json" "d['data']['revision']")" = "$REV2" ] \
  && pass "HTML 拒绝后笔记未被修改（revision 仍 ${REV2}）" \
  || fail "HTML 拒绝后笔记未被修改" "body=$(head -c 200 "$TMP_DIR/t05-get-after-html.json")"

# --------------------------------------------- 8. 空正文清空（不是删除）
python3 - "$TMP_DIR/t05-put7.json" <<'PY'
import json, sys
body = {"title": "清空测试", "markdown": "", "expectedRevision": None}
json.dump(body, open(sys.argv[1], "w", encoding="utf-8"), ensure_ascii=False)
PY
python3 - "$TMP_DIR/t05-put7.json" "$REV2" "$TMP_DIR/t05-put7b.json" <<'PY'
import json, sys
body = json.load(open(sys.argv[1], encoding="utf-8"))
body["expectedRevision"] = sys.argv[2]
json.dump(body, open(sys.argv[3], "w", encoding="utf-8"), ensure_ascii=False)
PY
code="$(req PUT "$UC_API/private-notes/$ENTRY_ID" "$TMP_DIR/t05-put7-resp.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  --data-binary @"$TMP_DIR/t05-put7b.json")"
check_code 200 "空正文清空（≠删除）→ 200" "$code" "$TMP_DIR/t05-put7-resp.json"
REV3="$(json_get "$TMP_DIR/t05-put7-resp.json" "d['data']['revision']")"
code="$(req GET "$UC_API/private-notes/$ENTRY_ID" "$TMP_DIR/t05-get-cleared.json")"
[ "$(json_get "$TMP_DIR/t05-get-cleared.json" "d['data']['exists']")" = "True" ] \
  && pass "清空正文后 exists 仍 true（记录未删）" \
  || fail "清空正文后 exists 仍 true" "body=$(head -c 200 "$TMP_DIR/t05-get-cleared.json")"
[ "$(json_get "$TMP_DIR/t05-get-cleared.json" "d['data']['markdown']")" = "" ] \
  && pass "清空后 markdown 为空串" \
  || fail "清空后 markdown 为空串" "body=$(head -c 200 "$TMP_DIR/t05-get-cleared.json")"

# --------------------------------------------- 9. 恢复正文供导出测试
python3 - "$TMP_DIR/t05-put8.json" <<'PY'
import json, sys
body = {"title": "导出验收笔记", "markdown": "# 私人标题\n\n这一行必须逐字出现在导出里。\n密码提示：NOT-A-SECRET\n", "expectedRevision": None}
json.dump(body, open(sys.argv[1], "w", encoding="utf-8"), ensure_ascii=False)
PY
python3 - "$TMP_DIR/t05-put8.json" "$REV3" "$TMP_DIR/t05-put8b.json" <<'PY'
import json, sys
body = json.load(open(sys.argv[1], encoding="utf-8"))
body["expectedRevision"] = sys.argv[2]
json.dump(body, open(sys.argv[3], "w", encoding="utf-8"), ensure_ascii=False)
PY
code="$(req PUT "$UC_API/private-notes/$ENTRY_ID" "$TMP_DIR/t05-put8-resp.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  --data-binary @"$TMP_DIR/t05-put8b.json")"
check_code 200 "恢复正文 → 200" "$code" "$TMP_DIR/t05-put8-resp.json"
REV4="$(json_get "$TMP_DIR/t05-put8-resp.json" "d['data']['revision']")"

# --------------------------------------------- 10. 导出：正文逐字 + no-store + attachment
code="$(curl -s -w '%{http_code}' -D "$TMP_DIR/t05-export-headers.txt" -o "$TMP_DIR/t05-export.md" \
  -b "$COOKIES" -c "$COOKIES" "$UC_API/private-notes/$ENTRY_ID/export")"
check_code 200 "导出 → 200" "$code" "$TMP_DIR/t05-export.md"
grep -qi 'no-store' "$TMP_DIR/t05-export-headers.txt" \
  && pass "导出响应 Cache-Control: no-store" \
  || fail "导出响应 Cache-Control" "headers=$(head -5 "$TMP_DIR/t05-export-headers.txt" | tr '\n' ' ')"
grep -qi 'attachment' "$TMP_DIR/t05-export-headers.txt" \
  && pass "导出 Content-Disposition: attachment" \
  || fail "导出 Content-Disposition" "headers=$(head -5 "$TMP_DIR/t05-export-headers.txt" | tr '\n' ' ')"
grep -qi 'text/markdown' "$TMP_DIR/t05-export-headers.txt" \
  && pass "导出 Content-Type: text/markdown" \
  || fail "导出 Content-Type" "headers=$(head -5 "$TMP_DIR/t05-export-headers.txt" | tr '\n' ' ')"
python3 - "$TMP_DIR/t05-export.md" <<'PY'
import sys
content = open(sys.argv[1], encoding="utf-8").read()
assert "# 导出验收笔记" in content, "标题缺失"
assert "# 私人标题\n\n这一行必须逐字出现在导出里。\n密码提示：NOT-A-SECRET\n" in content, "正文未逐字复制"
assert "书名：私人笔记验收书" in content, "书名缺失"
assert "作者：验收作者" in content, "作者缺失"
print("ok")
PY
[ $? = 0 ] && pass "导出正文逐字复制（标题/正文/书名/作者）" \
  || fail "导出正文逐字复制" "content=$(head -c 200 "$TMP_DIR/t05-export.md" | tr '\n' ' ')"

# --------------------------------------------- 11. 列表 + q 过滤
code="$(req GET "$UC_API/private-notes?page=1&size=20" "$TMP_DIR/t05-list1.json")"
check_code 200 "列表 → 200" "$code" "$TMP_DIR/t05-list1.json"
TOTAL="$(json_get "$TMP_DIR/t05-list1.json" "d['data']['total']")"
[ -n "$TOTAL" ] && [ "$TOTAL" != "None" ] && [ "$TOTAL" != "0" ] \
  && pass "列表 total ≥ 1（${TOTAL}）" \
  || fail "列表 total" "body=$(head -c 200 "$TMP_DIR/t05-list1.json")"
# 正文不出现在列表项
python3 - "$TMP_DIR/t05-list1.json" <<'PY'
import json, sys
d = json.load(open(sys.argv[1], encoding="utf-8"))
items = d.get("data", {}).get("items", [])
assert isinstance(items, list) and len(items) >= 1, "items 空"
for item in items:
    assert "markdown" not in item, "列表项泄露 markdown 字段！"
print("ok")
PY
[ $? = 0 ] && pass "列表项不泄露正文（无 markdown 字段）" \
  || fail "列表项不泄露正文" "body=$(head -c 300 "$TMP_DIR/t05-list1.json")"

code="$(req GET "$UC_API/private-notes?page=1&size=20&q=t05nohitxyz" "$TMP_DIR/t05-list2.json")"
[ "$(json_get "$TMP_DIR/t05-list2.json" "d['data']['total']")" = "0" ] \
  && pass "q 过滤无命中 → total=0" \
  || fail "q 过滤无命中" "body=$(head -c 200 "$TMP_DIR/t05-list2.json")"

# --------------------------------------------- 12. Unicode/UTF-8 边界与两客户端并发（纯合成数据）
python3 - "$TMP_DIR" "$REV4" <<'PY'
import json, pathlib, sys
p, rev = pathlib.Path(sys.argv[1]), sys.argv[2]
for name, title, markdown in (
    ('boundary-ok', '🎉' * 120, '🎉' * 32768),
    ('boundary-title', '🎉' * 121, '安全'),
    ('boundary-body', '安全', 'x' * 131073),
):
    (p / ('t05-' + name + '.json')).write_text(
        json.dumps({'title': title, 'markdown': markdown, 'expectedRevision': rev},
                   ensure_ascii=False), encoding='utf-8')
PY
for pair in 'boundary-ok:200' 'boundary-title:400' 'boundary-body:413'; do
  name="${pair%%:*}"; want="${pair#*:}"
  code="$(req PUT "$UC_API/private-notes/$ENTRY_ID" "$TMP_DIR/t05-$name-response.json" \
    -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
    --data-binary @"$TMP_DIR/t05-$name.json")"
  check_code "$want" "Unicode/UTF-8 $name" "$code" "$TMP_DIR/t05-$name-response.json"
  if [ "$name" = 'boundary-ok' ] && [ "$code" = '200' ]; then
    REV4="$(json_get "$TMP_DIR/t05-$name-response.json" "d['data']['revision']")"
    python3 - "$TMP_DIR" "$REV4" <<'PY'
import json, pathlib, sys
p = pathlib.Path(sys.argv[1])
for name in ('boundary-title', 'boundary-body'):
    f = p / ('t05-' + name + '.json')
    d = json.loads(f.read_text(encoding='utf-8'))
    d['expectedRevision'] = sys.argv[2]
    f.write_text(json.dumps(d, ensure_ascii=False), encoding='utf-8')
PY
  fi
done

python3 - "$TMP_DIR" "$REV4" <<'PY'
import json, pathlib, sys
p = pathlib.Path(sys.argv[1])
for i in (1, 2):
    (p / f't05-concurrent-{i}.json').write_text(json.dumps({
        'title': '并发合成测试', 'markdown': f'客户端{i}',
        'expectedRevision': sys.argv[2]}, ensure_ascii=False), encoding='utf-8')
PY
for i in 1 2; do
  (curl -s -o "$TMP_DIR/t05-concurrent-$i-response.json" -w '%{http_code}' -X PUT \
    -b "$COOKIES" -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
    -H 'Content-Type: application/json' --data-binary @"$TMP_DIR/t05-concurrent-$i.json" \
    "$UC_API/private-notes/$ENTRY_ID" > "$TMP_DIR/t05-concurrent-$i-status.txt") &
done
wait
A="$(< "$TMP_DIR/t05-concurrent-1-status.txt")"
B="$(< "$TMP_DIR/t05-concurrent-2-status.txt")"
if [ "$A,$B" = '200,409' ] || [ "$A,$B" = '409,200' ]; then
  pass "同 revision 两客户端并发仅一方成功（${A}/${B}）"
else
  fail "同 revision 两客户端并发" "期望 200/409，实际 $A/$B"
fi
code="$(req GET "$UC_API/private-notes/$ENTRY_ID" "$TMP_DIR/t05-after-concurrent.json")"
check_code 200 "并发后读取最新 revision" "$code" "$TMP_DIR/t05-after-concurrent.json"
REV4="$(json_get "$TMP_DIR/t05-after-concurrent.json" "d['data']['revision']")"

# --------------------------------------------- 13. 乐观锁删除
code="$(curl -s -o "$TMP_DIR/t05-del1.json" -w '%{http_code}' -X DELETE \
  -b "$COOKIES" -c "$COOKIES" -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  -H 'If-Match: "99999"' \
  "$UC_API/private-notes/$ENTRY_ID")"
if [ "$code" = "409" ] && grep -q 'VERSION_CONFLICT\|已被其它请求' "$TMP_DIR/t05-del1.json"; then
  pass "错误 If-Match（带引号 RFC 7232）删除 → 409"
else
  fail "错误 If-Match（带引号 RFC 7232）删除" "HTTP $code  body=$(head -c 200 "$TMP_DIR/t05-del1.json")"
fi

code="$(curl -s -o "$TMP_DIR/t05-del2.json" -w '%{http_code}' -X DELETE \
  -b "$COOKIES" -c "$COOKIES" -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  "$UC_API/private-notes/$ENTRY_ID")"
if [ "$code" = "428" ] && grep -q 'VERSION_REQUIRED\|缺少 revision' "$TMP_DIR/t05-del2.json"; then
  pass "缺 If-Match 删除 → 428"
else
  fail "缺 If-Match 删除" "HTTP $code  body=$(head -c 200 "$TMP_DIR/t05-del2.json")"
fi

code="$(curl -s -o "$TMP_DIR/t05-del3.json" -w '%{http_code}' -X DELETE \
  -b "$COOKIES" -c "$COOKIES" -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  -H "If-Match: \"${REV4}\"" \
  "$UC_API/private-notes/$ENTRY_ID")"
check_code 204 "正确 If-Match（带引号 RFC 7232）删除 → 204" "$code" "$TMP_DIR/t05-del3.json"
# 删除后读回：Halo 扩展删除→fetch 可见有秒级一致性窗口，轮询而非立即断言
DEL_OK=0
for i in 1 2 3 4 5; do
  code="$(req GET "$UC_API/private-notes/$ENTRY_ID" "$TMP_DIR/t05-get-after-del.json")"
  [ "$(json_get "$TMP_DIR/t05-get-after-del.json" "d['data']['exists']")" = "False" ] && { DEL_OK=1; break; }
  sleep 3
done
[ "$DEL_OK" = "1" ] \
  && pass "删除后 exists=false（回到骨架，含一致性等待）" \
  || fail "删除后 exists=false" "body=$(head -c 200 "$TMP_DIR/t05-get-after-del.json")"

# --------------------------------------------- 13. 匿名访问被拒
code="$(req_anon GET "$UC_API/private-notes?page=1&size=5" "$TMP_DIR/t05-anon1.json")"
[ "$code" = "302" ] || [ "$code" = "403" ] \
  && pass "匿名 GET 列表被拒（HTTP ${code}）" \
  || fail "匿名 GET 列表被拒" "HTTP $code"
code="$(req_anon GET "$UC_API/private-notes/$ENTRY_ID" "$TMP_DIR/t05-anon2.json")"
[ "$code" = "302" ] || [ "$code" = "403" ] \
  && pass "匿名 GET 详情被拒（HTTP ${code}）" \
  || fail "匿名 GET 详情被拒" "HTTP $code"
code="$(req_anon GET "$UC_API/private-notes/$ENTRY_ID/export" "$TMP_DIR/t05-anon3.json")"
[ "$code" = "302" ] || [ "$code" = "403" ] \
  && pass "匿名导出被拒（HTTP ${code}）" \
  || fail "匿名导出被拒" "HTTP $code"
# 匿名 PUT（无 cookie）
code="$(req_anon PUT "$UC_API/private-notes/$ENTRY_ID" "$TMP_DIR/t05-anon4.json" \
  -H 'Content-Type: application/json' --data-binary '{"markdown":"x","expectedRevision":null}')"
[ "$code" = "302" ] || [ "$code" = "403" ] \
  && pass "匿名 PUT 被拒（HTTP ${code}）" \
  || fail "匿名 PUT 被拒" "HTTP $code"

# --------------------------------------------- 14. 写端点 CSRF/Origin 防线（带会话）
code="$(curl -s -o "$TMP_DIR/t05-noorigin.json" -w '%{http_code}' -X PUT \
  -b "$COOKIES" -c "$COOKIES" -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" \
  --data-binary '{"markdown":"x","expectedRevision":null}' \
  "$UC_API/private-notes/$ENTRY_ID")"
[ "$code" = "403" ] \
  && pass "带会话无 Origin PUT → 403" \
  || fail "带会话无 Origin PUT" "HTTP $code"
code="$(curl -s -o "$TMP_DIR/t05-badorigin.json" -w '%{http_code}' -X PUT \
  -b "$COOKIES" -c "$COOKIES" -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" \
  -H 'Origin: https://evil.example' \
  --data-binary '{"markdown":"x","expectedRevision":null}' \
  "$UC_API/private-notes/$ENTRY_ID")"
[ "$code" = "403" ] \
  && pass "跨域 Origin PUT → 403" \
  || fail "跨域 Origin PUT" "HTTP $code"
code="$(curl -s -o "$TMP_DIR/t05-nocsrf.json" -w '%{http_code}' -X PUT \
  -b "$COOKIES" -c "$COOKIES" -H 'Content-Type: application/json' -H "Origin: $ORIGIN" \
  --data-binary '{"markdown":"x","expectedRevision":null}' \
  "$UC_API/private-notes/$ENTRY_ID")"
[ "$code" = "403" ] \
  && pass "缺 X-Yuejian-CSRF PUT → 403" \
  || fail "缺 X-Yuejian-CSRF PUT" "HTTP $code"

# 仅清除本脚本可证明来源的合成条目；私人笔记已由上方按版本删掉。
code="$(req GET "$RAW_API/yuejianentries/$ENTRY_ID" "$TMP_DIR/t05-entry-before-cleanup.json")"
if [ "$code" = '200' ] && [ "$(json_get "$TMP_DIR/t05-entry-before-cleanup.json" "d['spec']['sourceId']")" = 't05-note-acceptance' ] \
  && [ "$(json_get "$TMP_DIR/t05-entry-before-cleanup.json" "d['spec']['sourceType']")" = 'BOOK' ]; then
  code="$(req DELETE "$RAW_API/yuejianentries/$ENTRY_ID" "$TMP_DIR/t05-entry-deleted.json" \
    -H "X-XSRF-TOKEN: $HALO_CSRF")"
  check_code 200 "删除脚本合成 BOOK 条目" "$code" "$TMP_DIR/t05-entry-deleted.json"
else
  fail "合成条目清理前校验" "条目不存在或身份不符，拒绝删除（HTTP $code）"
fi

echo ""
echo "== T05 验收结束：通过 $PASS / 失败 $FAIL =="
[ "$FAIL" = "0" ] && exit 0 || exit 1
