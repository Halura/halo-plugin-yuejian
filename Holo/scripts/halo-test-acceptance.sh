#!/usr/bin/env bash
# T01 隔离实例验收（逐项断言真实响应与异步状态）。
#
# 覆盖：用修复后的 halo-test-start.sh 启动 → 登录 → 重启后自动启动 →
#       首页/Console/reading/ui 资源 → 禁用 → 启用 → 卸载 → 重装 → 启用 → 重启 →
#       日志类加载与 ERROR 检查。每一步都断言实际 HTTP 响应码、响应体积或
#       Kubernetes 风格的异步 status.phase，**不把脚本 exit 0 当业务成功**。
#
# 前置：产品 JAR 已构建（build/libs/plugin-yuejian-1.0.0-alpha.1.jar）、
#       实例已初始化（scripts/halo-test-setup.sh 跑过一次）、18090 空闲。
# 用法：scripts/halo-test-acceptance.sh
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
cd "$ROOT"

BASE="http://127.0.0.1:18090"
INSTANCE_DIR="$ROOT/.local/halo-2.26.1"
COOK="$INSTANCE_DIR/session.cookies"
CONSOLE_LOG="$INSTANCE_DIR/logs/console.log"
PLUG_DIR="$INSTANCE_DIR/work/plugins"
PRODUCT_JAR="$ROOT/build/libs/plugin-yuejian-1.0.0-alpha.1.jar"
PLUGIN="plugin-yuejian"
PASS=0; FAIL=0
ok(){ PASS=$((PASS+1)); echo "  [PASS] $1"; }
bad(){ FAIL=$((FAIL+1)); echo "  [FAIL] $1"; }
eq(){ if [ "$2" = "$3" ]; then ok "$1 = $2"; else bad "$1：期望 $3，实际 $2"; fi }
neq(){ if [ "$2" != "$3" ]; then ok "$1 = $2（≠ $3）"; else bad "$1：不应等于 $3"; fi }

code(){ curl -s -o /dev/null -w '%{http_code}' -b "$COOK" --max-time 10 "$BASE$1"; }
size(){ curl -s -o /dev/null -w '%{size_download}' -b "$COOK" --max-time 10 "$BASE$1"; }

phase(){
  # 返回 "<spec.enabled>|<status.phase>"；对象不存在时返回 "None|None"
  curl -s -b "$COOK" --max-time 10 "$BASE/apis/plugin.halo.run/v1alpha1/plugins/$PLUGIN" | python3 -c 'import json,sys
try:
    d=json.load(sys.stdin)
except Exception:
    print("PARSE_ERROR"); sys.exit(0)
if not isinstance(d, dict):
    d={}
spec=d.get("spec"); st=d.get("status")
spec=spec if isinstance(spec, dict) else {}
st=st if isinstance(st, dict) else {}
print("%s|%s" % (str(spec.get("enabled")), str(st.get("phase"))))'
}

wait_for(){ # wait_for <enabled|phase 期望值> <超时秒> <说明>
  local want="$1" limit="$2" label="$3" i got
  for i in $(seq 1 "$limit"); do
    got="$(phase)"
    if [ "$got" = "$want" ]; then ok "${label}：${i}s 后达到 ${got}"; return 0; fi
    sleep 1
  done
  bad "${label}：${limit}s 内未达到 ${want}（最后为 ${got}）"; return 1
}

wait_for_any(){ # wait_for_any <超时秒> <说明> <候选值...>
  local limit="$1" label="$2"
  shift 2
  local wants="$*" i got
  for i in $(seq 1 "$limit"); do
    got="$(phase)"
    case " $wants " in *" $got "*) ok "${label}：${i}s 后达到 ${got}"; return 0;; esac
    sleep 1
  done
  bad "${label}：${limit}s 内未达到「${wants}」中任一（最后为 ${got}）"; return 1
}

echo "=== 0. 前置：停掉一切实例，确认端口空闲 ==="
bash scripts/halo-test-stop.sh >/dev/null 2>&1 || true
sleep 2
if lsof -nP -iTCP:18090 -sTCP:LISTEN >/dev/null 2>&1; then bad "18090 仍被占用"; else ok "18090 空闲"; fi
[ -f "$PRODUCT_JAR" ] && ok "产品 JAR 存在：$(basename "$PRODUCT_JAR") $(stat -f %z "$PRODUCT_JAR") B" || bad "缺产品 JAR：$PRODUCT_JAR"

