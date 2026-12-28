#!/usr/bin/env bash
set -euo pipefail

# Build script for VW ID. ICAS3 (2995) Soda Music (com.luna.music.car) zero-root relay patch.
#
# Usage:
#   ./build.sh [path/to/orig-soda.apk]
#
# Optional environment variables:
#   ANDROID_JAR   Path to Android SDK android.jar (API 28+)
#   D8            Path to d8 binary
#   ZIPALIGN      Path to zipalign binary
#   APKSIGNER     Path to apksigner binary
#   APKTOOL_JAR   Path to apktool.jar (v2.9+ / v3.x)
#   JAVA_HOME     Path to JDK 11/17+
#   KEYSTORE      Path to signing keystore (.jks, auto-generated if absent)
#   OUT_APK       Output APK path (default: ./soda-music-vw-relay.apk)

DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_PARENT="$(cd "$DIR/../.." && pwd)"

# Auto-detect bundled android-toolchain if present
BUNDLED_TC="${TOOLCHAIN_DIR:-$REPO_PARENT/tools/android-toolchain}"
if [ -z "${JAVA_HOME:-}" ] && [ -d "$BUNDLED_TC/jdk-17.0.21.1+2" ]; then
    export JAVA_HOME="$BUNDLED_TC/jdk-17.0.21.1+2"
fi
if [ -n "${JAVA_HOME:-}" ]; then
    export PATH="$JAVA_HOME/bin:$PATH"
fi

JAVA="${JAVA:-$(command -v java || true)}"
JAVAC="${JAVAC:-$(command -v javac || true)}"
KEYTOOL="${KEYTOOL:-$(command -v keytool || true)}"

# Auto-detect Android SDK / build-tools
pick_first() {
    for p in "$@"; do
        if [ -n "$p" ] && [ -e "$p" ]; then
            echo "$p"
            return 0
        fi
    done
    return 1
}

ANDROID_JAR="${ANDROID_JAR:-$(pick_first \
    "$BUNDLED_TC/android-9/android.jar" \
    "${ANDROID_HOME:-}/platforms/android-28/android.jar" \
    "${ANDROID_HOME:-}/platforms/android-30/android.jar" \
    "${ANDROID_HOME:-}/platforms/android-33/android.jar" \
    "${ANDROID_SDK_ROOT:-}/platforms/android-28/android.jar" || true)}"

LATEST_BT=""
for sdk in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}"; do
    if [ -n "$sdk" ] && [ -d "$sdk/build-tools" ]; then
        LATEST_BT="$(ls -d "$sdk/build-tools"/* 2>/dev/null | sort -V | tail -n 1 || true)"
        [ -n "$LATEST_BT" ] && break
    fi
done

D8="${D8:-$(pick_first "$BUNDLED_TC/android-11/d8" "${LATEST_BT:+$LATEST_BT/d8}" "$(command -v d8 || true)" || true)}"
ZIPALIGN="${ZIPALIGN:-$(pick_first "$BUNDLED_TC/android-11/zipalign" "${LATEST_BT:+$LATEST_BT/zipalign}" "$(command -v zipalign || true)" || true)}"
APKSIGNER="${APKSIGNER:-$(pick_first "$BUNDLED_TC/android-11/apksigner" "${LATEST_BT:+$LATEST_BT/apksigner}" "$(command -v apksigner || true)" || true)}"
APKTOOL_JAR="${APKTOOL_JAR:-$(pick_first "$REPO_PARENT/tools/smali/apktool.jar" "$DIR/apktool.jar" || true)}"

ORIG_APK="${1:-${ORIG_APK:-$DIR/orig-soda.apk}}"
OUT_APK="${OUT_APK:-$DIR/soda-music-vw-relay.apk}"
KEYSTORE="${KEYSTORE:-$DIR/soda-relay.jks}"
WORK="$DIR/.build"

for need in JAVA JAVAC KEYTOOL ANDROID_JAR D8 ZIPALIGN APKSIGNER APKTOOL_JAR; do
    if [ -z "${!need}" ] || [ ! -e "${!need}" ]; then
        echo "ERROR: Required tool/file '$need' not found (value='${!need}')." >&2
        echo "Hint: set ANDROID_HOME, JAVA_HOME, and APKTOOL_JAR (download apktool.jar from https://github.com/iBotPeaches/Apktool/releases)." >&2
        exit 1
    fi
done

if [ ! -f "$ORIG_APK" ]; then
    echo "ERROR: Original Soda Music APK not found at: $ORIG_APK" >&2
    echo "Hint: pull it from your head unit via:" >&2
    echo "  APK_PATH=\$(adb shell pm path com.luna.music.car | head -n1 | cut -d: -f2 | tr -d '\\r')" >&2
    echo "  adb pull \"\$APK_PATH\" \"$DIR/orig-soda.apk\"" >&2
    exit 1
fi

rm -rf "$WORK"
mkdir -p "$WORK/classes" "$WORK/dex5" "$WORK/dex3only"

echo "=== 1. Compile LocalMediaRelay + SignatureSpoof -> classes5.dex ==="
"$JAVAC" -source 1.8 -target 1.8 -encoding UTF-8 \
    -classpath "$ANDROID_JAR" \
    -d "$WORK/classes" \
    "$DIR/src/com/vwid/sodaproxy/LocalMediaRelay.java" \
    "$DIR/src/com/vwid/sodaproxy/SignatureSpoof.java"

"$D8" --min-api 24 --lib "$ANDROID_JAR" --output "$WORK/dex5" \
    "$WORK/classes/com/vwid/sodaproxy/"*.class
mv "$WORK/dex5/classes.dex" "$WORK/classes5.dex"
ls -lh "$WORK/classes5.dex"

