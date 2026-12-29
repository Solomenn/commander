#!/bin/bash
# 把 prescript-watch.apk 装到手表。
# 插线：bash install.sh          （手表放在充电底座上，底座的 USB 线插 Mac）
# 无线：bash install.sh 手表IP   （手表的开发者选项里有 Wi-Fi 调试时才能用）
# adb 下载到临时文件夹，装完就删，不在 Mac 上留东西。
cd "$(dirname "$0")" || exit 1
IP="$1"
PKG=${PKG:-px.terminal}; APK=${APK:-prescript-watch.apk}      # timer/install.sh 借这个脚本装指令计时
if [ -z "$ADB" ]; then
  T=$(mktemp -d); trap '"$ADB" kill-server >/dev/null 2>&1; rm -rf "$T"' EXIT
  echo "正在下载 adb（谷歌官方，约 16 MB）"
  curl -fL -# -o "$T/a.zip" https://dl.google.com/android/repository/platform-tools-latest-darwin.zip && unzip -q "$T/a.zip" -d "$T" || { echo "adb 下载失败，检查网络后重跑"; exit 1; }
  ADB="$T/platform-tools/adb"
fi
"$ADB" start-server >/dev/null 2>&1

if [ -n "$IP" ]; then
  case "$IP" in *:*) ;; *) IP="$IP:5555";; esac
  echo "正在连接 $IP，手表上弹出询问时点允许"
  D="$IP"
else
  echo "正在找插着线的手表，手表上弹出“允许 USB 调试吗”时点确定（最多等 2 分钟）"
fi
SAID=""
for i in $(seq 1 60); do
  if [ -n "$IP" ]; then
    [ $((i % 5)) = 1 ] && "$ADB" connect "$IP" >/dev/null 2>&1
    S=$("$ADB" devices | awk -v d="$IP" '$1==d{print $2}')
  else
    # 只看插线的设备：编号里没有冒号，也不是模拟器
    L=$("$ADB" devices | awk 'NR>1 && NF>=2 && $1 !~ /:/ && $1 !~ /^emulator-/')
    if [ "$(printf '%s\n' "$L" | grep -c .)" -gt 1 ]; then echo "插着不止一台安卓设备，只留手表再重跑"; exit 1; fi
    D=$(printf '%s' "$L" | awk '{print $1}'); S=$(printf '%s' "$L" | awk '{print $2}')
  fi
  [ "$S" = device ] && OK=1 && break
  if [ "$S" = unauthorized ] && [ -z "$SAID" ]; then echo "找到手表了，请在手表上点确定"; SAID=1; fi
  sleep 2
done
if [ -z "$OK" ]; then
  if [ "$S" = unauthorized ]; then echo "手表没有点确定。把手表从底座上拿起再放回，弹窗出来点确定，然后重跑"
  elif [ -n "$IP" ]; then echo "没连上。Mac 和手表要在同一个 Wi-Fi；校园网不行就都连 iPhone 热点再试"
  else echo "没找到手表。看三处：手表的 USB 调试开着；手表在底座上放正、显示在充电；底座直接插 Mac，不经过扩展坞。都对还找不到，就是这条底座线只供电、不传数据"; fi
  exit 1
fi
R=$("$ADB" -s "$D" install -r "$APK" 2>&1); echo "$R"
case "$R" in *INSTALL_FAILED_UPDATE_INCOMPATIBLE*)
  if [ "$PKG" = px.terminal ]; then echo "手表上装的那一版签名不同，要先卸载它才能装新的。手表上的任务和 API Key 会清空，之后重新扫一次码、填一次 Key；记忆在 iPhone 上有副本，不会丢"
  else echo "手表上装的那一版签名不同，要先卸载它才能装新的"; fi
  printf "按回车继续，按 Ctrl+C 取消"; read -r _ </dev/tty || exit 1
  "$ADB" -s "$D" uninstall "$PKG"; R=$("$ADB" -s "$D" install -r "$APK" 2>&1); echo "$R";;
esac
case "$R" in *Success*) ;; *) false;; esac || { echo "安装失败，把上面这行英文发给 Claude"; exit 1; }
"$ADB" -s "$D" shell appops set $PKG SYSTEM_ALERT_WINDOW allow      # 指令到了能自己亮屏弹出来
"$ADB" -s "$D" shell dumpsys deviceidle whitelist +$PKG >/dev/null  # 熄屏后不断网
"$ADB" -s "$D" shell am start -n $PKG/.Main >/dev/null
[ "$PKG" = px.terminal ] && echo "装好了。用 iPhone 相机扫手表上的二维码" || echo "装好了"
