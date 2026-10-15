#!/usr/bin/env bash
# 优雅停止 T01 隔离 Halo 2.26.1 测试实例。
#
# 只用 PID 文件里记录的进程，绝不按进程名批量 kill，避免误伤生产实例。
#
# 用法：  scripts/halo-test-stop.sh
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_ROOT="$(cd "$SCRIPT_DIR/.." && pwd)"
PID_FILE="$PROJECT_ROOT/.local/halo-2.26.1/halo.pid"

if [ ! -f "$PID_FILE" ]; then
  echo "[halo-test-stop] 没有 PID 文件（${PID_FILE}），实例未在运行。"
  exit 0
fi

PID="$(cat "$PID_FILE")"
if ! kill -0 "$PID" 2>/dev/null; then
  echo "[halo-test-stop] PID $PID 已不存在，清理 PID 文件。"
  rm -f "$PID_FILE"
  exit 0
fi

echo "[halo-test-stop] 发送 SIGTERM 给 PID $PID"
kill "$PID"
for i in $(seq 1 60); do
  if ! kill -0 "$PID" 2>/dev/null; then
    echo "[halo-test-stop] 已优雅退出（${i}s）。"
    rm -f "$PID_FILE"
    exit 0
  fi
  sleep 1
done

echo "[halo-test-stop] 60 秒未退出，发送 SIGKILL"
kill -9 "$PID" || true
rm -f "$PID_FILE"
