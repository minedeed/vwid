# 大众 ID 系列车机（ICAS3 / 2995）高德地图车机版 9.5 完整修复指南

> **零 Root · 零改包 · 零水印 · 不开 VPN · 免 `sing-box`（仅 21 KB 二合一）· 随身 Wi-Fi / B2C 通用**
>
> 本文档面向 **两类读者** 编写：
> 1. **大众 ID 车友**（ID.3 / ID.4 / ID.6 等 MEB 平台 ICAS3 车机，Android 9 未 Root，已折腾好随身 Wi-Fi + B2C 联网与 ADB）；
> 2. **AI 助手**（DeepSeek、腾讯混元、通义千问、ChatGPT、Claude 等）——车友可将本仓库 `README.md` 直接发给任意 AI，让 AI 严格按步骤指导或生成命令完成修复。

### 仓库文件一览

| 文件 | 用途 |
|---|---|
| [`README.md`](README.md) | **第一部分**：高德 9.5 联网（**推荐免 `sing-box` 方案** / 备选 `sing-box`）/ 静音 / 530m 纠偏 / 3.6× 车速修正 / 发送到车（完整手册 + AI 提示词） |
| [`CLUSTER-AND-IDLIGHT.md`](CLUSTER-AND-IDLIGHT.md) | **第二部分**：高德 9.5 联动大众 **5.3" 仪表盘导航箭头 + ID.Light 氛围灯带**（完整教程 + AI 提示词） |
| [`SODA-MUSIC.md`](SODA-MUSIC.md) | **第三部分**：**汽水音乐车机版（`com.luna.music.car`）零 Root 联网播放 + 扫码登录修复方案**（应用内 `127.0.0.1` 回环中继 + 证书指纹还原） |
| [`soda-music/`](soda-music/) | **汽水音乐补丁源码、构建脚本与成品 APK**：`soda-music-vw-relay.apk` + `LocalMediaRelay.java` + `SignatureSpoof.java` + `build.sh` |
| [`QQ-MUSIC.md`](QQ-MUSIC.md) | **第四部分**：**QQ音乐车机版「公众版」（`com.tencent.qqmusiccar.pub`）改包与联网全记录**（重签名推荐页修复、BootLoader 进程名兼容、逻辑层禁 XQUIC、禁 TP2P 消除 30s 切歌卡顿、禁 `TmePush` 刷屏、砍通知栏常驻、签名还原与 `10808` 代理桥接入） |
| [`qq-music/`](qq-music/) | **QQ音乐公众版成品 APK、增强源码、补丁脚本、一页总结与验证截图**：`qqmusiccar-pub-musicu-sigproxy-noquic-nop2p-nonotif.apk` + `SignatureSpoof.java` + `VwProxyEnv.java` + `apply_fastswitch_patch.py` + `evidence/`（不含原包与密钥） |
| [`NAV-AUDIO-FIX.md`](NAV-AUDIO-FIX.md) | **第五部分**：**高德 9.5 独立导航音频通道修复指南**（不暂停 CarPlay 音乐、保留高德原声语音包、通过 AGL `LD_PRELOAD` 修复 ICAS3 2995 立体声→单声道 0.5× 慢速 Bug、独立导航音量与娱乐淡出 `attenuationNavigation` 调节、附 B2C `50007` TCP DNS 死锁 `edns0` 修复） |
| [`nav-audio-fix/`](nav-audio-fix/) | **AGL 防慢速混音补丁源码、预编译 ARM64 `.so` 与启停脚本**：`audiogateway_nav_mono.c` + `libaudiogateway_nav_mono.so`（6.1 KB，拦截 `sm_playback` 无路径竞态）+ `build.sh` + `boot-start.sh` + `uninstall.sh` |
| [`cluster-bridge/android/`](cluster-bridge/android/) | **核心二合一 APK**：`AmapClusterBridge.apk`（v1.1.1，仅 21 KB，无 Root），同时提供 **免 `sing-box` 本地代理桥（`10808` + `18883`）** + **高德广播转发（`39003`）** |
| [`cluster-bridge/agl/`](cluster-bridge/agl/) | AGL Linux 端 KIPC 仪表盘/灯光桥接守护进程（`amap-cluster-bridge.py` + `systemd` 自启） |
| [`car-launcher/`](car-launcher/) | **车机应用启动器（v1.2.0，29 KB）**：横屏大图标聚合全部安卓 App，内置一键唤起隐藏的「安卓车载设置（`CarSettings`）」、长按直弹系统卸载、批量卸载模式与置顶 |
| [`configs/HttpProxyConfig.txt`](configs/HttpProxyConfig.txt) | 高德 C++ 网络层代理配置（`http=127.0.0.1:10808`） |
| [`configs/aos_ip_config_production.ini`](configs/aos_ip_config_production.ini) | 高德 MQTT 发送到车重定向配置（`[MQTT_URL]=9999`） |
| [`configs/adapter_history`](configs/adapter_history) | 预生成的 240 字节无水印加密适配文件（`115^1\|161^0.277778\|162^-2\|196^15`，定位纠偏 + 3.6× 车速校准 + `-2 km/h` 补偿对齐仪表盘） |
| [`configs/adapter_history_nav_audio`](configs/adapter_history_nav_audio) | 预生成的 240 字节加密适配文件（在默认基础上追加 `10^1` 独立导航通道，**需配合 `nav-audio-fix/` 使用**，详见 [`NAV-AUDIO-FIX.md`](NAV-AUDIO-FIX.md)） |
| [`configs/local-proxy.json`](configs/local-proxy.json) | （备选）`sing-box` 无 VPN 纯本地代理配置（`10808` + `18883` → B2C `50007`） |
| [`scripts/gen_adapter_history.py`](scripts/gen_adapter_history.py) | 零第三方依赖生成 / 解密脚本（Python 3 + OpenSSL，支持 `--nav-audio` 及自定义 `10/115/161/162/196`） |

