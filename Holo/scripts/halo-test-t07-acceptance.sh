#!/usr/bin/env bash
# T07: isolated Halo 2.26.1 JAR, strictly synthetic source data; no gateway credentials.
# Public visibility is enabled only while the single synthetic STATS publication exists.
set -uo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BASE=http://127.0.0.1:18090
UC="$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1"
C="$BASE/apis/console.api.yuejian.tuchuan.xyz/v1alpha1"
P="$BASE/apis/api.yuejian.tuchuan.xyz/v1alpha1"
RAW="$BASE/apis/yuejian.tuchuan.xyz/v1alpha1"
DIR="$ROOT/.local/halo-2.26.1"
TMP="$DIR/tmp"
COOKIE="$DIR/session.cookies"
OUTSIDER="$DIR/session-outsider.cookies"
mkdir -p "$TMP"
PASS=0 FAIL=0
pass() { PASS=$((PASS+1)); echo "PASS  $1"; }
fail() { FAIL=$((FAIL+1)); echo "FAIL  $1: $2"; }
check() { if [ "$2" = "$3" ]; then pass "$1 (HTTP $2)"; else fail "$1" "wanted $3, got $2; $(head -c 180 "$4" 2>/dev/null)"; fi; }
jget() { python3 -c 'import json,sys; d=json.load(open(sys.argv[1])); print(eval(sys.argv[2],{"__builtins__":{}},{"d":d,"len":len}))' "$1" "$2"; }
req() { local method="$1" url="$2" dest="$3"; shift 3; curl -sS -o "$dest" -w '%{http_code}' -X "$method" "$@" "$url"; }
owner() { local method="$1" url="$2" dest="$3"; shift 3; req "$method" "$url" "$dest" -b "$COOKIE" -c "$COOKIE" "$@"; }
write_owner() { local method="$1" url="$2" dest="$3"; shift 3; owner "$method" "$url" "$dest" -H "Origin: $BASE" -H "X-Yuejian-CSRF: $YCSRF" -H 'Content-Type: application/json' "$@"; }
write_raw() { local method="$1" url="$2" dest="$3"; shift 3; owner "$method" "$url" "$dest" -H "X-XSRF-TOKEN: $HALO_CSRF" -H 'Content-Type: application/json' "$@"; }

# ---------------------------------------------------------------------------
# 失败安全恢复（T07 硬要求）
#
# 本脚本是唯一允许临时打开 publicEnabled 的场景，所以任何退出路径
# （正常结束、显式 exit、set -u 中止、SIGINT/SIGTERM）都必须把公开开关复核成 false，
# 并删掉本脚本创建的合成数据。恢复动作只依据「服务端当前真实状态」，不依赖脚本流程变量：
#   1) ENABLED_FLAG=1 表示本脚本可能已打开开关——在请求发出**之前**置位，宁可多查一次；
#   2) 恢复前先 GET C/status，只有读到 true 才写 false；已经是 false 就什么都不做；
#   3) 读不到状态时只在 stderr 报警，绝不把「读不到」当成「已经是 false」。
# ---------------------------------------------------------------------------
ENABLED_FLAG=0        # 1 = 本脚本可能已打开 publicEnabled
PUB_PENDING=0         # 1 = 合成发布记录可能存在，需要删除
RAW_PENDING=""        # 待清理的合成原始资源（kind:plural:id，空格分隔）
YCSRF=""
HALO_CSRF=""
SETTINGS_HTTP=""
PUB_ID=""
REV=""

synthetic_raw_pending() {
  RAW_PENDING="YuejianEntry:yuejianentries:$1 YuejianAnnotation:yuejianannotations:$2 YuejianReadingStats:yuejianreadingstats:$3"
}

# 读服务端真实公开开关；读不到时输出 unknown（不猜）。
current_public_enabled() {
  local code
  code="$(owner GET "$C/status" "$TMP/t07-recover-status.json")"
  [ "$code" = 200 ] || { echo unknown; return 0; }
  jget "$TMP/t07-recover-status.json" 'd["data"]["publicEnabled"]' 2>/dev/null || echo unknown
}

