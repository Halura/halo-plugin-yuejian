#!/usr/bin/env bash
# T02 隔离实例验收：三身份权限、稳定 ID、revision 语义、CSRF/Origin 防线、幂等初始化与重启。
#
# 与 halo-test-acceptance.sh（T01 的 37 项）并列：那个脚本证明"插件能装能跑"，
# 本脚本证明"T02 的模型/权限/写保护真的按计划 §4—§5 生效"。
# 全程只用 .local/halo-2.26.1/secrets.env 里的随机口令，不打印任何口令。
#
# 用法：
#   bash scripts/halo-test-t02-acceptance.sh            # 需要实例已在运行
#   bash scripts/halo-test-t02-acceptance.sh --skip-jar # 跳过重新装 jar（只跑断言）
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
# 实例目录可用 HALO_INSTANCE_DIR 覆盖（与 b08-t05-e2e.sh 同款）：本分支 worktree 里没有 .local。
INSTANCE_DIR="${HALO_INSTANCE_DIR:-$PROJECT_ROOT/.local/halo-2.26.1}"
SECRETS="$INSTANCE_DIR/secrets.env"
TMP_DIR="$INSTANCE_DIR/tmp"
COOKIES="$INSTANCE_DIR/session.cookies"
OUTSIDER_COOKIES="$INSTANCE_DIR/session-outsider.cookies"
OUTSIDER_USER="yuejian-outsider"
OUTSIDER_PASSWORD_FILE="$INSTANCE_DIR/outsider-password"

BASE="http://127.0.0.1:18090"
ORIGIN="$BASE"
CONSOLE_API="$BASE/apis/api.console.halo.run/v1alpha1"
EXT_API="$BASE/apis/plugin.halo.run/v1alpha1/plugins"
RAW_API="$BASE/apis/yuejian.tuchuan.xyz/v1alpha1"
UC_API="$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1"
CONSOLE_YJ_API="$BASE/apis/console.api.yuejian.tuchuan.xyz/v1alpha1"
PLUGIN="plugin-yuejian"
CONFIG_MAP="plugin-yuejian-config"
JAR="$PROJECT_ROOT/build/libs/plugin-yuejian-1.0.0-alpha.1.jar"
SKIP_JAR=0
[ "${1:-}" = "--skip-jar" ] && SKIP_JAR=1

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

check_code() { # <期望码> <描述> <实际码> [响应体文件]
  local expect="$1" desc="$2" actual="$3" body="${4:-}"
  if [ "$actual" = "$expect" ]; then
    pass "${desc}（HTTP ${actual}）"
  else
    fail "$desc" "期望 HTTP ${expect}，实际 $actual  body=$(head -c 200 "$body" 2>/dev/null)"
  fi
}

json_get() { # <文件> <python 表达式，用 d 表示根对象>
  python3 -c "import json,sys
try:
    d=json.load(open(sys.argv[1], encoding='utf-8'))
except Exception as e:
    print(''); sys.exit(0)
print($2)" "$1" 2>/dev/null
}

csrf_token_from_jar() { grep -i 'XSRF-TOKEN' "$1" | tail -1 | awk '{print $7}'; }

