#!/usr/bin/env bash
set -euo pipefail

DIR="$(cd -- "$(dirname -- "$0")" && pwd)"
cd "$DIR"

SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
BUILD_TOOLS="$SDK/build-tools/36.0.0"
PLATFORM="$SDK/platforms/android-35/android.jar"

AAPT2="$BUILD_TOOLS/aapt2"
D8="$BUILD_TOOLS/d8"
ZIPALIGN="$BUILD_TOOLS/zipalign"
APKSIGNER="$BUILD_TOOLS/apksigner"

OUT="$DIR/build"
rm -rf "$OUT/gen" "$OUT/obj" "$OUT/dex" "$OUT/res.zip" "$OUT/unsigned.apk" "$OUT/aligned.apk"
mkdir -p "$OUT/gen" "$OUT/obj" "$OUT/dex"

echo "[1/5] Compiling resources with aapt2..."
"$AAPT2" compile --dir "$DIR/res" -o "$OUT/res.zip"
"$AAPT2" link \
  -I "$PLATFORM" \
  --manifest "$DIR/AndroidManifest.xml" \
  -A "$DIR/assets" \
  --java "$OUT/gen" \
  --min-sdk-version 28 \
  --target-sdk-version 28 \
  -o "$OUT/unsigned.apk" \
  "$OUT/res.zip"

echo "[2/5] Compiling Java sources..."
find "$DIR/src" "$OUT/gen" -name "*.java" > "$OUT/sources.txt"
javac --release 11 -encoding UTF-8 -classpath "$PLATFORM" -d "$OUT/obj" @"$OUT/sources.txt"

echo "[3/5] Converting bytecode to DEX with d8..."
find "$OUT/obj" -name "*.class" > "$OUT/classes.txt"
"$D8" --min-api 28 --lib "$PLATFORM" --output "$OUT/dex" @"$OUT/classes.txt"

(cd "$OUT/dex" && zip -q "$OUT/unsigned.apk" classes.dex)

echo "[4/5] Aligning APK..."
"$ZIPALIGN" -f 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

KEYSTORE="$DIR/release.jks"
KS_PASS="${JMGO_KS_PASS:-jmgo_n3_control_local}"
if [ ! -f "$KEYSTORE" ]; then
  echo "[4.5/5] Generating signing keystore..."
  keytool -genkeypair \
    -keystore "$KEYSTORE" \
    -storepass "$KS_PASS" \
    -keypass "$KS_PASS" \
    -alias n3control \
    -keyalg RSA \
    -keysize 2048 \
    -validity 10000 \
    -dname "CN=JMGO N3 Control, O=Local, C=UA"
fi

echo "[5/5] Signing APK..."
"$APKSIGNER" sign \
  --ks "$KEYSTORE" \
  --ks-pass "pass:$KS_PASS" \
  --key-pass "pass:$KS_PASS" \
  --out "$OUT/JMGO-N3-Control.apk" \
  "$OUT/aligned.apk"

rm -rf "$OUT/gen" "$OUT/obj" "$OUT/dex" "$OUT/res.zip" "$OUT/unsigned.apk" "$OUT/aligned.apk" "$OUT/sources.txt" "$OUT/classes.txt"
ls -lh "$OUT/JMGO-N3-Control.apk"
echo "Build complete: $OUT/JMGO-N3-Control.apk"
