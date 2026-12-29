#!/usr/bin/env python3
"""
Apply VW ID ICAS3 (2995) fast song-switch & persistent-notification removal patches
to a decompiled QQ Music Car Public Edition (com.tencent.qqmusiccar.pub, v3.18.0.3)
apktool directory.

Fixes applied:
  1. Disable TP2P / QMDL (libtp2p.so) -> eliminates 30.1s hard stall on song switch
  2. Disable XQUIC at logic layer (QuicService.J + QuicRequestExecutor.intercpet)
     -> eliminates 3s+ UDP 443 ERROR -10 retries on music_open_api.fcg
  3. Disable TmePush native session loop (PushNative.<clinit> + TMEMatrix.startMatrixCore)
     -> eliminates 500-900 lines/s retry storm, multi-second GC pauses & UI jank
  4. Remove persistent notification bar item (unless --keep-notif is passed)
     -> pins built-in NotificationParams.a = 1 & disables PlayerNotificationManager

Usage:
  python3 apply_fastswitch_patch.py <decompiled_apktool_dir> [--keep-notif]
"""

import argparse
from pathlib import Path
import re


def replace_method(root: Path, rel_path: str, sig_prefix: str, replacement: str) -> None:
    p = root / rel_path
    text = p.read_text(encoding="utf-8")
    pattern = re.compile(
        r"^" + re.escape(sig_prefix) + r".*?^\.end method",
        re.MULTILINE | re.DOTALL,
    )
    matches = list(pattern.finditer(text))
    if len(matches) != 1:
        raise RuntimeError(f"{rel_path}: expected 1 match for {sig_prefix!r}, got {len(matches)}")
    new_text = text[: matches[0].start()] + replacement.strip("\n") + text[matches[0].end() :]
    p.write_text(new_text, encoding="utf-8")
    print(f"[OK] {rel_path}: replaced {sig_prefix}")


