#!/usr/bin/env bash
# T8 视觉验收造数与现场管理脚本（F03/F04/F07）
#
# 严格守卫：只允许 127.0.0.1:18090，禁止访问生产 8090。
# 遵循规范：通过 CR API 操作，为合成数据打上 yuejian.tuchuan.xyz/fixture: visual 标签。
# 支持子命令：
#   backup         备份既有 73 条 YuejianEntry 到 .local/evidence/T8/backup-entries.json
#   set-books <N>  设置书架书籍数量为 N (0, 1, 20, 21, 22)
#   f07-variants   创建 F07 封面变体条目 (有效图片、缺图、404坏图、非法URL)
#   clean          清理所有打上 fixture: visual 标签的条目
#   restore        恢复最初备份的既有条目
#   status         查询当前条目总数与 fixture 分布
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"

# 8090 绝对守卫
if [ "${PORT:-}" = "8090" ]; then
  echo "[GUARD ERROR] 严格禁止访问生产端口 8090！" >&2
  exit 1
fi

source "$SCRIPT_DIR/local-env.sh" >/dev/null

INSTANCE_DIR="$PROJECT_ROOT/.local/halo-2.26.1"
SECRETS="$INSTANCE_DIR/secrets.env"
COOKIES="$INSTANCE_DIR/session.cookies"
BASE="http://127.0.0.1:18090"
EVID_DIR="$PROJECT_ROOT/.local/evidence/T8"
BACKUP_FILE="$EVID_DIR/backup-entries.json"

case "$BASE" in
  *":8090"*) echo "[GUARD ERROR] 严格禁止访问生产端口 8090！" >&2; exit 1 ;;
esac

mkdir -p "$EVID_DIR" "$INSTANCE_DIR/tmp"

# 确保有管理会话
ensure_session() {
  if [ ! -f "$COOKIES" ]; then
    echo "[visual-fixtures] session.cookies 不存在，正在登录..."
    bash "$SCRIPT_DIR/halo-test-api.sh" login
  fi
  local code
  code="$(curl -s -o /dev/null -w "%{http_code}" -b "$COOKIES" "$BASE/apis/plugin.halo.run/v1alpha1/plugins" || true)"
  if [ "$code" = "302" ] || [ "$code" = "401" ] || [ "$code" = "000" ]; then
    echo "[visual-fixtures] 会话失效，重新登录..."
    bash "$SCRIPT_DIR/halo-test-api.sh" login
  fi
}

csrf_token() {
  grep -i 'XSRF-TOKEN' "$COOKIES" | tail -1 | awk '{print $7}'
}

yj_csrf_token() {
  curl -s -b "$COOKIES" -H "Origin: $BASE" "$BASE/apis/uc.api.yuejian.tuchuan.xyz/v1alpha1/session" \
    | python3 -c 'import json,sys; print(json.load(sys.stdin).get("data",{}).get("csrfToken",""))'
}

# 备份所有条目
cmd_backup() {
  ensure_session
  echo "[visual-fixtures] 正在备份既有条目到 $BACKUP_FILE..."
  curl -s -b "$COOKIES" "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries?size=1000" > "$BACKUP_FILE"
  local total
  total="$(python3 -c 'import json; print(len(json.load(open("'"$BACKUP_FILE"'")).get("items",[])))')"
  echo "[visual-fixtures] 备份完成，总条目数: $total"
}

# 等待 GC 物理删除指定条目
wait_for_deletion() {
  local name="$1"
  local max_wait=30
  local count=0
  while [ $count -lt $max_wait ]; do
    local code
    code="$(curl -s -o /dev/null -w "%{http_code}" -b "$COOKIES" "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries/$name" || true)"
    if [ "$code" = "404" ]; then
      return 0
    fi
    sleep 0.5
    count=$((count+1))
  done
  echo "[visual-fixtures WARN] 等待 $name GC 404 超时 (15s)" >&2
  return 1
}

# 清理所有 visual fixture
cmd_clean() {
  ensure_session
  local csrf
  csrf="$(csrf_token)"
  echo "[visual-fixtures] 扫描并清理所有 visual fixture..."
  local fixtures
  fixtures="$(curl -s -b "$COOKIES" "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries?size=1000" | python3 -c '
import json, sys
d = json.load(sys.stdin)
for it in d.get("items", []):
    if it.get("metadata", {}).get("labels", {}).get("yuejian.tuchuan.xyz/fixture") == "visual":
        print(it["metadata"]["name"])
')"

  for name in $fixtures; do
    echo "  正在删除 fixture: $name..."
    curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $csrf" -X DELETE "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries/$name" > /dev/null || true
    wait_for_deletion "$name" || true
  done
  echo "[visual-fixtures] Fixture 清理完毕"
}

