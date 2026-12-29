# QQ音乐车机版「公众版」（`com.tencent.qqmusiccar.pub`）改包补丁源码与文档

> 完整分析、对照实验、改动清单与复现步骤请见仓库根目录 [**`QQ-MUSIC.md`**](../QQ-MUSIC.md)。  
> 为控制仓库体积与密钥安全，本目录仅收录**最终成品 APK**、增强源码、文档与实测截图，不包含原版/历史中间 APK 及签名 keystore（`.jks`）。

## 文件清单
- [`qqmusiccar-pub-musicu-sigproxy-noquic-nop2p-nonotif.apk`](qqmusiccar-pub-musicu-sigproxy-noquic-nop2p-nonotif.apk)：最终成品 APK（84,702,279 字节，SHA-256：`6c074c57ccaa6f17e0078d7f77361d76a55b48777013086bf00b22839d00ee08`）
  - 在基础改包（`musicu.fcg` + `BLUtils.e` + `.pub` 包名 + `SignatureSpoof` + `VwProxyEnv`）之上，进一步修复车机实测切歌慢 30s+ 的 4 个根因（禁 TP2P/QMDL、逻辑层禁 XQUIC、禁 `TmePush` 重试风暴、修 `VwProxyEnv` 子线程探测与过滤 `:50006`）并砍掉通知栏常驻
- [`../QQ-MUSIC.md`](../QQ-MUSIC.md)：QQ音乐车机版 3.18.0.3 公众版改包全记录（含实车切歌慢 30s 根因定位与去常驻通知方案）
- [`qqmusic-resign-fix-onepager.md`](qqmusic-resign-fix-onepager.md) / [`qqmusic-resign-fix-onepager.html`](qqmusic-resign-fix-onepager.html)：一页精简总结（Markdown / 可打印 HTML 版）
- [`apply_fastswitch_patch.py`](apply_fastswitch_patch.py)：切歌提速 + 去通知栏常驻 smali 补丁脚本（支持 `--keep-notif` 保留前台通知）
- [`src/com/vwid/qqproxy/SignatureSpoof.java`](src/com/vwid/qqproxy/SignatureSpoof.java)：Hook `PackageInfo.CREATOR` + `IPackageManager`，还原腾讯原版证书指纹（编译进 `classes7.dex`）
- [`src/com/vwid/qqproxy/VwProxyEnv.java`](src/com/vwid/qqproxy/VwProxyEnv.java)：子线程探测并注入 Native/Java 代理环境（优先 `127.0.0.1:10808`，跳过 B2B `:50006`，补齐 `nonProxyHosts`）
- [`evidence/`](evidence/)：7 张真机验证截图（协议弹窗、推荐页加载、二次冷启动、签名还原、10808 代理桥、去 `-quic` 验证）

## 快速安装
```bash
adb install -r qqmusiccar-pub-musicu-sigproxy-noquic-nop2p-nonotif.apk
```
> 若使用 `--keep-notif` 保留前台服务保活同时想隐藏通知栏，可执行 `adb shell appops set com.tencent.qqmusiccar.pub POST_NOTIFICATION ignore`。详细验证、代理桥接配置与从源码复现步骤见 [`../QQ-MUSIC.md`](../QQ-MUSIC.md)。