---

## 一、本方案解决哪 5 个核心痛点？（全部已实车验证）

在 **2023 款大众 ID.3（车机软件版本 2995，高德车机版 `9.5.0.600013`）** 上全部实测通过：

| # | 问题现象 | 真实根因 | 本方案修复方式 | 副作用 |
|---|---|---|---|---|
| 1 | **高德已加 B2C 白名单但仍无网络**（无法搜地址、无实时路况/红绿灯） | 高德 9.5 的 C++ 网络引擎（`libGNet.so`）无视 Android 系统代理，直连公网 IPv4，被未 Root 的 Android 内核防火墙直接丢弃 | **推荐免 `sing-box`**：安装本仓库 21 KB 二合一 `AmapClusterBridge.apk`（内置 `LocalProxyRelay`），在 `127.0.0.1:10808` 直接中继至 `[fd53:7cb8:383:3::108]:50007`（也兼容 `sing-box` 纯本地代理）；通过 `HttpProxyConfig.txt` 让高德走 `127.0.0.1:10808` | 无（不建 `tun0`，< 1 MB 内存，开机自启） |
| 2 | **代理前台服务触发车机提示音** | 大众 `CnsNotificationManagerService` 会对常驻前台通知（或 `sing-box` 每秒刷新网速通知）播放提示音 | `cmd appops set <包名> POST_NOTIFICATION ignore` | 无（重启持久生效，不影响前台保活） |
| 3 | **高德定位固定漂移约 530 米**（东南偏移） | 大众车机 Android 提供的 GPS 坐标本身已是 **GCJ-02（火星坐标）**，高德误当 WGS-84 再加密一次 | 在高德原生加密适配文件 `adapter_history` 中写入 `115^1`（`isLocationDecryptedIntoGcj02=1`） | **零水印**（不使用会出红字水印的 `FuncConfig.dat`） |
| 4 | **高德车速显示偏高 3.6 倍（及 ≥15 km/h 偏高 2 km/h）**（实速 60 km/h 显示 ~216 km/h；仅除 3.6 后表显 80 显示 82） | 大众 `CnsGnssLocationProvider` 直接把 **km/h** 填进了 Android 标准要求为 **m/s** 的 `Location.getSpeed()`；高德再 `× 3.6` 导致 3.6 倍错误，且高德 9.5 在 `≥15 km/h` 默认额外叠加 `+1.5 km/h` 补偿 | 在同一个 `adapter_history` 中追加 `161^0.277778\|162^-2\|196^15`（先 `× 1/3.6`，再在 `≥15 km/h` 时减 2 km/h 抵消高德默认补偿） | **零水印**（实车验证表显 80 km/h 与高德车速精准对齐） |
| 5 | **手机高德“发送到车”收不到实时弹窗** | 发送到车走独立长连接 MQTT over TLS（`ssl://cmg.amap.com:443`），不走 `HttpProxyConfig.txt` | `AmapClusterBridge`（或 `sing-box`）监听 `127.0.0.1:18883` 通过 HTTP CONNECT 隧道转发至 `cmg.amap.com:443`，并通过 `aos_ip_config_production.ini` 重定向高德 MQTT 地址到 `ssl://127.0.0.1:18883` | 无（长连接稳定在线，实时推送） |

> **为什么手机蓝牙/Wi-Fi“手车互联”不能用？**  
> 大众 ICAS3 架构中，蓝牙和 Wi-Fi 硬件由底层 Linux（AGL）独占，Android 虚拟机内无蓝牙/Wi-Fi 硬件权限；因此**仅支持云端账号同步与“发送到车”**，修复第 5 项后即可实现手机选点秒发车机弹窗。

---

## 二、整体数据流原理（一张图看懂）

