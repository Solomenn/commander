#!/bin/bash
# 不用 gradle：aapt2 打资源 → javac 编译 → d8 转 dex → 对齐签名
set -e
cd "$(dirname "$0")"
BT=$ANDROID_HOME/build-tools/36.0.0; JAR=$ANDROID_HOME/platforms/android-30/android.jar
rm -rf out; mkdir -p out/gen out/cls
$BT/aapt2 compile --dir res -o out/res.zip
$BT/aapt2 link -o out/a.apk -I $JAR --manifest AndroidManifest.xml -A assets --java out/gen out/res.zip
javac -nowarn -encoding UTF-8 -source 8 -target 8 -bootclasspath $JAR -classpath $BT/core-lambda-stubs.jar -d out/cls $(find src out/gen -name '*.java') 2>&1 | grep -v 'JAVA_\|^Note\|^warning\|warnings\?$' || true
$BT/d8 --release --lib $JAR --min-api 28 --output out $(find out/cls -name '*.class')
(cd out && zip -q a.apk classes.dex)
$BT/zipalign -f 4 out/a.apk out/b.apk
[ -f sign.jks ] || keytool -genkeypair -keystore sign.jks -storepass prescript -alias px -keyalg RSA -keysize 2048 -validity 20000 -dname CN=prescript
$BT/apksigner sign --ks sign.jks --ks-pass pass:prescript --out prescript-watch.apk out/b.apk
ls -l prescript-watch.apk
