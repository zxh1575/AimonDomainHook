#!/bin/bash
# 一键编译 AimonDomainHook LSPosed 模块 -> ../AimonDomainHook.apk
# 个人配置（法务链接、签名口令）放在本地 local.properties，不进入公开仓库
set -e
cd "$(dirname "$0")"

SDK="${ANDROID_HOME:-/root/.codebuddy/artifact/2f8a7d30-9c21-4f0b-1d8b-628317489000/android-sdk}"
BT="$SDK/build-tools/34.0.0"
ANDROID_JAR="$SDK/platforms/android-34/android.jar"
XP_API="${XP_API:-./xposed-api-82.jar}"
STT_CP="./stt_jars/vosk-classes.jar:./stt_jars/jna-classes.jar"
OUT=./build
FINAL=../AimonDomainHook.apk

[ -f "$ANDROID_JAR" ] || { echo "缺少 Android SDK: $ANDROID_JAR"; exit 1; }
[ -f "$XP_API" ] || { echo "缺少 Xposed API jar: $XP_API"; exit 1; }
[ -f ./stt_jars/vosk-classes.jar ] || { echo "缺少 Vosk/JNA jar"; exit 1; }

rm -rf "$OUT"
mkdir -p "$OUT/gen/com/aimon/domainhook" "$OUT/obj" "$OUT/dex"

# 读取本地可选配置（local.properties 已加入 .gitignore）
read_prop() {
    [ -f ./local.properties ] || return 0
    sed -n "s/^$1=//p" ./local.properties | head -n 1
}
LEGAL_TERMS="$(read_prop legal.terms.url)"
LEGAL_PRIVACY="$(read_prop legal.privacy.url)"
LEGAL_THIRD="$(read_prop legal.third.url)"
CUSTOM_SERVER="$(read_prop custom.server.url)"
KS_PASS="${KEYSTORE_PASSWORD:-$(read_prop keystore.password)}"

echo "[1/7] 生成 BuildConfig..."
cat > "$OUT/gen/com/aimon/domainhook/BuildConfig.java" <<EOF
package com.aimon.domainhook;

/** 由 build.sh 根据本地 local.properties 生成，不包含在公开源码中 */
public final class BuildConfig {
    public static final String LEGAL_TERMS_URL = "${LEGAL_TERMS}";
    public static final String LEGAL_PRIVACY_URL = "${LEGAL_PRIVACY}";
    public static final String LEGAL_THIRD_URL = "${LEGAL_THIRD}";
    public static final String CUSTOM_SERVER_URL = "${CUSTOM_SERVER}";
}
EOF

echo "[2/7] 编译资源..."
"$BT/aapt2" compile --dir res -o "$OUT/res.zip"

echo "[3/7] 链接资源并生成 R.java..."
"$BT/aapt2" link -o "$OUT/base.apk" \
    -I "$ANDROID_JAR" \
    --manifest AndroidManifest.xml \
    --java "$OUT/gen" \
    -R "$OUT/res.zip" \
    --auto-add-overlay \
    --min-sdk-version 24 \
    --target-sdk-version 34

echo "[4/7] 编译 Java..."
javac -source 8 -target 8 \
    -bootclasspath "$ANDROID_JAR" \
    -cp "$XP_API:$STT_CP" \
    -d "$OUT/obj" \
    $(find src "$OUT/gen" -name "*.java")

echo "[5/7] dex 打包..."
"$BT/d8" --min-api 24 --lib "$ANDROID_JAR" \
    --output "$OUT/dex" \
    $(find "$OUT/obj" -name "*.class") \
    ./stt_jars/vosk-classes.jar ./stt_jars/jna-classes.jar

echo "[6/7] 组装 APK..."
(cd "$OUT/dex" && zip -q -u ../base.apk classes.dex)
# 离线 STT 模型与 native 库已分离到 ../AimonSTT-Pack.zip，按需导入，不打进 APK
zip -q -u "$OUT/base.apk" $(find assets -type f)
"$BT/zipalign" -p -f 4 "$OUT/base.apk" "$OUT/aligned.apk"

echo "[7/7] 签名..."
if [ ! -f ./module-release.jks ]; then
    if [ -z "$KS_PASS" ]; then
        KS_PASS="$(head -c 24 /dev/urandom | base64 | tr -d '\n')"
        echo "keystore.password=$KS_PASS" >> ./local.properties
        echo "已生成随机签名口令并写入本地 local.properties（不会提交到 Git）"
    fi
    keytool -genkeypair -v -keystore ./module-release.jks -alias aimonhook \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -storepass "$KS_PASS" -keypass "$KS_PASS" \
        -dname "CN=AimonDomainHook, OU=Personal, O=Personal, L=NA, ST=NA, C=CN" >/dev/null 2>&1
fi
if [ -z "$KS_PASS" ]; then
    echo "缺少签名口令：请在 local.properties 设置 keystore.password，或设置环境变量 KEYSTORE_PASSWORD"
    exit 1
fi
"$BT/apksigner" sign \
    --ks ./module-release.jks --ks-key-alias aimonhook \
    --ks-pass pass:"$KS_PASS" --key-pass pass:"$KS_PASS" \
    --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
    --out "$FINAL" "$OUT/aligned.apk"

echo "=== 校验 ==="
"$BT/apksigner" verify --verbose "$FINAL"
"$BT/aapt" dump badging "$FINAL" | grep -E "package:|application-label:|sdkVersion:|targetSdkVersion:"
echo "完成：$FINAL"