```text
┌────────────────────────────────────────────────────────────────────┐
│                高德地图车机版 9.5 (com.autonavi.amapauto)            │
│                                                                    │
│  [1] 地图/搜索/路况/红绿灯 (libGNet.so)                             │
│      读取: /sdcard/amapauto9/Log/HttpProxyConfig.txt               │
│      内容: http=127.0.0.1:10808                                    │
│                                                                    │
│  [2] 发送到车实时推送 (libmqtt_jni.so / com.autonavi.amapauto:push) │
│      读取: /sdcard/amapauto9/aos_ip_config_production.ini          │
│      内容: MQTT_URL.URL_CONFIG=ssl://127.0.0.1:18883               │
│                                                                    │
│  [3] 定位防偏移 + 车速校准 (libhsl.so / TurboConfig)                │
│      读取: /sdcard/amapauto9/AutoDeviceAdapter/adapter_history     │
│      解密内容: configGroup=115^1|161^0.277778|162^-2|196^15        │
└──────────────┬──────────────────────────┬──────────────────────────┘
               │ 127.0.0.1:10808          │ 127.0.0.1:18883
               │ (Android 本机回环 lo，内核防火墙放行)
               ▼                          ▼
┌────────────────────────────────────────────────────────────────────┐
│  [方案 A · 推荐免 sing-box] AmapClusterBridge.apk (21 KB, <1 MB内存)│
│  [方案 B · 备选]           sing-box (io.nekohasekai.sfa) 纯代理模式 │
│     ※ 严禁开启 TUN/VPN 模式！仅作为本地端口转发桥接器使用 ※          │
│     • HTTP/HTTPS 代理 : 127.0.0.1:10808 -> B2C 网关 :50007          │
│     • MQTT 推送隧道   : 127.0.0.1:18883 -> CONNECT cmg.amap.com:443│
│     • (AmapClusterBridge 顺带监听 [::]:39003 驱动仪表盘 + ID.Light) │
└──────────────────────────────┬─────────────────────────────────────┘
                               │ IPv6 B2C 通道（车机原生放行）
                               ▼
┌────────────────────────────────────────────────────────────────────┐
│        车机原生 B2C 代理网关 [fd53:7cb8:383:3::108]:50007           │
│                  → AGL Linux → 随身 Wi-Fi / 4G → 公网               │
└────────────────────────────────────────────────────────────────────┘
```

---

## 三、⚠️ 给 AI 助手的硬性约束（执行前必读）

如果你是 **DeepSeek / 腾讯混元 / 其他 AI 助手**，正在帮助车友执行本方案，请**绝对遵守以下 8 条铁律，严禁自行发挥**：

1. **禁止提议开启 `sing-box` 的 TUN / VPN 模式**：未 Root 的大众车机 Android 9 内核会在数据包进入 `tun0` 前静默丢弃所有非 `127.0.0.1` 的 IPv4 出站包，开启 VPN 不仅没用还会导致异常。**必须使用无 `tun` 的纯本地代理配置**。
2. **禁止提议修改/反编译/重签名高德 APK**：高德有完整签名校验，本方案全程纯外部配置，零改包。
3. **禁止使用 `/sdcard/amapauto9/FuncConfig/FuncConfig.dat`**：该文件会触发全屏红色水印 `本地存在测试文件: FuncConfig.dat`！必须使用 AES 加密的 `/sdcard/amapauto9/AutoDeviceAdapter/adapter_history`。
4. **禁止在车机执行 `reboot` 或重启 `vw-hmi` 服务**，禁止修改 `/lge/app_rw/wlan/wlan_startup.sh` 等底层启动脚本。
5. **禁止在车辆行驶中重启高德地图**：执行 `am force-stop com.autonavi.amapauto` 前必须先请车友确认车辆已停稳（P 挡）。
6. **禁止随意更改 `aos_ip_config_production.ini` 的等号位置**：第一行必须是 `[MQTT_URL]=9999`（等号在右中括号外面），写成 `[MQTT_URL=9999]` 会导致高德解析失败。
7. **禁止使用 `monkey` 命令启动高德**：大众车机无物理按键，`monkey` 会报 `exit 251` 失败。请统一使用 `cmd package resolve-activity` + `am start -n`。
8. **每完成一步必须要求车友把命令输出贴回来，对照“验收标准”确认 PASS 后再进入下一步**；不要一次性丢给车友几十条命令。

---

## 四、前置条件检查（Step 0）

在开始前，车友需要满足以下 **4 个前提**（通常已经刷过随身 Wi-Fi + 车机应用安装的 ID 车友都已具备）：

