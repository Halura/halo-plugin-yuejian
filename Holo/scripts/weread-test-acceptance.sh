#!/usr/bin/env bash
# T03 验收：微信读书协议适配（本地可执行部分）。
#
# 与 halo-test-acceptance.sh（T01 的 37 项）、halo-test-t02-acceptance.sh（T02 的 66/65 项）并列：
# 本脚本证明"11 个接口的类型化映射、单位口径、分页终止、错误与升级处理按计划 §4.4/§7 生效"。
#
# 与 T01/T02 不同，T03 的验收**不需要运行中的 Halo 实例**：全部证据来自
# 假上游服务器（com.sun.net.httpserver）+ 单元测试 + 静态一致性检查。
# 真实账号只读核对（计划 §7.3）在没有 API Key 时明确记为 BLOCKED，不算通过也不算失败。
#
# 用法：
#   bash scripts/weread-test-acceptance.sh            # 跑全部本地验收并写日志
#   bash scripts/weread-test-acceptance.sh --skip-test # 只跑静态检查（复用上次测试结果）
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
INSTANCE_DIR="${PROJECT_ROOT}/.local/halo-2.26.1"
AUDIT_DIR="${PROJECT_ROOT}/.local/audit/t03"
STAMP="$(date +%Y%m%d-%H%M%S)"
LOG="${AUDIT_DIR}/acceptance-${STAMP}.log"
GRADLE_LOG="${AUDIT_DIR}/gradle-test-${STAMP}.log"
FIXTURES="${PROJECT_ROOT}/src/test/resources/weread"
SKIP_TEST=0
[ "${1:-}" = "--skip-test" ] && SKIP_TEST=1

mkdir -p "${AUDIT_DIR}"

PASS=0
FAIL=0
BLOCKED=0
pass() { PASS=$((PASS + 1)); printf 'PASS     %s\n' "$1"; }
fail() { FAIL=$((FAIL + 1)); printf 'FAIL     %s\n' "$1"; }
blocked() { BLOCKED=$((BLOCKED + 1)); printf 'BLOCKED  %s\n' "$1"; }
info() { printf '         %s\n' "$1"; }

# 本沙箱不允许进程替换（/dev/fd），因此用"子进程全部输出重定向到日志、结束后整份打印"的方式留痕。
if [ -z "${ACCEPTANCE_CHILD:-}" ]; then
  ACCEPTANCE_CHILD=1 ACCEPTANCE_LOG="${LOG}" bash "$0" "$@" >"${LOG}" 2>&1
  rc=$?
  cat "${LOG}"
  echo "（完整日志：${LOG}）"
  exit ${rc}
fi
LOG="${ACCEPTANCE_LOG:-${LOG}}"

echo "== T03 验收（本地模拟层）$(date '+%F %T %Z') =="
echo "工程：${PROJECT_ROOT}"
echo

# ------------------------------------------------- 1. 单元/契约测试
if [ "${SKIP_TEST}" = "0" ]; then
  echo "-- 运行 ./gradlew --no-daemon --offline test（完整单测套件）"
  # 注意：local-env.sh 里有 set -euo pipefail，必须放在子 shell 里 source，
  # 否则它的 set -e 会泄漏进本脚本，让第一处"无害的非零退出"（例如 grep|head 的 SIGPIPE）静默中断整轮验收。
  (cd "${PROJECT_ROOT}" \
    && { [ -f "${SCRIPT_DIR}/local-env.sh" ] && source "${SCRIPT_DIR}/local-env.sh" >/dev/null 2>&1 || true; } \
    && ./gradlew --no-daemon --offline test) >"${GRADLE_LOG}" 2>&1
  GRADLE_EXIT=$?
  info "gradle 退出码：${GRADLE_EXIT}（完整输出：${GRADLE_LOG}）"
  if [ "${GRADLE_EXIT}" = "0" ]; then
    pass "完整单测套件退出码 0"
  else
    fail "完整单测套件退出码 ${GRADLE_EXIT}" "见 ${GRADLE_LOG}"
  fi
else
  info "-- 跳过测试执行（--skip-test），复用 build/test-results 中的上次结果"
fi

