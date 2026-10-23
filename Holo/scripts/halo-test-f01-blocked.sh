#!/usr/bin/env bash
# T7.5 F01 阻断分支运行态验证脚本
# 验证 PublicationService 8 个阻断分支的 HTTP 409、PUBLICATION_BLOCKED 与对应 message。
# 严格遵守 8090 守卫，仅访问 127.0.0.1:18090。

set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
source "$PROJECT_ROOT/scripts/local-env.sh"

INSTANCE_DIR="$PROJECT_ROOT/.local/halo-2.26.1"
COOKIES="$INSTANCE_DIR/session.cookies"
BASE="http://127.0.0.1:18090"
EVID="$PROJECT_ROOT/.local/evidence/T7.5"
mkdir -p "$EVID"

# 8090 守卫
case "$BASE" in
  *":8090"*) echo "禁止访问 8090" >&2; exit 1 ;;
esac

echo "=== 开始 F01 阻断分支运行态验证 ==="

# 确保已登录
bash "$PROJECT_ROOT/scripts/halo-test-api.sh" login

CSRF=$(grep -i 'XSRF-TOKEN' "$COOKIES" | tail -1 | awk '{print $7}')
YJ_CSRF=$(curl -s -b "$COOKIES" -H "Origin: $BASE" "$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/session" | python3 -c 'import json, sys; print(json.load(sys.stdin)["data"]["csrfToken"])')

PASS_COUNT=0
TOTAL_COUNT=0

assert_blocked() {
  local name="$1"
  local resp_file="$2"
  local expected_msg="$3"
  TOTAL_COUNT=$((TOTAL_COUNT + 1))

  local code
  code=$(head -n 1 "$resp_file" | awk '{print $2}')
  if [ "$code" != "409" ]; then
    echo "  FAIL [$name] 期望 HTTP 409，实得 $code" >&2
    return 1
  fi

  local json_part
  json_part=$(sed -n '/^{/,$p' "$resp_file")
  
  local err_code err_msg has_reason
  err_code=$(echo "$json_part" | python3 -c 'import json, sys; d=json.load(sys.stdin); print(d.get("error", {}).get("code", ""))')
  err_msg=$(echo "$json_part" | python3 -c 'import json, sys; d=json.load(sys.stdin); print(d.get("error", {}).get("message", ""))')
  has_reason=$(echo "$json_part" | python3 -c 'import json, sys; d=json.load(sys.stdin); print("reason" in d.get("error", {}))')

  if [ "$err_code" != "PUBLICATION_BLOCKED" ]; then
    echo "  FAIL [$name] 期望错误码 PUBLICATION_BLOCKED，实得 $err_code" >&2
    return 1
  fi

  if [ "$err_msg" != "$expected_msg" ]; then
    echo "  FAIL [$name] 文案不符！" >&2
    echo "    期望: $expected_msg" >&2
    echo "    实得: $err_msg" >&2
    return 1
  fi

  if [ "$has_reason" = "True" ]; then
    echo "  FAIL [$name] 响应体中意外出现了 reason 字段（违反无新增 reason 契约）" >&2
    return 1
  fi

  echo "  PASS [$name] 409 PUBLICATION_BLOCKED 且文案完全匹配"
  PASS_COUNT=$((PASS_COUNT + 1))
}

# 真实测试基准对象
ENTRY_ID="e-482a7c085cbf9b808046efa04288e311ca082fbae3220aea03c0d26b5870b0be"
ANNO_ID="a-6ebd76949b05deeebae30f8ce8a89d2fb54bc3957a2201dffd657eeb2edb19eb"

# ==============================================================================
# 分支 3：父书未发布 (BLOCKED_PARENT_MISSING)
# ==============================================================================
echo "--- 测试分支 3: 父书未发布 ---"
MSG_3="父书尚未发布：请先在本页确认并发布父书，然后重新预览并发布这条摘录。"
curl -s -i -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "X-Yuejian-CSRF: $YJ_CSRF" -H "Origin: $BASE" -H "Content-Type: application/json"   -X POST "$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/publication-previews"   -d '{"kind":"ANNOTATION","sourceRef":"'"$ANNO_ID"'","options":{}}' > "$EVID/resp-branch-3.txt"
assert_blocked "分支 3: 父书未发布" "$EVID/resp-branch-3.txt" "$MSG_3"