# 登录（Halo 用 JSEncrypt/RSAES-PKCS1-v1_5 加密口令后提交），复现同一算法。
# Halo 对 /login 有速率限制：短时间内多次登录会被短时拒绝。
# 实测：第二轮验收里「授权后重新登录」偶发失败，几分钟后用同一口令手工登录即成功。
# 因此 login_as 负责"带退避重试"，单次尝试放在 login_as_once 里。
login_as() { # <用户> <口令> <cookie jar>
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

login_as_once() { # <用户> <口令> <cookie jar>（单次尝试，不做重试）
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
  local result
  result="$(curl -s -o /dev/null -w '%{http_code} %{redirect_url}' -b "$jar" -c "$jar" -X POST "$BASE/login" \
        --data-urlencode "_csrf=$csrf" \
        --data-urlencode "username=$user" \
        --data-urlencode "password=$enc")"
  code="${result%% *}"
  location="${result#* }"
  # 口令错误时 Halo 也返回 302，只是跳到 /login?error=...，必须看 Location 才算登录成功
  [ "$code" = "302" ] && ! printf '%s' "$location" | grep -q '/login'
}

wait_for_phase() { # <期望 phase> <超时秒>
  local want="$1" timeout="${2:-60}" i=0 phase=""
  while [ "$i" -lt "$timeout" ]; do
    curl -s -b "$COOKIES" "$EXT_API/$PLUGIN" -o "$TMP_DIR/plugin-state.json"
    phase="$(json_get "$TMP_DIR/plugin-state.json" "d.get('status',{}).get('phase')")"
    [ "$phase" = "$want" ] && return 0
    sleep 2
    i=$((i + 2))
  done
  echo "等待插件进入 $want 超时（当前 ${phase}）" >&2
  return 1
}

plugin_put_enabled() { # <true|false> <输出文件>：每次写前重新 GET，避免旧 version 触发 409
  local want="$1" out="$2" code="" i py
  # bash 取小写 true/false，Python 必须用 True/False（第一版直接用 $want 会 NameError）
  if [ "$want" = "true" ]; then py="True"; else py="False"; fi
  for i in 1 2 3; do
    curl -s -b "$COOKIES" "$EXT_API/$PLUGIN" -o "$TMP_DIR/plugin-state.json"
    code="$(req PUT "$EXT_API/$PLUGIN" "$out" -H 'Content-Type: application/json' \
      -H "X-XSRF-TOKEN: $HALO_CSRF" --data-binary "$(python3 -c "
import json;d=json.load(open('$TMP_DIR/plugin-state.json'));d['spec']['enabled']=$py;print(json.dumps(d))")")"
    [ "$code" = "200" ] && break
    sleep 2
  done
  printf '%s' "$code"
}

# 轮询"响应体里的 error.code 变成期望值"：Halo 的角色聚合是异步的，
# 刚创建的 RoleBinding 不会立刻生效（实测需要十几秒）。
wait_json_code() { # <URL> <cookie jar> <期望 code> <超时秒> <输出文件>
  local url="$1" jar="$2" want="$3" timeout="${4:-30}" out="$5" i=0 got=""
  while [ "$i" -lt "$timeout" ]; do
    curl -s -o "$out" -b "$jar" "$url"
    got="$(json_get "$out" "d.get('error',{}).get('code')")"
    [ "$got" = "$want" ] && { printf '%s' "$got"; return 0; }
    sleep 2
    i=$((i + 2))
  done
  printf '%s' "$got"
}

# 读取 settingsRevision（Halo 的 ConfigMap 版本会在插件升级/重建配置后被异步推进，
# 因此每个依赖 revision 的写操作都必须当场重新读取，不能沿用早先的快照）
current_revision() { # <输出文件>
  req GET "$CONSOLE_YJ_API/session" "$1" >/dev/null
  json_get "$1" "d.get('data',{}).get('settingsRevision')"
}

req() { # <方法> <URL> <输出文件> [curl 参数...]（用 COOKIES）
  local method="$1" url="$2" out="$3"
  shift 3
  curl -s -o "$out" -w '%{http_code}' -X "$method" -b "$COOKIES" -c "$COOKIES" "$@" "$url"
}

req_anon() { # 匿名：不带 cookie jar
  local method="$1" url="$2" out="$3"
  shift 3
  curl -s -o "$out" -w '%{http_code}' -X "$method" "$@" "$url"
}

# ---------------------------------------------------------------- 0. 前置
echo "== T02 验收开始 =="
code="$(curl -s -o /dev/null -w '%{http_code}' "$BASE/actuator/health/readiness")"
check_code 200 "隔离实例就绪（${BASE}）" "$code"
if [ "$code" != "200" ]; then
  echo "实例未运行，终止。" >&2
  exit 1
fi

login_as "$HALO_TEST_ADMIN_USER" "$HALO_TEST_ADMIN_PASSWORD" "$COOKIES" \
  && pass "超级管理员登录（RSA 口令加密流程）" || fail "超级管理员登录" "未拿到 302"
HALO_CSRF="$(csrf_token_from_jar "$COOKIES")"

# ------------------------------------------------- 1. 安装 T02 jar 并等待启动
if [ "$SKIP_JAR" = "0" ]; then
  [ -f "$JAR" ] || { echo "缺少 ${JAR}，请先 ./gradlew build" >&2; exit 1; }
  code="$(curl -s -o "$TMP_DIR/upgrade.json" -w '%{http_code}' -b "$COOKIES" -c "$COOKIES" \
    -H "X-XSRF-TOKEN: $HALO_CSRF" -X POST -F "file=@$JAR" "$CONSOLE_API/plugins/$PLUGIN/upgrade")"
  check_code 200 "升级安装 T02 jar（$(basename "$JAR") $(wc -c < "$JAR" | tr -d ' ')B）" "$code" "$TMP_DIR/upgrade.json"
fi
if wait_for_phase STARTED 60; then
  pass "插件进入 STARTED"
else
  fail "插件进入 STARTED" "见 $TMP_DIR/plugin-state.json"
fi

# 插件刚启动时 YuejianInitializer 是异步建 YuejianState 的：升级安装后立即断言会拿到 404。
# 这里先等状态对象可读（最多 60 秒），避免把"初始化还没跑完"误报成失败。
STATE_READY=0
for _ in 1 2 3 4 5 6 7 8 9 10 11 12; do
  probe_state="$(curl -s -o /dev/null -w '%{http_code}' -b "$COOKIES" "$RAW_API/yuejianstates/main")"
  if [ "$probe_state" = "200" ]; then
    STATE_READY=1
    break
  fi
  sleep 5
done
[ "$STATE_READY" = "1" ] || echo "      提示：等待 YuejianState/main 可读超时（60 秒），下一项断言可能失败"

# ------------------------------------------------- 2. 主人身份：C/session 与原始模型
code="$(req GET "$CONSOLE_YJ_API/session" "$TMP_DIR/c-session.json")"
check_code 200 "主人 GET C/session" "$code" "$TMP_DIR/c-session.json"
YCSRF="$(json_get "$TMP_DIR/c-session.json" "d['data']['csrfToken']")"
REV="$(json_get "$TMP_DIR/c-session.json" "d['data']['settingsRevision']")"
if [ "${#YCSRF}" = "64" ]; then
  pass "C/session 签发 64 位十六进制 CSRF token"
else
  fail "C/session 签发 CSRF token" "长度=${#YCSRF}"
fi
if printf '%s' "$REV" | grep -Eq '^[0-9]+$'; then
  pass "C/session 暴露 settingsRevision=${REV}（前端据此提交 expectedRevision）"
else
  fail "C/session 暴露 settingsRevision" "实际='$REV'"
fi

code="$(req GET "$RAW_API/yuejianstates/main" "$TMP_DIR/state.json")"
check_code 200 "主人 GET 原始模型 yuejianstates/main" "$code" "$TMP_DIR/state.json"
BOUND_OWNER="$(json_get "$TMP_DIR/state.json" "d.get('spec',{}).get('boundOwnerUsername')")"
[ "$BOUND_OWNER" = "$HALO_TEST_ADMIN_USER" ] \
  && pass "YuejianState 已绑定主人（${BOUND_OWNER}）" \
  || fail "YuejianState 绑定主人" "实际='$BOUND_OWNER'"
STATE_VERSION_BEFORE="$(json_get "$TMP_DIR/state.json" "d.get('metadata',{}).get('version')")"
SCHEMA_VERSION="$(json_get "$TMP_DIR/state.json" "d.get('spec',{}).get('schemaVersion')")"
[ "$SCHEMA_VERSION" = "1" ] \
  && pass "schemaVersion=1 已落库" \
  || fail "schemaVersion" "实际='$SCHEMA_VERSION'"

# 66 字符稳定 ID：创建 → 按名读取（计划 §4.1 要求真实实例验证）
ENTRY_ID="$(python3 -c "
import hashlib
print('e-' + hashlib.sha256('WEREAD:acceptance-book'.encode()).hexdigest())")"
[ "${#ENTRY_ID}" = "66" ] \
  && pass "稳定 ID 长度 66（${ENTRY_ID}）" \
  || fail "稳定 ID 长度" "实际 ${#ENTRY_ID}"
python3 - "$ENTRY_ID" "$TMP_DIR/entry.json" <<'PY'
import json, sys
entry_id, path = sys.argv[1], sys.argv[2]
entry = {
    "apiVersion": "yuejian.tuchuan.xyz/v1alpha1",
    "kind": "YuejianEntry",
    "metadata": {"name": entry_id, "annotations": {}},
    "spec": {"sourceType": "WEREAD", "sourceId": "acceptance-book", "title": "验收样本书目",
             "readingState": "READING", "progressPercent": 42, "inShelf": True},
}
json.dump(entry, open(path, "w", encoding="utf-8"), ensure_ascii=False)
PY
code="$(req POST "$RAW_API/yuejianentries" "$TMP_DIR/entry-created.json" \
  -H 'Content-Type: application/json' -H "X-XSRF-TOKEN: $HALO_CSRF" \
  --data-binary @"$TMP_DIR/entry.json")"
if [ "$code" = "201" ]; then
  pass "主人创建 66 字符 ID 的 YuejianEntry（HTTP 201）"
elif [ "$code" = "400" ] && grep -q '名称重复' "$TMP_DIR/entry-created.json"; then
  # Halo 对重名返回 400「名称重复」（不是 409），重复执行时必须按"已存在"处理
  pass "66 字符 ID 的 YuejianEntry 已存在（HTTP 400 名称重复，重复执行）"
elif [ "$code" = "409" ]; then
  pass "66 字符 ID 的 YuejianEntry 已存在（HTTP 409，重复执行）"
else
  fail "创建 66 字符 ID 的 YuejianEntry" "HTTP $code  body=$(head -c 200 "$TMP_DIR/entry-created.json")"
fi
code="$(req GET "$RAW_API/yuejianentries/$ENTRY_ID" "$TMP_DIR/entry-read.json")"
check_code 200 "按名读取 66 字符 ID 的 YuejianEntry" "$code" "$TMP_DIR/entry-read.json"
TITLE="$(json_get "$TMP_DIR/entry-read.json" "d.get('spec',{}).get('title')")"
[ "$TITLE" = "验收样本书目" ] \
  && pass "重启前条目字段可读（title=${TITLE}）" \
  || fail "条目字段" "title='$TITLE'"

# ------------------------------------------------- 3. 三身份：匿名与外部账号
code="$(req_anon GET "$RAW_API/yuejianentries" "$TMP_DIR/anon-raw.json")"
if [ "$code" = "302" ] || [ "$code" = "401" ] || [ "$code" = "403" ]; then
  pass "匿名 GET 原始模型被拒绝（HTTP ${code}，无数据泄露）"
else
  fail "匿名 GET 原始模型被拒绝" "HTTP $code body=$(head -c 200 "$TMP_DIR/anon-raw.json")"
fi
code="$(req_anon GET "$CONSOLE_YJ_API/session" "$TMP_DIR/anon-c.json")"
if [ "$code" = "302" ] || [ "$code" = "401" ] || [ "$code" = "403" ]; then
  pass "匿名 GET C/session 被拒绝（HTTP ${code}）"
else
  fail "匿名 GET C/session 被拒绝" "HTTP $code"
fi

# 外部账号：不存在则建；口令一律以服务端重置为唯一事实来源。
# 踩过的坑：Halo 口令策略只允许 A-Za-z0-9!@#$%^&*.?，且首次建号用的口令
# 不一定是本地文件里的值，于是"登录失败"会被误当成"非主人已登录"。
if [ ! -f "$OUTSIDER_PASSWORD_FILE" ]; then
  (umask 077 && openssl rand -hex 20 > "$OUTSIDER_PASSWORD_FILE")
fi
OUTSIDER_PASSWORD="$(cat "$OUTSIDER_PASSWORD_FILE")"
python3 - "$TMP_DIR/outsider.json" "$OUTSIDER_USER" "$OUTSIDER_PASSWORD" <<'PY'
import json, sys
path, name, password = sys.argv[1], sys.argv[2], sys.argv[3]
json.dump({"name": name, "email": name + "@example.invalid",
           "displayName": "阅间验收外部账号", "password": password, "roles": []},
          open(path, "w", encoding="utf-8"), ensure_ascii=False)
PY
code="$(req POST "$CONSOLE_API/users" "$TMP_DIR/outsider-created.json" \
  -H 'Content-Type: application/json' -H "X-XSRF-TOKEN: $HALO_CSRF" \
  --data-binary @"$TMP_DIR/outsider.json")"
if [ "$code" = "200" ]; then
  pass "创建外部验收账号（无任何角色）"
elif [ "$code" = "400" ]; then
  pass "外部验收账号已存在（HTTP 400，重复执行）"
else
  fail "创建外部验收账号" "HTTP $code body=$(head -c 200 "$TMP_DIR/outsider-created.json")"
fi
code="$(req PUT "$CONSOLE_API/users/$OUTSIDER_USER/password" "$TMP_DIR/outsider-pw.json" \
  -H 'Content-Type: application/json' -H "X-XSRF-TOKEN: $HALO_CSRF" \
  --data-binary "{\"password\":\"$OUTSIDER_PASSWORD\"}")"
check_code 200 "重置外部账号口令（口令不打印）" "$code" "$TMP_DIR/outsider-pw.json"

rm -f "$OUTSIDER_COOKIES"
if login_as "$OUTSIDER_USER" "$OUTSIDER_PASSWORD" "$OUTSIDER_COOKIES"; then
  # 登录是否真的生效必须另行确认：口令错时 /login 也返回 302（只是跳到 ?error）。
  probe="$(curl -s -o /dev/null -w '%{http_code}' -b "$OUTSIDER_COOKIES" "$RAW_API/yuejianentries")"
  if [ "$probe" = "302" ]; then
    fail "外部账号登录生效" "带 cookie 仍被重定向到登录页（口令或账号异常）"
  else
    pass "外部账号登录生效（已登录的非主人身份，探测 ${probe}）"
  fi
else
  fail "外部账号登录" "未拿到 302"
fi
OUTSIDER_CSRF="$(csrf_token_from_jar "$OUTSIDER_COOKIES")"

# 第一层 = Halo RBAC：未授予任何角色时原始 group 与 O/C group 都被 Halo 直接拒（纯文本）
code="$(curl -s -o "$TMP_DIR/outsider-raw.json" -w '%{http_code}' -b "$OUTSIDER_COOKIES" "$RAW_API/yuejianentries")"
check_code 403 "非主人 GET 原始模型被 Halo RBAC 拒绝" "$code" "$TMP_DIR/outsider-raw.json"
code="$(curl -s -o "$TMP_DIR/outsider-uc.json" -w '%{http_code}' -b "$OUTSIDER_COOKIES" "$UC_API/session")"
check_code 403 "未授权角色时 GET O/session 被 Halo RBAC 拒绝" "$code" "$TMP_DIR/outsider-uc.json"
code="$(curl -s -o "$TMP_DIR/outsider-c.json" -w '%{http_code}' -b "$OUTSIDER_COOKIES" "$CONSOLE_YJ_API/session")"
check_code 403 "未授权角色时 GET C/session 被 Halo RBAC 拒绝" "$code" "$TMP_DIR/outsider-c.json"

# 第二层 = OwnerGuard：临时授予本插件主人角色，验证"拥有角色 ≠ 是主人"。
# 这是计划 §5.1"O/C 同时经 Halo 权限校验与 OwnerGuard"的真实证据；
# 同时证明授权角色并不会顺带打开原始模型 group（那里只有超管能过）。
OWNER_ROLE="plugin-yuejian-role-owner"
ROLE_BINDING="${OWNER_ROLE}-binding-outsider"
python3 - "$TMP_DIR/rolebinding.json" "$ROLE_BINDING" "$OWNER_ROLE" "$OUTSIDER_USER" <<'PY'
import json, sys
path, binding, role, user = sys.argv[1:5]
json.dump({"apiVersion": "v1alpha1", "kind": "RoleBinding",
           "metadata": {"name": binding},
           "roleRef": {"apiGroup": "", "kind": "Role", "name": role},
           "subjects": [{"apiGroup": "", "kind": "User", "name": user}]},
          open(path, "w", encoding="utf-8"), ensure_ascii=False)
PY
code="$(req POST "$BASE/api/v1alpha1/rolebindings" "$TMP_DIR/rb-created.json" \
  -H 'Content-Type: application/json' -H "X-XSRF-TOKEN: $HALO_CSRF" \
  --data-binary @"$TMP_DIR/rolebinding.json")"
if [ "$code" = "201" ] || [ "$code" = "200" ]; then
  pass "临时授予外部账号本插件主人角色（RoleBinding）"
else
  # 可能上一轮已残留同一 RoleBinding：删掉重试一次，保证脚本可重复执行
  req DELETE "$BASE/api/v1alpha1/rolebindings/$ROLE_BINDING" "$TMP_DIR/rb-stale.json" \
    -H "X-XSRF-TOKEN: $HALO_CSRF" >/dev/null
  sleep 1
  code="$(req POST "$BASE/api/v1alpha1/rolebindings" "$TMP_DIR/rb-created.json" \
    -H 'Content-Type: application/json' -H "X-XSRF-TOKEN: $HALO_CSRF" \
    --data-binary @"$TMP_DIR/rolebinding.json")"
  if [ "$code" = "201" ] || [ "$code" = "200" ]; then
    pass "临时授予外部账号本插件主人角色（RoleBinding，已清理残留后重试）"
  else
    fail "临时授予外部账号本插件主人角色" "HTTP $code body=$(head -c 200 "$TMP_DIR/rb-created.json")"
  fi
fi
sleep 2
# Spring Security 的 Authentication 在登录时就固化在会话里，新授予的角色要重新登录才生效
# （上一轮实测：不重登会一直停在 Halo RBAC 的纯文本 403，永远到不了第二层 OwnerGuard）
code="$(req PUT "$CONSOLE_API/users/$OUTSIDER_USER/password" "$TMP_DIR/outsider-pw2.json" \
  -H 'Content-Type: application/json' -H "X-XSRF-TOKEN: $HALO_CSRF" \
  --data-binary "{\"password\":\"$OUTSIDER_PASSWORD\"}")"
check_code 200 "授权后重置外部账号口令（口令不打印）" "$code" "$TMP_DIR/outsider-pw2.json"
rm -f "$OUTSIDER_COOKIES"
if login_as "$OUTSIDER_USER" "$OUTSIDER_PASSWORD" "$OUTSIDER_COOKIES"; then
  # login_as 只看 302，口令错时 /login 也返回 302（跳到 ?error），必须用会话探针确认
  probe="$(curl -s -o /dev/null -w '%{http_code}' -b "$OUTSIDER_COOKIES" "$RAW_API/yuejianentries")"
  if [ "$probe" = "302" ]; then
    fail "外部账号在授权后重新登录" "带 cookie 仍被重定向到登录页（口令或账号异常）"
  else
    pass "外部账号在授权后重新登录（会话权限刷新，原始模型探针 HTTP ${probe}）"
  fi
else
  fail "外部账号在授权后重新登录" "见 $TMP_DIR/login-outsider.cookies.html"
fi
code="$(curl -s -o "$TMP_DIR/outsider-uc2.json" -w '%{http_code}' -b "$OUTSIDER_COOKIES" "$UC_API/session")"
# Halo 的角色聚合是异步的：刚建的 RoleBinding 要十几秒才生效，这里轮询到第二层为止
UC_CODE="$(wait_json_code "$UC_API/session" "$OUTSIDER_COOKIES" OWNER_REQUIRED 40 "$TMP_DIR/outsider-uc2.json")"
[ "$UC_CODE" = "OWNER_REQUIRED" ] \
  && pass "有角色但非主人时 GET O/session 被第二层 OwnerGuard 拒绝（403 OWNER_REQUIRED）" \
  || fail "O/session 错误码 OWNER_REQUIRED（角色不等于主人）" "实际='$UC_CODE'"
code="$(curl -s -o "$TMP_DIR/outsider-raw2.json" -w '%{http_code}' -b "$OUTSIDER_COOKIES" "$RAW_API/yuejianentries")"
check_code 403 "授予主人角色后原始模型仍只有超管可读" "$code" "$TMP_DIR/outsider-raw2.json"
# 第二层证据用 GET C/status（不需要 CSRF token，能确定命中 OwnerGuard 而非 CSRF 层）
STATUS_CODE="$(wait_json_code "$CONSOLE_YJ_API/status" "$OUTSIDER_COOKIES" OWNER_REQUIRED 40 "$TMP_DIR/outsider-status.json")"
[ "$STATUS_CODE" = "OWNER_REQUIRED" ] \
  && pass "有角色但非主人时 GET C/status 被第二层 OwnerGuard 拒绝（403 OWNER_REQUIRED）" \
  || fail "C/status 错误码 OWNER_REQUIRED" "实际='$STATUS_CODE'"
code="$(curl -s -o "$TMP_DIR/outsider-put.json" -w '%{http_code}' -b "$OUTSIDER_COOKIES" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $OUTSIDER_CSRF" -H "Origin: $ORIGIN" \
  -X PUT --data-binary '{"expectedRevision":null,"syncEnabled":true}' "$CONSOLE_YJ_API/settings")"