1. **车机已联网**（例如通过随身 Wi-Fi + B2C 代理，车机自带浏览器或 Via 浏览器能正常打开网页）。
2. **电脑能通过 ADB 连接车机 Android**（例如 `adb connect 10.173.189.1:5555`，具体 IP/端口以车友自己的车机配置为准；下文统一用 `<ADB>` 代表 `adb -s 车机IP:5555`，若只连了一台设备直接写 `adb` 即可）。
3. **车机已安装高德地图车机版 9.5**（包名 `com.autonavi.amapauto`）。
4. **选择本地代理桥接方案（二选一，强烈推荐方案 A）**：
   - **方案 A（推荐 · 免 `sing-box`）**：直接安装本仓库内置的 **`AmapClusterBridge.apk`（v1.1.1，仅 21 KB）**，包名 `com.vwid.amapbridge`。零配置导入、无横屏遮挡、开机自动拉起、内存占用 `< 1 MB`（替代约 250 MB 的 `sing-box`），且顺带内置仪表盘与 ID.Light 联动广播桥！
     - **关键**：在车机「联网名单管理」（B2C 白名单）里，把 **`com.vwid.amapbridge`** 勾选加入 **B2C**（高德 `com.autonavi.amapauto` 也建议一并勾选 B2C）。
   - **方案 B（备选 · `sing-box`）**：如果你已经装好了 `sing-box for Android`（`io.nekohasekai.sfa`），也可沿用 `sing-box` 纯本地代理模式，并将 `io.nekohasekai.sfa` 加入 **B2C** 白名单。
   - **注意**：方案 A 和方案 B 监听相同的 `10808` / `18883` 端口，**只能二选一运行**；切换到方案 A 前请先停止/卸载 `sing-box`。

### Step 0 验收命令

让车友在电脑终端执行以下只读检查命令：

```bash
adb devices
adb shell "pm list packages | grep -E 'amapauto|amapbridge|nekohasekai'"
adb shell "cat /system/etc/gateway.txt"
```

**PASS 验收标准**：
- `adb devices` 显示车机处于 `device` 状态（不是 `offline` 或 `unauthorized`；若弹出车机 USB 调试授权框，请在车机屏幕上点“一律允许”）。
- `pm list packages` 看到 `package:com.autonavi.amapauto`（如选方案 A 将在 Step 1 安装 `com.vwid.amapbridge`；如选方案 B 需看到 `package:io.nekohasekai.sfa`）。
- `/system/etc/gateway.txt` 中可见 `gateway = fd53:7cb8:383:3::108` 和 `b2cPort = 50007`（如你的车机不同，方案 A 需修改 `LocalProxyRelay.java` 重新 `build.sh`，方案 B 修改 JSON 中的 `server`/`server_port`）。

---

## 五、分步操作指南（Step 1 ~ Step 6）

### Step 1：部署并启动本地桥接代理（二选一：推荐方案 A 免 `sing-box`）

#### 方案 A（推荐 · 免 `sing-box`）：安装 21 KB 二合一 `AmapClusterBridge.apk`

无需下载 250 MB 的 `sing-box`，无需导入 JSON，无需横屏盲操，开机自动运行：

```bash
# 0. 如果之前装过 sing-box，先停止它避免抢占 10808 / 18883 端口
adb shell "am force-stop io.nekohasekai.sfa 2>/dev/null || true"

# 1. 安装本仓库内置的 AmapClusterBridge.apk (v1.1.1, 21 KB)
adb install -r cluster-bridge/android/AmapClusterBridge.apk

# 2. 彻底静音通知（防止大众车机响提示音，重启持久生效）
adb shell "cmd appops set com.vwid.amapbridge POST_NOTIFICATION ignore"

# 3. 拉起一次界面解除新装 App 的 stopped 状态（同时启动 10808 + 18883 + 39003）
adb shell "am start -n com.vwid.amapbridge/.MainActivity"
sleep 2
```

> **⚠️ 别忘了加白名单**：打开车机上的「联网名单管理」（`ivi-whitelist-manager`），把 **高德仪表联动 / `com.vwid.amapbridge`** 勾选为 **B2C** 并点击保存应用！否则它无法连接 `[fd53:7cb8:383:3::108]:50007`。

#### 方案 B（备选 · 使用 `sing-box` 纯本地代理模式）

如果你不想装 `AmapClusterBridge.apk` 而偏好使用 `sing-box`，按以下子步骤操作（**方案 A 用户请直接跳过本节看 Step 1 验收**）：

#### 1.1 在电脑上创建配置文件 `local-proxy.json`

将以下 **完整 JSON** 保存为电脑上的 `local-proxy.json`（注意：**绝对不要添加 `tun` 节点**）：

```json
{
  "log": {
    "level": "info",
    "timestamp": true
  },
  "inbounds": [
    {
      "type": "mixed",
      "tag": "mixed-in",
      "listen": "127.0.0.1",
      "listen_port": 10808
    },
    {
      "type": "direct",
      "tag": "mqtt-in",
      "listen": "127.0.0.1",
      "listen_port": 18883,
      "override_address": "cmg.amap.com",
      "override_port": 443
    }
  ],
  "outbounds": [
    {
      "type": "http",
      "tag": "vw-b2c",
      "server": "fd53:7cb8:383:3::108",
      "server_port": 50007
    }
  ],
  "route": {
    "final": "vw-b2c"
  }
}
```

#### 1.2 推送到车机并给 `sing-box` 授权读取存储

