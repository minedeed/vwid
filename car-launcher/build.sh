#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_PARENT="$(cd "$SCRIPT_DIR/../.." && pwd)"
TOOLCHAIN="${TOOLCHAIN:-$REPO_PARENT/tools/android-toolchain}"
JAVA_HOME="$TOOLCHAIN/jdk-17.0.21.1+2"
export PATH="$JAVA_HOME/bin:$PATH"

ANDROID_JAR="$TOOLCHAIN/android-9/android.jar"
BUILD_TOOLS="$TOOLCHAIN/android-11"
AAPT2="$BUILD_TOOLS/aapt2"
D8="$BUILD_TOOLS/d8"
ZIPALIGN="$BUILD_TOOLS/zipalign"
APKSIGNER="$BUILD_TOOLS/apksigner"

BUILD_DIR="$SCRIPT_DIR/.build"
RES_DIR="$SCRIPT_DIR/res"
KEYSTORE="$SCRIPT_DIR/car-launcher.jks"
OUT_APK="$SCRIPT_DIR/vwid-car-launcher.apk"

rm -rf "$BUILD_DIR"
mkdir -p "$BUILD_DIR"/{compiled_res,classes,dex,gen} "$RES_DIR/mipmap-xhdpi" "$RES_DIR/mipmap-xxxhdpi"

# Generate crisp 192x192 and 96x96 automotive launcher PNG icons (pure Python, no PIL needed)
python3 - "$RES_DIR/mipmap-xxxhdpi/ic_launcher.png" "$RES_DIR/mipmap-xhdpi/ic_launcher.png" <<'PYEOF'
import math, struct, sys, zlib

def write_png(path, size):
    w = h = size
    rows = []
    cx = cy = (size - 1) / 2.0
    r_bg = size * 0.44
    corner = size * 0.22

    # 3x3 rounded app-grid tiles inside a rounded dark-blue automotive badge
    grid_margin = size * 0.23
    grid_span = size - 2 * grid_margin
    cell = grid_span / 3.0
    tile_r = cell * 0.34

    def in_rounded_box(x, y, x0, y0, x1, y1, r):
        px = min(max(x, x0 + r), x1 - r)
        py = min(max(y, y0 + r), y1 - r)
        d = math.hypot(x - px, y - py) - r
        return d

    for y in range(h):
        row = bytearray([0])
        for x in range(w):
            # Outer rounded square background
            d_bg = in_rounded_box(x, y, size*0.06, size*0.06, size*0.94, size*0.94, corner)
            if d_bg > 1.0:
                row.extend((0, 0, 0, 0))
                continue
            alpha_bg = max(0.0, min(1.0, 0.5 - d_bg))

            # Subtle vertical blue gradient
            t = y / float(h - 1)
            br = int(20 + 10 * (1 - t))
            bg = int(68 + 62 * (1 - t))
            bb = int(142 + 88 * (1 - t))

            # Draw 3x3 grid tiles (bottom-right tile highlighted in warm amber for settings)
            r, g, b = br, bg, bb
            for gy in range(3):
                for gx in range(3):
                    tx = grid_margin + (gx + 0.5) * cell
                    ty = grid_margin + (gy + 0.5) * cell
                    d_tile = in_rounded_box(x, y, tx - tile_r, ty - tile_r, tx + tile_r, ty + tile_r, tile_r * 0.35)
                    if d_tile < 1.0:
                        cov = max(0.0, min(1.0, 0.5 - d_tile))
                        if gx == 2 and gy == 2:
                            tr, tg, tb = 255, 202, 40
                        else:
                            tr, tg, tb = 242, 247, 255
                        r = int(r * (1 - cov) + tr * cov)
                        g = int(g * (1 - cov) + tg * cov)
                        b = int(b * (1 - cov) + tb * cov)

            row.extend((r, g, b, int(alpha_bg * 255)))
        rows.append(bytes(row))

    raw = b"".join(rows)
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xffffffff)

    ihdr = struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)
    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(raw, 9)) + chunk(b"IEND", b"")
    with open(path, "wb") as f:
        f.write(png)

write_png(sys.argv[1], 192)
write_png(sys.argv[2], 96)
PYEOF

echo "[1/5] Compiling resources with aapt2..."
"$AAPT2" compile --dir "$RES_DIR" -o "$BUILD_DIR/compiled_res/res.zip"
"$AAPT2" link \
    -o "$BUILD_DIR/unsigned.apk" \
    -I "$ANDROID_JAR" \
    --manifest "$SCRIPT_DIR/AndroidManifest.xml" \
    --java "$BUILD_DIR/gen" \
    --min-sdk-version 26 \
    --target-sdk-version 28 \
    "$BUILD_DIR/compiled_res/res.zip"

echo "[2/5] Compiling Java sources..."
javac --release 8 \
    -cp "$ANDROID_JAR" \
    -d "$BUILD_DIR/classes" \
    "$BUILD_DIR/gen/com/vwid/applauncher/R.java" \
    "$SCRIPT_DIR/src/com/vwid/applauncher/MainActivity.java"

echo "[3/5] Converting classes to DEX with d8..."
"$D8" --min-api 26 --lib "$ANDROID_JAR" --output "$BUILD_DIR/dex" \
    $(find "$BUILD_DIR/classes" -name '*.class')

echo "[4/5] Packaging and zipaligning APK..."
python3 - "$BUILD_DIR/unsigned.apk" "$BUILD_DIR/dex/classes.dex" "$BUILD_DIR/packed.apk" <<'PYEOF'
import sys, zipfile
src_apk, dex_path, out_apk = sys.argv[1], sys.argv[2], sys.argv[3]
with zipfile.ZipFile(src_apk, "r") as zin, zipfile.ZipFile(out_apk, "w") as zout:
    for item in zin.infolist():
        zout.writestr(item, zin.read(item.filename))
    zout.write(dex_path, "classes.dex", compress_type=zipfile.ZIP_DEFLATED)
PYEOF

"$ZIPALIGN" -f -p 4 "$BUILD_DIR/packed.apk" "$BUILD_DIR/aligned.apk"

echo "[5/5] Signing APK..."
if [[ ! -f "$KEYSTORE" ]]; then
    keytool -genkeypair -v -keystore "$KEYSTORE" -storepass vwidlauncher \
        -alias vwidlauncher -keypass vwidlauncher -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=VWID Launcher, OU=Car, O=VWID, C=CN" >/dev/null 2>&1
fi

"$APKSIGNER" sign \
    --ks "$KEYSTORE" \
    --ks-key-alias vwidlauncher \
    --ks-pass pass:vwidlauncher \
    --key-pass pass:vwidlauncher \
    --v1-signing-enabled true \
    --v2-signing-enabled true \
    --out "$OUT_APK" \
    "$BUILD_DIR/aligned.apk"

rm -rf "$BUILD_DIR"
ls -lh "$OUT_APK"
echo "Build succeeded: $OUT_APK"
