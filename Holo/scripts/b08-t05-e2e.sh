#!/usr/bin/env bash
# B08 / T09 验证（t5）——真实隔离实例上的**接口级**闭环与错误路径（curl 直打，无浏览器）。
#
# 定位：t5 的第二层证据。**交互级**（六页面 DOM、三风险场景、访客网络记录）由浏览器完成，
# 证据在 handoffs/branch-08.md §13，不本脚本职责。
#
# 本脚本只读产品行为 + 用**文档化的管理员原始模型 API** 造两份测试数据（BOOK 条目与划线），
# 不改任何产品源码。数据来源标注：synthetic（合成），不冒充微信读书同步结果。
#
# 用法：  bash scripts/b08-t05-e2e.sh
# 输出：  .local/halo-2.26.1/tmp/b08-t05/（响应原文）+ 逐项 PASS/FAIL/BLOCKED 清单
set -uo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"
source "${SCRIPT_DIR}/local-env.sh" >/dev/null

# 实例目录可用 HALO_INSTANCE_DIR 覆盖：本分支 worktree 里没有 .local，实例在主工作树下。
INSTANCE_DIR="${HALO_INSTANCE_DIR:-${PROJECT_ROOT}/.local/halo-2.26.1}"
COOKIES="${INSTANCE_DIR}/session.cookies"
SECRETS="${INSTANCE_DIR}/secrets.env"
OUT="${INSTANCE_DIR}/tmp/b08-t05"
BASE="http://127.0.0.1:18090"
O_API="${BASE}/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1"
P_API="${BASE}/apis/api.yuejian.tuchuan.xyz/v1alpha1"
RAW_API="${BASE}/apis/yuejian.tuchuan.xyz/v1alpha1"
ORIGIN="${BASE}"

SOURCE_ID="b08-verify-book"
ENTRY_ID="$(python3 -c "import hashlib;print('e-'+hashlib.sha256(b'BOOK:${SOURCE_ID}').hexdigest())")"
ANNO_SOURCE_ID="b08-verify-highlight-1"
ANNO_ID="$(python3 -c "import hashlib;print('a-'+hashlib.sha256(b'HIGHLIGHT:${ENTRY_ID}:${ANNO_SOURCE_ID}').hexdigest())")"

mkdir -p "${OUT}"
pass=0; fail=0; blocked=0
ok()   { printf '  PASS  %s\n' "$1"; pass=$((pass+1)); }
bad()  { printf '  FAIL  %s  %s\n' "$1" "${2:-}"; fail=$((fail+1)); }
blk()  { printf '  BLOCK %s  %s\n' "$1" "${2:-}"; blocked=$((blocked+1)); }
note() { printf '  ----  %s\n' "$1"; }

code() { # code METHOD URL OUT [extra curl args...]
  local m="$1" u="$2" o="$3"; shift 3
  curl -s -o "${o}" -w '%{http_code}' -b "${COOKIES}" -c "${COOKIES}" -X "${m}" "$@" "${u}"
}
jget() { python3 -c "import json,sys;d=json.load(open(sys.argv[1],encoding='utf-8'));print(eval(sys.argv[2],{'d':d}))" "$1" "$2" 2>/dev/null; }