# ==============================================================================
# 分支 4：父书不可见 (BLOCKED_PARENT_NOT_VISIBLE)
# 4A: 父书撤回
# 4B: 父书条目已删
# ==============================================================================
echo "--- 测试分支 4: 父书不可见 ---"
MSG_4="父书发布当前不可见（已撤回/已挂起，或其书籍记录已不存在）：请重新发布父书（需重新预览确认），再发布这条摘录。"

# 4A: 先发布父书 -> 再撤回
BOOK_PREVIEW=$(curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "X-Yuejian-CSRF: $YJ_CSRF" -H "Origin: $BASE" -H "Content-Type: application/json"   -X POST "$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/publication-previews"   -d '{"kind":"BOOK","sourceRef":"'"$ENTRY_ID"'","options":{"includeProgress":false}}')
BOOK_HASH=$(echo "$BOOK_PREVIEW" | python3 -c 'import json, sys; print(json.load(sys.stdin)["data"]["sourceHash"])')

# 创建父书发布
CREATE_RESP=$(curl -s -i -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "X-Yuejian-CSRF: $YJ_CSRF" -H "Origin: $BASE" -H "Content-Type: application/json"   -X POST "$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/publications"   -d '{"kind":"BOOK","sourceRef":"'"$ENTRY_ID"'","expectedSourceHash":"'"$BOOK_HASH"'","expectedRevision":null,"options":{"includeProgress":false}}')
PUB_ID=$(echo "$CREATE_RESP" | sed -n '/^{/,$p' | python3 -c 'import json, sys; print(json.load(sys.stdin)["data"]["publicationId"])')
PUB_REV=$(echo "$CREATE_RESP" | sed -n '/^{/,$p' | python3 -c 'import json, sys; print(json.load(sys.stdin)["data"]["revision"])')

# 撤回父书发布
curl -s -i -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "X-Yuejian-CSRF: $YJ_CSRF" -H "Origin: $BASE"   -H "If-Match: \"$PUB_REV\""   -X DELETE "$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/publications/$PUB_ID" > "$EVID/withdraw-book-resp.txt"

# 摘录预览验证 4A
curl -s -i -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "X-Yuejian-CSRF: $YJ_CSRF" -H "Origin: $BASE" -H "Content-Type: application/json"   -X POST "$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/publication-previews"   -d '{"kind":"ANNOTATION","sourceRef":"'"$ANNO_ID"'","options":{}}' > "$EVID/resp-branch-4a.txt"
assert_blocked "分支 4A: 父书已撤回" "$EVID/resp-branch-4a.txt" "$MSG_4"

# 4B: 另测「父书条目已删」：用 fixture 创造一条父书已删的状态
cat <<'EOINNER' > "$EVID/b4b-entry.json"
{
  "apiVersion": "yuejian.tuchuan.xyz/v1alpha1",
  "kind": "YuejianEntry",
  "metadata": {
    "name": "e-b4b-test-book",
    "labels": { "yuejian.tuchuan.xyz/fixture": "f01" }
  },
  "spec": {
    "sourceType": "BOOK",
    "sourceId": "b4b-source-1",
    "title": "B4B 测试书",
    "inShelf": true,
    "sourceSecret": false,
    "privacyCheckedAt": "2026-10-23T16:56:41Z",
    "fetchedAt": "2026-10-23T16:56:41Z"
  }
}
EOINNER
curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "Content-Type: application/json"   -X POST "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries" -d @"$EVID/b4b-entry.json" > /dev/null