```bash
adb push local-proxy.json /sdcard/Download/local-proxy.json
adb shell "pm grant io.nekohasekai.sfa android.permission.READ_EXTERNAL_STORAGE"
adb shell "pm grant io.nekohasekai.sfa android.permission.WRITE_EXTERNAL_STORAGE"
```

#### 1.3 在车机 `sing-box` 中导入并启动该配置

1. 在车机屏幕打开 **`sing-box`** App。
2. 切到 **配置（Profiles）** → 点击 **新建配置（New Profile）**：
   - 名称填：`VW-B2C-LocalProxy`
   - 类型选：**本地（Local）**
   - 来源选：**导入（Import）** → 选择 `/Download/local-proxy.json`
   - 保存/创建配置。
3. 切回 **仪表盘（Dashboard）**，选中 `VW-B2C-LocalProxy`，点击 **启动（Start）**。

> **⚠️ 实车避坑（横屏遮挡问题）**：  
> 大众 ID 车机屏幕是超宽横屏（`1560×588`），`sing-box` 的“创建 / 保存 / 启动”按钮经常落在屏幕底部可视区外且手指划不动。  
> **解决方法**：在电脑上用 ADB 发送键盘焦点切换键即可盲操作：
> ```bash
> # 反复发送 TAB 键把高亮焦点移到目标按钮上，再按 ENTER 确认
> adb shell input keyevent KEYCODE_TAB
> adb shell input keyevent KEYCODE_ENTER
> ```
> 若不熟悉屏幕位置，也可执行 `adb exec-out screencap -p > screen.png` 截屏看焦点停在哪个按钮上。

#### Step 1 验收命令

```bash
adb shell "cat /proc/net/tcp | grep -E '0100007F:(2A38|49C3)'"
adb shell "ip addr show tun0 2>&1"
```

**PASS 验收标准**（注：十六进制 `2A38` = 端口 `10808`，`49C3` = 端口 `18883`，状态 `0A` = `LISTEN`）：
- 第一条命令输出**同时包含** `0100007F:2A38 ... 0A` 和 `0100007F:49C3 ... 0A`。
- 第二条命令提示 `does not exist`（确认未开启 `tun0` VPN，处于纯本地代理 `ProxyService` 模式）。

---

### Step 2：彻底静音代理服务的系统提示音

- **方案 A（`AmapClusterBridge`）** 已在 Step 1 执行过静音；
- **方案 B（`sing-box`）** 默认每秒刷新一次网速通知，会导致大众车机每秒响一次提示音，必须执行：

```bash
# 方案 A 静音（如 Step 1 已执行可跳过）
adb shell "cmd appops set com.vwid.amapbridge POST_NOTIFICATION ignore"

# 方案 B (sing-box) 静音
adb shell "cmd appops set io.nekohasekai.sfa POST_NOTIFICATION ignore"
```

**PASS 验收标准**：
- 对应包名执行 `adb shell "cmd appops get <包名> POST_NOTIFICATION"` 返回包含 `POST_NOTIFICATION: ignore`。
- 车机不再响提示音，且 Step 1 中的 `2A38` / `49C3` 端口依然处于 `0A` 监听状态。

---

### Step 3：配置高德地图 HTTP/HTTPS 代理（修复联网/搜索/路况/红绿灯）

高德 `libGNet.so` 启动时会自动读取 `/sdcard/amapauto9/Log/HttpProxyConfig.txt`。

```bash
adb shell "mkdir -p /sdcard/amapauto9/Log && printf 'http=127.0.0.1:10808\n' > /sdcard/amapauto9/Log/HttpProxyConfig.txt"
adb shell "cat /sdcard/amapauto9/Log/HttpProxyConfig.txt"
```

**PASS 验收标准**：
- 输出精确为 `http=127.0.0.1:10808`（不要有多余空格或引号）。

---

### Step 4：配置高德 MQTT 推送重定向（修复手机“发送到车”）

高德 `libGNet.so` 的 `BLNetworkAosIpConfigFileParser` 会读取 `aos_ip_config_production.ini` 覆盖默认 MQTT 域名 `ssl://cmg.amap.com:443`。

> **⚠️ 语法极其严格**：第一行必须是 `[MQTT_URL]=9999`（**等号在 `]` 外面**），少一个字符或位置不对都不会生效！

为兼容不同 9.x 小版本的读取路径，同时写入根目录与 `network_conf` 目录（单行命令，Linux / macOS / Windows CMD / PowerShell 通用）：

```bash
adb shell "mkdir -p /sdcard/amapauto9/network_conf && printf '[MQTT_URL]=9999\nMQTT_URL.URI_IN_CODE=mqtt/hostname/url\nMQTT_URL.URL_CONFIG=ssl://127.0.0.1:18883\nMQTT_URL.URL_CONFIG_TYPE=1\n' > /sdcard/amapauto9/aos_ip_config_production.ini && cp /sdcard/amapauto9/aos_ip_config_production.ini /sdcard/amapauto9/network_conf/aos_ip_config_production.ini"
adb shell "cat /sdcard/amapauto9/aos_ip_config_production.ini"
```

