# 大众 ID 系列车机（ICAS3 / 2995）汽水音乐车机版零 Root 联网播放完整方案

> **零 Root · 零内核漏洞 · 不开 VPN / 不建 `tun0` · 零后台常驻进程 · 开机即播 · 扫码登录可用 · 不影响高德与原厂系统代理**
>
> 适用车机：VW ID.3 / ID.4 / ID.6（MEB 平台 ICAS3，固件 `ICAS3CN_MP_2995.00_251115_oem`，Android 9，`SELinux=Enforcing`，无 Android Root，已打通 B2C 联网）。
> 实车验证版本：汽水音乐车机版 `com.luna.music.car` v1.0.9（`versionCode=100009`）。

---

## 一、现象与根因分析

### 1. 为什么汽水音乐加入 B2C 白名单后“能刷出歌单、封面和歌词，却无法播放”？
汽水音乐的网络请求分为两层：
1. **Java 业务接口层（`OkHttp3`）**：默认走 Android 的 `ProxySelector.getDefault()` → 大众定制 `DefaultProxySelector` 自动将白名单 App 流量指向 IVI B2C 代理 `[fd53:7cb8:383:3::108]:50007`。因此首页推荐、歌单、封面、歌词及音频 CDN 地址（`https://v*-default.365yg.com/...`）都能正常加载。
2. **Native 音频播放与下载层（`libavmdlv2.so` + `libttmplayer.so`）**：底层 C/C++ 下载引擎完全不走 `DefaultProxySelector`，也不吃 `settings put global http_proxy`；它会直接调用 `com.ss.mediakit.net.LocalDNS`（`InetAddress.getAllByName`）解析 CDN 域名并尝试直连公网，触发无休止的 `UnknownHostException: Unable to resolve host "v26-default.365yg.com"`。

### 2. 为什么其他常见路线在 2995 零 Root 环境下行不通？（已实车 + 固件反汇编证伪）

| 路线 | 做法 | 实车与 2995 固件核验结果 |
|---|---|---|
| **路线 A（全局 `http_proxy`）** | `settings put global http_proxy 127.0.0.1:10808` | **无效**：实车测得 `libavmdlv2.so` 对 `10808` 0 连接，仍在 `LocalDNS` 循环报错。 |
| **路线 B（刷改 `system.img`）** | 修改 `/system/bin/netd` 放行 `tun0` | **量产车不可行**：受 `manifest.xml.sig`（RSA-2048）+ AVB 2.0（RSA-4096）+ `dm-verity` 三重校验。 |
| **路线 C（无 Root `VpnService / tun0`）** | 即使使用平台签名 `android.uid.system`（UID 1000）调 `INetworkManagementService.setFirewallInterfaceRule("tun0", true)` | **无 Root 不可行**：反汇编 2995 `/system/bin/netd` 证实大众将主链默认策略改为 `:INPUT DROP` / `:OUTPUT DROP`（`-j RETURN` 仍丢包，实测 `tun0` 收发 0 包），且内核 `4.14.137` 启用了 eBPF（`mUseBpfOwnerMatch=true`）导致 `fw_dozable` 等子链未在 `ip6tables` 创建，全文件仅 4 处 `ACCEPT` 模板（`127.0.0.1`、ADB `5555`、`vnet43` ICMP、`[::108]:50005-50007/9980/39001-39008/49570`）。 |
| **路线 D（IVI 侧透明代理）** | 在 AGL Linux 侧拦 Android 直连包 | **不可行**：直连包在 Android 内部就被 `fw_OUTPUT -j DROP` 丢弃，根本出不到 IVI。 |
| **本方案（应用内 `127.0.0.1` 回环中继 + 签名还原）** | 在汽水 APK 内嵌 `LocalMediaRelay` + `SignatureSpoof`（`classes5.dex`） | **实车完全通过**：零 Root、零 VPN、不依赖额外常驻进程、支持扫码登录、支持 200/206 Range 拖拽与切歌、重启即用。 |

---

## 二、核心架构与数据流

利用 2995 原厂 `/system/bin/netd` **原生放行的两条通道**：
- `-A fw_OUTPUT/fw_INPUT -s 127.0.0.1 -d 127.0.0.1 -p all -j ACCEPT`（本地回环全放行）
- `-A fw_OUTPUT/fw_INPUT -m owner --uid-owner <B2C_UID> ... fd53:7cb8:383:3::108 tcp 50005:50007 -j ACCEPT`（B2C 白名单直连 IVI 50007）