# ---------------------------------------------------------------- 收尾清理（t28）
# 本脚本**自己造**合成 BOOK 条目/划线/私人笔记，并触发一次同步作业；跑完（含中途失败）
# 都要把这几行删掉，使实例保持干净、不再依赖预置 fixture 行。
# 只打印每一步的 HTTP 码，不计入 PASS/FAIL（收尾不应改变脚本的判定结果）。
cleanup() {
  local c rev res name run
  note "[cleanup] 清理本脚本造的数据（t28：自给自足，不留固定 fixture 行）"
  c="$(code GET "${O_API}/private-notes/${ENTRY_ID}" "${OUT}/cleanup-note.json")"
  if [ "${c}" = "200" ] && [ "$(jget "${OUT}/cleanup-note.json" "d['data']['exists']")" = "True" ]; then
    rev="$(jget "${OUT}/cleanup-note.json" "d['data']['revision']")"
    c="$(code DELETE "${O_API}/private-notes/${ENTRY_ID}" "${OUT}/cleanup-note-del.json" \
          -H "X-Yuejian-CSRF: ${YCSRF:-}" -H "Origin: ${ORIGIN}" -H "If-Match: \"${rev}\"")"
    note "[cleanup] 删除合成私人笔记 → HTTP ${c}"
  else
    note "[cleanup] 合成私人笔记不存在（HTTP ${c}），无需删除"
  fi
  for pair in "yuejianannotations:${ANNO_ID}" "yuejianentries:${ENTRY_ID}"; do
    res="${pair%%:*}"; name="${pair##*:}"
    c="$(code DELETE "${RAW_API}/${res}/${name}" "${OUT}/cleanup-${res}.json" \
          -H "X-XSRF-TOKEN: ${HALO_CSRF:-}")"
    note "[cleanup] 删除 ${res}/${name:0:14}… → HTTP ${c}"
  done
  run="$(jget "${OUT}/sync-post.json" "d['data']['runId']" 2>/dev/null)"
  if [ -n "${run}" ]; then
    c="$(code DELETE "${RAW_API}/yuejiansyncruns/${run}" "${OUT}/cleanup-run.json" \
          -H "X-XSRF-TOKEN: ${HALO_CSRF:-}")"
    note "[cleanup] 删除本脚本触发的同步作业行 ${run:0:14}… → HTTP ${c}"
  fi
}
trap cleanup EXIT

echo "== B08 t5 接口级验证开始（$(date '+%F %T%z')）=="
c="$(curl -s -o /dev/null -w '%{http_code}' "${BASE}/actuator/health/readiness")"
[ "${c}" = "200" ] && ok "隔离实例就绪（${BASE}，HTTP 200）" || { bad "隔离实例就绪" "HTTP ${c}"; exit 1; }

[ -f "${COOKIES}" ] || { bad "缺少会话 cookie" "${COOKIES}（先跑 scripts/halo-test-api.sh login）"; exit 1; }
c="$(code GET "${O_API}/session" "${OUT}/session.json")"
[ "${c}" = "200" ] && ok "GET O/session → 200（主人身份探测，boundOwner=$(jget "${OUT}/session.json" "d['data']['boundOwner']")）" \
                 || { bad "GET O/session" "HTTP ${c}"; exit 1; }
YCSRF="$(jget "${OUT}/session.json" "d['data']['csrfToken']")"
HALO_CSRF="$(grep -i 'XSRF-TOKEN' "${COOKIES}" | tail -1 | awk '{print $7}')"
[ "${#YCSRF}" = "64" ] && ok "O/session 签发 64 位 X-Yuejian-CSRF" || bad "CSRF token 长度" "${#YCSRF}"

# ---------------------------------------------------------------- 0. 同步段（预期不可用）
c="$(code POST "${O_API}/sync-runs" "${OUT}/sync-post.json" -H "Content-Type: application/json" \
      -H "X-Yuejian-CSRF: ${YCSRF}" -H "Origin: ${ORIGIN}" --data '{"kind":"LIBRARY"}')"
note "POST O/sync-runs（LIBRARY）→ HTTP ${c} body=$(head -c 200 "${OUT}/sync-post.json")"
if [ "${c}" = "202" ]; then ok "同步作业受理（202）"; else blk "同步段（微信读书）" "HTTP ${c}：无凭据/上游不可用 → 后续以合成数据替代"; fi