echo
echo "=== 1. 用修复后的脚本启动隔离实例 ==="
bash scripts/halo-test-start.sh 2>&1 | sed 's/^/    /'
rc=${PIPESTATUS[0]}
eq "halo-test-start.sh 退出码" "$rc" "0"
HALO_PID="$(cat "$INSTANCE_DIR/halo.pid" 2>/dev/null || echo none)"
if [ "$HALO_PID" != "none" ] && kill -0 "$HALO_PID" 2>/dev/null; then
  ok "PID 文件有效且进程存活（PID=${HALO_PID}）"
else
  bad "PID 文件无效或进程不存在"
fi
eq "readiness" "$(curl -s -o /dev/null -w '%{http_code}' "$BASE/actuator/health/readiness")" "200"
LISTEN="$(lsof -nP -a -p "$HALO_PID" -iTCP -sTCP:LISTEN 2>/dev/null | tail -n +2 | awk '{print $9}' | sort -u | tr '\n' ' ')"
echo "    监听：$LISTEN"
printf '%s' "$LISTEN" | grep -q '127.0.0.1:18090' && ok "监听 127.0.0.1:18090" || bad "未监听 127.0.0.1:18090"
if printf '%s' "$LISTEN" | grep -vE '127\.0\.0\.1:|\[::1\]:' | grep -q .; then bad "存在非回环监听"; else ok "无非回环监听"; fi
[ -f "$INSTANCE_DIR/work/db/halo-next.mv.db" ] && ok "独立 H2 库文件存在（work/db/halo-next.mv.db）" || bad "缺独立 H2 库文件"

echo
echo "=== 2. 登录并确认会话有效 ==="
bash scripts/halo-test-api.sh login 2>&1 | tail -2 | sed 's/^/    /'
rc=${PIPESTATUS[0]}
eq "login 退出码" "$rc" "0"
[ -s "$COOK" ] && ok "会话 cookie jar 非空" || bad "会话 cookie jar 缺失"
eq "Console API（带会话）" "$(code /apis/api.console.halo.run/v1alpha1/plugins)" "200"
neq "Console API（不带会话）" "$(curl -s -o /dev/null -w '%{http_code}' "$BASE/apis/api.console.halo.run/v1alpha1/plugins")" "200"

echo
echo "=== 3. 重启后插件应已自动 STARTED（异步状态轮询）==="
wait_for "True|STARTED" 60 "重启后自动启动"
bash scripts/halo-test-api.sh plugin-state "$PLUGIN" 2>&1 | sed 's/^/    /'

echo
echo "=== 4. 资源与入口逐项断言（带会话）==="
c_root="$(code /)"; s_root="$(size /)"
eq "GET / 状态" "$c_root" "200"
if [ "$s_root" -gt 15000 ]; then ok "GET / 体积 ${s_root} B（>15000，theme-earth 正常渲染）"; else bad "GET / 体积仅 ${s_root} B"; fi
c_js="$(code /plugins/plugin-yuejian/assets/reading/yuejian-reading.js)"
s_js="$(size /plugins/plugin-yuejian/assets/reading/yuejian-reading.js)"
eq "reading JS 状态（ReverseProxy）" "$c_js" "200"
if [ "$s_js" -gt 50000 ]; then ok "reading JS 体积 ${s_js} B（>50000）"; else bad "reading JS 体积仅 ${s_js} B"; fi
c_css="$(code /plugins/plugin-yuejian/assets/reading/yuejian-reading.css)"
s_css="$(size /plugins/plugin-yuejian/assets/reading/yuejian-reading.css)"
eq "reading CSS 状态（ReverseProxy）" "$c_css" "200"
if [ "$s_css" -gt 100 ]; then ok "reading CSS 体积 ${s_css} B"; else bad "reading CSS 体积仅 ${s_css} B"; fi
eq "ui-plugin.json" "$(code /plugins/plugin-yuejian/assets/ui/ui-plugin.json)" "200"
eq "Console 页面（带会话）" "$(code /console)" "200"
neq "Console 页面（不带会话，应跳登录）" "$(curl -s -o /dev/null -w '%{http_code}' "$BASE/console")" "200"
eq "负向对照：不存在的 reading 资源" "$(code /plugins/plugin-yuejian/assets/reading/does-not-exist.js)" "404"