# 逐条验收标准 → 指定的测试方法（用 XML 结果核对，而不是"跑了全绿"这种笼统说法）
CRITERIA=$(cat <<'EOF'
A1|progress=1 显示 1%|WereadDtoMappingTest.bookProgress
A2|时长 3600 秒为 1 小时|UnitsTest.durationInSeconds
A3|scope=17 书籍不被丢弃|WereadDtoMappingTest.searchResults
A4|bookid 参数大小写正确（小写 bookid，且没有 bookId）|WereadApiTest.myReviews
A4|bookid 参数大小写正确（翻页仍用小写 bookid + synckey）|WereadApiTest.myReviewsNextPage
A5|重复游标终止|CursorPagerTest.duplicateCursorTerminates
A5|回包游标等于当前游标也终止|CursorPagerTest.sameAsCurrentTerminates
A6|升级响应停止后续请求（对象形态）|WereadGatewayClientTest.upgradeInfoStopsFurtherRequests
A6|升级响应停止后续请求（字符串形态）|WereadGatewayClientTest.upgradeInfoAsStringAlsoLatches
A6|升级后经 WereadApi 也不再出站|WereadApiTest.upgradeLatch
A7|假服务器断言 method/header/body，认证为固定假串|WereadGatewayClientTest.sendsFlatParamsWithAuthHeader
A7|保留字段不可被调用方覆盖|WereadGatewayClientTest.reservedFieldsCannotBeOverridden
A8|模拟 401 不重试|WereadGatewayClientTest.unauthorizedIsNotRetried
A8|模拟 429 + Retry-After|WereadGatewayClientTest.rateLimitHonoursRetryAfter
A8|模拟 500 重试后失败|WereadGatewayClientTest.serverErrorIsRetriedThenFails
A8|模拟超时重试后失败|WereadGatewayClientTest.timeoutIsRetriedThenFails
A8|模拟非 JSON|WereadGatewayClientTest.nonJsonIsNotRetried
A8|安全连接器拒绝回环（生产客户端不会指向本机）|WereadGatewayClientTest.secureClientRefusesLoopback
A9|/book/similar 显式 count+maxIdx，首页不带 sessionId|WereadApiTest.similar
A9|/book/similar 翻页带 sessionId 与最后一条 idx|WereadApiTest.similarNextPage
A10|未配置 Secret 时 0 出站|WereadGatewayClientTest.missingKeyMeansNotConfigured
A10|未配置时 WereadApi 也不出站|WereadApiTest.notConfiguredDoesNotCallOut
A11|数字游标按数字发送（lastSort/synckey/maxIdx）|WereadApiTest.notebooksNextPage
A12|本地非法入参不出站|WereadApiTest.blankBookIdFailsLocally
A12|非法 mode 不出站|WereadApiTest.readDataRejectsUnknownMode
A13|DTO 映射与单位口径（夹具逐端点）|WereadDtoMappingTest
EOF
)

RESULTS="$(PROJECT_ROOT="${PROJECT_ROOT}" CRITERIA="${CRITERIA}" python3 - <<'PY'
# 注意：Gradle 的 XML 里 <testcase name> 写的是 JUnit 的 DisplayName（我们的测试都有中文 @DisplayName），
# 不是方法名。所以先从测试源码建立 "类.方法 -> DisplayName" 映射，再用 DisplayName 去 XML 里核对；
# 映射或核对不到一律报 MISSING（=失败），绝不静默放过。
import glob, os, re, xml.etree.ElementTree as ET
root = os.environ['PROJECT_ROOT']

disp = {}
for path in glob.glob(os.path.join(root, 'src/test/java/**/*.java'), recursive=True):
    src = open(path, encoding='utf-8').read()
    m = re.search(r'class\s+(\w+)', src)
    if not m:
        continue
    cls = m.group(1)
    pattern = r'@DisplayName\(\s*"((?:[^"\\]|\\.)*)"\s*\)\s*(?:@\w+(?:\([^)]*\))?\s*)*void\s+(\w+)\s*\('
    for mm in re.finditer(pattern, src):
        disp[(cls, mm.group(2))] = mm.group(1).replace('\\"', '"')

runs = {}
for path in glob.glob(os.path.join(root, 'build/test-results/test/*.xml')):
    tree = ET.parse(path).getroot()
    for case in tree.findall('testcase'):
        cls = (case.get('classname') or '').rsplit('.', 1)[-1]
        ok = not (case.findall('failure') or case.findall('error') or case.findall('skipped'))
        runs[(cls, case.get('name'))] = ok

for line in os.environ['CRITERIA'].strip().splitlines():
    if not line.strip():
        continue
    parts = line.split('|')
    if len(parts) != 3:
        continue
    cid, desc, target = parts
    ok = None
    if '.' not in target:
        hits = [v for k, v in runs.items() if k[0] == target]
        ok = all(hits) if hits else None
    else:
        cls, meth = target.split('.', 1)
        dn = disp.get((cls, meth))
        hits = [v for k, v in runs.items() if k == (cls, dn)] if dn is not None else []
        if not hits and dn is None:
            hits = [v for k, v in runs.items() if k[0] == cls and k[1].startswith(meth)]
        if hits:
            ok = all(hits)
    if ok is None:
        print(f"MISSING|{cid}|{desc}|{target}")
    elif ok:
        print(f"OK|{cid}|{desc}|{target}")
    else:
        print(f"FAILED|{cid}|{desc}|{target}")
