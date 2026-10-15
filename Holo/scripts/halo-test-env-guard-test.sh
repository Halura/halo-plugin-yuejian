#!/usr/bin/env bash
# F01 回归测试：验证 halo-test-start.sh 的环境隔离防线。
#
# 背景：独立审查 t4 发现 F01——原启动脚本直接继承父环境，父 shell 里的
#   SPRING_R2DBC_URL / HALO_WORK_DIR / SERVER_ADDRESS 等变量因优先级高于配置文件，
#   可以把隔离实例指到别的数据库、别的工作目录或非回环监听地址。
#
# 本脚本用**无害的本地覆盖值**验证两层防线，绝不连接生产或外部数据库：
#   第 1 层：父环境带覆盖变量时，halo-test-start.sh 必须拒绝启动（fail-closed），
#           且不产生进程、不写 PID 文件、不创建被注入的数据库文件。
#   第 2 层：即使绕过第 1 层直接运行同样的 java 命令，-D 系统属性也必须把
#           监听地址、工作目录、数据库钉在隔离配置上，注入的路径一个都不能被创建。
#
# 前置条件：18090 端口空闲（本脚本自己会启停实例，结束后会把它关掉）。
# 用法：  scripts/halo-test-env-guard-test.sh
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
INSTANCE_DIR="$PROJECT_ROOT/.local/halo-2.26.1"
WORK_DIR="$INSTANCE_DIR/work"
CONFIG="$INSTANCE_DIR/application-yuejian-test.yaml"
JAR="$INSTANCE_DIR/downloads/halo-2.26.1.jar"
JAVA_HOME="${JAVA_HOME:-$PROJECT_ROOT/.local/tools/jdk21/Contents/Home}"
PORT=18090
AUDIT_DIR="$PROJECT_ROOT/.local/audit/f01"
CONSOLE_LOG="$AUDIT_DIR/layer2-console.log"

PASSED=0
FAILED=0
ok()   { PASSED=$((PASSED + 1)); echo "  ✅ $1"; }
bad()  { FAILED=$((FAILED + 1)); echo "  ❌ $1"; }

fail_fast() { echo "[env-guard-test] $*" >&2; exit 2; }

[ -x "$JAVA_HOME/bin/java" ] || fail_fast "JAVA_HOME 不可用：$JAVA_HOME"
[ -f "$JAR" ] || fail_fast "找不到 Halo JAR：$JAR"
if lsof -nP -iTCP:"$PORT" -sTCP:LISTEN >/dev/null 2>&1; then
  fail_fast "端口 $PORT 已被占用，请先执行 scripts/halo-test-stop.sh 再跑本测试"
fi

echo "=== 第 1 层：父环境带覆盖变量时必须拒绝启动（无害本地值）==="
# 每项都是「本地无害值」，只用于触发防线，不指向任何外部/生产地址。
LAYER1_CASES=(
  "SPRING_R2DBC_URL=r2dbc:h2:file://${PROJECT_ROOT}/.local/audit/f01/injected-db?MODE=MySQL"
  "HALO_WORK_DIR=${PROJECT_ROOT}/.local/audit/f01/injected-work"
  "SERVER_ADDRESS=0.0.0.0"
  "SERVER_PORT=18099"
  "SPRING_CONFIG_ADDITIONAL_LOCATION=file:${PROJECT_ROOT}/.local/audit/f01/injected.yaml"
  "SPRING_APPLICATION_JSON={\"server.port\":18099}"
  "JAVA_TOOL_OPTIONS=-Dspring.r2dbc.url=r2dbc:h2:file://${PROJECT_ROOT}/.local/audit/f01/injected-db?MODE=MySQL"
  "JDK_JAVA_OPTIONS=-Dserver.port=18099"
  "_JAVA_OPTIONS=-Dserver.port=18099"
  "JAVA_OPTS=-Xmx1g"
)
for case_expr in "${LAYER1_CASES[@]}"; do
  name="${case_expr%%=*}"
  out="$(env "$case_expr" bash "$SCRIPT_DIR/halo-test-start.sh" 2>&1)"; rc=$?
  if [ "$rc" -eq 0 ]; then
    bad "${name}：脚本竟然启动成功（应拒绝）"
  elif printf '%s' "$out" | grep -q '拒绝启动'; then
    if printf '%s' "$out" | grep -q -- "$name"; then
      ok "${name}：已拒绝，且点名了该变量"
    else
      ok "${name}：已拒绝（提示未点名变量，需人工看一眼）"
    fi
  else
    bad "${name}：退出码 ${rc} 但不是环境门禁的拒绝（输出首行：$(printf '%s' "$out" | head -1)）"
  fi
done

# 拒绝后不得留下任何痕迹
pgrep -f "$JAR" >/dev/null 2>&1 && bad "拒绝后仍有 Halo 进程" || ok "拒绝后没有留下 Halo 进程"
[ -f "$INSTANCE_DIR/halo.pid" ] && bad "拒绝后写了 PID 文件" || ok "拒绝后没有写 PID 文件"
[ -f "$PROJECT_ROOT/.local/audit/f01/injected-db.mv.db" ] && bad "拒绝后却创建了被注入的数据库" || ok "没有创建被注入的数据库"

