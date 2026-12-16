#!/bin/bash
# 不經 Gradle 的手動建置（aapt2 + kotlinc + d8 + apksigner）。
# 正常情況請用 Android Studio 或 ./gradlew assembleDebug；
# 本腳本是網路受限環境（Gradle 無法下載 plugin）時的備援，產出同樣是 debug 簽名 APK。
#
# 需要環境變數：
#   JAVA_HOME     JDK 17
#   ANDROID_HOME  Android SDK（platforms/android-34、build-tools/34.0.0）
#   KOTLINC       kotlinc 執行檔（預設從 PATH 找）
set -euo pipefail

export PATH="$JAVA_HOME/bin:$PATH"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
APP="$ROOT/app"
BUILD="$APP/build/manual"
ANDROID_JAR="$ANDROID_HOME/platforms/android-34/android.jar"
BUILD_TOOLS="$ANDROID_HOME/build-tools/34.0.0"
KOTLINC="${KOTLINC:-kotlinc}"
KOTLIN_STDLIB="$(dirname "$(dirname "$KOTLINC")")/lib/kotlin-stdlib.jar"
JAVAC="$JAVA_HOME/bin/javac"
KEYTOOL="$JAVA_HOME/bin/keytool"

rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"

echo "[1/6] aapt2 compile + link"
"$BUILD_TOOLS/aapt2" compile --dir "$APP/src/main/res" -o "$BUILD/compiled.zip"
# 原始 manifest 不寫 package（AGP 用 namespace）；aapt2 直連需要，暫時注入
sed 's/<manifest /<manifest package="com.annapet" /' \
    "$APP/src/main/AndroidManifest.xml" > "$BUILD/AndroidManifest.xml"
"$BUILD_TOOLS/aapt2" link \
    -o "$BUILD/unsigned.apk" \
    -I "$ANDROID_JAR" \
    --manifest "$BUILD/AndroidManifest.xml" \
    -A "$APP/src/main/assets" \
    --java "$BUILD/gen" \
    --custom-package com.annapet \
    --min-sdk-version 26 \
    --target-sdk-version 34 \
    --version-code 13 \
    --version-name 1.1.2 \
    "$BUILD/compiled.zip"

echo "[2/6] javac R.java"
find "$BUILD/gen" -name '*.java' > "$BUILD/r-sources.txt"
"$JAVAC" -encoding UTF-8 -cp "$ANDROID_JAR" -d "$BUILD/classes" @"$BUILD/r-sources.txt"

echo "[3/6] kotlinc"
"$KOTLINC" "$APP"/src/main/java/com/annapet/*.kt \
    -cp "$ANDROID_JAR:$BUILD/classes" \
    -d "$BUILD/classes" \
    -jvm-target 17

echo "[4/6] d8"
(cd "$BUILD/classes" && "$JAVA_HOME/bin/jar" cf "$BUILD/classes.jar" .)
"$BUILD_TOOLS/d8" --min-api 26 --lib "$ANDROID_JAR" \
    --output "$BUILD/dex" "$BUILD/classes.jar" "$KOTLIN_STDLIB"

echo "[5/6] 打包 + zipalign"
(cd "$BUILD/dex" && zip -q "$BUILD/unsigned.apk" classes.dex)
"$BUILD_TOOLS/zipalign" -f -p 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

echo "[6/6] debug 簽名"
# 固定 keystore（存專案外層，不隨 build 清除，確保可更新安裝）
KEYSTORE="$ROOT/../anna-pet-release.keystore"
if [ ! -f "$KEYSTORE" ]; then
    "$KEYTOOL" -genkeypair -keystore "$KEYSTORE" \
        -alias annapet -storepass annapet -keypass annapet \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Anna Pet,O=Anna,C=TW" >/dev/null 2>&1
fi
mkdir -p "$APP/build/outputs/apk/debug"
"$BUILD_TOOLS/apksigner" sign \
    --ks "$KEYSTORE" --ks-pass pass:annapet --key-pass pass:annapet \
    --out "$APP/build/outputs/apk/debug/app-debug.apk" \
    "$BUILD/aligned.apk"
"$BUILD_TOOLS/apksigner" verify "$APP/build/outputs/apk/debug/app-debug.apk"
echo "APK: $APP/build/outputs/apk/debug/app-debug.apk"
