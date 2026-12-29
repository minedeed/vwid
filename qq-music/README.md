# QQ音乐车机版「公众版」（`com.tencent.qqmusiccar.pub`）改包补丁源码与文档

> 完整分析、对照实验、改动清单与复现步骤请见仓库根目录 [**`QQ-MUSIC.md`**](../QQ-MUSIC.md)。  
> 为控制仓库体积与密钥安全，本目录**仅归档源码、文档与实测截图**，不包含原版/成品 APK 及签名 keystore（`.jks`）。

## 文件清单
- [`../QQ-MUSIC.md`](../QQ-MUSIC.md)：QQ音乐车机版 3.18.0.3 公众版改包全记录（推荐页 `musicu.fcg`、BootLoader `.pub` 进程名兼容、去 `-quic` 降级 TCP、签名还原与 `10808` 代理桥接入）
- [`qqmusic-resign-fix-onepager.md`](qqmusic-resign-fix-onepager.md) / [`qqmusic-resign-fix-onepager.html`](qqmusic-resign-fix-onepager.html)：一页精简总结（Markdown / 可打印 HTML 版）
- [`src/com/vwid/qqproxy/SignatureSpoof.java`](src/com/vwid/qqproxy/SignatureSpoof.java)：Hook `PackageInfo.CREATOR` + `IPackageManager`，还原腾讯原版证书指纹（编译进 `classes7.dex`）
- [`src/com/vwid/qqproxy/VwProxyEnv.java`](src/com/vwid/qqproxy/VwProxyEnv.java)：注入 Native 代理环境变量（`Os.setenv`）与 Java 代理属性，优先走车机高德代理桥 `127.0.0.1:10808`
- [`evidence/`](evidence/)：7 张真机验证截图（协议弹窗、推荐页加载、二次冷启动、签名还原、10808 代理桥、去 `-quic` 验证）

## 最终产物校验参考（需按文档自行构建，不入库）
- 包名 / 显示名：`com.tencent.qqmusiccar.pub` / QQ音乐公众版
- 最终产物名：`qqmusiccar-pub-musicu-sigproxy-noquic.apk`（84,657,223 字节）
- SHA-256：`25ed937b17511de3a3ee33b9c65c6a6e61acef68f3b29c2a8bcc76c9ee9dbed6`
- 详细构建与复现步骤见 [`../QQ-MUSIC.md` 第八节](../QQ-MUSIC.md#八复现步骤)。