echo
echo "=== 5. 禁用（异步状态轮询）==="
bash scripts/halo-test-api.sh plugin-disable "$PLUGIN" 2>&1 | sed 's/^/    /'
wait_for "False|DISABLED" 60 "禁用后到达 DISABLED"
# 实测记录（Halo 行为，非本插件缺陷）：路由是按插件对象注册的，与插件运行状态无关，
# 因此禁用后 reading 资源仍可访问；只有卸载（对象消失）才 404。下面的断言把该行为钉住。
c_js_dis="$(code /plugins/plugin-yuejian/assets/reading/yuejian-reading.js)"
s_js_dis="$(size /plugins/plugin-yuejian/assets/reading/yuejian-reading.js)"
echo "    禁用状态下 reading JS：HTTP ${c_js_dis}，${s_js_dis} B"
eq "禁用后 reading JS 仍按插件对象路由（Halo 行为，卸载后才 404）" "$c_js_dis" "200"

echo
echo "=== 6. 重新启用（异步状态轮询）==="
bash scripts/halo-test-api.sh plugin-enable "$PLUGIN" 2>&1 | sed 's/^/    /'
wait_for "True|STARTED" 60 "启用后到达 STARTED"
eq "重新启用后 reading JS 恢复 200" "$(code /plugins/plugin-yuejian/assets/reading/yuejian-reading.js)" "200"

echo
echo "=== 7. 卸载（异步：插件对象与 JAR 都必须消失）==="
bash scripts/halo-test-api.sh plugin-uninstall "$PLUGIN" 2>&1 | sed 's/^/    /'
gone=0
for i in $(seq 1 60); do
  st="$(phase)"
  if [ "$st" = "None|None" ] && ! ls "$PLUG_DIR" 2>/dev/null | grep -q '^plugin-yuejian-'; then
    gone=1; echo "    ${i}s 后卸载完成"; break
  fi
  sleep 1
done
[ "$gone" = "1" ] && ok "插件对象与 JAR 均已移除" || bad "卸载后仍有插件对象或 JAR 残留"
neq "卸载后 reading JS 不再 200" "$(code /plugins/plugin-yuejian/assets/reading/yuejian-reading.js)" "200"

echo
echo "=== 8. 重新安装产品 JAR（默认未启用）==="
bash scripts/halo-test-api.sh plugin-install "$PRODUCT_JAR" 2>&1 | sed 's/^/    /'
wait_for_any 30 "安装后为未启用状态" "False|DISABLED" "False|STOPPED"
ls "$PLUG_DIR" 2>/dev/null | grep '^plugin-yuejian-' | sed 's/^/    落盘：/'

echo
echo "=== 9. 启用 + 重启后仍自动启动 ==="
bash scripts/halo-test-api.sh plugin-enable "$PLUGIN" 2>&1 | sed 's/^/    /'
wait_for "True|STARTED" 60 "安装后启用到达 STARTED"
bash scripts/halo-test-stop.sh >/dev/null 2>&1 || true
sleep 2
bash scripts/halo-test-start.sh >/dev/null 2>&1
rc=$?
eq "重启（halo-test-start.sh）退出码" "$rc" "0"
bash scripts/halo-test-api.sh login >/dev/null 2>&1 || true
wait_for "True|STARTED" 60 "重启后再次自动 STARTED"
eq "重启后 reading JS" "$(code /plugins/plugin-yuejian/assets/reading/yuejian-reading.js)" "200"

echo
echo "=== 10. 本轮日志（最近一次启动标记之后）==="
START_LINE="$(grep -n '^====' "$CONSOLE_LOG" | tail -1 | cut -d: -f1)"
tail -n "+${START_LINE}" "$CONSOLE_LOG" > /tmp/halo-acceptance-lastrun.log
echo "    标记行号=${START_LINE}，本行日志行数=$(wc -l < /tmp/halo-acceptance-lastrun.log)"
n_class="$(grep -cE 'NoSuchMethodError|NoClassDefFoundError|ClassNotFoundException' /tmp/halo-acceptance-lastrun.log || true)"
eq "类加载错误计数" "$n_class" "0"
n_err="$(grep -cE '\bERROR\b' /tmp/halo-acceptance-lastrun.log || true)"
eq "ERROR 行计数" "$n_err" "0"
grep -q 'Plugin plugin-yuejian started with state STARTED\.' /tmp/halo-acceptance-lastrun.log \
  && ok "日志含『Plugin plugin-yuejian started with state STARTED.』" \
  || bad "日志缺少 STARTED 成功行"

echo
echo "=== 结果：通过 ${PASS}，失败 ${FAIL} ==="
[ "$FAIL" -eq 0 ] || exit 1
exit 0
