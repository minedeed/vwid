#!/usr/bin/env python3
"""
高德地图车机版 9.x adapter_history (V1 AES-128-CBC) 零依赖生成 / 解密工具
仅依赖系统自带 python3 + openssl，无需安装任何第三方 Python 包。

用法示例:
  # 1. 生成默认大众 ID 2995 修复文件（530m 偏移修复 115^1 + 3.6x 车速修正 161^0.277778 + 抵消高德默认 +1.5~2km/h 补偿 162^-2|196^15）
  python3 scripts/gen_adapter_history.py -o adapter_history

  # 2. 生成“独立导航音频通道（不打断 CarPlay）”版本（追加 10^1，需配合 AGL 侧 nav-audio-fix 防 0.5x 慢速补丁）
  python3 scripts/gen_adapter_history.py --nav-audio -o configs/adapter_history_nav_audio

  # 3. 自定义参数（例如微调为减 1km/h 或不减偏移）
  python3 scripts/gen_adapter_history.py --config-group "115^1|161^0.277778|162^-1|196^15" -o adapter_history

  # 4. 解密查看车机上拉取下来的 adapter_history 内容
  python3 scripts/gen_adapter_history.py --decode configs/adapter_history
"""

import argparse
import struct
import subprocess
import sys

KEY_V1 = b"Jbga21autoj7ZAsF"
IV_V1 = b"1dad13fda3f13g5e"
HEADER = b"1234567812345678"


def encrypt_v1(payload_text: str) -> bytes:
    payload = payload_text.encode("utf-8")
    raw = HEADER + struct.pack("<I", len(payload)) + payload
    pad = (-len(raw)) % 16
    if pad:
        raw += b"\x00" * pad
    return subprocess.check_output(
        [
            "openssl", "enc", "-aes-128-cbc", "-nopad",
            "-K", KEY_V1.hex(),
            "-iv", IV_V1.hex(),
        ],
        input=raw,
    )


def decrypt_v1(ciphertext: bytes) -> str:
    pt = subprocess.check_output(
        [
            "openssl", "enc", "-aes-128-cbc", "-d", "-nopad",
            "-K", KEY_V1.hex(),
            "-iv", IV_V1.hex(),
        ],
        input=ciphertext,
    )
    if len(pt) < 20 or pt[:16] != HEADER:
        raise ValueError("Invalid V1 header; not a valid adapter_history file")
    length = struct.unpack_from("<I", pt, 16)[0]
    return pt[20 : 20 + length].decode("utf-8", errors="replace")


def build_properties(config_group: str, file_version: str = "209912312359") -> str:
    return (
        "#VW ID.3 2995 GCJ02 + Speed Fix\n"
        "isLoaded=true\n"
        "isAdapted=true\n"
        f"fileVersion={file_version}\n"
        "adapterItemId=999999\n"
        "businessType=0\n"
        "isCloudControl=false\n"
        "deviceFeature=\n"
        f"configGroup={config_group}\n"
        "funcGroups=\n"
    )


def main() -> int:
    parser = argparse.ArgumentParser(description="Gaode Auto 9.x adapter_history V1 encrypt/decrypt tool")
    parser.add_argument("--decode", metavar="FILE", help="Decrypt an existing adapter_history file and print to stdout")
    parser.add_argument(
        "--config-group",
        default="115^1|161^0.277778|162^-2|196^15",
        help="Value for configGroup (default: '115^1|161^0.277778|162^-2|196^15')",
    )
    parser.add_argument(
        "--nav-audio",
        action="store_true",
        help="Prepend '10^1|' (isUserHighVersionAudioApi=1, Android USAGE_ASSISTANCE_NAVIGATION_GUIDANCE) "
             "so Gaode uses ANN_AMP_ANDROID_NAV without pausing CarPlay (pair with nav-audio-fix on AGL)",
    )
    parser.add_argument(
        "--file-version",
        default="209912312359",
        help="fileVersion to prevent cloud overwrite (default: 209912312359)",
    )
    parser.add_argument("-o", "--output", default="adapter_history", help="Output path (default: adapter_history)")
    args = parser.parse_args()

    if args.decode:
        data = open(args.decode, "rb").read()
        print(decrypt_v1(data), end="")
        return 0

    config_group = args.config_group
    if args.nav_audio and not any(part.startswith("10^") for part in config_group.split("|")):
        config_group = f"10^1|{config_group}"

    props = build_properties(config_group, args.file_version)
    ct = encrypt_v1(props)
    assert decrypt_v1(ct) == props, "Round-trip verification failed!"
    with open(args.output, "wb") as f:
        f.write(ct)
    print(f"OK: wrote {args.output} ({len(ct)} bytes), configGroup={config_group}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