check_code 403 "非主人 PUT C/settings 被拒绝" "$code" "$TMP_DIR/outsider-put.json"
PUT_CODE="$(json_get "$TMP_DIR/outsider-put.json" "d.get('error',{}).get('code')")"
# 非主人拿不到 CSRF token（签发只发生在主人/超管成功读取 session 时），
# 所以这一层可能是 CSRF_REJECTED 也可能是 OWNER_REQUIRED，两者都说明写请求未生效
case "$PUT_CODE" in
  OWNER_REQUIRED) pass "非主人 PUT 错误码 OWNER_REQUIRED（写入未生效）" ;;
  CSRF_REJECTED) pass "非主人 PUT 错误码 CSRF_REJECTED（拿不到 token，写入未生效）" ;;
  *) fail "非主人 PUT 错误码" "实际='$PUT_CODE'" ;;
esac

# 撤销临时授权，避免影响后续断言与重复执行
code="$(req DELETE "$BASE/api/v1alpha1/rolebindings/$ROLE_BINDING" "$TMP_DIR/rb-deleted.json")"
if [ "$code" = "200" ]; then
  pass "撤销外部账号的临时角色授权"
else
  fail "撤销临时角色授权" "HTTP $code"
fi
sleep 2
code="$(curl -s -o "$TMP_DIR/outsider-uc3.json" -w '%{http_code}' -b "$OUTSIDER_COOKIES" "$UC_API/session")"
check_code 403 "撤销授权后 O/session 重新被 Halo RBAC 拒绝" "$code" "$TMP_DIR/outsider-uc3.json"