# 恢复最初备份
cmd_restore() {
  ensure_session
  if [ ! -f "$BACKUP_FILE" ]; then
    echo "[visual-fixtures ERROR] 备份文件 $BACKUP_FILE 不存在，无法恢复！" >&2
    exit 1
  fi
  cmd_clean

  local csrf
  csrf="$(csrf_token)"

  echo "[visual-fixtures] 正在比对并恢复原始条目..."
  python3 -c '
import json, urllib.request, time

cookies = open("'"$COOKIES"'").read()
cookie_header = "; ".join([line.split("\t")[5] + "=" + line.split("\t")[6].strip() for line in cookies.splitlines() if not line.startswith("#") and "\t" in line])
csrf = "'"$csrf"'"

# 当前所有条目
req = urllib.request.Request("'"$BASE"'/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries?size=1000", headers={"Cookie": cookie_header})
curr_items = {it["metadata"]["name"]: it for it in json.loads(urllib.request.urlopen(req).read().decode())["items"]}

# 备份所有条目
backup_data = json.load(open("'"$BACKUP_FILE"'"))
orig_items = {it["metadata"]["name"]: it for it in backup_data.get("items", [])}

restored = 0
for name, orig in orig_items.items():
    if name not in curr_items:
        clean = {
            "apiVersion": orig["apiVersion"],
            "kind": orig["kind"],
            "metadata": {
                "name": orig["metadata"]["name"],
                "labels": orig["metadata"].get("labels", {})
            },
            "spec": orig["spec"]
        }
        body = json.dumps(clean).encode("utf-8")
        post_req = urllib.request.Request(
            "'"$BASE"'/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries",
            data=body,
            headers={
                "Cookie": cookie_header,
                "X-XSRF-TOKEN": csrf,
                "Content-Type": "application/json"
            },
            method="POST"
        )
        try:
            urllib.request.urlopen(post_req)
            restored += 1
        except Exception as e:
            print(f"恢复 {name} 失败: {e}")

print(f"恢复完成: 补充恢复了 {restored} 条条目")
'
  cmd_status
}

# 设置书本数 (0, 1, 20, 21, 22)
cmd_set_books() {
  local target_count="${1:-0}"
  ensure_session

  if [ ! -f "$BACKUP_FILE" ]; then
    cmd_backup
  fi

  local csrf
  csrf="$(csrf_token)"

  echo "[visual-fixtures] 设置书架书籍数量为: $target_count"

  # 获取当前所有 entry
  python3 -c '
import json, urllib.request, time, sys

target_count = int("'"$target_count"'")
cookies = open("'"$COOKIES"'").read()
cookie_header = "; ".join([line.split("\t")[5] + "=" + line.split("\t")[6].strip() for line in cookies.splitlines() if not line.startswith("#") and "\t" in line])
csrf = "'"$csrf"'"
base = "'"$BASE"'"

req = urllib.request.Request(f"{base}/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries?size=1000", headers={"Cookie": cookie_header})
curr_items = json.loads(urllib.request.urlopen(req).read().decode())["items"]

# 1. 删除所有现有条目
for it in curr_items:
    name = it["metadata"]["name"]
    del_req = urllib.request.Request(f"{base}/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries/{name}", headers={"Cookie": cookie_header, "X-XSRF-TOKEN": csrf}, method="DELETE")
    try:
        urllib.request.urlopen(del_req)
    except Exception:
        pass

# 等待 GC 清除
time.sleep(2.5)

# 2. 如果 target_count > 0，创建对应的 visual fixture
created = 0
for i in range(1, target_count + 1):
    name = f"e-visual-book-{i:03d}"
    doc = {
        "apiVersion": "yuejian.tuchuan.xyz/v1alpha1",
        "kind": "YuejianEntry",
        "metadata": {
            "name": name,
            "labels": {
                "yuejian.tuchuan.xyz/fixture": "visual"
            }
        },
        "spec": {
            "sourceId": f"visual-book-{i}",
            "sourceType": "BOOK",
            "title": f"测试书籍 {i:02d}",
            "author": f"作者 {i}",
            "coverUrl": "http://127.0.0.1:18090/images/logo.png",
            "readingState": "READING" if i % 2 == 1 else "FINISHED",
            "inShelf": True,
            "progressPercent": (i * 7) % 100,
            "readUpdatedAt": f"2026-10-24T{i%24:02d}:00:00Z"
        }
    }
    body = json.dumps(doc).encode("utf-8")
    post_req = urllib.request.Request(
        f"{base}/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries",
        data=body,
        headers={"Cookie": cookie_header, "X-XSRF-TOKEN": csrf, "Content-Type": "application/json"},
        method="POST"
    )
    urllib.request.urlopen(post_req)
    created += 1

print(f"[visual-fixtures] 成功创建了 {created} 本 visual fixture 书籍")
'
  cmd_status
}