# 写 publicEnabled=true/false。每次写入前重新 GET C/session 取最新 settingsRevision：
# revision 就是 ConfigMap 的 metadata.version，只有刚读到的值才可能与服务端当前版本一致
# （沿用会话开始时读到的旧值会在配置已被写过时得到 409）。
# 409 = 我们的视图过期：重读一次再试，最多 3 次。成功返回 0，HTTP 码留在 SETTINGS_HTTP。
put_public_enabled() {
  local want="$1" attempt code rev
  for attempt in 1 2 3; do
    code="$(owner GET "$C/session" "$TMP/t07-settings-session.json")"
    [ "$code" = 200 ] || { SETTINGS_HTTP="session:$code"; return 1; }
    rev="$(jget "$TMP/t07-settings-session.json" 'd["data"]["settingsRevision"]' 2>/dev/null)" || rev=""
    case "$rev" in
      ''|*[!0-9]*) SETTINGS_HTTP="revision:$rev"; return 1 ;;
    esac
    code="$(write_owner PUT "$C/settings" "$TMP/t07-settings-write.json" \
      --data-binary "{\"expectedRevision\":\"$rev\",\"publicEnabled\":$want}")"
    SETTINGS_HTTP="$code"
    [ "$code" = 200 ] && return 0
    [ "$code" = 409 ] || return 1
    sleep 1
  done
  return 1
}

# $1=1 记录断言（正常路径）；$1=0 尽力而为（trap 路径，只报警不计数）。
cleanup_publication() {
  local strict="$1" code
  [ "$PUB_PENDING" = 1 ] || return 0
  code="$(write_raw DELETE "$RAW/yuejianpublications/$PUB_ID" "$TMP/t07-clean-publication.json")"
  if [ "$strict" = 1 ]; then
    check '清理合成发布记录' "$code" 200 "$TMP/t07-clean-publication.json"
  else
    case "$code" in 200|404) ;; *) echo "[recover] 合成发布记录清理失败：HTTP $code" >&2 ;; esac
  fi
  PUB_PENDING=0
}

cleanup_raw() {
  local strict="$1" line kind plural id code
  for line in $RAW_PENDING; do
    IFS=: read -r kind plural id <<< "$line"
    code="$(write_raw DELETE "$RAW/$plural/$id" "$TMP/t07-clean-$kind.json")"
    if [ "$strict" = 1 ]; then
      check "清理合成 $kind" "$code" 200 "$TMP/t07-clean-$kind.json"
    else
      case "$code" in 200|404) ;; *) echo "[recover] 合成 $kind 清理失败：HTTP $code" >&2 ;; esac
    fi
  done
  RAW_PENDING=""
}

on_exit() {
  local rc=$? state
  trap - EXIT INT TERM
  if [ "$ENABLED_FLAG" = 1 ]; then
    state="$(current_public_enabled)"
    if [ "$state" = True ]; then
      if put_public_enabled false; then
        echo "[recover] 已把 publicEnabled 恢复为 false"
      else
        echo "[recover] 严重：publicEnabled 可能仍为 true（${SETTINGS_HTTP}），请人工确认 $C/status" >&2
      fi
    else
      echo "[recover] publicEnabled=${state}，无需恢复"
    fi
  fi
  cleanup_publication 0
  cleanup_raw 0
  exit "$rc"
}
trap on_exit EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

SESSION="$TMP/t07-session.json"
code="$(owner GET "$C/session" "$SESSION")"
[ "$code" = 200 ] || { echo "主人会话未就绪：HTTP $code" >&2; exit 1; }
YCSRF="$(jget "$SESSION" 'd["data"]["csrfToken"]')"
HALO_CSRF="$(awk 'tolower($0) ~ /xsrf-token/ {v=$7} END {print v}' "$COOKIE")"
code="$(owner GET "$C/status" "$TMP/t07-status.json")"
[ "$code" = 200 ] || exit 1
OLD_PUBLIC="$(jget "$TMP/t07-status.json" 'd["data"]["publicEnabled"]')"
[ "$OLD_PUBLIC" = False ] || { echo "安全中止：隔离实例 publicEnabled 非 false" >&2; exit 1; }
code="$(owner GET "$RAW/yuejianpublications" "$TMP/t07-old-publications.json")"
[ "$code" = 200 ] && [ "$(jget "$TMP/t07-old-publications.json" 'len(d["items"])')" = 0 ] || { echo '安全中止：实例已有发布记录' >&2; exit 1; }
pass '隔离实例主人会话有效且此前无公开发布/公开开关关闭'

