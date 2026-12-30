#!/usr/bin/env bash
set -euo pipefail

# Cross-compile libaudiogateway_nav_mono.so for VW ICAS3 AGL Linux (aarch64, glibc 2.28).
# Supports either:
#   1) aarch64-linux-gnu-gcc (standard Debian/Ubuntu gcc-aarch64-linux-gnu), or
#   2) clang + ld.lld with target sysroot libs (SYSROOT_LIB containing libc.so.6 & libdl.so.2).

DIR="$(cd "$(dirname "$0")" && pwd)"
SRC="$DIR/audiogateway_nav_mono.c"
OUT="$DIR/libaudiogateway_nav_mono.so"

if command -v aarch64-linux-gnu-gcc >/dev/null 2>&1 && [ -z "${CLANG:-}" ]; then
    aarch64-linux-gnu-gcc -shared -O2 -fPIC -fno-stack-protector -Wall -Wextra \
        -Wl,-soname,libaudiogateway_nav_mono.so -Wl,-z,relro,-z,now \
        -o "$OUT" "$SRC" -ldl
elif [ -n "${CLANG:-}" ] || command -v clang >/dev/null 2>&1; then
    CC="${CLANG:-clang}"
    LD="${LLD:-ld.lld}"
    SYSROOT_LIB="${SYSROOT_LIB:-}"
    if [ -z "$SYSROOT_LIB" ] || [ ! -f "$SYSROOT_LIB/libdl.so.2" ] || [ ! -f "$SYSROOT_LIB/libc.so.6" ]; then
        echo "ERROR: When building with clang+ld.lld, set SYSROOT_LIB to a directory containing target aarch64 libc.so.6 and libdl.so.2." >&2
        echo "       Alternatively, install gcc-aarch64-linux-gnu and re-run ./build.sh." >&2
        exit 1
    fi
    OBJ="$DIR/.audiogateway_nav_mono.o"
    trap 'rm -f "$OBJ"' EXIT
    "$CC" --target=aarch64-linux-gnu -ffreestanding -O2 -fPIC -fno-stack-protector -Wall -Wextra \
        -c "$SRC" -o "$OBJ"
    "$LD" -shared --eh-frame-hdr -z relro -z now \
        -soname libaudiogateway_nav_mono.so \
        -o "$OUT" "$OBJ" \
        "$SYSROOT_LIB/libdl.so.2" \
        "$SYSROOT_LIB/libc.so.6"
else
    echo "ERROR: Neither aarch64-linux-gnu-gcc nor clang found." >&2
    exit 1
fi

chmod 644 "$OUT"
ls -lh "$OUT"
sha256sum "$OUT"
