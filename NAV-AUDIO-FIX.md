# 大众 ID 系列车机（ICAS3 / 2995）高德地图 9.5 独立导航音频通道修复指南

> **不暂停 CarPlay 音乐 · 保留高德原声语音包 · 1.0× 原速清晰播报 · 独立导航音量控制 · 零改高德 APK · 零改原厂 `/lge/app_ro`**
>
> 本方案在 **2023 款大众 ID.3（车机软件版本 ICAS3 SW 2995，高德车机版 `9.5.0.600006` / `9.5.0.600013`）** 上实车逆向并验证通过。
> 同样支持直接发给 **DeepSeek / 腾讯混元 / ChatGPT / Claude** 等 AI 助手按步骤指导部署。

---

## 一、问题根因（为什么高德会打断 CarPlay，而改通道后又变慢？）

### 1. 为什么默认高德一播报就会把 CarPlay 音乐暂停，而原车百度地图不会？

- **原车百度地图（`com.baidu.BaiduMap.auto`）**：通过 `TTSPlayerInterceptor` 走车机内置 `CnsTextToSpeechService` → AGL 播报通道 **`ANN_AMP_TTS_READOUT`**（`sink=announcement`），属于播报混音通道，不会抢占娱乐焦点，因此 CarPlay 音乐不会暂停/断开。
- **高德地图车机版 9.5（`com.autonavi.amapauto`）默认行为**：默认 `audioChannel=3`（`STREAM_MUSIC` / `USAGE_MEDIA`），音频走 Android `BUS00_MEDIA`（`/dev/vbpipe2`）→ AGL **`ENT_AMP_ONLINE_APP`**（娱乐主通道，优先级 900，在大众混音表 `MIB3_Audiotable_ICAS3_CNMP.xml` 中与 `ENT_AMP_CARPLAY_MEDIA` 互为 `S` 互斥替代关系）。于是**高德每说一句话，AGL 就会强制切走/暂停 CarPlay 娱乐通道**。

### 2. 为什么在 `adapter_history` 里加上 `10^1` 后不打断 CarPlay 了，但语速变成 0.5× 慢动作？

在高德原生加密适配文件 `/sdcard/amapauto9/AutoDeviceAdapter/adapter_history` 中启用 **`10^1`**（`isUserHighVersionAudioApi=1`）后：
- 高德改用 Android 高版本 `AudioAttributes`：`usage=12`（`USAGE_ASSISTANCE_NAVIGATION_GUIDANCE`）、`content=1`（`CONTENT_TYPE_SPEECH`）；
- 通过 `CnsAudioAdditionalService.requestNavigationFocus` 申请导航播报焦点，音频路由至 Android `BUS02_NAV_GUIDANCE`（`USECASE_AUDIO_PLAYBACK_DRIVER_SIDE` → `/dev/vbpipe4`）→ AGL **`ANN_AMP_ANDROID_NAV`**（`app_id=241`，独立导航音量 `VolumeNavigation`）；
- **CarPlay 音乐不再被暂停！**

但此时会踩中 **大众 ICAS3 SW 2995 固件的一处原生声道错配 Bug**：

| 环节 | 实际配置（已实机抓帧 & 反汇编证实） | 码率 | 每 20 ms 字节数 |
|---|---|---|---|
| **Android 侧** `/vendor/etc/audio_policy_configuration.xml` (`BUS02_NAV_GUIDANCE` → `/dev/vbpipe4`) | `48000 Hz`, **`2 声道 (STEREO)`**, `S16_LE` | `192,000 B/s` | `3840 B` |
| **AGL 侧** `/lge/app_ro/audiogateway/audiogateway` (`openInterface()` 打开 `app_id=241/243/244` → `/proc/asound/card0/pcm2p`) | `48000 Hz`, **`1 声道 (MONO)`**, `S16_LE` | `96,000 B/s` | `1920 B` |

- `audiogateway` 把 Android 发来的 3840 字节立体声（左右声道成对：`[(13, 13), (6, 6), (-7, -7), (-14, -14), ...]`）原封不动喂进了 `48 kHz 单声道` 的 `pcm2p` 设备！
- 导致每 20 ms 的立体声数据被当作 40 ms 单声道慢慢播完——实测 Android `send_vpipe_data(bytes=3840)` 被背压卡死在 **40.0 ms/包**，人耳听起来就是 **0.5 倍慢动作、变调拉长**。

### 3. 本方案如何优雅修复？（`LD_PRELOAD` 拦截 `sm_playback`）