```text
┌─────────────────────────────────────────────────────────────────────────┐
│             汽水音乐车机版 (com.luna.music.car, B2C 白名单)               │
│                                                                         │
│  [启动阶段] CustomApplication.attachBaseContext()                        │
│      └─> SignatureSpoof.install(base)  (classes5.dex)                   │
│            Hook PackageInfo.CREATOR + IPackageManager                   │
│            还原原版 ByteDance 证书指纹 -> 抖音 OAuth / 扫码登录正常通过     │
│                                                                         │
│  [播歌/预加载/下载阶段] DataLoaderHelper._removeRepeatUrls(String[])     │
│      └─> LocalMediaRelay.rewriteUrls(urls)  (classes5.dex)              │
│            https://v11-default.365yg.com/...                            │
│              ──▶  http://127.0.0.1:<随机端口>/r/<base64url>               │
│                                                                         │
│  [Native 媒体引擎] libavmdlv2.so / libttmplayer.so                      │
│      连接 127.0.0.1:<随机端口>（IPv4 字面量，零 DNS，netd 原生放行）       │
│                               │                                         │
│                               ▼                                         │
│  [内置回环中继] LocalMediaRelay (纯 Java 线程池, 127.0.0.1:<随机端口>)    │
│      • 解码目标 URL，内部跟随 301/302/307/308 重定向                      │
│      • 完整透传 Range / User-Agent / Cookie / 200 & 206 流式转发          │
│      • 主通道: CONNECT [fd53:7cb8:383:3::108]:50007 + TLS(SNI)          │
│      • 备通道: 自动回退 127.0.0.1:10808 (AmapClusterBridge)              │
└───────────────────────────────┬─────────────────────────────────────────┘
                                │ IPv6 B2C 通道（车机原生放行）
                                ▼
             IVI B2C 代理网关 [fd53:7cb8:383:3::108]:50007
                      → AGL Linux → 随身 Wi-Fi / 4G → 365yg CDN
```

### 源码结构（[`soda-music/`](soda-music/)）

| 文件 | 说明 |
|---|---|
| [`soda-music/soda-music-vw-relay.apk`](soda-music/soda-music-vw-relay.apk) | 已构建并实车验证的成品 APK（v1.0.9，38 MB，SHA-256：`eab37d03347d96c86c0873f1184729107d12b17fc0184053bf0096fda4513d31`） |
| [`soda-music/src/com/vwid/sodaproxy/LocalMediaRelay.java`](soda-music/src/com/vwid/sodaproxy/LocalMediaRelay.java) | 应用内 `127.0.0.1` 随机端口 HTTP→HTTPS CONNECT 流式中继（主走 `[::108]:50007`，失败回退 `127.0.0.1:10808`，内部处理 302 与 Range 206） |
| [`soda-music/src/com/vwid/sodaproxy/SignatureSpoof.java`](soda-music/src/com/vwid/sodaproxy/SignatureSpoof.java) | 原版 ByteDance 证书还原（`MD5=cf9024ea72d9c71813238b13ea107a3d`，`SHA1=26d0b419505f9e747bac03d6be8e691de3d8e188`），解决重签名后抖音扫码登录报“授权错误” |
| [`soda-music/build.sh`](soda-music/build.sh) | 自动化重打包脚本（编译 `classes5.dex`、smali 仅对 `classes3.dex` 注入 3 行调用、保持原版 `.so` 与 `resources.arsc` `Stored` 4KB 对齐并签名） |
| [`soda-music/README.md`](soda-music/README.md) | 目录速查与命令行速览 |

---

## 三、快速安装指南（直接使用成品 APK）

### 前提
- 车机已开通 ADB 并能上网（B2C 通道正常）；
- 汽水音乐 `com.luna.music.car` 已在车机「联网名单管理」中勾选为 **B2C**（若此前未装过，装完勾选一次 B2C 即可）。

### 安装步骤
> 首次替换原版 APK 因签名不同需先卸载旧版（登录态会清空，装完重新扫码登录一次即可）；后续再更新同签名版本直接 `adb install -r` 覆盖安装，不丢登录态。

```bash
# 0.（可选）先备份车机上现有的原版 APK，方便随时回滚
APK_PATH=$(adb shell pm path com.luna.music.car | head -n1 | cut -d: -f2 | tr -d '\r')
[ -n "$APK_PATH" ] && adb pull "$APK_PATH" orig-soda.apk

# 1. 卸载原版并安装补丁版
adb uninstall com.luna.music.car
adb install soda-music/soda-music-vw-relay.apk

# 2. 启动汽水音乐
adb shell am start -n com.luna.music.car/.app.framework.ui.MainActivity
```

