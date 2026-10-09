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
SESSION="$TMP/t07-session.json"
code="$(owner GET "$C/session" "$SESSION")"
[ "$code" = 200 ] || { echo "主人会话未就绪：HTTP $code" >&2; exit 1; }
YCSRF="$(jget "$SESSION" 'd["data"]["csrfToken"]')"
HALO_CSRF="$(awk 'tolower($0) ~ /xsrf-token/ {v=$7} END {print v}' "$COOKIE")"
OLD_REV="$(jget "$SESSION" 'd["data"]["settingsRevision"]')"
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
code="$(write_owner POST "$UC/publications" "$TMP/t07-publish-created.json" --data-binary @"$BODY")"
check '主人明确 null+hash 才首次发布 STATS' "$code" 201 "$TMP/t07-publish-created.json"
REV="$(jget "$TMP/t07-publish-created.json" 'd["data"]["revision"]')"
code="$(req GET "$P/summaries" "$TMP/t07-public-before.json")"
check '开关关闭时匿名查询列表可访问但为空' "$code" 200 "$TMP/t07-public-before.json"
[ "$(jget "$TMP/t07-public-before.json" 'd["total"]')" = 0 ] && pass '公开开关默认关闭不会泄露已存快照' || fail '公开开关默认为关' '非零 total'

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

# Enable only while a single known synthetic STATS snapshot is published; restore before cleanup.
code="$(write_owner PUT "$C/settings" "$TMP/t07-enable.json" --data-binary "{\"expectedRevision\":\"$OLD_REV\",\"publicEnabled\":true}")"
check '合成测试临时开启公开开关' "$code" 200 "$TMP/t07-enable.json"
NEW_REV="$(jget "$TMP/t07-enable.json" 'd["data"]["revision"]')"
code="$(req GET "$P/summaries" "$TMP/t07-public-on.json")"
check '匿名查询已主动公开的合成 STATS' "$code" 200 "$TMP/t07-public-on.json"
python3 - "$TMP/t07-public-on.json" "$PUB_ID" <<'PY'
import json,sys
x=json.load(open(sys.argv[1])); items=x.get('items',x.get('data',{}).get('items',[]));
assert len(items)==1 and items[0]['publicationId']==sys.argv[2],x
assert set(items[0]) <= {'publicationId','mode','periodStart','periodEnd','totalReadSeconds','readDays','sourceFetchedAt','publishedAt'},items[0]
assert 'synthetic-private' not in json.dumps(x,ensure_ascii=False),x
PY
if [ "$?" = 0 ]; then pass '匿名快照严格字段白名单且不含私人阅读摘要'; else fail '匿名字段白名单' '包含敏感字段或数据缺失'; fi
code="$(req GET "$P/books" "$TMP/t07-public-books.json")"
check '匿名书目接口可读但无私书副本' "$code" 200 "$TMP/t07-public-books.json"
[ "$(jget "$TMP/t07-public-books.json" 'd["total"]')" = 0 ] && pass '门禁关闭不把合成书私有源公开' || fail '书目门禁' '非零 total'
code="$(req GET "$P/annotations" "$TMP/t07-public-annos.json")"
check '匿名摘录接口可读但无父书不会出现' "$code" 200 "$TMP/t07-public-annos.json"
[ "$(jget "$TMP/t07-public-annos.json" 'd["total"]')" = 0 ] && pass '无父书摘录未公开' || fail '摘录门禁' '非零 total'

code="$(write_owner PUT "$C/settings" "$TMP/t07-disable.json" --data-binary "{\"expectedRevision\":\"$NEW_REV\",\"publicEnabled\":false}")"
check '立即恢复公开开关=false' "$code" 200 "$TMP/t07-disable.json"
code="$(req GET "$P/summaries" "$TMP/t07-public-off.json")"
[ "$code" = 200 ] && [ "$(jget "$TMP/t07-public-off.json" 'd["total"]')" = 0 ] && pass '关闭公开开关后无访客可见快照' || fail '关闭开关立即隐藏' "HTTP $code"
code="$(write_owner DELETE "$UC/publications/$PUB_ID" "$TMP/t07-withdraw.json" -H "If-Match: \"$REV\"")"
check '条件撤回合成 STATS 副本' "$code" 204 "$TMP/t07-withdraw.json"
for line in "YuejianEntry:yuejianentries:$BOOK_ID" "YuejianAnnotation:yuejianannotations:$ANNO_ID" "YuejianReadingStats:yuejianreadingstats:$STATS_ID"; do
  IFS=: read -r kind plural id <<< "$line"
  code="$(write_raw DELETE "$RAW/$plural/$id" "$TMP/t07-clean-$kind.json")"
  check "清理合成 $kind" "$code" 200 "$TMP/t07-clean-$kind.json"
done
echo "== T07 本地隔离验收：PASS=$PASS FAIL=$FAIL (BOOK/ANNOTATION 成功发布真实门禁未打开，不作为已验) =="
[ "$FAIL" -eq 0 ]
