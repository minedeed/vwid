# QQ音乐车机版 · 公众版改包修复全记录

> 2026-12-29 · 真机 Samsung SM-F711U（Android 15, arm64）· QQ音乐车机版 3.18.0.3（`com.tencent.qqmusiccar`）
> 目标：改名为「QQ音乐公众版」、换包名 `com.tencent.qqmusiccar.pub`、用自有 keystore 重签后，启动与推荐页全部正常

## 一句话结论

三个问题、三个根因、七项改动（含签名还原与代理增强）：

1. **重签名后推荐页加载失败** → 推荐接口 `car.y.qq.com/cgi-bin/musics.fcg` 走 MER 加密签名，重签后服务端所有 module 回业务码 `2000`；修复＝`QQMusicCGIConfig` 把它换成同域不加密接口 `musicu.fcg`。
2. **改包名 `.pub` 后卡启动页 / 灰屏** → BootLoader 启动任务把「要求进程名」硬编码成 `com.tencent.qqmusiccar`，`.pub` 下进程名不匹配导致主进程启动任务被跳过；修复＝`BLUtils.e()` 加 `.pub` 进程名兼容。
3. **QUIC/UDP 443 未降级 + 车机代理与签名增强** → 7 文件 16 处去 `-quic` 域名，并新增 `SignatureSpoof`（还原腾讯原版签名）与 `VwProxyEnv`（子线程探测 `127.0.0.1:10808` 高德代理桥，跳过 B2B `:50006`）。
4. **车机实测切歌慢 30s+ 与通知栏常驻** → 禁用 TP2P/QMDL（消除 30.1s 本地代理超时）、逻辑层禁 XQUIC（消除 `music_open_api.fcg` UDP `ERROR -10` 重试）、禁用 `TmePush` 无退避刷屏风暴，并锁定 `NotificationParams.a = 1` + 禁用 `PlayerNotificationManager` 砍掉常驻通知。

最终产物：[`qqmusiccar-pub-musicu-sigproxy-noquic-nop2p-nonotif.apk`](qqmusiccar-pub-musicu-sigproxy-noquic-nop2p-nonotif.apk)（包名 `com.tencent.qqmusiccar.pub`，显示名「QQ音乐公众版」，SHA-256 `6c074c57...d00ee08`；旧里程碑包见历史表）。

---

## 一、对照实验矩阵（全部真机实测，Confirmed）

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

## 二、问题①：重签名后推荐页「加载失败」

### 根因

- 推荐数据走 `car.y.qq.com/cgi-bin/musics.fcg`，请求头带 `M-Encoding: m1`、`x-sign-data-type: json`、`sign`、`mask`（native `libmer.so` 的 `MERJni.calc` 计算）；
- 重签名后服务端对该接口**所有 module 调用只回业务码 `2000`**（HTTP 200、data 为空）→ 推荐页「加载失败」；
- 其它接口（`api.tencentmusic.com` trpc、`tmead`、`report`、`qmlisten` 等）不受影响 → 登录/播放/搜索正常。

### 定位证据链

1. **MITM 明文取证**：重打包注入 `network_security_config`（信任 user CA）+ 手机装 mitmproxy CA → 解出 `musics.fcg` 请求头/响应明文（zlib）。
2. **排除项**：openapi 的 `CommonBody.sign` = `MD5(params+opiAppKey+ts)`、qimei 申请 `sign` = `MD5("qimei_qq_gaode_android"+key+ts)`，均**不含**证书指纹。
3. **签名开关**：`CarMerAdapter.a(Request,byte[])` 比较 `QQMusicCGIConfig.b`（`defaultSignCgi`）与请求 cgi，相等才做 MER 签名；`b` = `car.y.qq.com/cgi-bin/musics.fcg`，同 host 另有 `musicw.fcg` / `musicu.fcg`。
4. **旁证**：同类案例「sign 需要包名做验证，让请求走不加密接口即可」→ 改走 `musicu.fcg`。

### 修复（1 行字符串）

`smali_classes4/com/tencent/qqmusiccommon/appconfig/QQMusicCGIConfig.smali` 第 74 行：

```diff
- const-string v1, "car.y.qq.com/cgi-bin/musics.fcg"
+ const-string v1, "car.y.qq.com/cgi-bin/musicu.fcg"
```

---

## 三、问题②：改包名 `.pub` 后卡启动页 / 灰屏

### 根因：BootLoader 启动任务按硬编码进程名过滤