### 实车验收命令
```bash
# 查看签名还原与中继拉流日志
adb logcat -d -s SodaSig:I SodaRelay:I
```

**PASS 验收标准**：
- `SodaSig` 输出：
  - `installed: creatorHook=true ipmHook=true`
  - `selfCheck MD5=cf9024ea72d9c71813238b13ea107a3d SHA1=26d0b419505f9e747bac03d6be8e691de3d8e188`
- `SodaRelay` 输出：
  - `LocalMediaRelay listening on 127.0.0.1:<port>`
  - `rewrite host=v*-default.365yg.com -> 127.0.0.1:<port>`
  - `req#1 GET 200/206 bytes=... host=v*-default.365yg.com`
- 车机端**扫码登录正常授权**，切歌、拖拽进度条与声音输出流畅，`LocalDNS` / `UnknownHostException` 报错为 0。

### 一键回滚到原版
```bash
adb uninstall com.luna.music.car
adb install orig-soda.apk
```

---

## 四、从源码自行构建（复现或适配新版本）

如果你希望基于自己提取的原版 `orig-soda.apk` 自行编译打包：

1. 准备依赖：
   - JDK 11/17（`javac`、`java`、`keytool`）
   - Android SDK（`android.jar` API 28+、`d8`、`zipalign`、`apksigner`）
   - `apktool.jar`（v2.9+ / v3.x，下载自 [iBotPeaches/Apktool](https://github.com/iBotPeaches/Apktool/releases)，放到 `soda-music/apktool.jar` 或通过 `APKTOOL_JAR` 指定）
   - Python 3
2. 将原版汽水车机 APK 放到 `soda-music/orig-soda.apk`（或作为第一个参数传入）：
   ```bash
   cd soda-music
   ANDROID_HOME=/path/to/android-sdk APKTOOL_JAR=/path/to/apktool.jar ./build.sh ./orig-soda.apk
   ```
3. 脚本自动完成：
   - `javac` + `d8` 编译 `LocalMediaRelay.java` 与 `SignatureSpoof.java` → `classes5.dex`；
   - 仅提取 `classes3.dex` 做 baksmali，在 `DataLoaderHelper._removeRepeatUrls()` 返回前插入 2 行调用、在 `CustomApplication.attachBaseContext()` 开头插入 1 行调用，再 smali 回 `classes3.dex`；
   - 逐条保留原 APK 内所有 `.so` 与 `resources.arsc` 的 `Stored`（未压缩）格式，剥离旧签名后合并 `classes3.dex` 与 `classes5.dex`；
   - `zipalign -p 4`（确保原生 `.so` 4096 字节页对齐）+ `apksigner` 签名并校验。

> **说明**：若未来升级汽水音乐新版本后原版证书变化，可用 `openssl pkcs7 -inform DER -in META-INF/CERT.RSA -print_certs | openssl x509 -outform DER | base64` 重新提取证书更新到 `SignatureSpoof.java` 的 `ORIG_CERT_B64`。

---

## 五、实车常见问题排查

1. **安装后打开刷不出歌单 / 提示无网络**
   - 卸载重装后 Android 会分配新的 UID。通常车机白名单服务会自动同步，如未自动同步，在车机「联网名单管理」中重新确认 `com.luna.music.car` 已勾选 **B2C** 并点保存即可。
   - 检查命令：`adb shell dumpsys network_management | grep 'UID firewall  rule:'` 与 `adb shell dumpsys package com.luna.music.car | grep userId=`。
2. **扫码登录提示“授权错误”**
   - 确认安装的是包含 `SignatureSpoof` 的最新版 APK，运行 `adb logcat -d -s SodaSig:I` 检查是否输出 `creatorHook=true ipmHook=true` 及原版 SHA1。
3. **日志显示已缓存 100% 但进度条停在 0:00 且无声音（极少数异常场景）**
   - 检查 `adb shell dumpsys media.audio_flinger | grep -A 16 AudioOut_25`：若显示 `Blocked in write: yes` 且 `Standby: yes`（连原厂 QQ 音乐也无声），说明 Android 音频 HAL（`AudioOut_25`）与 IVI 音频总线失步死锁，**长按车机左下角电源键约 10 秒完整重启一次车机**即可恢复。
4. **重启后电脑连不上 `adb connect 10.173.189.1:5555`**
   - 若车机 IVI 侧装有 `/data/lge/wlan/hook.sh`，偶发开机时 `xtables` 锁竞态漏插 `ANDROID_ISOLATION_OUT_FILTER` 5555 放行规则，通过 SSH 执行 `ssh root@10.173.189.1 "/bin/sh /data/lge/wlan/hook.sh --adb"` 即可恢复。
