#!/usr/bin/env bash
# Build 作业打印助手 v3.4 APK with local JDK + Android SDK only.
# Signing key lives outside this folder; password read from a private file.
set -euo pipefail
cd "$(dirname "$0")"

JDK="$HOME/workspace/tools/jdk"
SDK="$HOME/workspace/tools/android-sdk"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
KEYSTORE="${HOMEWORKPRINT_KEYSTORE:-$HOME/.homeworkprint-signing/homeworkprint-release.jks}"
PASS_FILE="${HOMEWORKPRINT_KEYSTORE_PASS_FILE:-$HOME/.homeworkprint-signing/keystore-password.txt}"
OUT="${HOMEWORKPRINT_OUT:-$HOME/workspace/your_files/homework-print-v3.4.apk}"
export PATH="$JDK/bin:$PATH"

rm -rf build/classes build/dex build/apk
mkdir -p build/classes build/dex build/apk

echo "== compile =="
"$JDK/bin/javac" -encoding UTF-8 -source 8 -target 8 \
  -bootclasspath "$ANDROID_JAR" -classpath "$ANDROID_JAR" \
  -d build/classes \
  $(find src -name '*.java')

echo "== dex =="
"$BT/d8" --release --lib "$ANDROID_JAR" --output build/dex \
  $(find build/classes -name '*.class')

echo "== package =="
"$BT/aapt2" compile --dir res -o build/apk/res.zip
"$BT/aapt2" link -o build/apk/unsigned.apk \
  -I "$ANDROID_JAR" --manifest AndroidManifest.xml build/apk/res.zip \
  --min-sdk-version 24 --target-sdk-version 28 \
  --version-code 17 --version-name 3.4
cd build/dex && zip -q ../apk/unsigned.apk classes.dex && cd ../..

echo "== align + sign =="
"$BT/zipalign" -f 4 build/apk/unsigned.apk build/apk/aligned.apk
"$BT/apksigner" sign \
  --ks "$KEYSTORE" --ks-key-alias homeworkprint \
  --ks-pass "file:$PASS_FILE" --key-pass "file:$PASS_FILE" \
  --out "$OUT" build/apk/aligned.apk

echo "== verify =="
"$BT/apksigner" verify --print-certs "$OUT" | head -3
"$BT/aapt" dump badging "$OUT" | head -3
ls -l "$OUT"
sha256sum "$OUT"
