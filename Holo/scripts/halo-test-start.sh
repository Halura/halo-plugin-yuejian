#!/usr/bin/env bash
# 启动 T01 隔离 Halo 2.26.1 测试实例（只监听 127.0.0.1:18090）。
#
# 绝对不做的事：不读生产配置、不写生产工作目录、不碰 halo.service / Cloudflare Tunnel、
# 不使用 Halo 默认数据库口令 admin/123456（本脚本首次运行会随机生成并只写进 .local/）。
#
# 环境隔离（独立审查 t4 / F01 的修复）：
#   Spring Boot 的属性优先级是「命令行参数 > 系统属性 > 环境变量 > 配置文件」。
#   原始版本只把隔离配置作为 --spring.config.additional-location 传进去，
#   父 shell 里的 SPRING_R2DBC_URL / HALO_WORK_DIR / SERVER_ADDRESS 之类变量
#   优先级更高，能把实例指到别的数据库、别的工作目录或不安全的监听地址。
#   现在用两层处理：
#     第 1 层（fail-closed）：启动前检查父环境，发现会覆盖隔离配置的变量就拒绝启动；
#     第 2 层（钉死）：关键设置用 -D 系统属性传（优先级高于环境变量），口令仍只留在 600 的 YAML 里。
#   就绪后还会断言「只监听回环」和「用的确实是本实例工作目录」。
#
# 用法：  scripts/halo-test-start.sh
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
# shellcheck source=./local-env.sh
source "$SCRIPT_DIR/local-env.sh" >/dev/null

INSTANCE_DIR="$PROJECT_ROOT/.local/halo-2.26.1"
WORK_DIR="$INSTANCE_DIR/work"
LOG_DIR="$INSTANCE_DIR/logs"
JAR="$INSTANCE_DIR/downloads/halo-2.26.1.jar"
CONFIG="$INSTANCE_DIR/application-yuejian-test.yaml"
SECRETS="$INSTANCE_DIR/secrets.env"
PID_FILE="$INSTANCE_DIR/halo.pid"
PORT=18090

fail() { echo "[halo-test-start] 失败：$*" >&2; exit 1; }

# ---------------------------------------------------------------------------
# 第 1 层：环境隔离门禁（fail-closed）
# 只打印变量名，不打印变量值——值里可能有生产凭据。
# HALO_TEST_* 是本工程自用的隔离变量（数据库口令、管理员口令），必须放行。
# ---------------------------------------------------------------------------
assert_env_isolated() {
  local offenders="" name upper
  while IFS='=' read -r name _; do
    [ -n "$name" ] || continue
    upper="$(printf '%s' "$name" | tr '[:lower:]' '[:upper:]')"
    case "$upper" in
      HALO_TEST_*) continue ;;
    esac
    case "$upper" in
      SPRING_*|SERVER_*|MANAGEMENT_*|LOGGING_*|HALO_* \
      |JAVA_TOOL_OPTIONS|JDK_JAVA_OPTIONS|_JAVA_OPTIONS|JAVA_OPTS|JAVA_OPTIONS|CLASSPATH)
        offenders="${offenders}${offenders:+, }${name}" ;;
    esac
  done < <(env)

  if [ -n "$offenders" ]; then
    fail "父环境存在会覆盖隔离配置的变量（只列名字，不打印值）：${offenders}
  这些变量（Spring Boot 里环境变量优先级高于配置文件）足以让本实例
  连到别的数据库、写到别的工作目录、或监听非回环地址。本脚本 fail-closed，拒绝启动。
  请先清理，例如：
      env -u SPRING_R2DBC_URL -u HALO_WORK_DIR -u SERVER_ADDRESS scripts/halo-test-start.sh
  或在干净环境里启动：
      env -i HOME=\"\$HOME\" PATH=\"\$PATH\" bash scripts/halo-test-start.sh"
  fi
}

assert_env_isolated

[ -f "$JAR" ] || fail "找不到 Halo JAR：$JAR"
[ -x "${JAVA_HOME:-}/bin/java" ] || fail "JAVA_HOME 未指向可用的 JDK21：${JAVA_HOME:-<unset>}"

mkdir -p "$WORK_DIR/db" "$WORK_DIR/logs" "$WORK_DIR/plugins" "$LOG_DIR"

# 1. 生成本实例专用数据库口令（只在首次生成，保存在被 .gitignore 排除的 .local 下）
if [ ! -f "$SECRETS" ]; then
  umask 077
  {
    echo "HALO_TEST_DB_USER=halo_test"
    echo "HALO_TEST_DB_PASSWORD=$(openssl rand -hex 24)"
  } > "$SECRETS"
  chmod 600 "$SECRETS"
  echo "[halo-test-start] 已生成隔离数据库口令文件：${SECRETS}（内容不打印）"
fi
# shellcheck disable=SC1090
source "$SECRETS"

# 2. 渲染实例配置（口令只出现在这个 600 权限的文件里，不进命令行、不进日志）
sed -e "s|@WORK_DIR@|$WORK_DIR|g" \
    -e "s|@DB_USER@|$HALO_TEST_DB_USER|g" \
    -e "s|@DB_PASSWORD@|$HALO_TEST_DB_PASSWORD|g" \
    "$SCRIPT_DIR/halo-test/application-yuejian-test.yaml.tmpl" > "$CONFIG"