# All generated ids and content are deliberately synthetic. No real reading data is read or sent.
read -r BOOK_ID ANNO_ID STATS_ID PUB_ID <<EOF
$(python3 - <<'PY'
import hashlib
h=lambda s:hashlib.sha256(s.encode()).hexdigest()
b='e-'+h('BOOK:t07-synthetic-book')
a='a-'+h('HIGHLIGHT:'+b+':t07-synthetic-highlight')
k='t07-synthetic-weekly'
print(b,a,'s-'+h(k),'p-'+h('STATS:'+k))
PY
)
EOF
synthetic_raw_pending "$BOOK_ID" "$ANNO_ID" "$STATS_ID"
python3 - "$TMP" "$BOOK_ID" "$ANNO_ID" "$STATS_ID" <<'PY'
import json,sys,datetime
root,book,anno,stats=sys.argv[1:]
now=datetime.datetime.now(datetime.timezone.utc).isoformat().replace('+00:00','Z')
def put(name,kind,spec):
 json.dump(dict(apiVersion='yuejian.tuchuan.xyz/v1alpha1',kind=kind,metadata=dict(name=name),spec=spec),open(root+'/t07-'+kind+'.json','w'),ensure_ascii=False)
put(book,'YuejianEntry',dict(sourceType='BOOK',sourceId='t07-synthetic-book',title='合成书📚',author='合成作者',inShelf=True,sourceSecret=False,privacyCheckedAt=now,fetchedAt=now))
put(anno,'YuejianAnnotation',dict(entryId=book,sourceKind='HIGHLIGHT',sourceId='t07-synthetic-highlight',sourcePresent=True,sourceHash='0'*64,text='合成划线\n🧪'))
put(stats,'YuejianReadingStats',dict(mode='weekly',periodKey='t07-synthetic-weekly',periodStart='2026-10-05T00:00:00Z',periodEnd='2026-10-12T00:00:00Z',totalReadSeconds=321,readDays=2,fetchedAt=now,readSummary=[dict(entryId=book,title='synthetic-private')]))
PY
for line in "YuejianEntry:yuejianentries:$BOOK_ID" "YuejianAnnotation:yuejianannotations:$ANNO_ID" "YuejianReadingStats:yuejianreadingstats:$STATS_ID"; do
  IFS=: read -r kind plural id <<< "$line"
  code="$(write_raw POST "$RAW/$plural" "$TMP/t07-created-$kind.json" --data-binary @"$TMP/t07-$kind.json")"
  check "创建合成 $kind" "$code" 201 "$TMP/t07-created-$kind.json"
done

code="$(write_owner POST "$UC/publication-previews" "$TMP/t07-book-preview.json" --data-binary "{\"kind\":\"BOOK\",\"sourceRef\":\"$BOOK_ID\",\"options\":{}}")"
check 'BOOK 在重启关闭的架同步门禁下不可公开' "$code" 409 "$TMP/t07-book-preview.json"
code="$(write_owner POST "$UC/publication-previews" "$TMP/t07-anno-preview.json" --data-binary "{\"kind\":\"ANNOTATION\",\"sourceRef\":\"$ANNO_ID\",\"options\":{}}")"
check 'ANNOTATION 缺少已发布可见父书不可公开' "$code" 409 "$TMP/t07-anno-preview.json"
code="$(write_owner POST "$UC/publication-previews" "$TMP/t07-private-preview.json" --data-binary "{\"kind\":\"PRIVATE_NOTE\",\"sourceRef\":\"$BOOK_ID\",\"options\":{}}")"
check '伪造 PRIVATE_NOTE kind 被拒' "$code" 400 "$TMP/t07-private-preview.json"
code="$(write_owner POST "$UC/publication-previews" "$TMP/t07-stats-preview.json" --data-binary '{"kind":"STATS","sourceRef":"t07-synthetic-weekly","options":{}}')"
check 'STATS 与书架门禁解耦，可预览' "$code" 200 "$TMP/t07-stats-preview.json"
HASH="$(jget "$TMP/t07-stats-preview.json" 'd["data"]["sourceHash"]')"

