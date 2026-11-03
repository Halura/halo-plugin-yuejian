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
if [ "$code" = "200" ]; then
  ok "GET O/stats?mode=weekly 200（已存在同步统计数据）"
  # F02：契约 OkStats.data 是平铺字段；旧实现曾直出 CR 模型（data.spec/data.metadata），
  # 导致前端 data.periodKey=undefined、发布时报 sourceRef 不合法。以下断言固化了正确形状。
  mode_val="$(json_get "$TMP_DIR/t06-stats.json" "d.get('data', {}).get('mode', '')")"
  if [ "$mode_val" = "weekly" ]; then
    ok "stats data.mode 与请求模式一致（实测 weekly）"
  else
    bad "stats data.mode 与期望不符" "期望 weekly 实得 ${mode_val}；$(head -c 200 "$TMP_DIR/t06-stats.json")"
  fi
  period_key="$(json_get "$TMP_DIR/t06-stats.json" "d.get('data', {}).get('periodKey', '')")"
  case "$period_key" in
    ""|MISSING|PARSE_ERROR|None)
      bad "stats data.periodKey 非空（前端用它作发布 sourceRef）" "实测 '${period_key}'；$(head -c 200 "$TMP_DIR/t06-stats.json")" ;;
    *)
      ok "stats data.periodKey 非空（实测 ${period_key}）" ;;
  esac
  nested="$(json_get "$TMP_DIR/t06-stats.json" "'spec' in d.get('data', {}) or 'metadata' in d.get('data', {})")"
  check "stats data 不含 spec/metadata（平铺投影，F02）" False "$nested" "$(head -c 200 "$TMP_DIR/t06-stats.json")"
elif [ "$code" = "404" ]; then
  ok "GET O/stats?mode=weekly 404（未同步空周期）"
  msg="$(json_get "$TMP_DIR/t06-stats.json" "d.get('error', {}).get('message', '')")"
  if printf '%s' "$msg" | grep -q "UNFETCHED"; then
    ok "stats 空周期 message 携带 UNFETCHED 语义（周期键在 message 内）"
  else
    bad "stats UNFETCHED 语义" "$(head -c 200 "$TMP_DIR/t06-stats.json")"
  fi
else
  bad "GET O/stats?mode=weekly 状态码异常（期望 200 或 404，实测 ${code}）" "$(head -c 200 "$TMP_DIR/t06-stats.json")"
fi
code="$(curl -s -o /dev/null -w '%{http_code}' -b "$COOKIES" -H "Origin: $ORIGIN" "$UC_API/stats?mode=daily")"
check "stats mode=daily 400" 400 "$code"
# 不收任意起止日期：显式 400 VALIDATION_FAILED（BL-07 / CCP-BL07-01）
code="$(curl -s -o "$TMP_DIR/t06-stats3.json" -w '%{http_code}' -b "$COOKIES" -H "Origin: $ORIGIN" "$UC_API/stats?mode=weekly&from=2026-01-01&to=2026-01-31")"
check "stats 传入 from/to 参数 400" 400 "$code" "$(head -c 200 "$TMP_DIR/t06-stats3.json" 2>/dev/null || true)"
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
if [ "$code" = "503" ]; then
  ok "recommendations 未配置凭据 503"
  reccode="$(json_get "$TMP_DIR/t06-rec.json" "d.get('error', {}).get('code', '')")"
  check "recommendations 错误码 NOT_CONFIGURED（F06-4 修复）" "NOT_CONFIGURED" "$reccode" "$(head -c 150 "$TMP_DIR/t06-rec.json")"
elif [ "$code" = "200" ]; then
  ok "recommendations 已配置凭据 200"
  rec_check="$(python3 -c "
import json, sys
try:
    d = json.load(open('$TMP_DIR/t06-rec.json'))
    data = d.get('data')
    if not isinstance(data, dict):
        print('DATA_NOT_OBJECT'); sys.exit(1)
    if 'items' not in data:
        print('ITEMS_KEY_MISSING'); sys.exit(1)
    items = data['items']
    if not isinstance(items, list):
        print('ITEMS_NOT_LIST'); sys.exit(1)
    print(f'OK:{len(items)}')
except Exception as e:
    print(f'EXCEPTION:{e}'); sys.exit(1)
" 2>&1)"
  if [ $? -eq 0 ] && [[ "$rec_check" =~ ^OK:([0-9]+)$ ]]; then
    items_count="${BASH_REMATCH[1]}"
    ok "recommendations data.items 键存在且为 list 类型（实测 ${items_count} 条）"
  else
    bad "recommendations items 格式非法" "详情：${rec_check} body=$(head -c 150 "$TMP_DIR/t06-rec.json")"
  fi
else
  bad "recommendations 状态码异常（期望 503 或 200，实测 ${code}）" "$(head -c 150 "$TMP_DIR/t06-rec.json")"
fi
code="$(curl -s -o /dev/null -w '%{http_code}' -b "$COOKIES" -H "Origin: $ORIGIN" "$UC_API/similar/nonexistent-entry")"
check "similar 未知 entryId 404" 404 "$code"
# ---------- 4. POST catalog-entries：CSRF 门禁 + 校验 ----------
code="$(curl -s -o "$TMP_DIR/t06-ce.json" -w '%{http_code}' -b "$COOKIES" -X POST "$UC_API/catalog-entries" -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $CSRF" -H "Origin: $ORIGIN" --data '{"bookId":""}')"
check "catalog-entries 空 bookId 400" 400 "$code"
code="$(curl -s -o "$TMP_DIR/t06-ce2.json" -w '%{http_code}' -b "$COOKIES" -X POST "$UC_API/catalog-entries" -H 'Content-Type: application/json' -H "Origin: $ORIGIN" --data '{"bookId":"bid-t06"}')"
check "catalog-entries 无 CSRF 被拒" 403 "$code" "$(head -c 150 "$TMP_DIR/t06-ce2.json")"
echo
echo "== T06 冒烟：通过 $PASS 失败 $FAIL =="
rm -f "$COOKIES"
[ "$FAIL" = "0" ] || exit 1
