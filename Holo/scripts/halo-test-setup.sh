#!/usr/bin/env bash
# 初始化 T01 隔离 Halo 2.26.1 实例（只在未初始化时执行一次）。
#
# 为什么走表单而不是 JSON 接口：本版本 Halo 的 `/api/v1alpha1/system/setup`
# 在未初始化状态下也要求登录（实测 302 到 /login?authentication_required），
# 真正可用的初始化入口是服务端渲染的 `POST /system/setup` 表单（实测 204）。
#
# 安全要求（对应 T01 约束「不使用开发者本地默认用户名密码」）：
#   - 管理员账号密码在本机随机生成，写入 .local/halo-2.26.1/secrets.env（600，被 .gitignore 排除）；
#   - 密码只经 curl 的 --data-urlencode 传输，不打印、不写入日志；
#   - 站点标题固定为本地验收用文本，不涉及真实博客内容。
#
# 用法：  scripts/halo-test-setup.sh
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
INSTANCE_DIR="$PROJECT_ROOT/.local/halo-2.26.1"
TMP_DIR="$INSTANCE_DIR/tmp"
SECRETS="$INSTANCE_DIR/secrets.env"
BASE="http://127.0.0.1:18090"

[ -f "$SECRETS" ] || { echo "[halo-test-setup] 找不到 ${SECRETS}，请先运行 halo-test-start.sh" >&2; exit 1; }
mkdir -p "$TMP_DIR"
# shellcheck disable=SC1090
source "$SECRETS"

if ! grep -q '^HALO_TEST_ADMIN_PASSWORD=' "$SECRETS"; then
  umask 077
  {
    echo "HALO_TEST_ADMIN_USER=yuejian-admin"
    echo "HALO_TEST_ADMIN_PASSWORD=$(openssl rand -hex 20)"
    echo "HALO_TEST_ADMIN_EMAIL=yuejian-test@example.invalid"
  } >> "$SECRETS"
  chmod 600 "$SECRETS"
  echo "[halo-test-setup] 已生成随机管理员口令：${SECRETS}（内容不打印）"
fi
# shellcheck disable=SC1090
source "$SECRETS"
export HALO_TEST_ADMIN_USER HALO_TEST_ADMIN_PASSWORD HALO_TEST_ADMIN_EMAIL

PAGE="$TMP_DIR/setup-page.html"
COOKIES="$TMP_DIR/setup.cookies"

code="$(curl -s -c "$COOKIES" -o "$PAGE" -w '%{http_code}' "$BASE/system/setup")"
if [ "$code" = "302" ]; then
  echo "[halo-test-setup] 实例已初始化（GET /system/setup 返回 302），跳过初始化。"
  exit 0
fi
if [ "$code" != "200" ]; then
  echo "[halo-test-setup] 意外状态：GET /system/setup 返回 $code" >&2
  exit 1
fi

csrf="$(grep -oE 'name="_csrf" value="[^"]+"' "$PAGE" | head -1 | sed -E 's/.*value="([^"]+)".*/\1/')"
[ -n "$csrf" ] || { echo "[halo-test-setup] 未在初始化页面上找到 _csrf" >&2; exit 1; }

code="$(curl -s -o "$INSTANCE_DIR/setup-response.txt" -w '%{http_code}' \
        -b "$COOKIES" -c "$COOKIES" -X POST "$BASE/system/setup" \
        --data-urlencode "_csrf=$csrf" \
        --data-urlencode "language=zh-CN" \
        --data-urlencode "externalUrl=$BASE" \
        --data-urlencode "siteTitle=阅间本地验收实例" \
        --data-urlencode "username=$HALO_TEST_ADMIN_USER" \
        --data-urlencode "email=$HALO_TEST_ADMIN_EMAIL" \
        --data-urlencode "password=$HALO_TEST_ADMIN_PASSWORD" \
        --data-urlencode "confirmPassword=$HALO_TEST_ADMIN_PASSWORD")"
echo "[halo-test-setup] POST /system/setup -> HTTP $code"

for i in $(seq 1 60); do
  code="$(curl -s -o /dev/null -w '%{http_code}' "$BASE/system/setup")"
  if [ "$code" = "302" ]; then
    echo "[halo-test-setup] 初始化完成（${i}s），GET /system/setup 现在返回 302。"
    exit 0
  fi
  sleep 1
done
echo "[halo-test-setup] 60 秒内未完成初始化" >&2
exit 1