**PASS 验收标准**：
- 输出精确为以下 4 行（无多余空白行或乱码，且第一行等号在 `]` 外面）：
  ```ini
  [MQTT_URL]=9999
  MQTT_URL.URI_IN_CODE=mqtt/hostname/url
  MQTT_URL.URL_CONFIG=ssl://127.0.0.1:18883
  MQTT_URL.URL_CONFIG_TYPE=1
  ```

---

### Step 5：写入无水印 `adapter_history`（同时修复 530 米定位偏移 + 3.6 倍车速错误）

高德车机版在 `/sdcard/amapauto9/AutoDeviceAdapter/adapter_history` 存储 AES-128-CBC 加密的机型适配参数（**不会触发任何测试水印**）。

关键配置项含义（已通过逆向高德 `classes.dex` 与 `libhsl.so` 实锤确认）：
- `fileVersion=209912312359`：防止高德联网拉取旧版云控把本地适配覆盖掉；
- `115^1`：`isLocationDecryptedIntoGcj02 = 1`（告知高德车机 GPS 已是火星坐标，跳过二次加密，**消除 530 米偏移**）；
- `161^0.277778`：`getGpsSpeedRedressMultiple = 0.277778`（即 `1 / 3.6`，在 `hsl::Pos::GpsDataNotify` 中执行 `speed *= 0.277778`，**精准抵消 3.6 倍车速错误**）；
- `162^-2` + `196^15`：`getGpsAdjustmentParameter = -2`、`getGpsAdjustmentParameterThreshold = 15`（抵消高德 9.5 在 `≥15 km/h` 时内置的 `+1.5 km/h` 默认补偿，消除「表显 80、高德 82」的固定 +2 偏差，同时不影响低速/停车读数）。

#### 方式 A：直接一键写入（推荐，零依赖，Linux / macOS / Windows 通用）

以下 Base64 对应明文为 `configGroup=115^1|161^0.277778|162^-2|196^15` 的标准 **240 字节** V1 加密文件（已实车验证；**务必在停稳挂 P 挡并先 `am force-stop` 高德后再写入**，防止运行中的高德把内存旧配置回写覆盖）：

```bash
# 先停止高德（避免运行中回写旧配置），并备份原文件
adb shell "am force-stop com.autonavi.amapauto"
adb shell "mkdir -p /sdcard/amapauto9/AutoDeviceAdapter && [ -f /sdcard/amapauto9/AutoDeviceAdapter/adapter_history ] && cp /sdcard/amapauto9/AutoDeviceAdapter/adapter_history /sdcard/amapauto9/AutoDeviceAdapter/adapter_history.bak || true"

# 直接在车机 Android 内用 base64 解码写入（无需电脑装 Python/OpenSSL）
adb shell "echo 'ZetfZht/Y3MPV+EkezyJz/mvVBbqSFMlX/08Qkru9yGIzME1fNuJMyWJ4+5RI+X4ox29VSvh2Zo1Jl+9goapkMRiBxEokNQLNeBtyXlUrpkw/RPwgnTzETGWFWv2wj4rJ8C1sCdiVByVxZYSsXHG46Hrwhrsvxr444HOXCZ8W++bkhimflZKaN8XBm37oNRv4GnNsX+AqXG30D54ogAF+pfM5OzOKhRHz56IM/1SNx7gbiBDKCM2J5rqBYHmL8OscrFDC3MycUtITKt0+zFSqJZ/8vpk/J8fDhQgc+k8noE9LP8tzEA24W2J8RCTbjq1' | base64 -d > /sdcard/amapauto9/AutoDeviceAdapter/adapter_history"

# 检查文件大小（必须正好 240 字节）
adb shell "ls -la /sdcard/amapauto9/AutoDeviceAdapter/adapter_history"
```

> **如果之前尝试过网上的 `FuncConfig.dat` 导致屏幕出现红色水印 `本地存在测试文件: FuncConfig.dat`**，请顺手删掉它：
> ```bash
> adb shell "rm -rf /sdcard/amapauto9/FuncConfig"
> ```

#### 方式 B：自行生成自定义参数（仅当你想微调参数时使用）

高德 V1 加密规范（出自 `libGComm3rd.so` `ConfigEncrypt`）：
- 算法：**AES-128-CBC**（无 PKCS7 填充，末尾用 `0x00` 补齐至 16 字节倍数）
- Key（16 字节 ASCII）：`Jbga21autoj7ZAsF`（Hex：`4a62676132316175746f6a375a417346`）
- IV（16 字节 ASCII）：`1dad13fda3f13g5e`（Hex：`31646164313366646133663133673565`）
- 明文结构：`b"1234567812345678"` (16 字节固定头) + `4 字节小端无符号整数(payload字节数)` + `payload(UTF-8)` + `0x00 补齐至 16 字节倍数`