- 各主进程启动任务分别通过 `BaseSyncTask` / `BaseBootTask` / `Task` 构造时，把「要求进程名」硬编码为 `"com.tencent.qqmusiccar"`（包括 `MainViewTask`、`EdgeTask`、`AdInitTask`、`NetWorkInitTask`、`SkinManagerTask`、`LifeCycleTask`、`LoginInitTask`、`PlayerInitTask`、`OpenglLeakTask`，以及沿用 `BaseSyncTask` 默认值的 `FirstInitTask`、`ChannelTask`、`MLogTask`）；
- 执行前 `Task.z()` 判定：

```java
if (!BLUtils.e(this.l /* 当前进程名 */, this.k /* 任务要求进程名 */)) {
    A(2);   // 标记跳过，直接返回（不抛错、不执行 t()）
    return;
}
```

- `BLUtils.e(cur, req)` 原逻辑只有 `"ALL_PROCESS".equals(req) || req.equals(cur)`；
- 改包名后当前进程名是 `com.tencent.qqmusiccar.pub`，**永不等于** `com.tencent.qqmusiccar` → 主进程启动任务全部被静默跳过 → `MainViewTask`（`startMainView`）和 `EdgeTask`（`OpenApiSDK.init` / `CoreAds` / `NetWorkInit`）均不执行 → 卡在 `android:id/content` 为空的 `AppStarterActivity`（表现为 `#292D3B` 灰屏）。

**日志特征**：仅有 `LiteInitTask` 等 `"ALL_PROCESS"` 任务执行，没有 `MainViewTask` / `EdgeTask` / `OpenApiSDK` / `CoreAds` / `workAfterPrivacyAgree`，且出现 `SDKException: SDK已销毁或未初始化`。

### 修复：`BLUtils.e()` 增加 `.pub` 进程名兼容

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

### 定位过程中的排除项（曾走过的岔路）

- `NoClassDefFoundError: BaseCgiRequest` / `Global$GlobalListener` —— 原版同样存在（只引用无定义），红鲱鱼；
- `ImportantPreferences` 协议状态 / 冷启动时序 —— 非主因；
- 5 处 smali 硬编码 authority（`SearchContract`、`SearchProvider`×2、`UpdateUtilKt`、`PlayProcessProviderUri$2`）—— 已同步为 `.pub`（干净起见保留），但非卡启动主因；
- 「签名绑定登录态」旧判断 —— 已被对照实验推翻（推荐内容是公共流）。

---

## 四、基础修复里程碑产物与校验

> 最新完整版（含签名还原、代理 env、切歌提速与去常驻通知）见第八节 `qqmusiccar-pub-musicu-sigproxy-noquic-nop2p-nonotif.apk`。

| 项 | 值 |
|---|---|
| 里程碑文件 | `qqmusiccar-pub-musicu-fix.apk`（本地构建基础修复版，不含第八节增强，不入库） |
| 大小 | 84,698,125 字节 |
| 包名 | `com.tencent.qqmusiccar.pub` |
| 显示名 | QQ音乐公众版 |
| 签名 | v1 / v2 / v3 全通过；证书 `CN=QQMusic Public, O=VWID, C=CN`，SHA-256 `ecdd486fab0f6e185ea5be7b3269a97335092668e5f3537326931b855ce0f4e5` |
| APK SHA-256 | `67ddbae5db89c9469afd1eea17078d41d84461189915e7ee410173d3bd21a98d` |

### 基础修复改动清单（最终版另含第八节 2 项改动）

| # | 文件 | 改动 |
|---|---|---|
| 1 | `smali_classes4/com/tencent/qqmusiccommon/appconfig/QQMusicCGIConfig.smali` | `musics.fcg` → `musicu.fcg` |
| 2 | `smali/com/tencent/bootloader/BLUtils.smali`（`e()`） | `.pub` 进程名兼容 |
| 3 | `AndroidManifest.xml` | `package` → `com.tencent.qqmusiccar.pub`；authorities / permissions / taskAffinity 同步 `.pub` |
| 4 | `res/values*/strings.xml` | `app_name` → QQ音乐公众版 |
| 5 | 5 处 smali 硬编码 authority | 同步 `.pub`（见上） |

---

## 五、真机验证记录

| 步骤 | 结果 |
|---|---|
| 首启 | ✅ 正常弹出用户协议（旧 `.pub` 版从不弹） |
| 点「同意」 | ✅ `workAfterPrivacyAgree` → `NetWorkInitTask` / `EdgeTask` → `OpenApiSDK: QQMusic SDK start, ver:5.2.68` → `CoreAds: init` |
| 推荐页 | ✅ 完整加载（为你推荐 / 猜你喜欢 / 大家都在听 / 自驾出行 / 你的歌单宝藏库） |
| 二次冷启动 | ✅ 正常（y.gtimg.cn×31、qpic×8、car.y.qq.com×4、qplaycloud-quic×6…，弹扫码登录框） |