PY
)"

while IFS='|' read -r state cid desc target; do
  case "${state}" in
    OK) pass "${cid} ${desc}（${target}）" ;;
    FAILED) fail "${cid} ${desc}（${target} 失败）" "见 ${GRADLE_LOG}" ;;
    MISSING) fail "${cid} ${desc}（找不到测试结果 ${target}）" "见 ${GRADLE_LOG}" ;;
  esac
done <<<"${RESULTS}"

# 逐条核对静默空转 = 没核对，必须显式失败，避免"看起来跑了其实没查"
if [ -z "${RESULTS}" ]; then
  fail "逐条验收标准核对未产出任何结果" "见 ${GRADLE_LOG}"
fi
echo

# ------------------------------------------------- 2. 静态一致性检查
echo "-- 静态检查"

# 2.1 夹具脱敏：不允许出现长随机串（Key/口令形态）
LEAK="$(grep -rEoh '[A-Za-z0-9_+/=-]{32,}' "${FIXTURES}" 2>/dev/null | sort -u | sed -n '1,5p')"
if [ -z "${LEAK}" ]; then
  pass "夹具无 32+ 字符的长随机串（Key/口令形态）"
else
  fail "夹具里出现疑似密钥/口令形态的长串" "${LEAK}"
fi
if grep -rq 'Bearer ' "${FIXTURES}" 2>/dev/null; then
  fail "夹具里出现 Authorization 值"
else
  pass "夹具不含 Authorization/Bearer 值"
fi
FIXTURE_COUNT="$(ls -1 "${FIXTURES}"/*.json 2>/dev/null | wc -l | tr -d ' ')"
if [ "${FIXTURE_COUNT}" = "11" ]; then
  pass "11 个端点各一份脱敏夹具（实测 ${FIXTURE_COUNT} 份）"
else
  fail "夹具数量不是 11" "实测 ${FIXTURE_COUNT} 份"
fi

# 2.2 错误码：Java 枚举 与 docs/openapi.yaml 必须一致
CODES="$(PROJECT_ROOT="${PROJECT_ROOT}" python3 - <<'PY'
import os, re
root = os.environ['PROJECT_ROOT']
enum = open(os.path.join(root, 'src/main/java/xyz/tuchuan/yuejian/support/ApiErrorCode.java'),
            encoding='utf-8').read()
java = set(re.findall(r'^\s{4}([A-Z][A-Z_]+)\((\d+),', enum, re.M))
java_names = {n for n, _ in java}
try:
    import yaml
except ImportError:
    yaml = None
if yaml is not None:
    doc = yaml.safe_load(open(os.path.join(root, 'docs/openapi.yaml'), encoding='utf-8'))
    yaml_names = set(doc['components']['schemas']['Error']['properties']['code']['enum'])
else:
    text = open(os.path.join(root, 'docs/openapi.yaml'), encoding='utf-8').read()
    block = text.split('code:', 1)[1].split('enum:', 1)[1].split('message:', 1)[0]
    yaml_names = set(re.findall(r'^\s+-\s+([A-Z][A-Z_]+)$', block, re.M))
print(f"java={len(java_names)} yaml={len(yaml_names)}")
print("only_java=" + ",".join(sorted(java_names - yaml_names)))
print("only_yaml=" + ",".join(sorted(yaml_names - java_names)))
print("upstream_error_present=" + str('UPSTREAM_ERROR' in java_names or 'UPSTREAM_ERROR' in yaml_names))
PY
)"
COUNTS="$(echo "${CODES}" | grep '^java=')"
ONLY_JAVA="$(echo "${CODES}" | grep '^only_java=' | cut -d= -f2)"
ONLY_YAML="$(echo "${CODES}" | grep '^only_yaml=' | cut -d= -f2)"
LEGACY="$(echo "${CODES}" | grep '^upstream_error_present=' | cut -d= -f2)"
info "${COUNTS}"
if [ -z "${ONLY_JAVA}" ] && [ -z "${ONLY_YAML}" ]; then
  pass "错误码枚举 Java 与 openapi.yaml 完全一致（含 UPSTREAM_BAD_RESPONSE/UPSTREAM_FAILED）"