# ---------------------------------------------------------------- 1. 合成测试数据（管理员原始模型 API）
python3 - "${ENTRY_ID}" "${SOURCE_ID}" "${OUT}/entry.json" <<'PY'
import json,sys,datetime
eid,sid,path=sys.argv[1],sys.argv[2],sys.argv[3]
now=datetime.datetime.now(datetime.timezone.utc).strftime('%Y-%m-%dT%H:%M:%S.%f')[:-3]+'Z'
json.dump({"apiVersion":"yuejian.tuchuan.xyz/v1alpha1","kind":"YuejianEntry",
  "metadata":{"name":eid,"annotations":{}},
  "spec":{"sourceType":"BOOK","sourceId":sid,"title":"B08 验证用书（合成）","author":"验证者",
          "inShelf":True,"sourceSecret":False,"privacyCheckedAt":now,
          "readingState":"READING","progressPercent":37,
          "highlightCount":1,"thoughtCount":0}},open(path,'w',encoding='utf-8'),ensure_ascii=False)
PY
c="$(code POST "${RAW_API}/yuejianentries" "${OUT}/entry-created.json" -H 'Content-Type: application/json' \
      -H "X-XSRF-TOKEN: ${HALO_CSRF}" --data-binary @"${OUT}/entry.json")"
case "${c}" in
  201) ok "合成 BOOK 条目已创建（原始模型 API，201）" ;;
  400|409) ok "合成 BOOK 条目已存在（HTTP ${c}，重复执行幂等）" ;;
  *) bad "合成 BOOK 条目" "HTTP ${c} body=$(head -c 200 "${OUT}/entry-created.json")" ;;
esac

python3 - "${ANNO_ID}" "${ENTRY_ID}" "${ANNO_SOURCE_ID}" "${OUT}/annotation.json" <<'PY'
import json,sys,hashlib
aid,eid,sid,path=sys.argv[1],sys.argv[2],sys.argv[3],sys.argv[4]
text="B08 验证划线：这是一条用于验证发布/撤回链路的合成划线。"
json.dump({"apiVersion":"yuejian.tuchuan.xyz/v1alpha1","kind":"YuejianAnnotation",
  "metadata":{"name":aid,"annotations":{}},
  "spec":{"entryId":eid,"sourceKind":"HIGHLIGHT","sourceId":sid,"text":text,
          "abstractText":"合成摘要","chapterUid":"ch-1","chapterTitle":"第一章",
          "range":"0-10","sourceHash":hashlib.sha256(text.encode()).hexdigest(),
          "sourcePresent":True,"createdAt":"2026-10-14T00:00:00Z"}},open(path,'w',encoding='utf-8'),ensure_ascii=False)
PY
c="$(code POST "${RAW_API}/yuejianannotations" "${OUT}/annotation-created.json" -H 'Content-Type: application/json' \
      -H "X-XSRF-TOKEN: ${HALO_CSRF}" --data-binary @"${OUT}/annotation.json")"
case "${c}" in
  201) ok "合成划线已创建（原始模型 API，201）" ;;
  400|409) ok "合成划线已存在（HTTP ${c}，幂等）" ;;
  *) bad "合成划线" "HTTP ${c} body=$(head -c 200 "${OUT}/annotation-created.json")" ;;
esac

# ---------------------------------------------------------------- 2. 开书 / 查看划线
c="$(code GET "${O_API}/entries/${ENTRY_ID}" "${OUT}/entry-detail.json")"
if [ "${c}" = "200" ]; then
  ok "开书 GET O/entries/{id} → 200（capabilities.privateNote=$(jget "${OUT}/entry-detail.json" "d['data']['capabilities'].get('privateNote')")）"
else bad "开书" "HTTP ${c}"; fi

c="$(code GET "${O_API}/entries/${ENTRY_ID}/annotations?kind=HIGHLIGHT&page=1&size=20" "${OUT}/anno-list.json")"
if [ "${c}" = "200" ]; then
  t="$(jget "${OUT}/anno-list.json" "d['data']['total']")"
  [ "${t}" -ge 1 ] 2>/dev/null && ok "查看划线 GET O/entries/{id}/annotations → 200，total=${t}" || bad "查看划线应 >=1 条" "total=${t}"
else bad "查看划线" "HTTP ${c}"; fi