通过 systemd 运行时 drop-in（`/run/systemd/system/audiogateway.service.d/zz-nav-mono.conf`）给 `audiogateway.service` 注入轻量级 6.1 KB 动态库 [`nav-audio-fix/libaudiogateway_nav_mono.so`](nav-audio-fix/libaudiogateway_nav_mono.so)：

```text
[Android 端（无需 Root）]
  高德 9.5 (adapter_history 含 10^1)
       │ AudioTrack: USAGE_ASSISTANCE_NAVIGATION_GUIDANCE (usage=12)
       │ 48000 Hz, 2ch Stereo, S16_LE (3840 B / 20 ms)
       ▼
  BUS02_NAV_GUIDANCE (/dev/vbpipe4)
       ▼
[AGL Linux 端（root，不动 /lge/app_ro 原厂文件）]
  audiogateway.service (LD_PRELOAD=/lge/app_rw/audiogateway-nav-fix/libaudiogateway_nav_mono.so)
       │ 拦截 sm_playback(app_id, buf, size_ptr, flag_ptr):
       │   • app_id ∈ {241, 243, 244} → 实时立体声转单声道 (L + R) >> 1 (3840 B → 1920 B)
       │   • 其他所有通道 (媒体 240/195、麦克风 246 等) → 零开销原样透传
       ▼
  libsmsound.so::sm_playback → audiomgnt (/proc/asound/card0/pcm2p, 48 kHz Mono)
       ▼
  DSP 混音输出：高德原声语音 1.0× 原速清晰播报 + CarPlay / 娱乐音乐不中断！
```

> **为什么拦截 `sm_playback` 而不是 `open`/`read`？**
> 反汇编 `audiogateway` 证实：`vPipeReadThread::sourceGetVbpipe()` 将 `/dev/vbpipe*` 路径写入**同一个全局静态缓冲区**；多个线程并发调用会阻塞的 Hypervisor `vbpipe_open` 时会相互覆盖路径字符串，导致在 `open()` 返回后检查路径极易竞态漏判。
> 直接拦截 `sm_playback(int app_id, const void *buf, size_t *len_ptr, const void *flag_ptr)`（注意第 3 个参数是 `size_t *` 指针而非值）按 `app_id` 精准分流，**彻底消除路径竞态，且不碰任何 libc 文件 I/O**。

### 实机验证数据（ICAS3 SW 2995）

- 抓取 `/dev/vbpipe4` (`app_id=241`) 前 8 帧非零样本：`[(13, 13), (6, 6), (-7, -7), (-14, -14), (-11, -11), (0, 0), (9, 9), (9, 9)]`（证实左右声道成对立体声）。
- `audiogateway` `GOT[sm_playback]` 命中 `libaudiogateway_nav_mono.so`，累计混音 `333` 包（`1,278,720 B → 639,360 B`，`errors=0`，`last_ret=0`）。
- Android `send_vpipe_data(vbpipe_fd=17, bytes=3840)` 发包间隔从修复前的 **`40.0 ms/包`**（0.5× 慢速）恢复至 **`~19.4 ms/包`**（1.0× 原速）。

---

## 二、⚠️ 给 AI 助手的硬性约束（执行前必读）

如果你是 AI 助手正在协助车友部署，**请绝对遵守以下 6 条安全铁律**：

1. **严禁重启或杀死 `audiomgnts.service`！** 该服务配置了 `FailureAction=reboot-immediate`，任何重启/杀进程操作都会导致整台车机立刻硬重启。本方案仅重启独立的叶节点服务 `audiogateway.service`（无 `FailureAction`）。
2. **严禁修改 `/lge/app_ro` 只读分区中的任何原厂文件**，严禁执行整机 `reboot` 或重启 `vw-hmi.service`。
3. **热重启 `audiogateway.service` 后必须重启安卓虚拟机（`adb reboot`）**：Hypervisor `/dev/vbpipe*` 需要两端重新握手；若只重启 AGL 侧的 `audiogateway.service` 而不重启安卓虚拟机，安卓 `audio_hw_primary` 会因旧句柄报 `send_bytes=-1` 导致临时无声，执行一次 `adb reboot` 即可完全恢复（约 30 秒，不影响 AGL 车机系统与仪表）。
4. **严禁在车机 Android 上执行 `dumpsys media.audio_flinger`**：ICAS3 2995 固件中 `deep_out-out_dump` 可能触发 `audioserver` 崩溃重启（查焦点请只用 `dumpsys audio`）。
5. **写入 `adapter_history` 前必须先 `am force-stop com.autonavi.amapauto`**，且必须先停稳车（P 挡）；不要覆盖掉原有的定位与车速参数 `115^1|161^0.277778|162^-2|196^15`。
6. **先临时验证满意后，再写入 `/data/lge/wlan/hook.sh` 做开机持久化**；写完必须用 `sh -n /data/lge/wlan/hook.sh` 校验语法。

