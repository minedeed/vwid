#!/usr/bin/env bash
set -euo pipefail

# Build AmapClusterBridge.apk from source without Gradle.
# Usage:
#   JAVA_HOME=/path/to/jdk17 ANDROID_BUILD_TOOLS=/path/to/build-tools/30.0.3 ANDROID_JAR=/path/to/platforms/android-28/android.jar ./build.sh

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
OUT="$SCRIPT_DIR/build"
BT="${ANDROID_BUILD_TOOLS:?Please set ANDROID_BUILD_TOOLS (directory containing aapt2, d8, zipalign, apksigner)}"
AJAR="${ANDROID_JAR:?Please set ANDROID_JAR (path to android-28 android.jar)}"
KS="${KEYSTORE_PATH:-$SCRIPT_DIR/local-debug.keystore}"
KS_PASS="${KEYSTORE_PASS:-vwidbridge}"

rm -rf "$OUT" && mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/apk"

javac --release 8 -cp "$AJAR" -d "$OUT/classes" \
  "$SCRIPT_DIR"/src/com/vwid/amapbridge/*.java

"$BT/d8" --min-api 21 --lib "$AJAR" --output "$OUT/dex" \
  $(find "$OUT/classes" -name "*.class")

"$BT/aapt2" link -I "$AJAR" \
  --manifest "$SCRIPT_DIR/AndroidManifest.xml" \
  -o "$OUT/apk/unsigned.apk"

(cd "$OUT/dex" && zip -q "$OUT/apk/unsigned.apk" classes.dex)
"$BT/zipalign" -f 4 "$OUT/apk/unsigned.apk" "$OUT/apk/aligned.apk"

if [ ! -f "$KS" ]; then
  keytool -genkeypair -v -keystore "$KS" -storepass "$KS_PASS" -keypass "$KS_PASS" \
    -alias vwid -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=VWID AmapBridge, OU=VWID, O=VWID, L=CN, ST=CN, C=CN"
fi

"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --ks-key-alias vwid --out "$SCRIPT_DIR/AmapClusterBridge.apk" "$OUT/apk/aligned.apk"
"$BT/apksigner" verify "$SCRIPT_DIR/AmapClusterBridge.apk"
echo "Built: $SCRIPT_DIR/AmapClusterBridge.apk"
