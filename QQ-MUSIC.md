# QQ音乐车机版「公众版」改包全记录

> 整理时间：2026-12-29
> 真机：Samsung SM-F711U（Android 15, arm64）· 车机：VW ID ICAS3 / 2995（Android 9）
> 目标 APK：QQ音乐车机版 3.18.0.3（`com.tencent.qqmusiccar`）
> 最终产物：`com.tencent.qqmusiccar.pub`「QQ音乐公众版」— `qqmusiccar-pub-musicu-sigproxy-noquic-nop2p-nonotif.apk`

---

## 目录

- [一、总览：一句话结论](#一总览一句话结论)
- [二、问题清单与根因](#二问题清单与根因)
- [三、对照实验矩阵（真机实测，Confirmed）](#三对照实验矩阵真机实测confirmed)
- [四、修复详解](#四修复详解)
  - [4.1 问题一：重签名后推荐页「加载失败」](#41-问题一重签名后推荐页加载失败)
  - [4.2 问题二：改包名 `.pub` 后卡启动页与灰屏](#42-问题二改包名-pub-后卡启动页与灰屏)
  - [4.3 问题三：QUIC/UDP 443 未降级](#43-问题三quicudp-443-未降级)
  - [4.4 增强一：SignatureSpoof 签名还原](#44-增强一signaturespoof-签名还原)
  - [4.5 增强二：VwProxyEnv 内置代理环境](#45-增强二vwproxyenv-内置代理环境)
  - [4.6 车机实测切歌慢（30s+）修复与砍掉通知栏常驻](#46-车机实测切歌慢30s修复与砍掉通知栏常驻)
- [五、手机代理环境模拟（对齐车机）](#五手机代理环境模拟对齐车机)
- [六、最终产物与全部改动清单](#六最终产物与全部改动清单)
- [七、真机验证记录](#七真机验证记录)
- [八、复现步骤](#八复现步骤)
- [九、踩坑记录](#九踩坑记录)
- [十、遗留事项与备注](#十遗留事项与备注)

---

## 一、总览：一句话结论

三个问题、三个根因、七项改动（见 6.2 节清单，含两项车机代理与签名增强），最终得到可用的「QQ音乐公众版」：

1. **重签名后推荐页加载失败** → 推荐接口 `car.y.qq.com/cgi-bin/musics.fcg` 走 MER 加密签名，重签后服务端所有 module 回业务码 `2000`；修复＝换成同域不加密接口 `musicu.fcg`。
2. **改包名 `.pub` 后卡启动页/灰屏** → BootLoader 启动任务硬编码进程名 `com.tencent.qqmusiccar`，`.pub` 下进程名不匹配导致全部启动任务被跳过；修复＝`BLUtils.e()` 加 `.pub` 进程名兼容。
3. **QUIC/UDP 443 仍直连** → 系统 HTTP 代理管不到 UDP，`qplaycloud-quic.y.qq.com` 的 XQUIC 连接绕过代理直连；修复＝7 文件 16 处域名去掉 `-quic`，QUIC 不再建立 UDP 443 连接。

外加两项增强（借鉴汽水音乐方案）：
- **SignatureSpoof**：Hook `PackageInfo.CREATOR` + `IPackageManager`，把包签名还原为腾讯原版证书；
- **VwProxyEnv**：`Os.setenv` + `System.setProperty` 设置代理环境（优先车机高德代理桥 `127.0.0.1:10808`）。

---

## 二、问题清单与根因

| # | 现象 | 根因 | 修复位置 |
|---|---|---|---|
| ① | 重签名后推荐页「加载失败」 | `car.y.qq.com/cgi-bin/musics.fcg` 走 MER 签名（`M-Encoding: m1` + `sign` + `mask`），重签后服务端回 `code:2000` | `QQMusicCGIConfig.smali` 换 `musicu.fcg` |
| ② | 改包名 `.pub` 卡启动 / 灰屏 | BootLoader `Task.z()` 按硬编码进程名过滤，`.pub` 进程名不匹配 → 主进程启动任务全部跳过 → `MainViewTask` / `EdgeTask`（`OpenApiSDK.init`）等全不跑 | `BLUtils.e()` 加 `.pub` 兼容 |
| ③ | QUIC 仍走 UDP 443 直连 | `qplaycloud-quic.y.qq.com` 的 XQUIC 连接；HTTP 代理不管 UDP | 7 文件 16 处去 `-quic` |
| ④ | 重签名后签名指纹与原版不符（潜在校验风险） | 证书被换 | 新增 `SignatureSpoof`（classes7.dex） |
| ⑤ | Native 层不走系统代理 / 主线程探测误落回 B2B 50006 | `attachBaseContext` 主线程 `Socket.connect` 抛 `NetworkOnMainThreadException` 回退到 `ip6-ivi:50006` | `VwProxyEnv` 改为子线程 `QQProxyProbe` 探测 + 过滤 `:50006` + 补 `nonProxyHosts` |
| ⑥ | 车机实测切歌卡死 **30.1 秒** | `libtp2p.so` 本地回环代理不读 `http_proxy`，直连公网被 2995 防火墙丢包，等 30s 超时才降级直连 CDN（实际起播仅 0.3s） | 禁 TP2P/QMDL（`AudioStreamP2PController.b()/P()=false` + `AudioStreamP2PHelper.p()=null`） |
| ⑦ | 去 `-quic` 后 XQUIC 仍重试 3s+（`ERROR -10`） | 替换 `qplaycloud-quic` → `qplaycloud` 连 `UrlConfig` QUIC 白名单也一并改成了 `qplaycloud.y.qq.com` | `QuicService.J()` 强制关闭 + `QuicRequestExecutor.intercpet()=false` |
| ⑧ | 切歌掉帧（187 帧）与 4s 长 GC | `TmePush`（`libpushbase.so`）解析 `accesstpush.tencentmusic.com` 失败后以 500~900 条/秒无退避死循环刷屏 | `PushNative.<clinit>()` 不加载 `pushbase` + `TMEMatrix.startMatrixCore()` 空返回 |
| ⑨ | 通知栏常驻播放通知 | `BizPlayerProvider` 将 `NotificationParams.a` 设为 `2` 并由 `PlayerNotificationManager` 刷新 `id=2` | 锁定 `NotificationParams.a = 1`（官方内置无通知开关）+ 禁 `PlayerNotificationManager.f()/g()/h()` |

---

## 三、对照实验矩阵（真机实测，Confirmed）

| 包名 | 签名 | 代码 | 结果 |
|---|---|---|---|
| 原包名 | 官方签名 | 原版 | ✅ 正常（基线） |
| 原包名 | 自有签名 | 原版 | 启动正常、推荐页「加载失败」（`musics.fcg` 全 `code:2000`） |
| 原包名 | 自有签名 | 原版 + 修①(musicu) | ✅ 推荐页完整加载 |
| `.pub` | 自有签名 | 原版 + 改包名 | ❌ 卡空壳启动页 / 灰屏（未触发完整初始化） |
| `.pub` | 自有签名 | 原版 + 修① | ❌ 仍卡空壳启动页 / 灰屏（与签名/接口修复无关） |
| `.pub` | 自有签名 | 原版 + 修① + 修②(BLUtils) | ✅ 弹协议 → 同意 → 推荐页完整加载 → 二次冷启动正常 |
| `.pub` | 自有签名 | + 修① + 修② + SignatureSpoof/VwProxyEnv + 去 `-quic` | ✅ 推荐页正常，且 `/proc/net/udp` 无 UDP 443 连接 |

---

## 四、修复详解

### 4.1 问题一：重签名后推荐页「加载失败」

**根因**：
- 推荐数据走 `car.y.qq.com/cgi-bin/musics.fcg`，请求头带 `M-Encoding: m1`、`x-sign-data-type: json`、`sign`、`mask`（native `libmer.so` 的 `MERJni.calc` 计算）；
- 重签名后服务端对该接口**所有 module 调用只回业务码 `2000`**（HTTP 200、data 为空）→ 推荐页「加载失败」；
- 其它接口（`api.tencentmusic.com` trpc、`tmead`、`report`、`qmlisten` 等）不受影响。

**定位证据链**：
1. MITM 明文取证：重打包注入 `network_security_config`（信任 user CA）+ 手机装 mitmproxy CA → 解出 `musics.fcg` 请求头/响应明文（zlib）；
2. 排除项：openapi 的 `CommonBody.sign` = `MD5(params+opiAppKey+ts)`、qimei 申请 `sign` = `MD5("qimei_qq_gaode_android"+key+ts)`，均**不含**证书指纹；
3. 签名开关：`CarMerAdapter.a(Request,byte[])` 比较 `QQMusicCGIConfig.b`（`defaultSignCgi`）与请求 cgi，相等才做 MER 签名；`b` = `car.y.qq.com/cgi-bin/musics.fcg`，同 host 另有 `musicw.fcg` / `musicu.fcg`；
4. 旁证：同类案例「sign 需要包名做验证，让请求走不加密接口即可」→ 改走 `musicu.fcg`。

**修复（1 行字符串）**：

`smali_classes4/com/tencent/qqmusiccommon/appconfig/QQMusicCGIConfig.smali` 第 74 行：

```diff
- const-string v1, "car.y.qq.com/cgi-bin/musics.fcg"
+ const-string v1, "car.y.qq.com/cgi-bin/musicu.fcg"
```

---

### 4.2 问题二：改包名 `.pub` 后卡启动页与灰屏

**根因：BootLoader 启动任务按硬编码进程名过滤**

- 各主进程启动任务分别通过 `BaseSyncTask` / `BaseBootTask` / `Task` 构造时，把「要求进程名」硬编码为 `"com.tencent.qqmusiccar"`（包括 `MainViewTask`、`EdgeTask`、`TestServiceInitBeforeEdgeInitTask`、`AdInitTask`、`NetWorkInitTask`、`SkinManagerTask`、`LifeCycleTask`、`LoginInitTask`、`PlayerInitTask`、`OpenglLeakTask`，以及沿用 `BaseSyncTask` 默认值的 `FirstInitTask`、`ChannelTask`、`MLogTask`）；
- 执行前 `Task.z()` 判定：

```java
if (!BLUtils.e(this.l /* 当前进程名 */, this.k /* 任务要求进程名 */)) {
    A(2);   // 标记跳过，直接返回（不抛错、不执行 t()）
    return;
}
```

- `BLUtils.e(cur, req)` 原逻辑只有 `"ALL_PROCESS".equals(req) || req.equals(cur)`；
- 改包名后当前进程名是 `com.tencent.qqmusiccar.pub`，**永不等于** `com.tencent.qqmusiccar` → 上述主进程启动任务全部被静默跳过：
  - `MainViewTask` 被跳过 → `AppStarterActivity.startMainView()` 从未调用 → `android:id/content` 为空，仅显示 `#FF292D3B` 窗口背景（表现为纯灰屏）；
  - `EdgeTask` 被跳过 → `OpenApiSDK.init` / `CoreAds` / `NetWorkInit` 等均未执行 → `AppStarterHandler` 后台线程触发 `SDKException: SDK已销毁或未初始化`，主线程 `what=2` 每 50ms 无限轮询，卡死在空壳 `AppStarterActivity`。

**日志特征**：仅有声明 `"ALL_PROCESS"` 的 `LiteInitTask` 等执行，没有 `MainViewTask` / `EdgeTask` / `OpenApiSDK` / `CoreAds` / `workAfterPrivacyAgree`，且出现 `SDKException: SDK已销毁或未初始化`。

**修复：`BLUtils.e()` 增加 `.pub` 进程名兼容**

`smali/com/tencent/bootloader/BLUtils.smali`：

```java
// 原逻辑
return "ALL_PROCESS".equals(required) || required.equals(current);

// 修改后
if ("ALL_PROCESS".equals(required) || required.equals(current)) return true;
if (current == null || required == null) return false;
return required.equals(current.replace("com.tencent.qqmusiccar.pub", "com.tencent.qqmusiccar"));
```

smali 等价实现用 `String.replace(CharSequence, CharSequence)`，同时兼容主进程 `…pub` 与子进程 `…pub:xxx`；**原包名行为完全不变**。

**定位过程中的排除项（岔路）**：
- `NoClassDefFoundError: BaseCgiRequest` / `Global$GlobalListener` —— 原版同样存在（只引用无定义），红鲱鱼；
- `ImportantPreferences` 协议状态 / 冷启动时序 —— 非主因；
- 5 处 smali 硬编码 authority（`SearchContract`、`SearchProvider`×2、`UpdateUtilKt`、`PlayProcessProviderUri$2`）—— 已同步为 `.pub`（干净起见保留），但非卡启动主因；
- 「签名绑定登录态」旧判断 —— 已被对照实验推翻（推荐内容是公共流）。

---

### 4.3 问题三：QUIC/UDP 443 未降级

**现象（真机取证）**：

- `/proc/net/udp` 里 uid 10317（`com.tencent.qqmusiccar.pub`）存在一条 ESTABLISHED 的 UDP socket：
  `192.168.0.107:43420 → 140.206.162.175:443`；
- logcat：`libtquic.so` / `libXquic.so` 加载（`XQUIC JNI_OnLoad`）、`com.tme.cyclone.adapter.xquic.QuicRequestExecutor` 在用；
- 域名归属：DoH 解析 `qplaycloud-quic.y.qq.com` → `140.206.162.175` / `220.196.132.187`（命中）；
- 原因：Android 的 `settings put global http_proxy` 只作用于 TCP HTTP(S) 代理（CONNECT），UDP 不走 HTTP 代理，QUIC 直连。

**修复**：7 个文件共 16 处 `qplaycloud-quic.y.qq.com` → `qplaycloud.y.qq.com`：

| 文件 | 处数 |
|---|---|
| `openapisdk/business_common/cgi/UrlConfig.smali` | 4 |
| `openapisdk/hologram/QuicService$initQuic$1.smali` | 1 |
| `commercesdk/network/UrlConfig.smali` | 3 |
| `commercesdk/network/CycloneHelper$init$3$2.smali` | 2 |
| `qplayer/impl/cyclone/DefaultInitNetworkApi.smali` | 2 |
| `qqmusiccar/v2/net/cyclone/CarInitNetworkAPiImpl.smali` | 2 |
| `qqmusiccar/v3/fragment/basemode/BaseModeViewModel.smali` | 2 |

**验证**：
- `/proc/net/udp` 中 uid 10317 的 UDP 443 ESTABLISHED 连接消失（连续 3 次采样只剩未连接绑定 socket `00000000:A7A7 state 07`）；
- 全机 `/proc/net/udp` + `/proc/net/udp6` 无任何远端端口 443 的 UDP 连接；
- 网关日志出现 `qplaycloud.y.qq.com` 的 TCP CONNECT；推荐页完整加载。

---

### 4.4 增强一：SignatureSpoof 签名还原

借鉴汽水音乐方案（[`soda-music/src/com/vwid/sodaproxy/SignatureSpoof.java`](soda-music/src/com/vwid/sodaproxy/SignatureSpoof.java)）。

- 新增 `classes7.dex`（包 `com.vwid.qqproxy`），源码：[`qq-music/src/com/vwid/qqproxy/SignatureSpoof.java`](qq-music/src/com/vwid/qqproxy/SignatureSpoof.java)；
- Hook `PackageInfo.CREATOR`（Parcel 反序列化）+ `IPackageManager`（`getPackageInfo` 返回值）双层拦截；
- 把 `com.tencent.qqmusiccar.pub`（及 `com.tencent.qqmusiccar`）的签名替换为**腾讯原版证书**（来自 `orig-qqmusiccar.apk` 的 `META-INF/ANDROIDR.RSA`）：

| 指纹 | 值 |
|---|---|
| MD5 | `cbd27cd7c861227d013a25b2d10f0799` |
| SHA-1 | `bb987d06225a0f0e67e37ad5709af8fe6795df56` |
| SHA-256 | `bf3db8c6cbbf11104eb62fc20e9dfb27b37445d84bdb529241ed498b0044fa1e` |

- 注入点：`MusicApplication.attachBaseContext(Context)` 开头（`invoke-static {p1}, Lcom/vwid/qqproxy/SignatureSpoof;->install(Landroid/content/Context;)V`）；
- 真机日志：

```
I QQSig: installed: creatorHook=true ipmHook=true
I QQSig: selfCheck pkg=com.tencent.qqmusiccar.pub MD5=cbd27cd7... SHA1=bb987d06... SHA256=bf3db8c6...
```

---

### 4.5 增强二：VwProxyEnv 内置代理环境

源码：[`qq-music/src/com/vwid/qqproxy/VwProxyEnv.java`](qq-music/src/com/vwid/qqproxy/VwProxyEnv.java)

- `android.system.Os.setenv` 设置 `http_proxy` / `https_proxy` / `no_proxy`；
- `System.setProperty` 同步 `http.proxyHost/Port`、`https.proxyHost/Port`（Java 层 OkHttp 等也能读到）；
- 代理地址优先级：
  1. 探测 `127.0.0.1:10808`（300ms Socket connect）可达 → `http://127.0.0.1:10808`（车机上的**高德代理桥 `AmapClusterBridge`**，回环任意 UID 放行、桥本身已在 B2C 白名单，可免去给 `.pub` 新 UID 加白名单）；
  2. 系统 `global http_proxy`（手机测试环境 `127.0.0.1:10808`）；
  3. 兜底 `http://[fd53:7cb8:383:3::108]:50007`（车机 B2C 代理）。
- 注入点同 `SignatureSpoof`（`attachBaseContext` 开头）；
- 真机日志：

```
I QQProxyEnv: java proxy props: 127.0.0.1:10808
I QQProxyEnv: native proxy env installed: http://127.0.0.1:10808
```

---

### 4.6 车机实测切歌慢（30s+）修复与砍掉通知栏常驻

在实车 ICAS3（2995，UID `10091`）抓取完整切歌 logcat 与 `/proc/net/tcp` 后，定位到 4 个切歌慢根因并一并处理通知栏常驻（自动化补丁脚本见 [`qq-music/apply_fastswitch_patch.py`](qq-music/apply_fastswitch_patch.py)）：

1. **主因（30.1 秒硬卡）：禁用 TP2P/QMDL（`libtp2p.so`）**
   - 切歌时 `DownloadServiceLoader` 先 ping `http://127.0.0.1:<port>/vod.p2p.com/ping_server` 返回 200，随后向 `libtp2p.so` 本地代理请求音频流；但 `libtp2p.so` 不读取 `http_proxy` 环境变量，直连 `evdns`（`119.29.29.29/223.5.5.5`）和 CDN 被车机防火墙静默丢包，硬等 `0x7530`（30,000 ms）超时后才降级到 Java 直连 `isure6-stream-xyy6.tencentmusic.com`（降级后仅 **0.3 秒**即解码出声）。
   - 修复：`AudioStreamP2PController.b()`（`canUseP2P`）与 `P()` 均返回 `false`，`AudioStreamP2PHelper.p()` 返回 `null`（所有调用方已核验空安全），不再加载 `libtp2p.so` 或监听 4 个回环端口。
2. **次因一（3 秒+ 重试）：逻辑层彻底关闭 XQUIC**
   - 此前字符串替换把 `UrlConfig.<clinit>` 与 `QuicService$initQuic$1.i()` 的白名单也改成了 `qplaycloud.y.qq.com`，导致 `music_open_api.fcg` 反而命中 QUIC，在车机上连续报 `tquic_endpoint.cc(597) write packet[len: 1200] error: ERROR -10` 重试 3.16 秒。
   - 修复：`QuicService.J()` 入口强制 `p2 = 0`（`this.b = false` 直接返回，不加载 `libXquic.so`/`libtquic.so`），同时 `QuicRequestExecutor.intercpet()` 直接返回 `false`。
3. **次因二（主线程掉帧 & 4s GC）：停掉 `TmePush` 重试风暴**
   - `libpushbase.so` 解析 `accesstpush.tencentmusic.com` 失败后无退避死循环重连（13.4 秒打出 7,465 条 `E/TmePush`，峰值 896 条/秒），伴随 `GC total 4.182s` 与 `Choreographer: Skipped 187 frames`。
   - 修复：`PushNative.<clinit>()` 不调用 `System.loadLibrary("pushbase")`（保持 `PushNative.a = false`），`TMEMatrix.startMatrixCore()` 空返回。
4. **次因三：修复 `VwProxyEnv` 主线程探测失败误落回 B2B 代理 `ip6-ivi:50006`**
   - 原 `probe("127.0.0.1", 10808)` 在 `attachBaseContext()` 主线程执行同步 `Socket.connect()`，在 `targetSdk=33` 下抛 `NetworkOnMainThreadException` 被吞，回退到全局代理 `ip6-ivi:50006`（B2B 端口，非 B2C `50007`）。
   - 修复：[`VwProxyEnv.java`](qq-music/src/com/vwid/qqproxy/VwProxyEnv.java) 改为子线程 `QQProxyProbe` 探测（`join(450)`）、过滤 `*:50006` / `ip6-ivi:50006`、补齐 `http.nonProxyHosts` / `https.nonProxyHosts`（`localhost|127.0.0.1|::1`）及大写 `HTTP_PROXY` / `HTTPS_PROXY` / `NO_PROXY`。
5. **砍掉通知栏常驻**
   - `BizPlayerProvider` 与 `QQPlayerServiceNew` 锁定内置无通知开关 `NotificationParams.a = 1`（走官方自带的 `[makeForeground] not show Notification` 与 `startService` 分支，避免 5 秒前台服务崩溃，且不影响 `MediaSession` 切歌/媒体卡片），同时禁用 `PlayerNotificationManager.f()/g()/h()`。
   - 若切到导航后台听歌需要保留前台服务保活，可用 `apply_fastswitch_patch.py --keep-notif` 构建并配合 `adb shell appops set com.tencent.qqmusiccar.pub POST_NOTIFICATION ignore` 系统级隐藏通知。

---

## 五、手机代理环境模拟（对齐车机）

车机上 `AmapClusterBridge`（`com.vwid.amapbridge`，俗称「高德代理桥」）：

| 监听 | 用途 | 上游 |
|---|---|---|
| `127.0.0.1:10808` | HTTP 代理 | `[fd53:7cb8:383:3::108]:50007` |
| `127.0.0.1:10809` | SOCKS5 | 同上 |
| `127.0.0.1:18883` | MQTT 隧道 | 同上 |

手机上模拟该环境：

```bash
# 手机全局代理指向 127.0.0.1:10808（端口号对齐高德代理桥）
adb shell settings put global http_proxy 127.0.0.1:10808
# 反向映射：手机 10808 → 本机网关 18080（另保留 18080 / 50007）
adb reverse tcp:10808 tcp:18080
adb reverse tcp:18080 tcp:18080
adb reverse tcp:50007 tcp:18080
```

链路：`手机 App → 127.0.0.1:10808 → adb reverse → 本机网关 127.0.0.1:18080（仅 TCP，不转发 UDP/QUIC）→ 127.0.0.1:7890 → 公网`。

> 注意：`adb reverse` 会随 adb daemon 回收而失效，需后台循环保活（`while true; do adb connect …; adb reverse …; sleep 3; done`）。

---

## 六、最终产物与全部改动清单

### 6.1 最终产物

| 项 | 值 |
|---|---|
| 文件 | [`qq-music/qqmusiccar-pub-musicu-sigproxy-noquic-nop2p-nonotif.apk`](qq-music/qqmusiccar-pub-musicu-sigproxy-noquic-nop2p-nonotif.apk) |
| 大小 | 84,702,279 字节 |
| 包名 | `com.tencent.qqmusiccar.pub` |
| 显示名 | QQ音乐公众版 |
| 签名 | v1 / v2 / v3 全通过；自有证书 `CN=QQMusic Public, O=VWID, C=CN`，SHA-256 `ecdd486fab0f6e185ea5be7b3269a97335092668e5f3537326931b855ce0f4e5` |
| APK SHA-256 | `6c074c57ccaa6f17e0078d7f77361d76a55b48777013086bf00b22839d00ee08` |
| 源码与脚本 | [`qq-music/src/com/vwid/qqproxy/`](qq-music/src/com/vwid/qqproxy/)（`SignatureSpoof.java`、`VwProxyEnv.java`）+ [`qq-music/apply_fastswitch_patch.py`](qq-music/apply_fastswitch_patch.py) |

### 6.2 全部改动清单

| # | 文件 | 改动 |
|---|---|---|
| 1 | `smali_classes4/com/tencent/qqmusiccommon/appconfig/QQMusicCGIConfig.smali` | `musics.fcg` → `musicu.fcg` |
| 2 | `smali/com/tencent/bootloader/BLUtils.smali`（`e()`） | `.pub` 进程名兼容 |
| 3 | `AndroidManifest.xml` | `package` → `com.tencent.qqmusiccar.pub`；authorities / permissions / taskAffinity 同步 `.pub` |
| 4 | `res/values*/strings.xml` | `app_name` → QQ音乐公众版 |
| 5 | 5 处 smali 硬编码 authority | 同步 `.pub`（`SearchContract` / `SearchProvider`×2 / `UpdateUtilKt` / `PlayProcessProviderUri$2`） |
| 6 | `classes7.dex`（新增） | `SignatureSpoof` + `VwProxyEnv`（子线程探测 `127.0.0.1:10808`、跳过 `:50006`、补 `nonProxyHosts`），注入 `MusicApplication.attachBaseContext()` |
| 7 | 7 个 smali（16 处）+ `QuicService` + `QuicRequestExecutor` | 去 `-quic` 域名 + 逻辑层彻底关闭 XQUIC（`QuicService.J` 强制 `p2=0`、`QuicRequestExecutor.intercpet=false`） |
| 8 | `AudioStreamP2PController` + `AudioStreamP2PHelper` | 禁用 TP2P/QMDL（`b()/P()=false`、`p()=null`），消除切歌 30.1s 卡死 |
| 9 | `PushNative` + `TMEMatrix` | 不加载 `libpushbase.so` + `startMatrixCore()` 空返回，消除 `TmePush` 刷屏风暴 |
| 10 | `BizPlayerProvider` + `QQPlayerServiceNew` + `PlayerNotificationManager` | 锁定 `NotificationParams.a = 1` + 禁用 `f()/g()/h()`，砍掉通知栏常驻 |

### 6.3 历史版本产物

| 文件 | SHA-256 | 说明 |
|---|---|---|
| `orig-qqmusiccar.apk` | `09e830e56bc4c2d39867b5fb5190371101fa8a552ac10af291d0e7ff87a645ff` | 官方原版（3.18.0.3） |
| `qqmusiccar-mitm-inspect.apk` | `5df761727cda4e51fb5b6d62e9a9efe50f89995e0b9f10342fbaa6f0d893de2b` | MITM 取证包（注入 `network_security_config` 信任用户 CA） |
| `qqmusiccar-public-vw-proxy.apk` | `31aaf3beea2bb4164ade40ca52a1babc7409ae5a0e75b2dc1341187824457ee8` | 早期公众版 + 固定车机代理 env 实验包（已被最终版取代） |
| `qqmusiccar-resigned-musicu.apk` | `dd23ea8b5b876e1d900b2ba82fe8585fcb8ab21d02b114ea19c5f3b3fc1c9bb0` | 同包名 + musicu 修复（首个可用修复版） |
| `qqmusiccar-public-resigned.apk` | `2cd635446eb3d65e996bb6b611adcafaa6aa96fc96321fb11455a7acc2b11b46` | 旧公众版重新签名 |
| `qqmusiccar-public-clean.apk` | `e9d01f2fe9a8bdb2a56a1aa68ece5b41f4a3da84383c34024de76ab0ebec195a` | 原版代码 + `.pub` 包名（实验包） |
| `qqmusiccar-pub-musicu.apk` | `427877e50f21404180fa3b1a8745bc499bc045868f3124eeeb2b3f0cf867c362` | `.pub` + musicu（卡启动，未含 BLUtils 修复） |
| `qqmusiccar-pub-musicu-fix.apk` | `67ddbae5db89c9469afd1eea17078d41d84461189915e7ee410173d3bd21a98d` | `.pub` + musicu + BLUtils（启动修复） |
| `qqmusiccar-pub-musicu-sigproxy.apk` | `ed72c40fca18fe397655f9ddc27d7e6038f95ecd25ee3fea97929020eef12a97` | + SignatureSpoof + VwProxyEnv(10808) |
| `qqmusiccar-pub-musicu-sigproxy-noquic.apk` | `25ed937b17511de3a3ee33b9c65c6a6e61acef68f3b29c2a8bcc76c9ee9dbed6` | + 去 `-quic` 域名（实车发现 TP2P 30s 卡切歌） |
| `qqmusiccar-pub-musicu-sigproxy-noquic-nop2p.apk` | `ea1994cb1e1743de2a9843258ed5c54b554f566e55c5517cec88434f377a81ac` | + 切歌提速 4 项修复（保留前台通知，可用 `--keep-notif` 复现） |
| `qqmusiccar-pub-musicu-sigproxy-noquic-nop2p-nonotif.apk` | `6c074c57ccaa6f17e0078d7f77361d76a55b48777013086bf00b22839d00ee08` | **最终版**：+ 切歌提速 4 项修复 + 砍掉通知栏常驻 |

---

## 七、真机验证记录

| 步骤 | 结果 |
|---|---|
| 首启 | ✅ 正常弹出用户协议（旧 `.pub` 版从不弹） |
| 点「同意」 | ✅ `workAfterPrivacyAgree` → `NetWorkInitTask` / `EdgeTask` → `OpenApiSDK: QQMusic SDK start, ver:5.2.68` → `CoreAds: init` |
| 推荐页 | ✅ 完整加载（为你推荐 / 猜你喜欢 / 大家都在听 / 自驾出行 / 你的歌单宝藏库） |
| 二次冷启动 | ✅ 正常（y.gtimg.cn、qpic、car.y.qq.com 等，弹扫码登录框） |
| 签名还原 | ✅ `QQSig: installed: creatorHook=true ipmHook=true`；selfCheck 为腾讯原版指纹 |
| 代理 env | ✅ `QQProxyEnv: java proxy props: 127.0.0.1:10808` / `native proxy env installed: http://127.0.0.1:10808` |
| QUIC 消除 | ✅ `/proc/net/udp` 无 UDP 443 ESTABLISHED；全机无远端 443 的 UDP 连接 |
| 业务请求 | ✅ 网关日志 `qplaycloud.y.qq.com` TCP CONNECT、`y.gtimg.cn`、`qpic.y.qq.com`、`isure6.stream.qqmusic.qq.com` 等 |

证据截图（[`qq-music/evidence/`](qq-music/evidence/)）：

- [`pub-privacy-dialog.png`](qq-music/evidence/pub-privacy-dialog.png) — 首启协议弹窗
- [`pub-recommend-loaded.png`](qq-music/evidence/pub-recommend-loaded.png) — 推荐页完整加载
- [`pub-recommend-2nd-launch.png`](qq-music/evidence/pub-recommend-2nd-launch.png) — 二次冷启动
- [`pub-sigproxy-recommend.png`](qq-music/evidence/pub-sigproxy-recommend.png) — SignatureSpoof + VwProxyEnv 版
- [`pub-sigproxy-10808.png`](qq-music/evidence/pub-sigproxy-10808.png) — 10808 桥版
- [`noquic-recommend.png`](qq-music/evidence/noquic-recommend.png) — 去 `-quic` 版
- [`musicu-recommend.png`](qq-music/evidence/musicu-recommend.png) — musicu 修复版

---

## 八、复现步骤

```bash
# 0) 补齐工具链 PATH（java / javac / d8 / zipalign / apksigner / adb）
export PATH="$PWD/deploy/android-venv/jdk/bin:$PWD/tools/android-toolchain/android-11:$PWD/tools:$PATH"

# 1) 反编译
java -jar tools/smali/apktool.jar d orig-qqmusiccar.apk -o qqm

# 2) 按「改动清单」修改 smali / manifest / strings
#    （1) QQMusicCGIConfig: musics.fcg → musicu.fcg
#      2) BLUtils.e: .pub 进程名兼容
#      3) manifest: package/authorities → .pub
#      4) strings: app_name → QQ音乐公众版
#      5) 5 处硬编码 authority → .pub
#      6) 7 文件 16 处 qplaycloud-quic → qplaycloud
#      7) MusicApplication.attachBaseContext 注入 SignatureSpoof/VwProxyEnv）

# 2.5) 应用切歌提速与去常驻通知 smali 补丁（如需保留前台通知加 --keep-notif）
python3 qq-music/apply_fastswitch_patch.py qqm

# 3) 编译 classes7.dex（com.vwid.qqproxy 两个 Java 类）
javac -source 1.8 -target 1.8 -encoding UTF-8 \
  -classpath tools/android-toolchain/android-9/android.jar \
  -d /tmp/qqproxy_build/classes \
  qq-music/src/com/vwid/qqproxy/*.java
d8 --min-api 24 --lib tools/android-toolchain/android-9/android.jar \
  --output /tmp/qqproxy_build/dex /tmp/qqproxy_build/classes/com/vwid/qqproxy/*.class

# 4) apktool 打包 → 把 classes7.dex 插入 zip（deflate）→ zipalign → 签名
java -jar tools/smali/apktool.jar b qqm -o unsigned.apk
#  （python zipfile 把 classes7.dex 追加进 unsigned.apk）
zipalign -f -p 4 unsigned.apk aligned.apk
apksigner sign --ks /path/to/your-qqmusic.jks --ks-key-alias qqmusic \
  --ks-pass pass:<your_pass> --key-pass pass:<your_pass> \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out qqmusiccar-pub-musicu-sigproxy-noquic-nop2p-nonotif.apk aligned.apk

# 5) 装机（非官方签名需先卸官方版或临时关闭 verifier）
adb shell "settings put global verifier_verify_adb_installs 0; settings put global package_verifier_enable 0"
adb install -r qqmusiccar-pub-musicu-sigproxy-noquic-nop2p-nonotif.apk
adb shell "settings put global verifier_verify_adb_installs 1; settings put global package_verifier_enable 1"
```

> 签名 keystore 请本地自行用 `keytool -genkeypair` 生成（不随仓库分发）。

---

## 九、踩坑记录

- **`adb reverse` 随 adb daemon 回收**：每条命令结束连接即断开，曾造成「官方版也加载失败」的假阴性误判。对照测试必须用后台循环保活（`while true; do adb connect …; adb reverse tcp:10808 tcp:18080; sleep 3; done`）。
- **release 版网络日志被关闭**：只能靠 MITM（注入 `network_security_config` 信任 user CA + 手机安装 mitmproxy CA）拿明文。
- **smali diff 噪声**：apktool 重打包后大量字段默认值差异，真正改动很少（需看语义）。
- **点击协议按钮需精确坐标**：用 `uiautomator dump` 取 bounds 中心再 `input tap`。
- **`zip -0` 重打包会让 APK 体积翻倍**（190MB）；应直接 `apksigner sign` 原包或保留原压缩方式。
- **`d8` 需要 `java` 在 PATH 中**（`exec: java: 未找到` 报错时补 PATH）。
- **手机屏幕锁屏**：`input keyevent KEYCODE_WAKEUP` + 上滑解锁后再启动 App。
- 沙箱每命令回收 adb daemon：`connect/reverse/install/proxy/launch` 最好同命令完成；无线 adb 端口会变（需重扫或重连）。

---

## 十、遗留事项与备注

- 手机测试代理环境（10808）靠 `adb reverse` 保活；车机上对应的是 `AmapClusterBridge`（高德代理桥）10808 → `[fd53:7cb8:383:3::108]:50007`，无需 adb。
- `SignatureSpoof` 只替换了 `PackageInfo` 层返回的签名（`getPackageInfo` / `Parcel` 路径）；如遇 native 层直接读 APK 证书的校验，需另行处理。（注：`SignatureSpoof.java` 顶部注释中手写的 SHA-1 示例为旧值，实际内嵌的 `ORIG_CERT_B64` 证书 DER 字节与真机 selfCheck 均为腾讯原版 SHA-1 `bb987d06...`。）
- 去 `-quic` 后所有请求走 TCP 443 经代理；如果车机端有 QUIC 专属业务依赖，需留意（当前验证推荐页/播放正常）。
- 探针环境遗留：虚拟网关 `127.0.0.1:18080`（→7890）、mitmproxy `18081`（upstream 7890）、手机已装 mitmproxy 用户 CA、adb reverse 保活后台任务。
- 旧版 `qqmusiccar-public-vw-proxy.apk`（早期带 `VwProxyEnv` 固定车机代理的包）已被上述流程取代，仅作历史留档。

---

> 证据分级：**Confirmed** 为真机/本机可复现实测；文档整理于 2026-12-29。