# ------------------------------------------------- 4. 写保护：CSRF / Origin / Content-Type / revision
code="$(req PUT "$CONSOLE_YJ_API/settings" "$TMP_DIR/put-notoken.json" \
  -H 'Content-Type: application/json' -H "Origin: $ORIGIN" \
  --data-binary '{"expectedRevision":null,"syncEnabled":true}')"
check_code 403 "无 X-Yuejian-CSRF 的写请求被拒绝" "$code" "$TMP_DIR/put-notoken.json"
code="$(req PUT "$CONSOLE_YJ_API/settings" "$TMP_DIR/put-badtoken.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: 0000000000000000000000000000000000000000000000000000000000000000" \
  -H "Origin: $ORIGIN" --data-binary '{"expectedRevision":null,"syncEnabled":true}')"
check_code 403 "错误 CSRF token 的写请求被拒绝" "$code" "$TMP_DIR/put-badtoken.json"
code="$(req PUT "$CONSOLE_YJ_API/settings" "$TMP_DIR/put-badorigin.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H 'Origin: https://evil.example' \
  --data-binary '{"expectedRevision":null,"syncEnabled":true}')"
check_code 403 "跨站 Origin 的写请求被拒绝" "$code" "$TMP_DIR/put-badorigin.json"
SAME_SITE_CODE="$(req PUT "$CONSOLE_YJ_API/settings" "$TMP_DIR/put-subdomain.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H 'Origin: http://evil.127.0.0.1:18090' \
  --data-binary '{"expectedRevision":null,"syncEnabled":true}')"