---

## 三、前置条件检查（Step 0）

需要同时具备：
1. **电脑可 SSH 登录车机 AGL Linux（root）**（例如 `ssh root@10.173.189.1`）。
2. **电脑可 ADB 连接车机 Android**（例如 `adb connect 10.173.189.1:5555`），车机已装高德地图车机版 9.5。

```bash
# 1. 检查 ADB
adb devices

# 2. 检查 AGL audiogateway 与架构
ssh root@10.173.189.1 '
uname -m
systemctl is-active audiogateway.service
pidof audiogateway
ls -la /lge/app_rw
'
```

**PASS 验收标准**：`uname -m` 为 `aarch64`，`audiogateway.service` 为 `active`，且有正常 PID。

---

## 四、分步部署（Step 1 ~ Step 4）

先进入仓库根目录：

```bash
git clone https://github.com/minedeed/vwid.git
cd vwid
```

### Step 1：部署 AGL 侧防慢速混音库（`libaudiogateway_nav_mono.so`）

> 仓库 [`nav-audio-fix/libaudiogateway_nav_mono.so`](nav-audio-fix/libaudiogateway_nav_mono.so) 已预编译好（ARM64，6.1 KB），也可用 [`nav-audio-fix/build.sh`](nav-audio-fix/build.sh) 从 [`audiogateway_nav_mono.c`](nav-audio-fix/audiogateway_nav_mono.c) 自行重新编译。

```bash
# 1. 在 AGL 创建目录并上传 .so 与启停脚本（使用 ssh 管道，兼容无 sftp-server 的 AGL）
ssh root@10.173.189.1 'mkdir -p /lge/app_rw/audiogateway-nav-fix'
ssh root@10.173.189.1 'cat > /lge/app_rw/audiogateway-nav-fix/libaudiogateway_nav_mono.so' < nav-audio-fix/libaudiogateway_nav_mono.so
ssh root@10.173.189.1 'cat > /lge/app_rw/audiogateway-nav-fix/boot-start.sh' < nav-audio-fix/boot-start.sh
ssh root@10.173.189.1 'cat > /lge/app_rw/audiogateway-nav-fix/uninstall.sh' < nav-audio-fix/uninstall.sh

# 2. 赋予权限并激活运行
ssh root@10.173.189.1 '
chmod 644 /lge/app_rw/audiogateway-nav-fix/libaudiogateway_nav_mono.so
chmod 755 /lge/app_rw/audiogateway-nav-fix/boot-start.sh /lge/app_rw/audiogateway-nav-fix/uninstall.sh
/bin/sh /lge/app_rw/audiogateway-nav-fix/boot-start.sh
sleep 1
PID=$(pidof audiogateway)
echo "audiogateway PID=$PID"
grep libaudiogateway_nav_mono /proc/$PID/maps | head -n 3
'
```

**PASS 验收标准**：`/proc/$PID/maps` 中能看到 `/lge/app_rw/audiogateway-nav-fix/libaudiogateway_nav_mono.so` 已映射加载。

---

### Step 2：给高德 9.5 开启独立导航通道（`adapter_history` 写入 `10^1`）

仓库已预生成好包含 `10^1`（独立导航通道）+ 原有定位纠偏与车速校准（`115^1|161^0.277778|162^-2|196^15`）的加密文件 [`configs/adapter_history_nav_audio`](configs/adapter_history_nav_audio)（240 字节，零水印）。

> 如需自定义车速偏移（例如 `162^-1`），可用脚本自行生成：
> ```bash
> python3 scripts/gen_adapter_history.py --nav-audio --config-group "115^1|161^0.277778|162^-1|196^15" -o configs/adapter_history_nav_audio
> ```

```bash
# 1. 停掉高德并备份现有 adapter_history
adb shell "am force-stop com.autonavi.amapauto"
adb shell "cp /sdcard/amapauto9/AutoDeviceAdapter/adapter_history /sdcard/amapauto9/AutoDeviceAdapter/adapter_history.bak.pre-navaudio 2>/dev/null || true"

# 2. 推送带 10^1 的新 adapter_history
adb shell "mkdir -p /sdcard/amapauto9/AutoDeviceAdapter"
adb push configs/adapter_history_nav_audio /sdcard/amapauto9/AutoDeviceAdapter/adapter_history
adb shell "ls -la /sdcard/amapauto9/AutoDeviceAdapter/adapter_history"
```