chmod 600 "$CONFIG"

# 3. 端口占用检查，避免误连到别的服务
if lsof -nP -iTCP:"$PORT" -sTCP:LISTEN >/dev/null 2>&1; then
  fail "端口 $PORT 已被占用，请先确认不是生产/其他实例：$(lsof -nP -iTCP:"$PORT" -sTCP:LISTEN | tail -n +2 | head -3)"
fi

# 4. 启动
# 第 2 层：把不涉密的关键设置用系统属性钉死（系统属性优先级高于环境变量与配置文件）。
# 数据库口令仍只存在于 $CONFIG（600），绝不出现在命令行里（否则会出现在 ps 输出中）。
JAVA_ARGS=(
  -Dfile.encoding=UTF-8
  -Dserver.address=127.0.0.1
  -Dserver.port="$PORT"
  -Dhalo.work-dir="$WORK_DIR"
  -Dhalo.external-url="http://127.0.0.1:$PORT"
  -Dspring.config.additional-location="file:$CONFIG"
  -Dspring.r2dbc.url="r2dbc:h2:file:///$WORK_DIR/db/halo-next?MODE=MySQL&DB_CLOSE_ON_EXIT=FALSE"
  -Dlogging.file.name="$WORK_DIR/logs/halo.log"
  # globalinfo：Halo Console 引导所需（只含 externalUrl/locale/siteTitle）；仍不用 "*"。
  -Dmanagement.endpoints.web.exposure.include=health,info,globalinfo
)
if [ "${HALO_TEST_SAFE_MODE:-false}" = "true" ]; then
  JAVA_ARGS+=(-Dyuejian.safe-mode=true)
  echo "[halo-test-start] 已启用安全模式：-Dyuejian.safe-mode=true"
fi

# 日志用追加（>>）而不是覆盖（>），并在每次启动前插入分隔标记：
# 这样「重启后仍无 NoSuchMethodError/ClassNotFound」可以在同一份日志里逐次核对。
echo "[halo-test-start] 启动 Halo：$JAR"
{
  echo ""
  echo "=================================================================="
  echo "[halo-test-start] $(date '+%Y-%m-%dT%H:%M:%S%z') 启动，JAR=$JAR"
  echo "=================================================================="
} >> "$LOG_DIR/console.log"
nohup "$JAVA_HOME/bin/java" "${JAVA_ARGS[@]}" -jar "$JAR" \
  >> "$LOG_DIR/console.log" 2>&1 &
HALO_PID=$!
echo "$HALO_PID" > "$PID_FILE"
echo "[halo-test-start] PID=${HALO_PID}，控制台日志：${LOG_DIR}/console.log"

# 5. 等待就绪（最多 180 秒）
ready=0
for i in $(seq 1 180); do
  if ! kill -0 "$HALO_PID" 2>/dev/null; then
    echo "[halo-test-start] 进程已退出，日志末尾："
    tail -40 "$LOG_DIR/console.log"
    rm -f "$PID_FILE"
    exit 1
  fi
  code="$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$PORT/actuator/health/readiness" || true)"
  if [ "$code" = "200" ]; then
    echo "[halo-test-start] 已就绪（${i}s），http://127.0.0.1:$PORT"
    ready=1
    break
  fi
  sleep 1
done
if [ "$ready" != "1" ]; then
  echo "[halo-test-start] 180 秒内未就绪，日志末尾："
  tail -60 "$LOG_DIR/console.log"
  exit 1
fi

# 6. 就绪后断言：监听地址必须是回环，工作目录必须真的是本实例的
stop_and_fail() {
  echo "[halo-test-start] 立即停止 PID $HALO_PID，避免带着错误配置继续运行" >&2
  kill "$HALO_PID" 2>/dev/null || true
  rm -f "$PID_FILE"
  fail "$1"
}

listens="$(lsof -nP -a -p "$HALO_PID" -iTCP -sTCP:LISTEN 2>/dev/null | tail -n +2 || true)"
if [ -z "$listens" ]; then
  stop_and_fail "就绪但查不到监听套接字，无法确认只监听回环，按失败处理"
fi
non_loopback="$(printf '%s\n' "$listens" | grep -vE '127\.0\.0\.1:|\[::1\]:' || true)"
if [ -n "$non_loopback" ]; then
  echo "$non_loopback" >&2
  stop_and_fail "存在非回环监听地址"
fi
echo "[halo-test-start] 监听检查通过：$(printf '%s\n' "$listens" | awk '{print $9}' | sort -u | tr '\n' ' ')"

if [ ! -f "$WORK_DIR/db/halo-next.mv.db" ]; then
  stop_and_fail "本实例工作目录下没有数据库文件（$WORK_DIR/db/halo-next.mv.db），说明配置被外部覆盖"
fi
echo "[halo-test-start] 工作目录检查通过：$WORK_DIR/db/halo-next.mv.db"

exit 0
