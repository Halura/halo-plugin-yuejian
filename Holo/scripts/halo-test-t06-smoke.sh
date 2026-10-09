#!/usr/bin/env bash
# T06 十端点真实实例冒烟：owner 门禁 / 负向校验 / UNFETCHED 语义 / CSRF / catalog 不写上游书架。
# 隔离实例 127.0.0.1:18090，合成凭据，不接生产。
set -u
PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
source "$PROJECT_ROOT/scripts/local-env.sh"
INSTANCE_DIR="$PROJECT_ROOT/.local/halo-2.26.1"
TMP_DIR="$INSTANCE_DIR/tmp"
COOKIES="$INSTANCE_DIR/session-t06.cookies"
BASE="http://127.0.0.1:18090"
ORIGIN="$BASE"
UC_API="$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1"
source "$INSTANCE_DIR/secrets.env"   # 合成测试凭据（隔离实例）
PASS=0; FAIL=0
ok(){ PASS=$((PASS+1)); echo "  PASS $1"; }
bad(){ FAIL=$((FAIL+1)); echo "  FAIL $1 —— $2"; }
check(){ local name="$1" want="$2" got="$3" detail="${4:-}"; if [ "$got" = "$want" ]; then ok "$name"; else bad "$name" "期望 $want 实得 ${got}；${detail}"; fi }
json_get(){ python3 -c "
import json,sys
try:
  d=json.load(open('$1'))
except Exception:
  print('PARSE_ERROR'); sys.exit()
try:
  print(eval(sys.argv[1],{'d':d}))
except Exception:
  print('MISSING')" "$2"; }

mkdir -p "$TMP_DIR"
rm -f "$COOKIES"

# ---------- 0. 主人登录（Halo RSA 加密登录流程，同 T02 脚本） ----------
page="$TMP_DIR/t06-login.html"
curl -s -c "$COOKIES" -o "$page" "$BASE/login"
csrf="$(grep -oE 'name="_csrf" value="[^"]+"' "$page" | head -1 | sed -E 's/.*value="([^"]+)".*/\1/')"
pubkey="$(grep -oE 'const publicKey = "[^"]+"' "$page" | head -1 | sed -E 's/const publicKey = "([^"]+)"/\1/' | sed 's/\\//g')"
echo "$pubkey" | base64 -d > "$TMP_DIR/t06-pub.der"
openssl rsa -pubin -inform DER -in "$TMP_DIR/t06-pub.der" -out "$TMP_DIR/t06-pub.pem" 2>/dev/null
enc="$(printf '%s' "$HALO_TEST_ADMIN_PASSWORD" | openssl pkeyutl -encrypt -pubin -inkey "$TMP_DIR/t06-pub.pem" -pkeyopt rsa_padding_mode:pkcs1 | base64 | tr -d '\n')"
res="$(curl -s -o /dev/null -w '%{http_code} %{redirect_url}' -b "$COOKIES" -c "$COOKIES" -X POST "$BASE/login" --data-urlencode "_csrf=$csrf" --data-urlencode "username=$HALO_TEST_ADMIN_USER" --data-urlencode "password=$enc")"
if [ "${res%% *}" = "302" ] && ! printf '%s' "${res#* }" | grep -q '/login'; then ok "主人登录"; else bad "主人登录" "$res"; exit 1; fi

# ---------- 1. yuejian 会话 CSRF（O 组 /session） ----------
code="$(curl -s -o "$TMP_DIR/t06-session.json" -w '%{http_code}' -b "$COOKIES" -H "Origin: $ORIGIN" "$UC_API/session")"
check "GET O/session 200" 200 "$code"
CSRF="$(json_get "$TMP_DIR/t06-session.json" "d['data']['csrfToken']")"
if [ "${#CSRF}" = "64" ]; then ok "yuejian CSRF token 64 位"; else bad "yuejian CSRF token" "len=${#CSRF} body=$(head -c 150 "$TMP_DIR/t06-session.json")"; fi

# ---------- 2. 未登录被拒 ----------
code="$(curl -s -o /dev/null -w '%{http_code}' "$UC_API/shelf")"
check "未登录 GET O/shelf 被拒（302 登录页）" 302 "$code"