# 造对应 PUBLISHED 记录
cat <<'EOINNER' > "$EVID/b4b-pub.json"
{
  "apiVersion": "yuejian.tuchuan.xyz/v1alpha1",
  "kind": "YuejianPublication",
  "metadata": {
    "name": "p-0ca789a72ab01da15f33f0b2fca8911e3b2e564d60c33a9ec17ea18b2cba723b",
    "labels": { "yuejian.tuchuan.xyz/fixture": "f01" }
  },
  "spec": {
    "kind": "BOOK",
    "sourceRef": "e-b4b-test-book",
    "entryId": "e-b4b-test-book",
    "status": "PUBLISHED",
    "publishedAt": "2026-10-23T16:56:41Z",
    "snapshot": { "title": "B4B" }
  }
}
EOINNER
# 计算 p-0ca... 对应 publicationId: StableIds.publicationId("BOOK", "e-b4b-test-book")
B4B_PUB_ID=$(python3 -c 'import hashlib; print("p-" + hashlib.sha256("BOOK:e-b4b-test-book".encode()).hexdigest())')
cat "$EVID/b4b-pub.json" | python3 -c 'import json, sys; d=json.load(sys.stdin); d["metadata"]["name"]="'"$B4B_PUB_ID"'"; print(json.dumps(d))' > "$EVID/b4b-pub-final.json"

curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "Content-Type: application/json"   -X POST "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianpublications" -d @"$EVID/b4b-pub-final.json" > /dev/null

# 造对应的注释对象
cat <<'EOINNER' > "$EVID/b4b-anno.json"
{
  "apiVersion": "yuejian.tuchuan.xyz/v1alpha1",
  "kind": "YuejianAnnotation",
  "metadata": {
    "name": "a-b4b-anno-test",
    "labels": { "yuejian.tuchuan.xyz/fixture": "f01" }
  },
  "spec": {
    "sourceKind": "HIGHLIGHT",
    "entryId": "e-b4b-test-book",
    "sourceId": "b4b-mark-1",
    "sourcePresent": true,
    "sourceHash": "b4bhash",
    "text": "测试正文",
    "createdAt": "2026-10-23T16:56:41Z"
  }
}
EOINNER
# 修正 annotationId 符合 StableIds
B4B_ANNO_ID=$(python3 -c 'import hashlib; print("a-" + hashlib.sha256("HIGHLIGHT:e-b4b-test-book:b4b-mark-1".encode()).hexdigest())')
cat "$EVID/b4b-anno.json" | python3 -c 'import json, sys; d=json.load(sys.stdin); d["metadata"]["name"]="'"$B4B_ANNO_ID"'"; print(json.dumps(d))' > "$EVID/b4b-anno-final.json"
curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "Content-Type: application/json"   -X POST "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianannotations" -d @"$EVID/b4b-anno-final.json" > /dev/null

# 现在删除父书条目
curl -s -X DELETE -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries/e-b4b-test-book" > /dev/null

# 触发预览
curl -s -i -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "X-Yuejian-CSRF: $YJ_CSRF" -H "Origin: $BASE" -H "Content-Type: application/json"   -X POST "$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/publication-previews"   -d '{"kind":"ANNOTATION","sourceRef":"'"$B4B_ANNO_ID"'","options":{}}' > "$EVID/resp-branch-4b.txt"
assert_blocked "分支 4B: 父书条目已删" "$EVID/resp-branch-4b.txt" "$MSG_4"

# 清理 4B fixture
curl -s -X DELETE -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianpublications/$B4B_PUB_ID" > /dev/null || true
curl -s -X DELETE -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianannotations/$B4B_ANNO_ID" > /dev/null || true
# 清理 4A 撤回的父书发布对象
curl -s -X DELETE -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianpublications/$PUB_ID" > /dev/null || true


# ==============================================================================
# 分支 5：来源私密或移出书架 (BLOCKED_SOURCE_PRIVATE_OR_REMOVED)
# 5A: inShelf=false
# 5B: sourceSecret=true
# ==============================================================================
echo "--- 测试分支 5: 来源私密或移出书架 ---"
MSG_5="来源当前为私密或已移出书架：请到书架页确认该书在架且非私密；必要时执行一次「同步书架」后重新预览。"

