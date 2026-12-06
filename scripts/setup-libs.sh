#!/usr/bin/env bash
# Linux / macOS 版的前置 jar 准备脚本，对应 scripts/setup-libs.ps1。
#
# 用法： ./scripts/setup-libs.sh [mods 目录]
#        默认目录是 ~/.minecraft/mods；也可以指向某个实例的 mods 文件夹。
#
# 仓库不附带前置模组（cat_jam / Net Music）的 jar，编译时直接从 libs/ 里读，
# 所以新克隆下来必须先跑一次这个脚本。
set -euo pipefail

MODS_DIR="${1:-$HOME/.minecraft/mods}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
LIBS="$ROOT/libs"
mkdir -p "$LIBS"

copy_required() {
    local pattern="$1" target="$2" found
    # shellcheck disable=SC2086
    found="$(find "$MODS_DIR" -maxdepth 1 -type f -name "$pattern" 2>/dev/null | sort | tail -n 1 || true)"
    if [ -z "$found" ]; then
        echo "在 '$MODS_DIR' 里找不到匹配 '$pattern' 的 jar。请把参数指向装了前置模组的 mods 目录。" >&2
        exit 1
    fi
    cp -f "$found" "$LIBS/$target"
    echo "已复制: $(basename "$found") -> libs/$target"
}

copy_required "cat_jam-*.jar" "cat_jam-1.3.1.jar"
copy_required "netmusic-*.jar" "netmusic-1.5.2.jar"

echo "libs/ 准备完成，可以运行 ./gradlew build"