BODY="$TMP/t07-publish.json"
python3 - "$HASH" "$BODY" <<'PY'
import json,sys
json.dump(dict(kind='STATS',sourceRef='t07-synthetic-weekly',options={},expectedSourceHash=sys.argv[1],expectedRevision=None),open(sys.argv[2],'w'))
PY
code="$(req POST "$UC/publications" "$TMP/t07-anon-write.json" -H "Origin: $BASE" -H 'Content-Type: application/json' --data-binary @"$BODY")"
check '匿名无法发起发布' "$code" 302 "$TMP/t07-anon-write.json"
code="$(req POST "$UC/publications" "$TMP/t07-outsider-write.json" -b "$OUTSIDER" -H "Origin: $BASE" -H 'Content-Type: application/json' --data-binary @"$BODY")"
check '非主人无法发起发布' "$code" 403 "$TMP/t07-outsider-write.json"
code="$(owner POST "$UC/publications" "$TMP/t07-nocsrf-write.json" -H "Origin: $BASE" -H 'Content-Type: application/json' --data-binary @"$BODY")"
check '主人没有插件 CSRF 不能发起发布' "$code" 403 "$TMP/t07-nocsrf-write.json"
code="$(owner POST "$UC/publications" "$TMP/t07-badorigin-write.json" -H "Origin: http://evil.127.0.0.1.nip.io:18090" -H "X-Yuejian-CSRF: $YCSRF" -H 'Content-Type: application/json' --data-binary @"$BODY")"
check '跨子域 Origin 不能发起发布' "$code" 403 "$TMP/t07-badorigin-write.json"
PUB_PENDING=1
code="$(write_owner POST "$UC/publications" "$TMP/t07-publish-created.json" --data-binary @"$BODY")"
check '主人明确 null+hash 才首次发布 STATS' "$code" 201 "$TMP/t07-publish-created.json"
REV="$(jget "$TMP/t07-publish-created.json" 'd["data"]["revision"]')"
code="$(req GET "$P/summaries" "$TMP/t07-public-before.json")"
check '开关关闭时匿名查询列表可访问但为空' "$code" 200 "$TMP/t07-public-before.json"
[ "$(jget "$TMP/t07-public-before.json" 'd["data"]["total"]')" = 0 ] && pass '公开开关默认关闭不会泄露已存快照' || fail '公开开关默认为关' '非零 total'

code="$(write_owner POST "$UC/publications" "$TMP/t07-duplicate.json" --data-binary @"$BODY")"
check '重复 null 发布冲突' "$code" 409 "$TMP/t07-duplicate.json"
python3 - "$BODY" "$TMP/t07-no-revision.json" <<'PY'
import json,sys
d=json.load(open(sys.argv[1]));d.pop('expectedRevision');json.dump(d,open(sys.argv[2],'w'))
PY
code="$(write_owner PUT "$UC/publications/$PUB_ID" "$TMP/t07-missing-rev.json" --data-binary @"$TMP/t07-no-revision.json")"
check '更新缺少 revision 返回 428' "$code" 428 "$TMP/t07-missing-rev.json"
code="$(write_owner PUT "$UC/publications/$PUB_ID" "$TMP/t07-stale.json" --data-binary "{\"kind\":\"STATS\",\"sourceRef\":\"t07-synthetic-weekly\",\"options\":{},\"expectedSourceHash\":\"$HASH\",\"expectedRevision\":\"999999\"}")"
check '过期 revision 返回 409' "$code" 409 "$TMP/t07-stale.json"

