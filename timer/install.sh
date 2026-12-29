#!/bin/bash
# 把 prescript-timer.apk（指令计时）装到手表，插线、无线的用法和 watch/install.sh 一样。不动指令终端。
cd "$(dirname "$0")" || exit 1
PKG=px.timer APK="$PWD/prescript-timer.apk" bash ../watch/install.sh "$@"