# 创建 F07 封面四变体条目
cmd_f07_variants() {
  ensure_session
  local csrf
  csrf="$(csrf_token)"

  echo "[visual-fixtures] 创建 F07 封面四种变体条目..."

  local variants=(
    '{"name":"e-visual-f07-valid","title":"F07-1 有效封面","coverUrl":"http://127.0.0.1:18090/images/logo.png"}'
    '{"name":"e-visual-f07-missing","title":"F07-2 缺图封面","coverUrl":""}'
    '{"name":"e-visual-f07-404","title":"F07-3 坏图404","coverUrl":"http://127.0.0.1:18090/images/not-exist-404.png"}'
    '{"name":"e-visual-f07-invalid","title":"F07-4 非法协议","coverUrl":"javascript:alert(1)"}'
  )

  for v in "${variants[@]}"; do
    local name title cover
    name="$(echo "$v" | python3 -c 'import json,sys; print(json.load(sys.stdin)["name"])')"
    title="$(echo "$v" | python3 -c 'import json,sys; print(json.load(sys.stdin)["title"])')"
    cover="$(echo "$v" | python3 -c 'import json,sys; print(json.load(sys.stdin)["coverUrl"])')"

    local payload
    payload="$(python3 -c '
import json
doc = {
    "apiVersion": "yuejian.tuchuan.xyz/v1alpha1",
    "kind": "YuejianEntry",
    "metadata": {
        "name": "'"$name"'",
        "labels": {"yuejian.tuchuan.xyz/fixture": "visual"}
    },
    "spec": {
        "sourceId": "'"$name"'",
        "sourceType": "BOOK",
        "title": "'"$title"'",
        "author": "封面测试",
        "coverUrl": "'"$cover"'",
        "readingState": "READING",
        "inShelf": True,
        "progressPercent": 50,
        "readUpdatedAt": "2026-10-24T12:00:00Z"
    }
}
print(json.dumps(doc))
')"
    curl -s -b "$COOKIES" -H "X-XSRF-TOKEN: $csrf" -H "Content-Type: application/json" \
      -d "$payload" "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries" > /dev/null
    echo "  已创建: $name ($title)"
  done
  cmd_status
}

# 当前状态查询
cmd_status() {
  ensure_session
  curl -s -b "$COOKIES" "$BASE/apis/yuejian.tuchuan.xyz/v1alpha1/yuejianentries?size=1000" | python3 -c '
import json, sys
d = json.load(sys.stdin)
items = d.get("items", [])
total = len(items)
fixtures = [it for it in items if it.get("metadata", {}).get("labels", {}).get("yuejian.tuchuan.xyz/fixture") == "visual"]
in_shelf = [it for it in items if it.get("spec", {}).get("inShelf") is True]
print(f"[visual-fixtures STATUS] 条目总数: {total} | fixture数: {len(fixtures)} | 在架数(inShelf=true): {len(in_shelf)}")
'
}

case "${1:-status}" in
  backup)
    cmd_backup
    ;;
  clean)
    cmd_clean
    ;;
  restore)
    cmd_restore
    ;;
  set-books)
    cmd_set_books "${2:-0}"
    ;;
  f07-variants)
    cmd_f07_variants
    ;;
  status)
    cmd_status
    ;;
  *)
    echo "用法: $0 {backup|set-books <N>|f07-variants|clean|restore|status}" >&2
    exit 1
    ;;
esac