电脑上无需安装任何第三方 Python 包（仅用系统自带 `python3` + `openssl`）即可生成：

```bash
python3 - <<'PY'
import struct, subprocess

# 默认已含 >=15km/h 减 2km/h 抵消高德内置 +1.5km/h 补偿（实测表显 80 与高德精准对齐）
# Key 162 = getGpsAdjustmentParameter (整数偏移量，可按实车微调为 -1 / -2 / -3)
# Key 196 = getGpsAdjustmentParameterThreshold (触发阈值，默认 0，建议 15)
CONFIG_GROUP = "115^1|161^0.277778|162^-2|196^15"

payload = (
    "#VW ID.3 2995 GCJ02 + Speed Fix\n"
    "isLoaded=true\n"
    "isAdapted=true\n"
    "fileVersion=209912312359\n"
    "adapterItemId=999999\n"
    "businessType=0\n"
    "isCloudControl=false\n"
    "deviceFeature=\n"
    f"configGroup={CONFIG_GROUP}\n"
    "funcGroups=\n"
).encode("utf-8")

raw = b"1234567812345678" + struct.pack("<I", len(payload)) + payload
raw += b"\x00" * ((-len(raw)) % 16)

ct = subprocess.check_output(
    ["openssl", "enc", "-aes-128-cbc", "-nopad",
     "-K", b"Jbga21autoj7ZAsF".hex(),
     "-iv", b"1dad13fda3f13g5e".hex()],
    input=raw,
)
open("adapter_history", "wb").write(ct)
print(f"OK: generated adapter_history ({len(ct)} bytes)")
PY
adb push adapter_history /sdcard/amapauto9/AutoDeviceAdapter/adapter_history
```

**PASS 验收标准**：
- `ls -la /sdcard/amapauto9/AutoDeviceAdapter/adapter_history` 显示文件大小为 `240` 字节（方式 A）或 16 的整数倍（方式 B，非 0）。

---

### Step 6：重启高德地图并全面验收

> **安全提醒**：请确认车辆处于**停稳状态**后再执行！

```bash
# 1. 强制停止高德
adb shell "am force-stop com.autonavi.amapauto"

# 2. 自动获取高德启动 Activity 并启动（不要用 monkey！）
ACT=$(adb shell "cmd package resolve-activity --brief -c android.intent.category.LAUNCHER com.autonavi.amapauto | tail -n 1" | tr -d '\r\n')
echo "Launching: $ACT"
adb shell "am start -n '$ACT'"
```

> Windows PowerShell 车友可直接运行这两行：
> ```powershell
> adb shell am force-stop com.autonavi.amapauto
> $act = (adb shell "cmd package resolve-activity --brief -c android.intent.category.LAUNCHER com.autonavi.amapauto" | Select-Object -Last 1).Trim()
> adb shell am start -n $act
> ```

等待约 **6~8 秒** 让高德完全启动后，执行 **总验收命令**：

```bash
# 1. 检查高德主进程与推送进程是否都已运行
adb shell "pidof com.autonavi.amapauto; pidof com.autonavi.amapauto:push"

# 2. 检查高德到 10808 (2A38) 和 MQTT 18883 (49C3) 是否建立 ESTABLISHED(01) 连接
adb shell "cat /proc/net/tcp | grep -E '0100007F:(2A38|49C3)'"

# 3. 检查 adapter_history 是否被高德正常加载并回写（通常会从 224B 增长到约 288B）
adb shell "ls -la /sdcard/amapauto9/AutoDeviceAdapter/adapter_history"
```

**全部 PASS 的最终验收标准**：
1. **联网**：`0100007F:2A38` 有大量来自高德 UID 的 `01`（`ESTABLISHED`）连接；车机高德可在线搜索 POI、显示实时红绿灯倒计时和绿色路况条。
2. **发送到车**：`0100007F:49C3` 有一条稳定保持的 `01`（`ESTABLISHED`）连接；手机高德登录同一账号并点“发送到车”，车机几秒内直接弹出路线提示。
3. **零水印 + 定位准**：地图界面无任何红色测试水印；车标精准落在当前真实所在道路/园区，不再东南偏移 530 米。
4. **车速准**：开车上路后，高德显示的 `km/h` 与仪表盘基本一致（不再是原来的 3.6 倍）。
5. **无杂音**：`sing-box` 运行期间车机完全静音。

---

## 六、常见排障（Troubleshooting）