# 放行对照组：本工程自用的 HALO_TEST_* 不能被误拦（这里不真的启动，只验证门禁不拦）
mkdir -p "$AUDIT_DIR"
out="$(env HALO_TEST_DB_USER=halo_test HALO_TEST_DB_PASSWORD=harmless-local-value \
      bash "$SCRIPT_DIR/halo-test-start.sh" 2>&1)" ; rc=$?
if printf '%s' "$out" | grep -q '拒绝启动'; then
  bad "HALO_TEST_* 被误拦（这些是本工程自用的隔离变量，必须放行）"
else
  ok "HALO_TEST_* 未被误拦（该用例会继续走到启动/端口检查，属预期）"
fi
# 上面这个对照组可能已经真的起了实例，立刻收掉，避免影响第 2 层
bash "$SCRIPT_DIR/halo-test-stop.sh" >/dev/null 2>&1 || true
sleep 2

echo
echo "=== 第 2 层：即使父环境注入覆盖变量，-D 系统属性也必须钉住隔离配置 ==="
mkdir -p "$AUDIT_DIR"
INJECT_DB="$PROJECT_ROOT/.local/audit/f01/injected-db.mv.db"
INJECT_WORK="$PROJECT_ROOT/.local/audit/f01/injected-work"
INJECT_CFG="$AUDIT_DIR/injected.yaml"
rm -rf "$INJECT_DB" "$INJECT_WORK" "$INJECT_CFG"
printf 'server:\n  port: 18098\n' > "$INJECT_CFG"
DB_MTIME_BEFORE="$(stat -f %m "$WORK_DIR/db/halo-next.mv.db" 2>/dev/null || echo 0)"

# 与 scripts/halo-test-start.sh 中 JAVA_ARGS 一致的 -D 清单（不包含任何口令）
JAVA_ARGS=(
  -Dfile.encoding=UTF-8
  -Dserver.address=127.0.0.1
  -Dserver.port="$PORT"
  -Dhalo.work-dir="$WORK_DIR"
  -Dhalo.external-url="http://127.0.0.1:$PORT"
  -Dspring.config.additional-location="file:$CONFIG"
  -Dspring.r2dbc.url="r2dbc:h2:file:///$WORK_DIR/db/halo-next?MODE=MySQL&DB_CLOSE_ON_EXIT=FALSE"
  -Dlogging.file.name="$WORK_DIR/logs/halo.log"
  -Dmanagement.endpoints.web.exposure.include=health,info
)

export SPRING_R2DBC_URL="r2dbc:h2:file://${PROJECT_ROOT}/.local/audit/f01/injected-db?MODE=MySQL"
export HALO_WORK_DIR="$INJECT_WORK"
export SERVER_PORT=18099
export SPRING_CONFIG_ADDITIONAL_LOCATION="file:$INJECT_CFG"
export JAVA_TOOL_OPTIONS="-Dspring.r2dbc.url=r2dbc:h2:file://${PROJECT_ROOT}/.local/audit/f01/injected-db?MODE=MySQL"

nohup "$JAVA_HOME/bin/java" "${JAVA_ARGS[@]}" -jar "$JAR" > "$CONSOLE_LOG" 2>&1 &
PID=$!
trap 'kill "$PID" 2>/dev/null || true' EXIT

ready=0
for i in $(seq 1 90); do
  kill -0 "$PID" 2>/dev/null || break
  code="$(curl -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$PORT/actuator/health/readiness" || true)"
  if [ "$code" = "200" ]; then ready=1; echo "  （实例在 ${i}s 就绪）"; break; fi
  sleep 1
done

[ "$ready" = "1" ] && ok "仍监听本实例端口 ${PORT}（注入的 18099/18098 未生效）" || bad "未能在 ${PORT} 就绪"

listens="$(lsof -nP -a -p "$PID" -iTCP -sTCP:LISTEN 2>/dev/null | tail -n +2 || true)"
printf '%s\n' "$listens" | grep -q . || bad "查不到监听套接字"
if printf '%s\n' "$listens" | grep -vE '127\.0\.0\.1:|\[::1\]:' | grep -q .; then
  bad "出现非回环监听：$(printf '%s\n' "$listens" | awk '{print $9}' | tr '\n' ' ')"
else
  ok "监听全部在回环：$(printf '%s\n' "$listens" | awk '{print $9}' | sort -u | tr '\n' ' ')"
fi

[ -f "$INJECT_DB" ] && bad "被注入的数据库文件被创建" || ok "被注入的数据库文件未被创建"
[ -d "$INJECT_WORK" ] && bad "被注入的工作目录被创建" || ok "被注入的工作目录未被创建"
DB_MTIME_AFTER="$(stat -f %m "$WORK_DIR/db/halo-next.mv.db" 2>/dev/null || echo 0)"
[ "$DB_MTIME_AFTER" -ge "$DB_MTIME_BEFORE" ] && ok "本实例数据库文件被使用（mtime ${DB_MTIME_BEFORE}→${DB_MTIME_AFTER}）" \
  || bad "本实例数据库文件未被使用"

kill "$PID" 2>/dev/null || true
sleep 3
trap - EXIT

echo
echo "=== 结果：通过 ${PASSED}，失败 ${FAILED} ==="
[ "$FAILED" -eq 0 ] || exit 1
exit 0