if [ "$SAME_SITE_CODE" = "403" ]; then
  pass "同站不同主机名的 Origin 也被拒绝（HTTP 403）"
else
  fail "同站不同主机名 Origin" "HTTP $SAME_SITE_CODE"
fi
code="$(req PUT "$CONSOLE_YJ_API/settings" "$TMP_DIR/put-ctype.json" \
  -H 'Content-Type: text/plain' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  --data-binary '{"expectedRevision":null,"syncEnabled":true}')"
check_code 400 "非 JSON Content-Type 的写请求被拒绝" "$code" "$TMP_DIR/put-ctype.json"
code="$(req PUT "$CONSOLE_YJ_API/settings" "$TMP_DIR/put-norev.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  --data-binary '{"syncEnabled":true}')"
check_code 428 "缺少 expectedRevision 的写请求要求前置条件" "$code" "$TMP_DIR/put-norev.json"
code="$(req PUT "$CONSOLE_YJ_API/settings" "$TMP_DIR/put-unknown.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  --data-binary '{"expectedRevision":null,"syncEnabled":true,"boundOwnerUsername":"attacker"}')"
check_code 400 "白名单外字段被拒绝（伪造 owner 无效）" "$code" "$TMP_DIR/put-unknown.json"
# 写前当场重读 revision：Halo 会在插件升级后异步重建 ConfigMap，
# 早先读到的 settingsRevision 可能已经过期（上一轮实测就是这样吃了 409）
REV="$(current_revision "$TMP_DIR/c-session-rev.json")"
code="$(req PUT "$CONSOLE_YJ_API/settings" "$TMP_DIR/put-conflict.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  --data-binary "{\"expectedRevision\":\"$REV\",\"syncEnabled\":true}")"
check_code 200 "携带正确 revision 的写请求成功" "$code" "$TMP_DIR/put-conflict.json"
NEW_REV="$(current_revision "$TMP_DIR/c-session-rev2.json")"
[ -n "$NEW_REV" ] && [ "$NEW_REV" != "None" ] && [ "$NEW_REV" != "$REV" ] \
  && pass "写入后 revision 前进（$REV → ${NEW_REV}）" \
  || fail "写入后 revision 前进" "旧=$REV 新=$NEW_REV"
code="$(req PUT "$CONSOLE_YJ_API/settings" "$TMP_DIR/put-stale.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  --data-binary "{\"expectedRevision\":\"$REV\",\"syncEnabled\":false}")"
check_code 409 "过期 revision 的写请求冲突（不覆盖）" "$code" "$TMP_DIR/put-stale.json"
code="$(req PUT "$CONSOLE_YJ_API/settings" "$TMP_DIR/put-restore.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  --data-binary "{\"expectedRevision\":\"$NEW_REV\",\"syncEnabled\":false,\"syncIntervalHours\":6,\"publicOrigin\":\"$ORIGIN\"}")"
check_code 200 "恢复公开开关关闭（默认同步/公开均关闭）" "$code" "$TMP_DIR/put-restore.json"

# ------------------------------------------------- 5. 首次初始化语义
# Halo 会按 plugin.yaml 的 spec.configMapName 预建 ConfigMap，而且删除后由 finalizer/GC
# 收尾、期间还在（上一轮实测：DELETE 返回 200 但随后 settingsRevision 仍是 10）。
# 因此真实可复现的"首次初始化"场景是：对象在、内容为空 → 允许用 expectedRevision=null 初始化。
code="$(req GET "$BASE/api/v1alpha1/configmaps/$CONFIG_MAP" "$TMP_DIR/cm-before.json")"
check_code 200 "读取 Halo 预建的配置 ConfigMap" "$code" "$TMP_DIR/cm-before.json"
python3 - "$TMP_DIR/cm-before.json" "$TMP_DIR/cm-cleared.json" <<'PY'
import json, sys
src, dst = sys.argv[1], sys.argv[2]
data = json.load(open(src, encoding="utf-8"))
data["data"] = {}
for key in ("managedFields", "deletionTimestamp"):
    data.get("metadata", {}).pop(key, None)
json.dump(data, open(dst, "w", encoding="utf-8"), ensure_ascii=False)
PY
code="$(req PUT "$BASE/api/v1alpha1/configmaps/$CONFIG_MAP" "$TMP_DIR/cm-updated.json" \
  -H 'Content-Type: application/json' -H "X-XSRF-TOKEN: $HALO_CSRF" \
  --data-binary @"$TMP_DIR/cm-cleared.json")"
if [ "$code" = "200" ]; then
  pass "清空 ConfigMap 内容，构造「真正的首次初始化」场景（HTTP ${code}）"
else
  fail "清空 ConfigMap 内容" "HTTP $code body=$(head -c 200 "$TMP_DIR/cm-updated.json")"
fi
code="$(req PUT "$CONSOLE_YJ_API/settings" "$TMP_DIR/put-init.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  --data-binary "{\"expectedRevision\":null,\"publicOrigin\":\"$ORIGIN\",\"timeZone\":\"Asia/Shanghai\"}")"
check_code 200 "无内容配置 + expectedRevision=null 完成首次初始化" "$code" "$TMP_DIR/put-init.json"
INIT_REV="$(json_get "$TMP_DIR/put-init.json" "d.get('data',{}).get('revision')")"
[ -n "$INIT_REV" ] && [ "$INIT_REV" != "None" ] \
  && pass "首次初始化返回新 revision=${INIT_REV}" \
  || fail "首次初始化返回 revision" "实际='$INIT_REV'"
code="$(req PUT "$CONSOLE_YJ_API/settings" "$TMP_DIR/put-reinit.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  --data-binary '{"expectedRevision":null,"syncEnabled":true}')"
check_code 409 "已初始化后再传 expectedRevision=null 被拒绝（初始化重跑不覆盖）" "$code" "$TMP_DIR/put-reinit.json"

# ------------------------------------------------- 6. 重启：幂等初始化 + 未完成同步标记 + 数据留存
python3 - "$TMP_DIR/run.json" <<'PY'
import json, sys
run = {"apiVersion": "yuejian.tuchuan.xyz/v1alpha1", "kind": "YuejianSyncRun",
       "metadata": {"name": "acceptance-restart-run", "annotations": {}},
       "spec": {"kind": "FULL_SHELF", "state": "RUNNING",
                "startedAt": "2026-10-08T00:00:00Z", "message": "验收：等待重启被标记"}}
json.dump(run, open(sys.argv[1], "w", encoding="utf-8"), ensure_ascii=False)
PY
code="$(req POST "$RAW_API/yuejiansyncruns" "$TMP_DIR/run-created.json" \
  -H 'Content-Type: application/json' -H "X-XSRF-TOKEN: $HALO_CSRF" \
  --data-binary @"$TMP_DIR/run.json")"
if [ "$code" = "201" ] || [ "$code" = "409" ]; then
  pass "创建 RUNNING 状态的 YuejianSyncRun（HTTP ${code}）"