---

### Step 3：重启安卓虚拟机完成 `/dev/vbpipe*` 握手并实机验收

```bash
# 重启安卓虚拟机（不影响车机 AGL 系统，约 30 秒完成）
adb reboot
```

等待约 **30 秒**后重新连接 ADB 并验收：

```bash
# 1. 重新连接 ADB 并确认开机完成
adb connect 10.173.189.1:5555
adb shell "getprop sys.boot_completed"

# 2. 检查 AGL audiogateway 同时打开了 /dev/vbpipe2（媒体）和 /dev/vbpipe4（导航）
ssh root@10.173.189.1 '
PID=$(pidof audiogateway)
echo "PID=$PID"
ls -la /proc/$PID/fd | grep vbpipe
grep libaudiogateway_nav_mono /proc/$PID/maps | head -n 2
'
```

**实车试听验收**：
1. 打开 CarPlay 播放音乐（或车机自带音乐），再打开高德触发任意一段语音播报（如路线规划、测试播报或路况播报）。
2. **PASS 标准**：
   - 高德播报为**原速、清晰原声语音包**（不再 0.5× 慢速拖音）；
   - CarPlay 音乐**不会被暂停或断开**；
   - 高德播报期间旋钮/音量键独立调节**导航音量（`VolumeNavigation`）**。
3. **（可选）检查发包速率**：播报完后运行
   ```bash
   adb logcat -d | grep 'send_vpipe_data, vbpipe_function, vbpipe_fd=' | tail -n 20
   ```
   相邻两条日志的时间戳间隔应稳定在 **18~20 ms**（修复前为 40 ms）。

---

### Step 4：确认效果满意后，写入 `/data/lge/wlan/hook.sh` 实现开机持久化

> 只有完成 Step 3 实车试听确认无误后，再执行本步。

```bash
ssh root@10.173.189.1 '
cp /data/lge/wlan/hook.sh /data/lge/wlan/hook.sh.bak-pre-nav-audio
grep -q "audiogateway-nav-fix/boot-start.sh" /data/lge/wlan/hook.sh || \
  printf "\n[ -f \"/lge/app_rw/audiogateway-nav-fix/boot-start.sh\" ] && /bin/sh \"/lge/app_rw/audiogateway-nav-fix/boot-start.sh\" >/dev/null 2>&1 &\n" >> /data/lge/wlan/hook.sh
sh -n /data/lge/wlan/hook.sh && echo "hook.sh syntax OK"
tail -n 10 /data/lge/wlan/hook.sh
'
```

---

## 五、导航播报时如何让背景音乐压低得更明显？（`attenuationNavigation`）

部分车友开启独立导航通道后会问：**“为什么高德播报时背景音乐压低不如原车百度明显？”**

这是大众原厂混音表 `/lge/app_ro/audiomgnt/audiotable/MIB3_Audiotable_ICAS3_CNMP.xml` 的设计差异：
- 原车百度走 `ANN_AMP_TTS_READOUT`（策略 `D`：播报时直接将娱乐静音/强压）；
- 高德独立通道走 `ANN_AMP_ANDROID_NAV`（继承 `ANN_AMP_NAV`，策略 `AR`：对 `ENT_AMP_CARPLAY_MEDIA` 和 `ENT_AMP_ONLINE_APP` 按车机参数 **`attenuationNavigation`** 做 DSP 压低）。

`attenuationNavigation` 的档位范围为 **`0` ~ `6`**（**数值越小，压低越强**）：

| 档位 | `offset` / `factor` | 听感效果 |
|---|---|---|
| **`0`** | `125 / 0` | **播报时背景音乐完全压低/静音**，播完自动恢复（最接近百度效果） |
| **`1`** | `40 / 0.5` | 强压低（背景音乐明显变轻） |
| **`2`** | `40 / 0.4` | 较强压低 |
| **`3`**（默认） | `40 / 0.3` | 轻微压低（在娱乐音量偏低时几乎听不出压低） |
| **`4` ~ `5`** | `40 / 0.2~0.1` | 极微压低 |
| **`6`** | `0 / 0` | 不压低（纯等音量混音） |

### 调整方式（二选一）

