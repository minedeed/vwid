# `nav-audio-fix` — 大众 ICAS3 (SW 2995) 安卓导航独立声道混音防慢速补丁

用于修复大众 ICAS3 2995 固件中 Android 导航通道（`BUS02_NAV_GUIDANCE` / `/dev/vbpipe4`）立体声输出与 AGL `audiogateway` 单声道播放（`ANN_AMP_ANDROID_NAV`, `app_id=241`, `pcm2p` 48 kHz mono）之间的声道数错配问题，实现 **高德 9.5 导航播报原速清晰 + 不暂停 CarPlay 音乐**。

完整原理、分步部署与验收请阅读仓库根目录的 [`NAV-AUDIO-FIX.md`](../NAV-AUDIO-FIX.md)。

## 目录文件

| 文件 | 说明 |
|---|---|
| [`audiogateway_nav_mono.c`](audiogateway_nav_mono.c) | `LD_PRELOAD` 拦截 `sm_playback` 的 C 源码（仅对 `app_id ∈ {241, 243, 244}` 做 48 kHz 立体声→单声道混音 `(L+R)>>1`，其余音频流原样透传） |
| [`libaudiogateway_nav_mono.so`](libaudiogateway_nav_mono.so) | 预编译好的 ARM64 动态库（6.1 KB，仅依赖 `libc.so.6` 与 `libdl.so.2`，已在 ICAS3 SW 2995 实机验证） |
| [`build.sh`](build.sh) | 交叉编译脚本（支持 `aarch64-linux-gnu-gcc` 或 `clang` + `ld.lld`） |
| [`boot-start.sh`](boot-start.sh) | AGL 运行时 systemd drop-in 加载脚本（可幂等挂载到 `/data/lge/wlan/hook.sh` 实现开机自启） |
| [`uninstall.sh`](uninstall.sh) | 一键卸载/恢复原厂 `audiogateway.service` 脚本 |
