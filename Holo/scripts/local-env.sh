#!/usr/bin/env bash
# 本机受限环境统一环境变量。
#
# 背景：本开发机的真实 HOME（HOME）在沙箱中不可写，
# Gradle / pnpm / Node 等工具默认往 HOME 写缓存并因此直接失败
# （实测：gradle --version 报 "Could not initialize native services"，
#  pnpm dlx 报 "EPERM: mkdir 'HOME/Library/Caches/pnpm/dlx/...'"）。
# 因此把 HOME 与全部 XDG 目录重定向到工程内被 .gitignore 排除的 .local/ 下。
#
# 用法：  source scripts/local-env.sh
set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

export HOME="$PROJECT_ROOT/.local/tools/home"
export XDG_CACHE_HOME="$HOME/.cache"
export XDG_CONFIG_HOME="$HOME/.config"
export XDG_DATA_HOME="$HOME/.local/share"
export XDG_STATE_HOME="$HOME/.local/state"
export GRADLE_USER_HOME="$PROJECT_ROOT/.local/tools/gradle-home"

# Gradle 工具链 / Halo 运行时使用的 JDK 21（本机自备，见 docs/versions.md）
JDK_HOME="$PROJECT_ROOT/.local/tools/jdk21/Contents/Home"
if [ -x "$JDK_HOME/bin/java" ]; then
  export JAVA_HOME="$JDK_HOME"
  export PATH="$JAVA_HOME/bin:$PATH"
fi

mkdir -p "$XDG_CACHE_HOME" "$XDG_CONFIG_HOME" "$XDG_DATA_HOME" "$XDG_STATE_HOME" "$GRADLE_USER_HOME"

echo "PROJECT_ROOT=$PROJECT_ROOT"
echo "HOME=$HOME"
echo "GRADLE_USER_HOME=$GRADLE_USER_HOME"
echo "JAVA_HOME=${JAVA_HOME:-<unset>}"