证据截图：[`evidence/pub-privacy-dialog.png`](evidence/pub-privacy-dialog.png)、[`evidence/pub-recommend-loaded.png`](evidence/pub-recommend-loaded.png)、[`evidence/pub-recommend-2nd-launch.png`](evidence/pub-recommend-2nd-launch.png)。

---

## 六、复现 / 构建命令

```bash
# 补齐工具链 PATH
export PATH="$PWD/deploy/android-venv/jdk/bin:$PWD/tools/android-toolchain/android-11:$PWD/tools:$PATH"

# 反编译
java -jar tools/smali/apktool.jar d orig-qqmusiccar.apk -o qqm
# ...按「改动清单」修改...
# 打包 → 对齐 → 签名
java -jar tools/smali/apktool.jar b qqm -o unsigned.apk
zipalign -f -p 4 unsigned.apk aligned.apk
apksigner sign --ks /path/to/your-qqmusic.jks --ks-key-alias qqmusic \
  --ks-pass pass:<your_pass> --key-pass pass:<your_pass> \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out qqmusiccar-pub-musicu-fix.apk aligned.apk

# 装机（非官方签名需先卸官方版或临时关闭 verifier）
adb shell "settings put global verifier_verify_adb_installs 0; settings put global package_verifier_enable 0"
adb install -r qqmusiccar-pub-musicu-fix.apk
adb shell "settings put global verifier_verify_adb_installs 1; settings put global package_verifier_enable 1"
```

> 签名 keystore 请本地自行生成（不随仓库分发）。

---

## 七、踩坑记录

- **`adb reverse` 随 adb daemon 回收**：每条命令结束连接即断开，曾造成「官方版也加载失败」的假阴性误判。对照测试必须用后台循环保活（`while true; do adb connect …; adb reverse tcp:18080 tcp:18080; sleep 2; done`）。
- **release 版网络日志被关闭**：只能靠 MITM（注入 `network_security_config` 信任 user CA + 手机安装 mitmproxy CA）拿明文。
- **smali diff 噪声**：apktool 重打包后大量字段默认值差异，真正改动很少（需看语义）。
- **点击协议按钮需精确坐标**：用 `uiautomator dump` 取 bounds 中心再 `input tap`。
- 探针环境遗留：虚拟网关 18080（→7890）、mitmproxy 18081（upstream 7890）、手机已装 mitmproxy 用户 CA、adb reverse 保活后台任务。

---

## 八、后续增强（2026-12-29 下午）

### 8.1 SignatureSpoof（签名还原，借鉴汽水音乐）

- 新增 `classes7.dex`（`com.vwid.qqproxy.SignatureSpoof`），Hook `PackageInfo.CREATOR` + `IPackageManager`，把 `com.tencent.qqmusiccar.pub` 的签名还原为**腾讯原版证书**（MD5 `cbd27cd7c861227d013a25b2d10f0799` / SHA1 `bb987d06225a0f0e67e37ad5709af8fe6795df56` / SHA256 `bf3db8c6…fa1e`）；
- 注入点：`MusicApplication.attachBaseContext()` 开头；
- 真机日志：`QQSig: installed: creatorHook=true ipmHook=true`、`selfCheck pkg=com.tencent.qqmusiccar.pub MD5=cbd27cd7…`。

### 8.2 VwProxyEnv（内置代理环境变量）

- `Os.setenv` 设置 `http_proxy` / `https_proxy` / `no_proxy`；并 `System.setProperty("http.proxyHost"…)` 同步 Java 层；
- 优先级：探测 `127.0.0.1:10808`（车机上的高德代理桥 `AmapClusterBridge`，已 B2C 白名单、回环任意 UID 可达）→ 系统 `global http_proxy` → `http://[fd53:7cb8:383:3::108]:50007`；
- 真机日志：`QQProxyEnv: native proxy env installed: http://127.0.0.1:10808` / `java proxy props: 127.0.0.1:10808`。

### 8.3 去 `-quic` 域名（彻底关闭 QUIC）