1. **车机界面直接调**：在大众原厂车机 **声音 → 音量 → 导航提示时娱乐淡出（降低娱乐音量）** 中调强。
2. **命令行查询/修改当前档位**（以改为 `1` 强压低或 `0` 完全压低为例）：
   ```bash
   # 查询当前 attenuationNavigation 的 URI 和数值
   ssh root@10.173.189.1 '
   /data/idboss/py311/bin/python3 -c "
   import urllib.request, json
   data = json.loads(urllib.request.urlopen(\"http://[::1]:49253/audiomanagement/soundparameters/\").read())[\"data\"]
   for x in data:
       if x.get(\"name\") == \"attenuationNavigation\":
           print(x)
   "'

   # 若需改为 1（或 0），将下面 <UUID> 替换为上面输出的 id 字段：
   # ssh root@10.173.189.1 'curl -s -X POST -H "Content-Type: application/json" -d "{\"value\":1}" "http://[::1]:49253/audiomanagement/soundparameters/<UUID>"'
   ```

---

## 六、完整回滚 / 卸载方法

如果任何时候想彻底恢复原状：

```bash
# 1. 卸载 AGL 侧补丁（如有写入 hook.sh，顺手去掉对应一行）
ssh root@10.173.189.1 '
/bin/sh /lge/app_rw/audiogateway-nav-fix/uninstall.sh
rm -rf /lge/app_rw/audiogateway-nav-fix
'

# 2. 恢复高德原来的 adapter_history（去掉 10^1）
adb shell "am force-stop com.autonavi.amapauto"
adb shell "cp /sdcard/amapauto9/AutoDeviceAdapter/adapter_history.bak.pre-navaudio /sdcard/amapauto9/AutoDeviceAdapter/adapter_history"

# 3. 重启安卓虚拟机重新握手 /dev/vbpipe*
adb reboot
```

---

## 七、附：排障记录 — 为何有时“只有 Via 浏览器能联网，其他播放器/高德全断网”？（B2C `50007` TCP DNS 死锁）

在大众 ICAS3 2995 实车排障中，如果出现 **Via 浏览器能打开网页（走系统全局代理 B2B `:50006`），但高德、QQ 音乐、汽水音乐等走 B2C `:50007` 的应用全部超时/无网络**，请重点检查 AGL 上的 `http-gateway.service`：

- **根因**：AGL 上部分自定义 `resolv.conf`（如 `/lge/app_rw/http-gateway-public-v5/resolv.conf`、`/lge/app_rw/vw-net-suite/resolv.conf`）未开启 `edns0`；当某些 CDN 域名（例如抖音/汽水系的 `v5-se-ex-mc-default.365yg.com` AAAA 记录）UDP DNS 响应超过 512 字节返回 `TC=1` 时，glibc 2.28 会回退到 **TCP 53** 查询；单线程的 `http-gateway` 若在 TCP 53 `read(..., 2)` 上永久阻塞，会导致整个 `50007` 端口连接堆积（大量 `CLOSE_WAIT`），所有 B2C 应用集体断网。
- **修复**：在 `resolv.conf` 的 `options` 行追加 **`edns0`**（例如 `options timeout:2 attempts:2 edns0`），然后重启 `http-gateway.service` 与 `http-gateway-b2b.service`：
  ```bash
  # 示例：检查当前 resolv.conf 与 http-gateway 阻塞状态
  ssh root@10.173.189.1 '
  cat /lge/app_rw/http-gateway-public-v5/resolv.conf 2>/dev/null
  cat /lge/app_rw/vw-net-suite/resolv.conf 2>/dev/null
  '
  # 给对应 resolv.conf 追加 edns0 后重启网关（不要动其他服务）
  # systemctl restart http-gateway.service http-gateway-b2b.service
  ```

---

## 八、给车友的「一键喂给 AI 助手」开场提示词

```text
请严格按照我发给你的《大众 ID 系列车机高德地图 9.5 独立导航音频通道修复指南》来指导我部署。
要求：
1. 严格遵守文档第二章的 6 条安全铁律：绝对不要让我重启或杀 audiomgnts.service，绝对不要改 /lge/app_ro 原厂文件，绝对不要执行 dumpsys media.audio_flinger。
2. 每次只给我【当前这一步】的命令，等我把终端实际输出贴给你、你确认 PASS 后再进入下一步。
3. 先完成 Step 1 ~ Step 3 并等我上车试听确认语速和 CarPlay 混音都正常后，再指导我做 Step 4 写入 hook.sh 持久化。
我的车机 AGL SSH 地址是 root@10.173.189.1，ADB 地址是 10.173.189.1:5555。
现在请先带我做 Step 0 前置检查。
```