def apply_patches(root: Path, keep_notif: bool = False) -> None:
    # 1. Disable TP2P / QMDL audio proxy
    replace_method(
        root,
        "smali_classes5/com/tencent/qqmusicsdk/player/playermanager/p2p/AudioStreamP2PController.smali",
        ".method public final P()Z",
        """
.method public final P()Z
    .locals 1

    const/4 v0, 0x0

    return v0
.end method
""",
    )
    replace_method(
        root,
        "smali_classes5/com/tencent/qqmusicsdk/player/playermanager/p2p/AudioStreamP2PController.smali",
        ".method public final b()Z",
        """
.method public final b()Z
    .locals 1

    const/4 v0, 0x0

    return v0
.end method
""",
    )
    replace_method(
        root,
        "smali_classes5/com/tencent/qqmusicsdk/player/playermanager/p2p/AudioStreamP2PHelper.smali",
        ".method public final p()Lcom/tencent/qqmusicsdk/player/playermanager/p2p/IQMP2PDownloader;",
        """
.method public final p()Lcom/tencent/qqmusicsdk/player/playermanager/p2p/IQMP2PDownloader;
    .locals 1
    .annotation build Lorg/jetbrains/annotations/Nullable;
    .end annotation

    const/4 v0, 0x0

    return-object v0
.end method
""",
    )

    # 2. Truly disable XQUIC (QuicService.J + QuicRequestExecutor.intercpet)
    qs_path = root / "smali_classes2/com/tencent/qqmusic/openapisdk/hologram/QuicService.smali"
    qs_text = qs_path.read_text(encoding="utf-8")
    qs_pat = re.compile(
        r"(:cond_0\s+const-string p3, \"context\".*?checkNotNullParameter\(Ljava/lang/Object;Ljava/lang/String;\)V\s+(?:\.line \d+\s+)*)(iput-boolean p2, p0, Lcom/tencent/qqmusic/openapisdk/hologram/QuicService;->b:Z)",
        re.DOTALL,
    )
    qs_new, n = qs_pat.subn(r"\1const/4 p2, 0x0\n\n    \2", qs_text)
    if n != 1:
        raise RuntimeError(f"QuicService.J target expected 1 match, got {n}")
    qs_path.write_text(qs_new, encoding="utf-8")
    print("[OK] QuicService.smali: forced p2=0 in J()")

    replace_method(
        root,
        "smali_classes5/com/tme/cyclone/adapter/xquic/QuicRequestExecutor.smali",
        ".method public intercpet(Lcom/tencent/qqmusicplayerprocess/network/base/Request;)Z",
        """
.method public intercpet(Lcom/tencent/qqmusicplayerprocess/network/base/Request;)Z
    .locals 1
    .param p1    # Lcom/tencent/qqmusicplayerprocess/network/base/Request;
        .annotation build Lorg/jetbrains/annotations/NotNull;
        .end annotation
    .end param

    const/4 v0, 0x0

    return v0
.end method
""",
    )

    # 3. Disable TmePush native retry storm (libpushbase.so)
    replace_method(
        root,
        "smali_classes5/com/tme/push/base/PushNative.smali",
        ".method static constructor <clinit>()V",
        """
.method static constructor <clinit>()V
    .locals 1

    const/4 v0, 0x0

    sput-boolean v0, Lcom/tme/push/base/PushNative;->a:Z

    return-void
.end method
""",
    )
    replace_method(
        root,
        "smali_classes5/com/tme/push/matrix/TMEMatrix.smali",
        ".method private static startMatrixCore(Lcom/tme/push/base/PushTransferAgent$TransferProxy;Lcom/tme/push/matrix/TMEMatrix$ActivityAssistanceCallback;Z)V",
        """
.method private static startMatrixCore(Lcom/tme/push/base/PushTransferAgent$TransferProxy;Lcom/tme/push/matrix/TMEMatrix$ActivityAssistanceCallback;Z)V
    .locals 0

    return-void
.end method
""",
    )

    if keep_notif:
        print("[SKIP] Keeping foreground service notification (--keep-notif)")
        return

    # 4. Remove persistent notification bar item (NotificationParams.a = 1 + PlayerNotificationManager)
    bp_path = root / "smali_classes2/com/tencent/qqmusic/openapisdk/hologram/BizPlayerProvider.smali"
    bp_text = bp_path.read_text(encoding="utf-8")
    bp_pat = re.compile(
        r"(:goto_0\s+)if-eqz p1, :cond_2.*?(:goto_1\s+sput v0, Lcom/tencent/qqmusicplayerprocess/service/NotificationParams;->a:I)",
        re.DOTALL,
    )
    bp_new, n = bp_pat.subn(
        r"\1const/4 v0, 0x1\n\n    sput v0, Lcom/tencent/qqmusicplayerprocess/service/NotificationParams;->a:I",
        bp_text,
    )
    if n != 1:
        raise RuntimeError(f"BizPlayerProvider NotificationParams target expected 1 match, got {n}")
    bp_path.write_text(bp_new, encoding="utf-8")
    print("[OK] BizPlayerProvider.smali: forced NotificationParams.a = 1")

    qp_path = root / "smali_classes2/com/tencent/qqmusicplayerprocess/service/QQPlayerServiceNew.smali"
    qp_text = qp_path.read_text(encoding="utf-8")
    for reg in ("v0", "p1"):
        target = f"    sput {reg}, Lcom/tencent/qqmusicplayerprocess/service/NotificationParams;->a:I"
        if qp_text.count(target) != 1:
            raise RuntimeError(f"QQPlayerServiceNew.smali: expected 1 match for {target}")
        qp_text = qp_text.replace(target, f"    const/4 {reg}, 0x1\n{target}", 1)
    qp_path.write_text(qp_text, encoding="utf-8")
    print("[OK] QQPlayerServiceNew.smali: pinned NotificationParams.a = 1")

    replace_method(
        root,
        "smali_classes2/com/tencent/qqmusicplayerprocess/service/PlayerNotificationManager.smali",
        ".method private final g(Landroid/app/Notification;)Z",
        """
.method private final g(Landroid/app/Notification;)Z
    .locals 1

    const/4 v0, 0x0

    return v0
.end method
""",
    )
    replace_method(
        root,
        "smali_classes2/com/tencent/qqmusicplayerprocess/service/PlayerNotificationManager.smali",
        ".method public final f()V",
        """
.method public final f()V
    .locals 0

    return-void
.end method
""",
    )
    replace_method(
        root,
        "smali_classes2/com/tencent/qqmusicplayerprocess/service/PlayerNotificationManager.smali",
        ".method public final h()V",
        """
.method public final h()V
    .locals 0

    return-void
.end method
""",
    )


def main() -> None:
    parser = argparse.ArgumentParser(description="Apply QQ Music Car fast-switch & no-notif smali patches")
    parser.add_argument("apktool_dir", type=Path, help="Decompiled apktool output directory")
    parser.add_argument("--keep-notif", action="store_true", help="Keep foreground service notification")
    args = parser.parse_args()
    apply_patches(args.apktool_dir, keep_notif=args.keep_notif)


if __name__ == "__main__":
    main()