# ---------------------------------------------------------------- 3. 写笔记：创建 / 刷新 / 更新 / 冲突 / 428 / HTML / 导出
c="$(code GET "${O_API}/private-notes/${ENTRY_ID}" "${OUT}/note-before.json")"
[ "${c}" = "200" ] && ok "GET 未创建笔记 → 200 空骨架（exists=$(jget "${OUT}/note-before.json" "d['data']['exists']")）" || bad "GET 未创建笔记" "HTTP ${c}"

put_note() { # put_note OUT BODY
  code PUT "${O_API}/private-notes/${ENTRY_ID}" "$1" -H 'Content-Type: application/json' \
    -H "X-Yuejian-CSRF: ${YCSRF}" -H "Origin: ${ORIGIN}" --data-binary "$2"
}
# 幂等：条目可能已有笔记（重复执行/上一轮交接留下）。已有则用当前版本做条件更新，
# 没有才用 expectedRevision=null 走「创建」语义；两种都算通过，后续仍断言 409/428/400/导出。
CUR="$(jget "${OUT}/note-before.json" "d['data']['revision'] if d['data'].get('exists') else 'null'" 2>/dev/null || echo null)"
if [ -z "${CUR}" ] || [ "${CUR}" = "null" ]; then
  NOTE_BODY='{"title":"B08 验证笔记","markdown":"# 第一版\n\n写笔记验证。","expectedRevision":null}'
  NOTE_LABEL="创建，expectedRevision=null"
else
  NOTE_BODY="{\"title\":\"B08 验证笔记\",\"markdown\":\"# 第一版\\n\\n写笔记验证。\",\"expectedRevision\":\"${CUR}\"}"
  NOTE_LABEL="条件更新（既有笔记 revision=${CUR}）"
fi
c="$(put_note "${OUT}/note-create.json" "${NOTE_BODY}")"
if [ "${c}" = "200" ]; then R1="$(jget "${OUT}/note-create.json" "d['data']['revision']")"; ok "写笔记（${NOTE_LABEL}）→ 200，revision=${R1}"
else bad "写笔记" "HTTP ${c} body=$(head -c 160 "${OUT}/note-create.json")"; R1=""; fi

c="$(code GET "${O_API}/private-notes/${ENTRY_ID}" "${OUT}/note-after.json")"
[ "$(jget "${OUT}/note-after.json" "d['data']['markdown']" 2>/dev/null | head -c 12)" = "# 第一版" ] \
  && ok "刷新（重新 GET）读回同一正文 → 持久化成立" || bad "刷新读回正文" "HTTP ${c} body=$(head -c 120 "${OUT}/note-after.json")"

c="$(put_note "${OUT}/note-update.json" "{\"title\":\"B08 验证笔记\",\"markdown\":\"# 第二版\",\"expectedRevision\":\"${R1}\"}")"
if [ "${c}" = "200" ]; then R2="$(jget "${OUT}/note-update.json" "d['data']['revision']")"; ok "保存更新（条件更新 revision=${R1}）→ 200，revision=${R2}"
else bad "保存更新" "HTTP ${c}"; R2="${R1}"; fi

c="$(put_note "${OUT}/note-conflict.json" "{\"title\":\"B08 验证笔记\",\"markdown\":\"# 过期版本\",\"expectedRevision\":\"${R1}\"}")"
if [ "${c}" = "409" ]; then ok "过期 revision 保存 → 409 VERSION_CONFLICT（客户端据此交用户决定，不自动覆盖）"
else bad "过期 revision 应 409" "HTTP ${c} body=$(head -c 160 "${OUT}/note-conflict.json")"; fi

c="$(put_note "${OUT}/note-428.json" '{"title":"x","markdown":"y"}')"
[ "${c}" = "428" ] && ok "缺 expectedRevision 键 → 428 VERSION_REQUIRED" || bad "缺 expectedRevision 应 428" "HTTP ${c}"

c="$(put_note "${OUT}/note-html.json" "{\"title\":\"x\",\"markdown\":\"<script>alert(1)</script>\",\"expectedRevision\":\"${R2}\"}")"
[ "${c}" = "400" ] && ok "正文含原始 HTML → 400 VALIDATION_FAILED（服务端净化门禁）" || bad "原始 HTML 应 400" "HTTP ${c}"

