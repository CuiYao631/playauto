#!/bin/sh
set -eu

if [ "$#" -gt 1 ]; then
    printf '用法：%s [输出 APK]\n' "$0" >&2
    exit 2
fi

project_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
"$project_dir/build-apk.sh"
apk="$project_dir/build/s111/AppleCarplay-S111.apk"
if [ "$#" -eq 1 ] && ! [ "$apk" -ef "$1" ]; then
    mkdir -p "$(dirname -- "$1")"
    cp "$apk" "$1"
    printf 'S111 APK: %s\n' "$1"
fi