echo "=== 2. Baksmali classes3.dex & hook DataLoaderHelper + CustomApplication ==="
unzip -qo "$ORIG_APK" classes3.dex -d "$WORK/dex3only"
mv "$WORK/dex3only/classes3.dex" "$WORK/dex3only/classes.dex"
(cd "$WORK/dex3only" && zip -q0 mini.apk classes.dex)

"$JAVA" -jar "$APKTOOL_JAR" d -r -f "$WORK/dex3only/mini.apk" -o "$WORK/smali3"

python3 - "$WORK/smali3/smali/com/ss/ttvideoengine/DataLoaderHelper.smali" \
          "$WORK/smali3/smali/com/luna/music/car/CustomApplication.smali" <<'PY'
import sys

dl_path, app_path = sys.argv[1], sys.argv[2]

# 1. Hook DataLoaderHelper._removeRepeatUrls
text = open(dl_path, "r", encoding="utf-8").read()
start = text.find(".method private _removeRepeatUrls([Ljava/lang/String;)[Ljava/lang/String;")
if start < 0:
    raise SystemExit("ERROR: _removeRepeatUrls not found")
end = text.find(".end method", start)
body = text[start:end]

target = "    :cond_5\n    :goto_3\n    return-object p1"
if target not in body:
    raise SystemExit("ERROR: expected return block not found in _removeRepeatUrls")

hook = (
    "    :cond_5\n"
    "    :goto_3\n"
    "    invoke-static {p1}, Lcom/vwid/sodaproxy/LocalMediaRelay;->rewriteUrls([Ljava/lang/String;)[Ljava/lang/String;\n"
    "    move-result-object p1\n"
    "    return-object p1"
)
open(dl_path, "w", encoding="utf-8").write(text[:start] + body.replace(target, hook, 1) + text[end:])
print("Patched DataLoaderHelper._removeRepeatUrls cleanly.")

# 2. Hook CustomApplication.attachBaseContext to install SignatureSpoof before any SDK initializes
app_text = open(app_path, "r", encoding="utf-8").read()
app_target = (
    ".method protected attachBaseContext(Landroid/content/Context;)V\n"
    "    .locals 0\n"
)
if app_target not in app_text:
    raise SystemExit("ERROR: CustomApplication.attachBaseContext not found")
app_hook = (
    ".method protected attachBaseContext(Landroid/content/Context;)V\n"
    "    .locals 0\n\n"
    "    invoke-static {p1}, Lcom/vwid/sodaproxy/SignatureSpoof;->install(Landroid/content/Context;)V\n"
)
open(app_path, "w", encoding="utf-8").write(app_text.replace(app_target, app_hook, 1))
print("Patched CustomApplication.attachBaseContext cleanly.")
PY

echo "=== 3. Reassemble classes3.dex ==="
"$JAVA" -jar "$APKTOOL_JAR" b "$WORK/smali3" -o "$WORK/mini-patched.apk"
unzip -qo "$WORK/mini-patched.apk" classes.dex -d "$WORK"
mv "$WORK/classes.dex" "$WORK/classes3.dex"
ls -lh "$WORK/classes3.dex"

echo "=== 4. Repackage APK preserving exact entry compression (Stored .so & resources.arsc) ==="
python3 - "$ORIG_APK" "$WORK/classes3.dex" "$WORK/classes5.dex" "$WORK/unsigned.apk" <<'PY'
import sys, zipfile

orig_path, dex3_path, dex5_path, out_path = sys.argv[1:5]
dex3_bytes = open(dex3_path, "rb").read()
dex5_bytes = open(dex5_path, "rb").read()

with zipfile.ZipFile(orig_path, "r") as zin, zipfile.ZipFile(out_path, "w") as zout:
    for info in zin.infolist():
        name = info.filename
        if name.startswith("META-INF/") and (
            name.endswith(".SF") or name.endswith(".RSA") or name.endswith(".DSA")
            or name.endswith(".EC") or name == "META-INF/MANIFEST.MF"
        ):
            continue
        new_info = zipfile.ZipInfo(name, date_time=info.date_time)
        new_info.compress_type = info.compress_type
        new_info.external_attr = info.external_attr
        if name == "classes3.dex":
            zout.writestr(new_info, dex3_bytes, compress_type=zipfile.ZIP_DEFLATED)
        else:
            zout.writestr(new_info, zin.read(name), compress_type=info.compress_type)
    d5_info = zipfile.ZipInfo("classes5.dex", date_time=(1981, 1, 1, 1, 1, 0))
    zout.writestr(d5_info, dex5_bytes, compress_type=zipfile.ZIP_DEFLATED)

print("Repackaged ->", out_path)
PY

echo "=== 5. Zipalign (-p 4 for 4096-byte .so alignment) & Sign ==="
"$ZIPALIGN" -f -p 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"

if [ ! -f "$KEYSTORE" ]; then
    "$KEYTOOL" -genkeypair -v \
        -keystore "$KEYSTORE" \
        -storepass sodarelay -keypass sodarelay \
        -alias sodarelay \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=VWID SodaRelay, O=VWID, C=CN"
fi

"$APKSIGNER" sign \
    --ks "$KEYSTORE" \
    --ks-key-alias sodarelay \
    --ks-pass pass:sodarelay \
    --key-pass pass:sodarelay \
    --v1-signing-enabled true \
    --v2-signing-enabled true \
    --out "$OUT_APK" \
    "$WORK/aligned.apk"

rm -f "${OUT_APK}.idsig"
"$APKSIGNER" verify --verbose "$OUT_APK" | head -n 10
rm -rf "$WORK"
ls -lh "$OUT_APK"
