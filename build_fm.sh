#!/bin/bash
# 构建双屏文件管理器 APK（独立项目 fm/，不依赖 Gradle）
set -e

ROOT="$(cd "$(dirname "$0")" && pwd)"
cd "$ROOT"

SDK="tools/android-sdk"
JDK="$ROOT/tools/jdk"
PLATFORM="$SDK/platforms/android-34/android.jar"
BUILD="fm/build"

BT="$(ls -d "$SDK"/build-tools/*/ 2>/dev/null | sort -V | tail -1)"
BT="${BT%/}"
if [ -z "$BT" ]; then echo "missing build-tools"; exit 1; fi
if [ ! -f "$PLATFORM" ]; then echo "missing platform android-34"; exit 1; fi

export JAVA_HOME="$JDK"

rm -rf "$BUILD"
mkdir -p "$BUILD/classes" "$BUILD/dex" "$BUILD/gen"

echo "== aapt2 compile res"
"$BT/aapt2.exe" compile --dir fm/res -o "$BUILD/res.zip"

echo "== aapt2 link"
"$BT/aapt2.exe" link \
  --manifest "fm/AndroidManifest.xml" \
  -I "$PLATFORM" \
  --min-sdk-version 29 \
  -A fm/assets \
  -R "$BUILD/res.zip" \
  --target-sdk-version 34 \
  --version-code 56 \
  --version-name "1.55" \
  --java "$BUILD/gen" \
  -o "$BUILD/base.apk"

echo "== javac"
find fm/src -name '*.java' > "$BUILD/sources.txt"
find "$BUILD/gen" -name '*.java' >> "$BUILD/sources.txt"
"$JDK/bin/javac.exe" -encoding UTF-8 -source 8 -target 8 \
  -bootclasspath "$PLATFORM" -classpath "$PLATFORM" \
  -d "$BUILD/classes" @"$BUILD/sources.txt"

echo "== d8"
find "$BUILD/classes" -name '*.class' > "$BUILD/classes.txt"
"$BT/d8.bat" --release --min-api 29 --lib "$PLATFORM" \
  --output "$BUILD/dex" @"$BUILD/classes.txt"

echo "== package"
python - "$BUILD/base.apk" "$BUILD/dex/classes.dex" "$BUILD/withdex.apk" <<'PY'
import sys, zipfile
src, dex, out = sys.argv[1], sys.argv[2], sys.argv[3]
zin = zipfile.ZipFile(src)
zout = zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED)
for item in zin.infolist():
    zout.writestr(item, zin.read(item.filename))
zout.writestr('classes.dex', open(dex, 'rb').read())
zout.close()
print('packaged', out)
PY

echo "== zipalign"
"$BT/zipalign.exe" -f -p 4 "$BUILD/withdex.apk" "$BUILD/aligned.apk"

echo "== sign"
if [ ! -f "tools/debug.keystore" ]; then
  "$JDK/bin/keytool.exe" -genkeypair -keystore "tools/debug.keystore" \
    -alias androiddebugkey -storepass android -keypass android \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=Android Debug,O=Android,C=US" >/dev/null 2>&1
fi
"$BT/apksigner.bat" sign --ks "tools/debug.keystore" \
  --ks-pass pass:android --key-pass pass:android \
  --out "DualFile.apk" "$BUILD/aligned.apk"

ls -lh "DualFile.apk"
echo "OK"