elif [ "$code" = "400" ] && grep -q '名称重复' "$TMP_DIR/run-created.json"; then
  pass "YuejianSyncRun 已存在（HTTP 400 名称重复，重复执行）"
else
  fail "创建 RUNNING 状态的 YuejianSyncRun" "HTTP $code body=$(head -c 200 "$TMP_DIR/run-created.json")"
fi

# 重复执行时上一条记录可能已被标记为 INTERRUPTED，重启验证要求"重启前是 RUNNING"，
# 所以这里显式把它改回 RUNNING（读最新版本再改，避免乐观锁冲突）
code="$(req GET "$RAW_API/yuejiansyncruns/acceptance-restart-run" "$TMP_DIR/run-before.json")"
check_code 200 "重启前读取同步记录" "$code" "$TMP_DIR/run-before.json"
python3 - "$TMP_DIR/run-before.json" "$TMP_DIR/run-running.json" <<'PY'
import json, sys
data = json.load(open(sys.argv[1], encoding="utf-8"))
data["spec"]["state"] = "RUNNING"
data["spec"]["message"] = "验收：等待重启被标记"
for key in ("managedFields", "deletionTimestamp"):
    data.get("metadata", {}).pop(key, None)
json.dump(data, open(sys.argv[2], "w", encoding="utf-8"), ensure_ascii=False)
PY
code="$(req PUT "$RAW_API/yuejiansyncruns/acceptance-restart-run" "$TMP_DIR/run-updated.json" \
  -H 'Content-Type: application/json' -H "X-XSRF-TOKEN: $HALO_CSRF" \
  --data-binary @"$TMP_DIR/run-running.json")"
if [ "$code" = "200" ]; then
  pass "重启前把同步记录置为 RUNNING（HTTP 200）"
else
  fail "重启前置同步记录为 RUNNING" "HTTP $code body=$(head -c 200 "$TMP_DIR/run-updated.json")"
fi

code="$(plugin_put_enabled false "$TMP_DIR/disable.json")"
if [ "$code" = "200" ]; then
  pass "停用插件（HTTP 200）"
else
  fail "停用插件" "HTTP $code"
fi
STOPPED=0
PHASE=""
for _ in $(seq 1 30); do
  curl -s -b "$COOKIES" "$EXT_API/$PLUGIN" -o "$TMP_DIR/plugin-state.json"
  PHASE="$(json_get "$TMP_DIR/plugin-state.json" "d.get('status',{}).get('phase')")"
  # Halo 2.26.1 实测：spec.enabled=false 后 phase 是 DISABLED（不是 STOPPED），约 2 秒内到位
  case "$PHASE" in DISABLED|STOPPED) STOPPED=1; break;; esac
  sleep 2
done
[ "$STOPPED" = "1" ] && pass "插件进入 ${PHASE}（停用生效）" || fail "插件停用" "phase='$PHASE'"
DISABLED_CODE="$(curl -s -o "$TMP_DIR/disabled-read.json" -w '%{http_code}' -b "$COOKIES" "$RAW_API/yuejianentries/$ENTRY_ID")"
if [ "$DISABLED_CODE" = "404" ] || [ "$DISABLED_CODE" = "403" ]; then
  # 404 = 插件路由已随插件停止而注销；200 说明插件其实还在跑，不能算通过
  pass "停用后原始模型接口不再提供业务数据（HTTP ${DISABLED_CODE}）"
else
  fail "停用后原始模型接口行为" "HTTP $DISABLED_CODE body=$(head -c 160 "$TMP_DIR/disabled-read.json")"
fi

code="$(plugin_put_enabled true "$TMP_DIR/enable.json")"
check_code 200 "重新启用插件" "$code" "$TMP_DIR/enable.json"
if wait_for_phase STARTED 60; then
  pass "插件重新进入 STARTED"
else
  fail "插件重新进入 STARTED" "见 $TMP_DIR/plugin-state.json"
fi

code="$(req GET "$RAW_API/yuejianstates/main" "$TMP_DIR/state-after.json")"
check_code 200 "重启后按名读取 YuejianState/main" "$code" "$TMP_DIR/state-after.json"
STATE_VERSION_AFTER="$(json_get "$TMP_DIR/state-after.json" "d.get('metadata',{}).get('version')")"
[ "$STATE_VERSION_AFTER" = "$STATE_VERSION_BEFORE" ] \
  && pass "幂等初始化：重启后 YuejianState 版本未变（${STATE_VERSION_AFTER}）" \
  || fail "幂等初始化" "重启前=$STATE_VERSION_BEFORE 重启后=$STATE_VERSION_AFTER"
BOUND_AFTER="$(json_get "$TMP_DIR/state-after.json" "d.get('spec',{}).get('boundOwnerUsername')")"
[ "$BOUND_AFTER" = "$HALO_TEST_ADMIN_USER" ] \
  && pass "重启后主人绑定保持（${BOUND_AFTER}）" \
  || fail "重启后主人绑定" "实际='$BOUND_AFTER'"
code="$(req GET "$RAW_API/yuejianentries/$ENTRY_ID" "$TMP_DIR/entry-after.json")"
check_code 200 "重启后 66 字符 ID 条目仍可读" "$code" "$TMP_DIR/entry-after.json"
code="$(req GET "$RAW_API/yuejiansyncruns/acceptance-restart-run" "$TMP_DIR/run-after.json")"
check_code 200 "重启后同步记录仍可读" "$code" "$TMP_DIR/run-after.json"
RUN_STATE="$(json_get "$TMP_DIR/run-after.json" "d.get('spec',{}).get('state')")"
[ "$RUN_STATE" = "INTERRUPTED" ] \
  && pass "重启把未完成同步标记为 INTERRUPTED" \
  || fail "未完成同步标记" "实际 state='$RUN_STATE'"
code="$(req GET "$BASE/api/v1alpha1/configmaps/$CONFIG_MAP" "$TMP_DIR/cm-after.json")"
check_code 200 "重启后配置 ConfigMap 仍在" "$code" "$TMP_DIR/cm-after.json"
CM_ORIGIN="$(json_get "$TMP_DIR/cm-after.json" "d.get('data',{}).get('basic')")"
case "$CM_ORIGIN" in
  *"$ORIGIN"*) pass "重启后配置内容保留（publicOrigin=${ORIGIN}）" ;;
  *) fail "重启后配置内容保留" "basic=$CM_ORIGIN" ;;
esac

# ------------------------------------------------- 7. 日志与产物
LOG="$INSTANCE_DIR/logs/console.log"
if [ -f "$LOG" ]; then
  BAD="$(grep -nE 'NoSuchMethodError|ClassNotFoundException|NoClassDefFoundError' "$LOG" | tail -5)"
  if [ -z "$BAD" ]; then
    pass "日志无 NoSuchMethodError/ClassNotFoundException/NoClassDefFoundError"
  else
    fail "日志出现类加载错误" "$BAD"
  fi
  YJ_ERROR="$(grep -nE 'xyz\.tuchuan\.yuejian.*(ERROR)' "$LOG" | tail -3)"
  if [ -z "$YJ_ERROR" ]; then
    pass "日志无本插件 ERROR"
  else
    fail "日志出现本插件 ERROR" "$YJ_ERROR"
  fi
