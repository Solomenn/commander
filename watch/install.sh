#!/bin/bash
# 把 prescript-watch.apk 装到手表。用法：bash install.sh 手表IP
# adb 下载到临时文件夹，装完就删，不在 Mac 上留东西。
cd "$(dirname "$0")" || exit 1
IP="$1"
[ -n "$IP" ] || read -r -p "手表的 IP（手表 Wi-Fi 调试页面上显示的，例如 192.168.1.8）: " IP
case "$IP" in *:*) ;; *) IP="$IP:5555";; esac
if [ -z "$ADB" ]; then
  T=$(mktemp -d); trap '"$ADB" kill-server >/dev/null 2>&1; rm -rf "$T"' EXIT
  echo "正在下载 adb（谷歌官方，约 15 MB）"
  curl -fL -# -o "$T/a.zip" https://dl.google.com/android/repository/platform-tools-latest-darwin.zip && unzip -q "$T/a.zip" -d "$T" || { echo "adb 下载失败，检查网络后重跑"; exit 1; }
  ADB="$T/platform-tools/adb"
fi
echo "正在连接 $IP，手表上弹出询问时点允许"
"$ADB" connect "$IP"
for i in $(seq 1 30); do [ "$("$ADB" -s "$IP" get-state 2>/dev/null)" = device ] && OK=1 && break; sleep 2; [ $((i % 5)) = 0 ] && "$ADB" connect "$IP" >/dev/null; done
[ -n "$OK" ] || { echo "没连上。Mac 和手表要在同一个 Wi-Fi；校园网不行就都连 iPhone 热点再试"; exit 1; }
"$ADB" -s "$IP" install -r prescript-watch.apk || { echo "安装失败，把上面这行英文发给 Claude"; exit 1; }
"$ADB" -s "$IP" shell appops set px.terminal SYSTEM_ALERT_WINDOW allow      # 指令到了能自己亮屏弹出来
"$ADB" -s "$IP" shell dumpsys deviceidle whitelist +px.terminal >/dev/null  # 熄屏后不断网
"$ADB" -s "$IP" shell am start -n px.terminal/.Main >/dev/null
echo "装好了。用 iPhone 相机扫手表上的二维码"