else
  fail "错误码枚举两侧不一致" "only_java=${ONLY_JAVA:-无} only_yaml=${ONLY_YAML:-无}"
fi
if [ "${LEGACY}" = "False" ]; then
  pass "T02 自造的 UPSTREAM_ERROR 已从代码与文档中移除"
else
  fail "UPSTREAM_ERROR 仍存在" "应已被 UPSTREAM_BAD_RESPONSE/UPSTREAM_FAILED 取代"
fi

# 2.3 契约文档：11 个 api_name 全覆盖
CONTRACT="${PROJECT_ROOT}/docs/weread-contract.md"
MISSING=""
for api in /shelf/sync /book/info /book/chapterinfo /book/getprogress /user/notebooks \
           /book/bookmarklist /review/list/mine /readdata/detail /store/search /book/recommend /book/similar; do
  grep -q -- "${api}" "${CONTRACT}" || MISSING="${MISSING} ${api}"
done
if [ -z "${MISSING}" ]; then
  pass "docs/weread-contract.md 覆盖 11 个 api_name"
else
  fail "契约文档缺少 api_name" "${MISSING}"
fi
for section in "错误映射" "UNKNOWN" "UPSERT_ONLY" "能力矩阵"; do
  grep -q -- "${section}" "${CONTRACT}" || fail "契约文档缺少小节" "${section}"
done
[ -f "${CONTRACT}" ] && pass "契约文档存在（$(wc -l <"${CONTRACT}" | tr -d ' ') 行）"

# 2.4 依赖锁定：基线哈希比对（本工程目录还没进 Git 存档，git diff 对未跟踪文件恒为真，不能用）
DEPS_BASELINE_BUILD="09b1454602a1e24372d97dbf54f91113a5ce78a295c27b869c5c9394b46c3b51"
DEPS_BASELINE_LOCK="701b128a9dc1e1221c5cb5ada06751f590f76cd21793e4808e0788d55cc07421"
ACTUAL_BUILD="$(shasum -a 256 "${PROJECT_ROOT}/build.gradle" | cut -d' ' -f1)"
ACTUAL_LOCK="$(shasum -a 256 "${PROJECT_ROOT}/gradle.lockfile" | cut -d' ' -f1)"
if [ "${ACTUAL_BUILD}" = "${DEPS_BASELINE_BUILD}" ] && [ "${ACTUAL_LOCK}" = "${DEPS_BASELINE_LOCK}" ]; then
  pass "build.gradle 与 gradle.lockfile 与 T03 基线哈希一致（未新增/变更依赖）"
else
  fail "构建依赖文件与 T03 基线不一致" "build.gradle=${ACTUAL_BUILD:0:12} 基线=${DEPS_BASELINE_BUILD:0:12}；lockfile=${ACTUAL_LOCK:0:12} 基线=${DEPS_BASELINE_LOCK:0:12}。若确实要改依赖，请用 --write-locks 更新并在 progress.md 说明，再同步本脚本基线"
fi

# 2.5 网关常量与快照一致
GW="${PROJECT_ROOT}/src/main/java/xyz/tuchuan/yuejian/weread/WereadGateway.java"
grep -q 'https://i.weread.qq.com/api/agent/gateway' "${GW}" && pass "网关 URL 与资料一致" || fail "网关 URL 不符" "${GW}"
grep -q 'SKILL_VERSION = "1.0.5"' "${GW}" && pass "skill_version=1.0.5 与快照顶部 version 一致" || fail "skill_version 与快照不符" "${GW}"
echo

# ------------------------------------------------- 3. 真实账号核对（阻塞项）
echo "-- 真实账号只读核对（计划 §7.3）"
HAVE_KEY=0
[ -n "${WEREAD_API_KEY:-}" ] && HAVE_KEY=1
if [ -f "${INSTANCE_DIR}/secrets.env" ] && grep -q 'WEREAD_API_KEY=' "${INSTANCE_DIR}/secrets.env"; then
  HAVE_KEY=1
fi
if [ "${HAVE_KEY}" = "0" ]; then
  blocked "真实账号只读调用（连通性/多页响应/空记录书籍/已知进度核对）：无 API Key，未执行"
else
  fail "检测到 API Key，但 T03 未执行真实只读核对" "不得把未执行记为通过；请人工授权后按 docs/weread-contract.md §8 逐项核对"
fi
blocked "发布链路：T03 不产出可发布内容，按计划保持阻塞"

echo
echo "== T03 验收结束：通过 ${PASS}、失败 ${FAIL}、阻塞 ${BLOCKED} =="
echo "日志：${LOG}"
[ "${FAIL}" = "0" ]