# ---------- 3. 十端点冒烟（owner 会话） ----------
echo "--- 读端点 ---"
# 3.1 shelf
code="$(curl -s -o "$TMP_DIR/t06-shelf.json" -w '%{http_code}' -b "$COOKIES" -H "Origin: $ORIGIN" "$UC_API/shelf")"
check "GET O/shelf 200" 200 "$code"
total="$(json_get "$TMP_DIR/t06-shelf.json" "d['data']['total']")"
if printf '%s' "$total" | grep -qE '^[0-9]+$'; then ok "shelf total 为数字（实测 ${total}，隔离库含 T02 验收残留）"; else bad "shelf total" "$(head -c 200 "$TMP_DIR/t06-shelf.json")"; fi
has_items="$(json_get "$TMP_DIR/t06-shelf.json" "len(d['data']['items'])")"
if printf '%s' "$has_items" | grep -qE '^[0-9]+$'; then ok "shelf items 数组存在（实测 ${has_items} 条）"; else bad "shelf items" "$(head -c 200 "$TMP_DIR/t06-shelf.json")"; fi
code="$(curl -s -o /dev/null -w '%{http_code}' -b "$COOKIES" -H "Origin: $ORIGIN" "$UC_API/shelf?type=MP")"
check "shelf type=MP 200" 200 "$code"
code="$(curl -s -o /dev/null -w '%{http_code}' -b "$COOKIES" -H "Origin: $ORIGIN" "$UC_API/shelf?type=BAD")"
check "shelf type=BAD 400" 400 "$code"
# 3.2 notebooks
code="$(curl -s -o "$TMP_DIR/t06-nb.json" -w '%{http_code}' -b "$COOKIES" -H "Origin: $ORIGIN" "$UC_API/notebooks")"
check "GET O/notebooks 200" 200 "$code"
# 3.3 stats
code="$(curl -s -o "$TMP_DIR/t06-stats.json" -w '%{http_code}' -b "$COOKIES" -H "Origin: $ORIGIN" "$UC_API/stats?mode=weekly")"
check "GET O/stats?mode=weekly 404（未同步）" 404 "$code"
msg="$(json_get "$TMP_DIR/t06-stats.json" "d['error']['message']")"
if printf '%s' "$msg" | grep -q "UNFETCHED"; then ok "stats 空周期 message 携带 UNFETCHED 语义（周期键在 message 内）"; else bad "stats UNFETCHED 语义" "$(head -c 200 "$TMP_DIR/t06-stats.json")"; fi
code="$(curl -s -o /dev/null -w '%{http_code}' -b "$COOKIES" -H "Origin: $ORIGIN" "$UC_API/stats?mode=daily")"
check "stats mode=daily 400" 400 "$code"
# 不收任意起止日期：若实现忽略未知参数则 200 也如实记录（以实测为准）
code="$(curl -s -o "$TMP_DIR/t06-stats3.json" -w '%{http_code}' -b "$COOKIES" -H "Origin: $ORIGIN" "$UC_API/stats?mode=weekly&from=2026-01-01&to=2026-01-31")"
echo "  INFO stats 任意起止日期参数 → HTTP ${code}（观测值，语义以实现为准）"
# 3.4 entries/{id} 与 chapters/annotations
code="$(curl -s -o "$TMP_DIR/t06-e.json" -w '%{http_code}' -b "$COOKIES" -H "Origin: $ORIGIN" "$UC_API/entries/nonexistent-entry")"
check "entries 未知 entryId 404" 404 "$code"
code="$(curl -s -o /dev/null -w '%{http_code}' -b "$COOKIES" -H "Origin: $ORIGIN" "$UC_API/entries/nonexistent-entry/chapters")"
check "chapters 未知 entryId 404" 404 "$code"
code="$(curl -s -o "$TMP_DIR/t06-a.json" -w '%{http_code}' -b "$COOKIES" -H "Origin: $ORIGIN" "$UC_API/entries/nonexistent-entry/annotations")"
check "annotations 未知 entryId 404" 404 "$code" "$(head -c 200 "$TMP_DIR/t06-a.json")"
# 3.5 discovery
code="$(curl -s -o /dev/null -w '%{http_code}' -b "$COOKIES" -H "Origin: $ORIGIN" "$UC_API/search")"
check "search 缺 q 400" 400 "$code"
code="$(curl -s -o /dev/null -w '%{http_code}' -b "$COOKIES" -H "Origin: $ORIGIN" "$UC_API/search?q=$(printf 'x%.0s' {1..101})")"
check "search q>100 字 400" 400 "$code"
code="$(curl -s -o "$TMP_DIR/t06-rec.json" -w '%{http_code}' -b "$COOKIES" -H "Origin: $ORIGIN" "$UC_API/recommendations")"
check "recommendations 未配置凭据 503" 503 "$code" "$(head -c 150 "$TMP_DIR/t06-rec.json")"
reccode="$(json_get "$TMP_DIR/t06-rec.json" "d['error']['code']")"
check "recommendations 错误码 NOT_CONFIGURED（F06-4 修复）" "NOT_CONFIGURED" "$reccode" "$(head -c 150 "$TMP_DIR/t06-rec.json")"
code="$(curl -s -o /dev/null -w '%{http_code}' -b "$COOKIES" -H "Origin: $ORIGIN" "$UC_API/similar/nonexistent-entry")"
check "similar 未知 entryId 404" 404 "$code"
# ---------- 4. POST catalog-entries：CSRF 门禁 + 校验 ----------
code="$(curl -s -o "$TMP_DIR/t06-ce.json" -w '%{http_code}' -b "$COOKIES" -X POST "$UC_API/catalog-entries" -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $CSRF" -H "Origin: $ORIGIN" --data '{"bookId":""}')"
check "catalog-entries 空 bookId 400" 400 "$code"
code="$(curl -s -o "$TMP_DIR/t06-ce2.json" -w '%{http_code}' -b "$COOKIES" -X POST "$UC_API/catalog-entries" -H 'Content-Type: application/json' -H "Origin: $ORIGIN" --data '{"bookId":"bid-t06"}')"
check "catalog-entries 无 CSRF 被拒" 403 "$code" "$(head -c 150 "$TMP_DIR/t06-ce2.json")"
echo
echo "== T06 冒烟：通过 $PASS 失败 $FAIL =="
[ "$FAIL" = "0" ] || exit 1
