#!/usr/bin/env sh
# 构建 GMS Free LSPosed 模块 APK（javac + d8 + aapt2 + zipalign + apksigner）
# 所有工具路径可用同名环境变量覆盖。
set -e

MODDIR=$(cd "$(dirname "$0")" && pwd)
ENGINE=${ENGINE:-/data/user/0/app.kxxy/files/engine}
ANDROID_JAR=${ANDROID_JAR:-$ENGINE/share/java/android.jar}
XPOSED_API=${XPOSED_API:-/data/user/0/app.kxxy/files/kxxy-home/开发一个新app/hwhook/app/libs/api-82.jar}
JAVAC=${JAVAC:-$ENGINE/lib/jvm/java-21-openjdk/bin/javac}
KEYTOOL=${KEYTOOL:-$ENGINE/lib/jvm/java-21-openjdk/bin/keytool}
D8=${D8:-$ENGINE/bin/d8}
AAPT2=${AAPT2:-$ENGINE/bin/aapt2}
ZIPALIGN=${ZIPALIGN:-$ENGINE/bin/zipalign}
APKSIGNER=${APKSIGNER:-$ENGINE/bin/apksigner}
KS=$MODDIR/gmsfree.keystore

[ -f "$XPOSED_API" ] || { echo "缺 Xposed API: $XPOSED_API" >&2; exit 2; }
[ -f "$ANDROID_JAR" ] || { echo "缺 android.jar: $ANDROID_JAR" >&2; exit 2; }
if [ ! -f "$KS" ]; then
  "$KEYTOOL" -genkeypair -keystore "$KS" -storepass android -keypass android \
    -alias androiddebugkey -dname "CN=Android Debug,O=Android,C=US" \
    -keyalg RSA -keysize 2048 -validity 10000 >/dev/null
fi

cd "$MODDIR"
rm -rf classes build
mkdir -p classes build/apk/assets

echo "[1/5] javac"
find src -name '*.java' > build/sources.txt
"$JAVAC" -source 8 -target 8 -encoding UTF-8 -Xlint:-options \
  -classpath "$XPOSED_API:$ANDROID_JAR" -d classes @build/sources.txt

echo "[2/5] d8 -> classes.dex"
"$D8" --min-api 26 --lib "$ANDROID_JAR" --output build \
  $(find classes -name '*.class')

echo "[3/5] aapt2 compile/link"
"$AAPT2" compile --dir res -o build/res.zip
"$AAPT2" link -o build/base.apk --manifest AndroidManifest.xml \
  -I "$ANDROID_JAR" build/res.zip

echo "[4/5] 组装 + 对齐"
( cd build/apk && unzip -q ../base.apk && cp ../classes.dex . \
  && cp "$MODDIR/assets/xposed_init" assets/ )
( cd build/apk && zip -q -r ../unsigned.apk . )
"$ZIPALIGN" -f 4 build/unsigned.apk build/aligned.apk

echo "[5/5] 签名"
OUT=$MODDIR/build/GMSFree.apk
"$APKSIGNER" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --out "$OUT" build/aligned.apk

"$APKSIGNER" verify --verbose "$OUT" | grep -E 'Verifies|Verified using' || true
ls -l "$OUT"
sha256sum "$OUT"
echo "完成: $OUT"
