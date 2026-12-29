#!/bin/bash
# 和 watch/build.sh 一样的做法；字体和签名用指令终端的那一份
set -e
cd "$(dirname "$0")"
BT=$ANDROID_HOME/build-tools/36.0.0; JAR=$ANDROID_HOME/platforms/android-30/android.jar
rm -rf out; mkdir -p out/gen out/cls out/assets
cp ../watch/assets/pixel.otf ../watch/assets/pixel-LICENSE.txt out/assets/
$BT/aapt2 compile --dir res -o out/res.zip
$BT/aapt2 link -o out/a.apk -I $JAR --manifest AndroidManifest.xml -A out/assets --java out/gen out/res.zip
javac -nowarn -encoding UTF-8 -source 8 -target 8 -bootclasspath $JAR -classpath $BT/core-lambda-stubs.jar -d out/cls $(find src out/gen -name '*.java') 2>&1 | grep -v 'JAVA_\|^Note\|^warning\|warnings\?$' || true
$BT/d8 --release --lib $JAR --min-api 28 --output out $(find out/cls -name '*.class')
(cd out && zip -q a.apk classes.dex)
$BT/zipalign -f 4 out/a.apk out/b.apk
$BT/apksigner sign --ks ../watch/sign.jks --ks-pass pass:prescript --out prescript-timer.apk out/b.apk
ls -l prescript-timer.apk