# Enable only while a single known synthetic STATS snapshot is published; the trap restores it.
ENABLED_FLAG=1
put_public_enabled true
check '合成测试临时开启公开开关' "$SETTINGS_HTTP" 200 "$TMP/t07-settings-write.json"
code="$(req GET "$P/summaries" "$TMP/t07-public-on.json")"
check '匿名查询已主动公开的合成 STATS' "$code" 200 "$TMP/t07-public-on.json"
python3 - "$TMP/t07-public-on.json" "$PUB_ID" <<'PY'
import json,sys
x=json.load(open(sys.argv[1])); d=x['data']; items=d['items']
assert d['total']==1 and len(items)==1 and items[0]['publicationId']==sys.argv[2],x
assert set(items[0]) <= {'publicationId','mode','periodStart','periodEnd','totalReadSeconds','readDays','sourceFetchedAt','publishedAt'},items[0]
assert 'synthetic-private' not in json.dumps(x,ensure_ascii=False),x
PY
if [ "$?" = 0 ]; then pass '匿名快照严格字段白名单且不含私人阅读摘要'; else fail '匿名字段白名单' '包含敏感字段或数据缺失'; fi
code="$(req GET "$P/books" "$TMP/t07-public-books.json")"
check '匿名书目接口可读但无私书副本' "$code" 200 "$TMP/t07-public-books.json"
[ "$(jget "$TMP/t07-public-books.json" 'd["data"]["total"]')" = 0 ] && pass '门禁关闭不把合成书私有源公开' || fail '书目门禁' '非零 total'
code="$(req GET "$P/annotations" "$TMP/t07-public-annos.json")"
check '匿名摘录接口可读但无父书不会出现' "$code" 200 "$TMP/t07-public-annos.json"
[ "$(jget "$TMP/t07-public-annos.json" 'd["data"]["total"]')" = 0 ] && pass '无父书摘录未公开' || fail '摘录门禁' '非零 total'

# 撤回刻意放在公开开关仍为 true 时执行：这样「访客看不见」只可能是撤回造成的，
# 不会与「开关关闭」混淆；主人侧记录仍在（撤回只置状态、不删除记录）。
code="$(write_owner DELETE "$UC/publications/$PUB_ID" "$TMP/t07-withdraw.json" -H "If-Match: \"$REV\"")"
check '条件撤回合成 STATS 副本' "$code" 204 "$TMP/t07-withdraw.json"
code="$(req GET "$P/summaries" "$TMP/t07-public-withdrawn.json")"
check '撤回后公开统计列表仍可访问' "$code" 200 "$TMP/t07-public-withdrawn.json"
[ "$(jget "$TMP/t07-public-withdrawn.json" 'd["data"]["total"]')" = 0 ] && pass '撤回后公开 URL 不可读：公开开关仍为 true，已撤回副本已从访客列表消失' || fail '撤回后公开 URL 不可读' "$(head -c 200 "$TMP/t07-public-withdrawn.json" 2>/dev/null)"
code="$(req GET "$P/books/$PUB_ID" "$TMP/t07-public-withdrawn-direct.json")"
check '撤回后该发布在公开详情 URL 上返回 404（STATS 无公开详情，恒定不可读）' "$code" 404 "$TMP/t07-public-withdrawn-direct.json"
code="$(owner GET "$UC/publications?status=WITHDRAWN" "$TMP/t07-owner-withdrawn.json")"
check '主人侧仍能查到已撤回记录' "$code" 200 "$TMP/t07-owner-withdrawn.json"
python3 - "$TMP/t07-owner-withdrawn.json" "$PUB_ID" <<'PY'
import json,sys
d=json.load(open(sys.argv[1]))['data']; items=d['items']
assert d['total']==1 and len(items)==1 and items[0]['publicationId']==sys.argv[2],d
assert items[0]['status']=='WITHDRAWN',items[0]
PY
if [ "$?" = 0 ]; then pass '撤回只置 WITHDRAWN，不删除记录（撤回非「静默消失」）'; else fail '撤回记录保留' '主人侧记录缺失或状态不符'; fi

put_public_enabled false
check '立即恢复公开开关=false' "$SETTINGS_HTTP" 200 "$TMP/t07-settings-write.json"
[ "$SETTINGS_HTTP" = 200 ] && ENABLED_FLAG=0
code="$(req GET "$P/summaries" "$TMP/t07-public-off.json")"
[ "$code" = 200 ] && [ "$(jget "$TMP/t07-public-off.json" 'd["data"]["total"]')" = 0 ] && pass '关闭公开开关后无访客可见快照' || fail '关闭开关立即隐藏' "HTTP $code"
cleanup_publication 1
cleanup_raw 1
echo "== T07 本地隔离验收：PASS=$PASS FAIL=$FAIL (BOOK/ANNOTATION 成功发布真实门禁未打开，不作为已验) =="
[ "$FAIL" -eq 0 ]