# 备份原 entry
ORIG_ENTRY=$(curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries/$ENTRY_ID")
echo "$ORIG_ENTRY" > "$EVID/orig-entry.json"

# 5A: inShelf=false
echo "$ORIG_ENTRY" | python3 -c '
import json, sys
d=json.load(sys.stdin)
d["spec"]["inShelf"] = False
print(json.dumps(d))
' > "$EVID/entry-inshelf-false.json"

curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "Content-Type: application/json"   -X PUT "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries/$ENTRY_ID"   -d @"$EVID/entry-inshelf-false.json" > /dev/null

curl -s -i -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "X-Yuejian-CSRF: $YJ_CSRF" -H "Origin: $BASE" -H "Content-Type: application/json"   -X POST "$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/publication-previews"   -d '{"kind":"BOOK","sourceRef":"'"$ENTRY_ID"'","options":{"includeProgress":false}}' > "$EVID/resp-branch-5a.txt"
assert_blocked "分支 5A: inShelf=false" "$EVID/resp-branch-5a.txt" "$MSG_5"

# 5B: sourceSecret=true
LATEST_ENTRY=$(curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries/$ENTRY_ID")
echo "$LATEST_ENTRY" | python3 -c '
import json, sys
d=json.load(sys.stdin)
d["spec"]["inShelf"] = True
d["spec"]["sourceSecret"] = True
print(json.dumps(d))
' > "$EVID/entry-secret-true.json"

curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "Content-Type: application/json"   -X PUT "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries/$ENTRY_ID"   -d @"$EVID/entry-secret-true.json" > /dev/null

curl -s -i -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "X-Yuejian-CSRF: $YJ_CSRF" -H "Origin: $BASE" -H "Content-Type: application/json"   -X POST "$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/publication-previews"   -d '{"kind":"BOOK","sourceRef":"'"$ENTRY_ID"'","options":{"includeProgress":false}}' > "$EVID/resp-branch-5b.txt"
assert_blocked "分支 5B: sourceSecret=true" "$EVID/resp-branch-5b.txt" "$MSG_5"

# 恢复原 entry
LATEST_ENTRY_REV=$(curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries/$ENTRY_ID" | python3 -c 'import json, sys; print(json.load(sys.stdin)["metadata"]["version"])')
RESTORE_ENTRY=$(cat "$EVID/orig-entry.json" | python3 -c 'import json, sys; d=json.load(sys.stdin); d["metadata"]["version"]='"$LATEST_ENTRY_REV"'; print(json.dumps(d))')
curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "Content-Type: application/json"   -X PUT "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries/$ENTRY_ID"   -d "$RESTORE_ENTRY" > /dev/null
echo "  [已恢复原 entry]"


# ==============================================================================
# 分支 6：标注来源不完整 (BLOCKED_ANNOTATION_INCOMPLETE)
# 6A: 缺正文 (text=null)
# 6B: 缺来源哈希 (sourceHash=null)
# ==============================================================================
echo "--- 测试分支 6: 标注来源不完整 ---"
MSG_6="标注来源信息不完整（正文或来源哈希缺失）：请先「抓取本书笔记」补齐缓存，再重新预览发布。"

# 6A: 造缺正文的 fixture 注释
ANNO_6A_NAME="a-f01-fixture-no-text"
cat <<EOINNER > "$EVID/anno-no-text.json"
{
  "apiVersion": "yuejian.tuchuan.xyz/v1alpha1",
  "kind": "YuejianAnnotation",
  "metadata": {
    "name": "$ANNO_6A_NAME",
    "labels": { "yuejian.tuchuan.xyz/fixture": "f01" }
  },
  "spec": {
    "sourceKind": "HIGHLIGHT",
    "entryId": "$ENTRY_ID",
    "sourceId": "no-text-1",
    "sourcePresent": true,
    "sourceHash": "hash123",
    "createdAt": "2026-10-23T16:56:41Z"
  }
}
EOINNER
curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "Content-Type: application/json"   -X POST "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianannotations" -d @"$EVID/anno-no-text.json" > /dev/null

curl -s -i -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "X-Yuejian-CSRF: $YJ_CSRF" -H "Origin: $BASE" -H "Content-Type: application/json"   -X POST "$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/publication-previews"   -d '{"kind":"ANNOTATION","sourceRef":"'"$ANNO_6A_NAME"'","options":{}}' > "$EVID/resp-branch-6a.txt"
assert_blocked "分支 6A: 缺正文" "$EVID/resp-branch-6a.txt" "$MSG_6"

curl -s -X DELETE -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianannotations/$ANNO_6A_NAME" > /dev/null

# 6B: 造缺来源哈希的 fixture 注释
ANNO_6B_NAME="a-f01-fixture-no-hash"
cat <<EOINNER > "$EVID/anno-no-hash.json"
{
  "apiVersion": "yuejian.tuchuan.xyz/v1alpha1",
  "kind": "YuejianAnnotation",
  "metadata": {
    "name": "$ANNO_6B_NAME",
    "labels": { "yuejian.tuchuan.xyz/fixture": "f01" }
  },
  "spec": {
    "sourceKind": "HIGHLIGHT",
    "entryId": "$ENTRY_ID",
    "sourceId": "no-hash-1",
    "sourcePresent": true,
    "text": "有正文但无哈希",
    "createdAt": "2026-10-23T16:56:41Z"
  }
}
EOINNER
curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "Content-Type: application/json"   -X POST "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianannotations" -d @"$EVID/anno-no-hash.json" > /dev/null

curl -s -i -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "X-Yuejian-CSRF: $YJ_CSRF" -H "Origin: $BASE" -H "Content-Type: application/json"   -X POST "$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/publication-previews"   -d '{"kind":"ANNOTATION","sourceRef":"'"$ANNO_6B_NAME"'","options":{}}' > "$EVID/resp-branch-6b.txt"
assert_blocked "分支 6B: 缺来源哈希" "$EVID/resp-branch-6b.txt" "$MSG_6"

curl -s -X DELETE -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianannotations/$ANNO_6B_NAME" > /dev/null


# ==============================================================================
# 分支 7：统计周期数据不完整 (BLOCKED_STATS_INCOMPLETE)
# ==============================================================================
echo "--- 测试分支 7: 统计不完整 ---"
MSG_7="统计周期数据不完整：请先在阅读足迹页同步阅读数据，再重新预览发布。"

# 注入不完整统计 CR (缺 totalReadSeconds)
cat <<'EOINNER' > "$EVID/stats-incomplete.json"
{
  "apiVersion": "yuejian.tuchuan.xyz/v1alpha1",
  "kind": "YuejianReadingStats",
  "metadata": {
    "name": "s-f01-fixture-incomplete",
    "labels": { "yuejian.tuchuan.xyz/fixture": "f01" }
  },
  "spec": {
    "mode": "weekly",
    "periodKey": "2099-W01",
    "periodStart": "2099-01-01T00:00:00Z",
    "periodEnd": "2099-01-07T00:00:00Z",
    "fetchedAt": "2026-10-23T16:56:41Z"
  }
}
EOINNER
# StableIds.statsId("2099-W01")
INCOMPLETE_STATS_NAME=$(python3 -c 'import hashlib; print("s-" + hashlib.sha256("2099-W01".encode()).hexdigest())')
cat "$EVID/stats-incomplete.json" | python3 -c 'import json, sys; d=json.load(sys.stdin); d["metadata"]["name"]="'"$INCOMPLETE_STATS_NAME"'"; print(json.dumps(d))' > "$EVID/stats-incomplete-final.json"

curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "Content-Type: application/json"   -X POST "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianreadingstats" -d @"$EVID/stats-incomplete-final.json" > /dev/null

curl -s -i -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "X-Yuejian-CSRF: $YJ_CSRF" -H "Origin: $BASE" -H "Content-Type: application/json"   -X POST "$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/publication-previews"   -d '{"kind":"STATS","sourceRef":"2099-W01","options":{}}' > "$EVID/resp-branch-7.txt"
assert_blocked "分支 7: 统计不完整" "$EVID/resp-branch-7.txt" "$MSG_7"

curl -s -X DELETE -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianreadingstats/$INCOMPLETE_STATS_NAME" > /dev/null


# ==============================================================================
# 分支 8：通用兜底 (BLOCKED_GENERIC)
# ==============================================================================
echo "--- 测试分支 8: 通用兜底 ---"
MSG_8="来源未通过公开核查：请检查来源是否仍在书架、父书是否已发布，以及完整书架核查是否已成功。"

cat <<'EOINNER' > "$EVID/b8-fixture-entry.json"
{
  "apiVersion": "yuejian.tuchuan.xyz/v1alpha1",
  "kind": "YuejianEntry",
  "metadata": {
    "name": "e-b8-test-entry",
    "labels": {
      "yuejian.tuchuan.xyz/fixture": "f01"
    }
  },
  "spec": {
    "sourceType": "MP",
    "sourceId": "mp-123",
    "title": "B8 微信公众号文章",
    "inShelf": true,
    "sourceSecret": false,
    "privacyCheckedAt": "2026-10-23T16:56:41Z",
    "fetchedAt": "2026-10-23T16:56:41Z"
  }
}
EOINNER
curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "Content-Type: application/json"   -X POST "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries" -d @"$EVID/b8-fixture-entry.json" > /dev/null

curl -s -i -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "X-Yuejian-CSRF: $YJ_CSRF" -H "Origin: $BASE" -H "Content-Type: application/json"   -X POST "$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/publication-previews"   -d '{"kind":"BOOK","sourceRef":"e-b8-test-entry","options":{"includeProgress":false}}' > "$EVID/resp-branch-8.txt"
assert_blocked "分支 8: 通用兜底 (sourceType=MP)" "$EVID/resp-branch-8.txt" "$MSG_8"

curl -s -X DELETE -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries/e-b8-test-entry" > /dev/null


# ==============================================================================
# 分支 2：书架核查过期 (BLOCKED_STALE_OR_GATE_CLOSED)
# ==============================================================================
echo "--- 测试分支 2: 书架核查过期 ---"
MSG_2="隐私核查已过期或完整书架核查未完成（例如插件刚重启）：请到书架页执行「同步书架」，等作业成功后再重新预览发布。"

# 备份原 State
ORIG_STATE=$(curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianstates/main")
echo "$ORIG_STATE" > "$EVID/orig-state.json"

# 将 lastSuccessfulShelfAt 改为 25 小时前
STALE_STATE=$(echo "$ORIG_STATE" | python3 -c '
import json, sys, datetime
d=json.load(sys.stdin)
t = datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(hours=25)
d["spec"]["lastSuccessfulShelfAt"] = t.strftime("%Y-%m-%dT%H:%M:%SZ")
print(json.dumps(d))
')

curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "Content-Type: application/json"   -X PUT "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianstates/main"   -d "$STALE_STATE" > /dev/null

curl -s -i -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "X-Yuejian-CSRF: $YJ_CSRF" -H "Origin: $BASE" -H "Content-Type: application/json"   -X POST "$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/publication-previews"   -d '{"kind":"BOOK","sourceRef":"'"$ENTRY_ID"'","options":{"includeProgress":false}}' > "$EVID/resp-branch-2.txt"
assert_blocked "分支 2: 书架核查过期" "$EVID/resp-branch-2.txt" "$MSG_2"

# 恢复原 State
LATEST_STATE_REV=$(curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianstates/main" | python3 -c 'import json, sys; print(json.load(sys.stdin)["metadata"]["version"])')
RESTORE_STATE=$(cat "$EVID/orig-state.json" | python3 -c 'import json, sys; d=json.load(sys.stdin); d["metadata"]["version"]='"$LATEST_STATE_REV"'; print(json.dumps(d))')
curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "Content-Type: application/json"   -X PUT "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianstates/main"   -d "$RESTORE_STATE" > /dev/null
echo "  [已恢复原 State]"

# 验证恢复后 preview 200
RETRY_PREVIEW=$(curl -s -o /dev/null -w '%{http_code}' -b "$COOKIES" -H "X-XSRF-TOKEN: $CSRF" -H "X-Yuejian-CSRF: $YJ_CSRF" -H "Origin: $BASE" -H "Content-Type: application/json"   -X POST "$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/publication-previews"   -d '{"kind":"BOOK","sourceRef":"'"$ENTRY_ID"'","options":{"includeProgress":false}}')
if [ "$RETRY_PREVIEW" = "200" ]; then
  echo "  [恢复确认] BOOK preview 恢复为 HTTP 200"
else
  echo "  [恢复警告] BOOK preview 状态码为 $RETRY_PREVIEW" >&2
fi

echo "=== F01 运行态验证完成: $PASS_COUNT / $TOTAL_COUNT 通过 ==="
