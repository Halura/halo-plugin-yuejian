#!/usr/bin/env bash
# T01 隔离实例的 Console/API 操作封装（真实命令，供 docs/runbook.md 引用）。
#
# 为什么需要它：Halo 的登录口令要在浏览器端用 RSA 公钥加密后才提交，
# 而且所有写操作都要带 CSRF 头，直接用裸 curl 复现很繁琐、容易写错。
# 本脚本把这条链路固定下来，并且全程使用 .local/halo-2.26.1/secrets.env 里的随机口令，
# 不使用任何默认账号密码，也不打印口令。
#
# 用法：
#   scripts/halo-test-api.sh login [username] [password] [cookies_file]
#   scripts/halo-test-api.sh plugin-list
#   scripts/halo-test-api.sh plugin-install build/libs/plugin-yuejian-1.0.0-alpha.1.jar
#   scripts/halo-test-api.sh plugin-upgrade plugin-yuejian build/libs/plugin-yuejian-1.0.0-alpha.1.jar
#   scripts/halo-test-api.sh plugin-enable plugin-yuejian
#   scripts/halo-test-api.sh plugin-disable plugin-yuejian
#   scripts/halo-test-api.sh plugin-uninstall plugin-yuejian
#   scripts/halo-test-api.sh plugin-state plugin-yuejian
#   scripts/halo-test-api.sh asset <路径>          # 例如 asset /plugins/plugin-yuejian/assets/reading/yuejian-reading.js
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
INSTANCE_DIR="$PROJECT_ROOT/.local/halo-2.26.1"
SECRETS="$INSTANCE_DIR/secrets.env"
JAR_COOKIES="$INSTANCE_DIR/session.cookies"
TMP_DIR="$INSTANCE_DIR/tmp"
BASE="http://127.0.0.1:18090"
PLUGIN_API="$BASE/apis/api.console.halo.run/v1alpha1/plugins"
EXT_API="$BASE/apis/plugin.halo.run/v1alpha1/plugins"

mkdir -p "$TMP_DIR"
[ -f "$SECRETS" ] || { echo "缺少 ${SECRETS}，请先运行 halo-test-start.sh 与 halo-test-setup.sh" >&2; exit 1; }
# shellcheck disable=SC1090
source "$SECRETS"
export HALO_TEST_ADMIN_USER HALO_TEST_ADMIN_PASSWORD

csrf_token() {
  # shellcheck disable=SC2002
  grep -i 'XSRF-TOKEN' "$JAR_COOKIES" | tail -1 | awk '{print $7}'
}

require_session() {
  [ -f "$JAR_COOKIES" ] || { echo "尚未登录，请先执行：$0 login" >&2; exit 1; }
  local code
  code="$(curl -s -o /dev/null -w '%{http_code}' -b "$JAR_COOKIES" "$EXT_API")"
  if [ "$code" = "302" ] || [ "$code" = "401" ]; then
    echo "会话已失效（${code}），请重新执行：$0 login" >&2
    exit 1
  fi
}

cmd_login() {
  local user="${1:-$HALO_TEST_ADMIN_USER}"
  local pass="${2:-$HALO_TEST_ADMIN_PASSWORD}"
  local cookies="${3:-$JAR_COOKIES}"

  local page="$TMP_DIR/login.html"
  rm -f "$cookies"
  curl -s -c "$cookies" -o "$page" "$BASE/login"

  local csrf public_key pem enc code
  csrf="$(grep -oE 'name="_csrf" value="[^"]+"' "$page" | head -1 | sed -E 's/.*value="([^"]+)".*/\1/')"
  public_key="$(grep -oE 'const publicKey = "[^"]+"' "$page" | head -1 | sed -E 's/const publicKey = "([^"]+)"/\1/' | sed 's/\\//g')"

  echo "$public_key" | base64 -d > "$TMP_DIR/login-pub.der"
  openssl rsa -pubin -inform DER -in "$TMP_DIR/login-pub.der" -out "$TMP_DIR/login-pub.pem" 2>/dev/null
  # Halo 前端用 JSEncrypt（RSAES-PKCS1-v1_5）加密口令后提交，这里用 openssl 复现同一算法
  enc="$(printf '%s' "$pass" \
        | openssl pkeyutl -encrypt -pubin -inkey "$TMP_DIR/login-pub.pem" -pkeyopt rsa_padding_mode:pkcs1 \
        | base64 | tr -d '\n')"

  code="$(curl -s -o /dev/null -w '%{http_code}' -b "$cookies" -c "$cookies" \
        -X POST "$BASE/login" \
        --data-urlencode "_csrf=$csrf" \
        --data-urlencode "username=$user" \
        --data-urlencode "password=$enc")"
  echo "login -> HTTP $code"
  [ "$code" = "302" ] || { echo "登录失败" >&2; exit 1; }
}