- 7 个文件 16 处 `qplaycloud-quic.y.qq.com` → `qplaycloud.y.qq.com`（`UrlConfig`×2、`QuicService$initQuic$1`、`CycloneHelper$init$3$2`、`DefaultInitNetworkApi`、`BaseModeViewModel`、`CarInitNetworkAPiImpl`）；
- 验证：`/proc/net/udp` 中 uid 10317 的 `→ 140.206.162.175:443 ESTABLISHED` 消失（连续采样仅剩未连接绑定 socket）；网关出现 `qplaycloud.y.qq.com` TCP CONNECT；推荐页正常。

### 8.4 手机代理环境模拟（对齐车机）

| 项 | 值 |
|---|---|
| 手机全局代理 | `settings put global http_proxy 127.0.0.1:10808`（端口对齐高德代理桥） |
| adb reverse | `tcp:10808 → tcp:18080`（另保留 18080 / 50007 映射），后台循环保活 |
| 出口 | 本机 `127.0.0.1:18080` 仅 TCP 网关（不转发 UDP/QUIC）→ `127.0.0.1:7890` → 公网 |
| 车机等价物 | `AmapClusterBridge` 127.0.0.1:10808 → `[fd53:7cb8:383:3::108]:50007` |

### 8.5 车机实测切歌慢（30s+）根因修复与去通知栏常驻（2026-12-29 晚）

在实车 ICAS3（2995）抓包与 logcat 分析发现 4 个切歌慢根因并全部修复（脚本见 [`apply_fastswitch_patch.py`](apply_fastswitch_patch.py)）：

1. **禁 TP2P/QMDL（主因：30.1s 硬卡）**：`libtp2p.so` 监听 `127.0.0.1` 但不读取 `http_proxy` 环境变量，被车机防火墙丢包后硬卡 30s 才降级直连 CDN（降级后仅 0.3s 起播）→ `AudioStreamP2PController.b()/P()` 返回 `false`，`AudioStreamP2PHelper.p()` 返回 `null`。
2. **逻辑层彻底禁 XQUIC（3s+ 重试）**：单纯替换 `qplaycloud-quic` → `qplaycloud` 连同 `UrlConfig` QUIC 白名单一起替换，导致 `music_open_api.fcg` 仍走 `libtquic.so` UDP 443 并触发 `ERROR -10` → `QuicService.J()` 强制 `enabled=false` + `QuicRequestExecutor.intercpet()` 返回 `false`。
3. **停 `TmePush` 刷屏风暴**：`libpushbase.so` 解析 `accesstpush.tencentmusic.com` 失败后以 500~900 条/秒死循环重试，引发 4s GC 与 187 帧掉帧 → `PushNative.<clinit>()` 不加载 `pushbase` + `TMEMatrix.startMatrixCore()` 空返回。
4. **修 `VwProxyEnv` 主线程探测 bug**：原 `attachBaseContext()` 主线程同步 `Socket.connect` 抛 `NetworkOnMainThreadException` 误落回 B2B 代理 `ip6-ivi:50006` → 改为 `QQProxyProbe` 子线程探测 + 过滤 `:50006` + 补齐 `http/https.nonProxyHosts`。
5. **砍掉通知栏常驻**：`BizPlayerProvider` 与 `QQPlayerServiceNew` 锁定内置无通知哨兵 `NotificationParams.a = 1`，并禁用 `PlayerNotificationManager.f()/g()/h()`（如需保留前台保活可加 `--keep-notif` 并配合 `appops set com.tencent.qqmusiccar.pub POST_NOTIFICATION ignore`）。

### 8.6 最新产物

| 项 | 值 |
|---|---|
| 文件 | [`qqmusiccar-pub-musicu-sigproxy-noquic-nop2p-nonotif.apk`](qqmusiccar-pub-musicu-sigproxy-noquic-nop2p-nonotif.apk)（84,702,279 字节） |
| SHA-256 | `6c074c57ccaa6f17e0078d7f77361d76a55b48777013086bf00b22839d00ee08` |
| 全部改动 | ① `musicu.fcg`　② `BLUtils.e` 进程名兼容　③ Manifest `.pub` 包名/权限/authority　④ 显示名「QQ音乐公众版」　⑤ 5 处 smali 硬编码 authority 同步 `.pub`　⑥ `SignatureSpoof` + `VwProxyEnv`（子线程 10808 探测 + 过滤 `:50006` + `nonProxyHosts`）　⑦ 逻辑层禁 XQUIC + 去 `-quic`　⑧ 禁 TP2P/QMDL　⑨ 禁 `TmePush`　⑩ 砍掉通知栏常驻 |

---

> 证据分级：**Confirmed** 为真机/本机可复现实测。文档生成于 2026-12-29。