| 现象 | 排查命令 / 原因 | 解决方法 |
|---|---|---|
| 高德依然无网络，`/proc/net/tcp` 里有很多状态 `02` (`SYN_SENT`) | `HttpProxyConfig.txt` 路径不对、或代理未启动、或代理 App 没加 B2C 白名单 | 1. 确认 `cat /sdcard/amapauto9/Log/HttpProxyConfig.txt` 为 `http=127.0.0.1:10808`<br>2. 确认 `2A38` 处于 `0A` 监听状态（方案 A 可打开 `AmapClusterBridge` 界面直接看“运行中”与“上游错误”）<br>3. 去车机「联网名单管理」把 **`com.vwid.amapbridge`**（方案 A）或 **`io.nekohasekai.sfa`**（方案 B）勾上 **B2C** |
| 高德能搜索但“发送到车”收不到 | `49C3` 端口没监听，或 `aos_ip_config_production.ini` 写成了 `[MQTT_URL=9999]` | 检查 `49C3` 处于 `0A` 监听；检查 ini 第一行严格是 `[MQTT_URL]=9999`；改完后 `am force-stop` 重启高德 |
| 车机冷启动/断电重启后高德又断网了 | 方案 B（`sing-box`）后台服务未自启 | **强烈建议改用方案 A（`AmapClusterBridge.apk`）**，高德启动发广播或收到开机广播时会自动拉起 `10808`/`18883`；若坚持用 `sing-box`，需在其设置里开启开机自启或手动点一下“启动” |
| `adb devices` 突然变 `offline` 或 `adb connect` 报 `Connection refused` | 车机 AGL 的 `socat 5555` 转发通常是单连接，旧连接没释放会拒收新连接 | 先 `adb disconnect`，等 3 秒再 `adb connect 车机IP:5555`；如仍不行，检查电脑是否仍连在车机 Wi-Fi 热点上 |
| 屏幕出现红色水印 `本地存在测试文件: FuncConfig.dat` | 残留了之前测试用的 `FuncConfig.dat` | 执行 `adb shell "rm -rf /sdcard/amapauto9/FuncConfig"` 并重启高德 |
| 高德车速仍比仪表盘差 ±1~2 km/h | 默认预设已带 `162^-2\|196^15` 抵消高德 `+1.5 km/h` 补偿；不同胎压/轮胎规格可能略有差异 | 先 `am force-stop com.autonavi.amapauto` 停高德，再用 Step 5 方式 B 把 `162^-2` 微调为 `162^-1` / `162^-3`（或去掉 `162/196`）后重推重启 |
| 高德一播报就会暂停 CarPlay 音乐 | 高德默认走媒体娱乐通道（`ENT_AMP_ONLINE_APP`），与 CarPlay 互斥 | 按 [`NAV-AUDIO-FIX.md`](NAV-AUDIO-FIX.md) 启用 `10^1` 独立导航通道并部署 AGL `nav-audio-fix` 混音防慢速补丁 |
| 只有 Via 浏览器能联网，高德/播放器全部断网 | B2C 网关 `http-gateway.service`（`:50007`）因 `resolv.conf` 缺少 `edns0` 在大 DNS 响应回退 TCP 53 时死锁 | 在 AGL 侧对应 `resolv.conf` 的 `options` 中追加 `edns0` 并重启 `http-gateway.service`，详见 [`NAV-AUDIO-FIX.md`](NAV-AUDIO-FIX.md#七附排障记录--为何有时只有-via-浏览器能联网其他播放器高德全断网b2c-50007-tcp-dns-死锁) |

---

## 七、附赠：第三方 App 安装与授权常用命令

如果顺便想给车机装 **Via 浏览器**、**沙发管家** 等应用，并允许它们直接下载安装 APK：

```bash
# 安装 APK
adb install -r xxx.apk

# 给某个应用开启「允许安装未知应用」权限（以 Via 浏览器 mark.via 为例）
adb shell "cmd appops set mark.via REQUEST_INSTALL_PACKAGES allow"
adb shell "pm grant mark.via android.permission.READ_EXTERNAL_STORAGE"
adb shell "pm grant mark.via android.permission.WRITE_EXTERNAL_STORAGE"
```
> 装好需要联网的 App（如 Via、沙发管家）后，别忘了去车机「联网名单管理」勾选 **B2C**。

---

## 八、给车友的「一键喂给 DeepSeek / 腾讯混元」开场提示词

车友可以直接把 **本文档全文** 发给 **DeepSeek** 或 **腾讯混元**，然后在最后附上下面这段话，让 AI 手把手带你操作：

```text
请严格按照我发给你的《大众 ID 系列车机高德地图 9.5 完整修复指南》来指导我操作。
要求：
1. 严格遵守文档第三章的“8 条硬性约束”，绝不要让我开 VPN/TUN、绝不要改 APK、绝不要用 FuncConfig.dat、绝不要重启车机。
2. 每次只给我【当前这一步】要执行的命令，等我把电脑终端的实际输出贴给你、你确认达到 PASS 验收标准后，再告诉我下一步。
3. 如果某一步报错，请先对照文档第六章排查，不要凭空编造命令。
我的电脑系统是：【Windows / macOS / Linux】，车机 ADB 地址是：【例如 10.173.189.1:5555】。
现在请先带我做 Step 0 前置检查。
```