cmd_plugin_list() {
  require_session
  curl -s -b "$JAR_COOKIES" "$PLUGIN_API?page=1&size=50" \
    | python3 -c 'import json,sys
d=json.load(sys.stdin)
for it in d.get("items",[]):
    print(f'"'"'{it["metadata"]["name"]:<28} enabled={it["spec"].get("enabled")} phase={it.get("status",{}).get("phase")}'"'"')'
}

cmd_plugin_install() {
  require_session
  local jar="$1"
  curl -s -o "$TMP_DIR/install.json" -w 'plugin-install -> HTTP %{http_code}\n' \
    -b "$JAR_COOKIES" -c "$JAR_COOKIES" -H "X-XSRF-TOKEN: $(csrf_token)" \
    -X POST -F "file=@$jar" "$PLUGIN_API/install"
}

cmd_plugin_upgrade() {
  require_session
  local name="$1" jar="$2"
  curl -s -o "$TMP_DIR/upgrade.json" -w 'plugin-upgrade -> HTTP %{http_code}\n' \
    -b "$JAR_COOKIES" -c "$JAR_COOKIES" -H "X-XSRF-TOKEN: $(csrf_token)" \
    -X POST -F "file=@$jar" "$PLUGIN_API/$name/upgrade"
}

set_enabled() {
  local name="$1" value="$2"
  require_session
  curl -s -b "$JAR_COOKIES" -o "$TMP_DIR/plugin.json" "$EXT_API/$name"
  python3 - "$value" "$TMP_DIR/plugin.json" "$TMP_DIR/plugin-put.json" <<'PY'
import json, sys
value = sys.argv[1] == "true"
src = json.load(open(sys.argv[2], encoding="utf-8"))
src["spec"]["enabled"] = value
json.dump(src, open(sys.argv[3], "w", encoding="utf-8"), ensure_ascii=False)
PY
  curl -s -o /dev/null -w "plugin-set-enabled(${value}) -> HTTP %{http_code}\n" \
    -b "$JAR_COOKIES" -c "$JAR_COOKIES" -H "X-XSRF-TOKEN: $(csrf_token)" \
    -H 'Content-Type: application/json' -X PUT --data-binary @"$TMP_DIR/plugin-put.json" "$EXT_API/$name"
}

cmd_plugin_enable()  { set_enabled "$1" true; }
cmd_plugin_disable() { set_enabled "$1" false; }

cmd_plugin_state() {
  require_session
  curl -s -b "$JAR_COOKIES" "$EXT_API/$1" | python3 -c 'import json,sys
d=json.load(sys.stdin); st=d.get("status",{})
print("name    =", d["metadata"]["name"])
print("version =", d["metadata"].get("version"), "| enabled =", d["spec"].get("enabled"), "| phase =", st.get("phase"))
for c in st.get("conditions", []):
    print("  -", c["type"], c["status"], c.get("reason"), c.get("message"))'
}

cmd_plugin_uninstall() {
  require_session
  curl -s -o /dev/null -w 'plugin-uninstall -> HTTP %{http_code}\n' \
    -b "$JAR_COOKIES" -c "$JAR_COOKIES" -H "X-XSRF-TOKEN: $(csrf_token)" \
    -X DELETE "$EXT_API/$1"
}

cmd_asset() {
  curl -s -o /dev/null -w '%{http_code} %{content_type} %{size_download}B  ' "$BASE$1"; echo "$1"
}

case "${1:-}" in
  login)            cmd_login "${2:-}" "${3:-}" "${4:-}" ;;
  plugin-list)      cmd_plugin_list ;;
  plugin-install)   cmd_plugin_install "$2" ;;
  plugin-upgrade)   cmd_plugin_upgrade "$2" "$3" ;;
  plugin-enable)    cmd_plugin_enable "$2" ;;
  plugin-disable)   cmd_plugin_disable "$2" ;;
  plugin-state)     cmd_plugin_state "$2" ;;
  plugin-uninstall) cmd_plugin_uninstall "$2" ;;
  asset)            cmd_asset "$2" ;;
  *) sed -n '2,20p' "$0"; exit 1 ;;
esac