fi
echo
# ------------------------------------------------- 8. t19 修复验收：F01 凭据存在性 + 安全矩阵补充
# 只用纯合成 Secret 与合成名称，不涉及真实 Key/账号；用完全部删除并复原配置。
SYNTH_KEY="synth-not-a-real-key-t19"
SYNTH_SECRET="yuejian-t19-synth"
EMPTY_SECRET="yuejian-t19-empty"
MISSING_SECRET="yuejian-t19-missing"
SYNTH_ENTRY_ID="e-$(python3 -c "import hashlib;print(hashlib.sha256(b'T19:audit-entry').hexdigest())")"

# 8.1 超管创建合成条目，供匿名/非主人做非 GET 权限探测
python3 - "$TMP_DIR/t19-entry.json" "$SYNTH_ENTRY_ID" <<'PY'
import json, sys
entry = {"apiVersion": "yuejian.tuchuan.xyz/v1alpha1", "kind": "YuejianEntry",
         "metadata": {"name": sys.argv[2], "annotations": {}},
         "spec": {"sourceType": "WEREAD", "sourceId": "t19-audit", "title": "T19 合成条目"}}
json.dump(entry, open(sys.argv[1], "w", encoding="utf-8"), ensure_ascii=False)
PY
code="$(req POST "$RAW_API/yuejianentries" "$TMP_DIR/t19-entry-created.json" \
  -H 'Content-Type: application/json' -H "X-XSRF-TOKEN: $HALO_CSRF" \
  --data-binary @"$TMP_DIR/t19-entry.json")"
if [ "$code" = "201" ] || { [ "$code" = "400" ] && grep -q '名称重复' "$TMP_DIR/t19-entry-created.json"; }; then
  pass "F01/权限探测前置：超管创建合成条目（HTTP ${code}）"
else
  fail "超管创建合成条目" "HTTP $code body=$(head -c 200 "$TMP_DIR/t19-entry-created.json")"
fi

# 8.2 合成 Secret：空 apiKey 与有效 apiKey
create_secret() { # <name> <stringData-json> <描述>
  local name="$1" string_data="$2" desc="$3" code
  python3 - "$TMP_DIR/t19-secret.json" "$name" "$string_data" <<'PY'
import json, sys
secret = {"apiVersion": "v1alpha1", "kind": "Secret",
          "metadata": {"name": sys.argv[2], "annotations": {}},
          "stringData": {"apiKey": sys.argv[3]}}
json.dump(secret, open(sys.argv[1], "w", encoding="utf-8"), ensure_ascii=False)
PY
  code="$(req POST "$BASE/api/v1alpha1/secrets" "$TMP_DIR/t19-secret-created.json" \
    -H 'Content-Type: application/json' -H "X-XSRF-TOKEN: $HALO_CSRF" \
    --data-binary @"$TMP_DIR/t19-secret.json")"
  if [ "$code" = "201" ] || [ "$code" = "200" ] \
    || { [ "$code" = "400" ] && grep -q '名称重复' "$TMP_DIR/t19-secret-created.json"; }; then
    pass "创建合成 Secret（${desc}，HTTP ${code}）"
  else
    fail "创建合成 Secret（${desc}）" "HTTP $code body=$(head -c 200 "$TMP_DIR/t19-secret-created.json")"
  fi
}

create_secret "$EMPTY_SECRET" "" "空 apiKey"
create_secret "$SYNTH_SECRET" "$SYNTH_KEY" "有效 apiKey（合成值）"

# 8.3 F01 四态：以 C/session 与 C/status 两个端点的 secretConfigured 为准
set_secret_name() { # <json 值：字符串字面量或 null> <描述>
  local value="$1" desc="$2" rev code
  rev="$(current_revision "$TMP_DIR/t19-rev.json")"
  code="$(req PUT "$CONSOLE_YJ_API/settings" "$TMP_DIR/t19-settings.json" \
    -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
    --data-binary "{\"expectedRevision\":\"${rev}\",\"secretName\":${value}}")"
  check_code 200 "设置 secretName（${desc}）" "$code" "$TMP_DIR/t19-settings.json"
}

assert_secret_configured() { # <期望 true|false> <描述>
  local expect="$1" desc="$2" session_value status_value
  req GET "$CONSOLE_YJ_API/session" "$TMP_DIR/t19-session.json" >/dev/null
  # json_get 走 Python，布尔会打印成 True/False；统一转小写再与 true/false 比较
  session_value="$(json_get "$TMP_DIR/t19-session.json" "d.get('data',{}).get('secretConfigured')" \
    | tr 'A-Z' 'a-z')"
  req GET "$CONSOLE_YJ_API/status" "$TMP_DIR/t19-status.json" >/dev/null
  status_value="$(json_get "$TMP_DIR/t19-status.json" "d.get('data',{}).get('secretConfigured')" \
    | tr 'A-Z' 'a-z')"
  if [ "$session_value" = "$expect" ] && [ "$status_value" = "$expect" ]; then
    pass "secretConfigured=${expect}（${desc}）"
  else
    fail "secretConfigured 应为 ${expect}（${desc}）" \
      "C/session=${session_value} C/status=${status_value}"
  fi
}

set_secret_name null "无引用"
assert_secret_configured false "无引用（secretName=null）"

set_secret_name "\"$MISSING_SECRET\"" "指向不存在的 Secret"
assert_secret_configured false "指向不存在的 Secret（${MISSING_SECRET}）"

set_secret_name "\"$EMPTY_SECRET\"" "指向空 apiKey 的 Secret"
assert_secret_configured false "Secret 存在但 apiKey 为空（${EMPTY_SECRET}）"

set_secret_name "\"$SYNTH_SECRET\"" "指向有效 apiKey 的 Secret"
assert_secret_configured true "Secret 存在且 apiKey 非空（${SYNTH_SECRET}）"

# 8.4 合成 Key 不得出现在响应体与日志
if grep -q "$SYNTH_KEY" "$TMP_DIR/t19-session.json" "$TMP_DIR/t19-status.json" 2>/dev/null; then
  fail "C/session 或 C/status 回传了 Key 内容" "grep 命中 $SYNTH_KEY"
else
  pass "C/session 与 C/status 响应体不含 Key 内容"
fi
LOG_HITS=0
for log in "$INSTANCE_DIR/logs/console.log" "$INSTANCE_DIR/work/logs/halo.log"; do
  [ -f "$log" ] && LOG_HITS=$((LOG_HITS + $(grep -c "$SYNTH_KEY" "$log" 2>/dev/null || true)))
done
if [ "$LOG_HITS" = "0" ]; then
  pass "插件与 Halo 日志不含合成 Key 内容"
else
  fail "日志出现合成 Key 内容" "命中 ${LOG_HITS} 行"
fi