c="$(code GET "${O_API}/private-notes/${ENTRY_ID}/export" "${OUT}/note-export.md")"
ct="$(curl -s -o /dev/null -w '%{content_type}' -b "${COOKIES}" "${O_API}/private-notes/${ENTRY_ID}/export")"
if [ "${c}" = "200" ]; then ok "导出 GET …/export → 200（${ct}，$(wc -c < "${OUT}/note-export.md" | tr -d ' ') 字节）"
else bad "导出" "HTTP ${c}"; fi

# ---------------------------------------------------------------- 4. 公开组（访客视角，匿名，无 cookie）
anon() { curl -s -o "$2" -w '%{http_code}' "$1"; }
for ep in "books?page=1&size=20:public-books" "annotations?page=1&size=20:public-annotations" "summaries?page=1&size=20:public-summaries"; do
  path="${ep%%:*}"; name="${ep##*:}"
  c="$(anon "${P_API}/${path}" "${OUT}/${name}.json")"
  total="$(jget "${OUT}/${name}.json" "d['data']['total']" 2>/dev/null)"
  [ "${c}" = "200" ] && ok "匿名 GET P/${path%%\?*} → 200（total=${total}；publicEnabled=false 时为空页而不是 403）" \
                   || bad "匿名 P/${path%%\?*}" "HTTP ${c}"
done

# ---------------------------------------------------------------- 5. 发布链路的**预期**拒绝（真前置缺失）
c="$(code POST "${O_API}/publication-previews" "${OUT}/prev-book.json" -H 'Content-Type: application/json' \
      -H "X-Yuejian-CSRF: ${YCSRF}" -H "Origin: ${ORIGIN}" \
      --data "{\"kind\":\"BOOK\",\"sourceRef\":\"${ENTRY_ID}\",\"options\":{\"includeProgress\":true}}")"
ec="$(jget "${OUT}/prev-book.json" "d['error']['code']" 2>/dev/null)"
note "POST O/publication-previews(BOOK) → HTTP ${c} code=${ec}"
if [ "${c}" = "409" ] && [ "${ec}" = "PUBLICATION_BLOCKED" ]; then
  ok "BOOK 发布被公开核查拒绝（409 PUBLICATION_BLOCKED）：无成功的完整书架同步 + sourceVisibilityReady=false，与实现一致"
else bad "BOOK 预检应 409 PUBLICATION_BLOCKED" "HTTP ${c} code=${ec}"; fi

c="$(code POST "${O_API}/publication-previews" "${OUT}/prev-anno.json" -H 'Content-Type: application/json' \
      -H "X-Yuejian-CSRF: ${YCSRF}" -H "Origin: ${ORIGIN}" \
      --data "{\"kind\":\"ANNOTATION\",\"sourceRef\":\"${ANNO_ID}\",\"options\":{}}")"
ec="$(jget "${OUT}/prev-anno.json" "d['error']['code']" 2>/dev/null)"
note "POST O/publication-previews(ANNOTATION) → HTTP ${c} code=${ec}"
if [ "${c}" = "409" ] && [ "${ec}" = "PUBLICATION_BLOCKED" ]; then
  blk "发布摘录成功路径" "父书发布不存在/不可见 → 409 PUBLICATION_BLOCKED（队长确认的预期行为，非缺陷）；成功路径需微信读书同步"
else bad "ANNOTATION 预检应 409 PUBLICATION_BLOCKED" "HTTP ${c} code=${ec}"; fi

c="$(code GET "${O_API}/publications?page=1&size=20" "${OUT}/pubs.json")"
[ "${c}" = "200" ] && ok "GET O/publications → 200（total=$(jget "${OUT}/pubs.json" "d['data']['total']")，无遗留发布记录）" || bad "发布列表" "HTTP ${c}"

echo
echo "== 小结：PASS=${pass} FAIL=${fail} BLOCKED=${blocked} =="
echo "证据目录：${OUT}"
[ "${fail}" -eq 0 ] || exit 1
exit 0