# 8.5 原始模型 CRUD 非 GET：匿名 302（含 Location 与响应体）、非主人 403
anon_probe() { # <方法> <描述>
  local method="$1" desc="$2" code body="$TMP_DIR/t19-anon-$1.body" headers="$TMP_DIR/t19-anon-$1.headers"
  code="$(curl -s -o "$body" -D "$headers" -w '%{http_code}' -X "$method" \
    -H 'Content-Type: application/json' \
    --data-binary '{"apiVersion":"yuejian.tuchuan.xyz/v1alpha1","kind":"YuejianEntry","metadata":{"name":"x"},"spec":{}}' \
    "$RAW_API/yuejianentries/$SYNTH_ENTRY_ID")"
  if [ "$code" = "302" ]; then
    pass "匿名 ${desc} 原始模型被拒（HTTP 302）"
  else
    fail "匿名 ${desc} 原始模型被拒" "期望 302，实际 $code"
  fi
}
anon_probe POST "POST"
anon_probe PUT "PUT"
anon_probe DELETE "DELETE"
if grep -qi '^location:.*\/login' "$TMP_DIR/t19-anon-POST.headers"; then
  pass "匿名 302 的 Location 指向登录页"
else
  fail "匿名 302 的 Location" "$(grep -i '^location:' "$TMP_DIR/t19-anon-POST.headers" | head -1)"
fi
if [ ! -s "$TMP_DIR/t19-anon-POST.body" ] && [ ! -s "$TMP_DIR/t19-anon-PUT.body" ] \
  && [ ! -s "$TMP_DIR/t19-anon-DELETE.body" ]; then
  pass "匿名 302 响应体为空（无数据泄露）"
else
  fail "匿名 302 响应体应为空" "POST=$(wc -c <"$TMP_DIR/t19-anon-POST.body") PUT=$(wc -c <"$TMP_DIR/t19-anon-PUT.body") DELETE=$(wc -c <"$TMP_DIR/t19-anon-DELETE.body")"
fi

outsider_probe() { # <方法> <描述>
  local method="$1" desc="$2" code
  code="$(curl -s -o "$TMP_DIR/t19-outsider-$1.body" -w '%{http_code}' -b "$OUTSIDER_COOKIES" \
    -X "$method" -H 'Content-Type: application/json' \
    --data-binary '{"apiVersion":"yuejian.tuchuan.xyz/v1alpha1","kind":"YuejianEntry","metadata":{"name":"x"},"spec":{}}' \
    "$RAW_API/yuejianentries/$SYNTH_ENTRY_ID")"
  if [ "$code" = "403" ]; then
    pass "非主人 ${desc} 原始模型被 Halo RBAC 拒绝（HTTP 403）"
  else
    fail "非主人 ${desc} 原始模型被拒" "期望 403，实际 $code body=$(head -c 120 "$TMP_DIR/t19-outsider-$1.body")"
  fi
}
outsider_probe POST "POST"
outsider_probe PUT "PUT"
outsider_probe DELETE "DELETE"

# 8.6 写保护补充：带 Cookie 无 Origin、跨子域 Origin
REV_NOW="$(current_revision "$TMP_DIR/t19-rev2.json")"
code="$(req PUT "$CONSOLE_YJ_API/settings" "$TMP_DIR/t19-no-origin.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" \
  --data-binary "{\"expectedRevision\":\"${REV_NOW}\",\"syncEnabled\":false}")"
check_code 403 "带 Cookie 但无 Origin 的写请求被拒绝" "$code" "$TMP_DIR/t19-no-origin.json"

code="$(req PUT "$CONSOLE_YJ_API/settings" "$TMP_DIR/t19-subdomain.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" \
  -H 'Origin: https://sub.blog.example.com' \
  --data-binary "{\"expectedRevision\":\"${REV_NOW}\",\"syncEnabled\":false}")"
check_code 403 "跨子域 Origin 的写请求被拒绝" "$code" "$TMP_DIR/t19-subdomain.json"

REV_NOW="$(current_revision "$TMP_DIR/t19-rev3.json")"
code="$(req PUT "$CONSOLE_YJ_API/settings" "$TMP_DIR/t19-control.json" \
  -H 'Content-Type: application/json' -H "X-Yuejian-CSRF: $YCSRF" -H "Origin: $ORIGIN" \
  --data-binary "{\"expectedRevision\":\"${REV_NOW}\",\"syncEnabled\":false}")"
check_code 200 "正确 Origin + 正确 CSRF 的写请求成功（对照组）" "$code" "$TMP_DIR/t19-control.json"

# 8.7 复原与清理：配置回到无引用，删除合成 Secret 与合成条目
set_secret_name null "复原为无引用"
assert_secret_configured false "复原后凭据状态为 false"
for name in "$EMPTY_SECRET" "$SYNTH_SECRET"; do
  code="$(req DELETE "$BASE/api/v1alpha1/secrets/$name" "$TMP_DIR/t19-secret-deleted.json" \
    -H "X-XSRF-TOKEN: $HALO_CSRF")"
  if [ "$code" = "200" ] || [ "$code" = "204" ]; then
    pass "删除合成 Secret ${name}（HTTP ${code}）"
  else
    fail "删除合成 Secret ${name}" "HTTP $code"
  fi
done
code="$(req DELETE "$RAW_API/yuejianentries/$SYNTH_ENTRY_ID" "$TMP_DIR/t19-entry-deleted.json" \
  -H "X-XSRF-TOKEN: $HALO_CSRF")"
if [ "$code" = "200" ] || [ "$code" = "204" ]; then
  pass "删除合成条目（HTTP ${code}）"
else
  fail "删除合成条目" "HTTP $code"
fi

# t28：本脚本自己造的两行也要在结束时清掉，使实例保持干净（不再依赖预置 fixture 行）。
# 只删"来源可证明是本脚本"的行：条目先校验 sourceType/sourceId，同步记录按固定名。
code="$(req GET "$RAW_API/yuejianentries/$ENTRY_ID" "$TMP_DIR/t28-entry-before-cleanup.json")"
if [ "$code" = '200' ] \
  && [ "$(json_get "$TMP_DIR/t28-entry-before-cleanup.json" "d['spec']['sourceId']")" = 'acceptance-book' ] \
  && [ "$(json_get "$TMP_DIR/t28-entry-before-cleanup.json" "d['spec']['sourceType']")" = 'WEREAD' ]; then
  code="$(req DELETE "$RAW_API/yuejianentries/$ENTRY_ID" "$TMP_DIR/t28-entry-deleted.json" \
    -H "X-XSRF-TOKEN: $HALO_CSRF")"
  if [ "$code" = "200" ] || [ "$code" = "204" ]; then
    pass "清理脚本自造的验收条目 acceptance-book（HTTP ${code}）"
  else
    fail "清理验收条目 acceptance-book" "HTTP $code"
  fi
else
  fail "验收条目清理前校验" "条目不存在或身份不符，拒绝删除（HTTP $code）"
fi

code="$(req DELETE "$RAW_API/yuejiansyncruns/acceptance-restart-run" "$TMP_DIR/t28-run-deleted.json" \
  -H "X-XSRF-TOKEN: $HALO_CSRF")"
if [ "$code" = "200" ] || [ "$code" = "204" ]; then
  pass "清理脚本自造的同步记录 acceptance-restart-run（HTTP ${code}）"
else
  fail "清理同步记录 acceptance-restart-run" "HTTP $code"
fi

echo "== T02 验收结束：通过 ${PASS}、失败 $FAIL =="
[ "$FAIL" = "0" ]
