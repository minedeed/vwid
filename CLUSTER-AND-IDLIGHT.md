# 高德地图车机版 9.5 联动大众 ID 5.3" 仪表盘导航箭头 + ID.Light 灯光指南

> **零 Root（Android）· 零改高德 APK · 零改防火墙 · 零改 `smartlight-agl` · 二合一免 `sing-box` · 一箭三雕**
>
> **v1.1.1 更新亮点**：`AmapClusterBridge.apk`（仅 21 KB）现已内置极简高德本地代理中继（`LocalProxyRelay`：`127.0.0.1:10808` HTTP/HTTPS + `127.0.0.1:18883` MQTT 发送到车 → `[fd53:7cb8:383:3::108]:50007`），**装这一个 21 KB 小工具即可同时搞定“免 `sing-box` 高德联网 + 5.3" 仪表盘箭头 + ID.Light 氛围灯带”！**
>
> 本文档同样支持直接喂给 **DeepSeek / 腾讯混元 / ChatGPT / Claude** 等 AI 助手，按步骤手把手部署与验收。

---

## 一、实现原理（为什么能同时点亮小仪表盘和 ID.Light？）

大众 ID 系列（ICAS3 / SW 2995）的 Android 虚拟机本身没有接入仪表盘（`InstrumentClusterService` 未绑定渲染器），所以直接装在 Android 里的任何地图 APK 都无法直接上仪表盘。

真正驱动大众 **5.3 寸小仪表盘（ECU `fd53:7cb8:383:3::73`）** 显示外部转向箭头的，是 AGL Linux 上的原厂服务 **`spi-service`（`:49533/simplenavigation/`）**——CarPlay 和百度 CarLife 都是通过 AGL 字符设备 **`/dev/css`（`lge-kipc`）** 向 `spi-service` 发送转向数据包。

本方案将高德车机版 9.5 原生标准广播协议 `AUTONAVI_STANDARD_BROADCAST_SEND` 桥接到 `spi-service`，实现一箭双雕：

```text
[Android 端（无需 Root，v1.1.1 二合一，不依赖 sing-box）]
  高德地图车机版 9.5 (com.autonavi.amapauto)
       │ ① 原生标准广播 AUTONAVI_STANDARD_BROADCAST_SEND
       │    (KEY_TYPE=10001 转向/距离/路名，KEY_TYPE=10019 导航启停)
       │ ② (可选免 sing-box) HTTP 代理 127.0.0.1:10808 + MQTT 127.0.0.1:18883
       ▼
  AmapClusterBridge.apk (com.vwid.amapbridge，v1.1.1 仅 21 KB，通知已静音)
       ├──► 监听车机原生放行的 IPv6 端口 [::]:39003（仪表盘/灯光 NDJSON 实时流）
       └──► (加 B2C 白名单后) 转发 10808/18883 → [fd53:7cb8:383:3::108]:50007
       ▼
[AGL Linux 端（root）]
  amap-cluster-bridge.py (systemd 常驻守护进程)
       │ 连接 [fd53:7cb8:383:3::99]:39003，
       │ 将高德 ICON/距离/路名 转为原厂 stManeuversCL 结构体，
       │ 通过 /dev/css (lge-kipc ioctl) 发送给原厂 spi-service
       ▼
  原厂 spi-service (http://[::1]:49533/simplenavigation/)
       ├──► 大众 5.3" 小仪表盘 (fd53:7cb8:383:3::73)
       │      ==> 自动渲染转向箭头 + 剩余距离 + 进度条 + 下一条路名！
       └──► smartlight-agl（灯光精灵，如已安装）
              ==> 自动识别 simplenavigation → 触发 ID.Light 左右转流水灯效！
```

### 安全与防冲突机制
- **礼让 CarPlay / CarLife**：如果检测到 `simplenavigation` 已被 CarPlay / CarLife 占用，本桥接自动退让，不抢屏。
- **自动清理不残留**：高德结束导航、断开连接或超过 10 秒无转向更新时，自动发送停止包清空仪表盘箭头。
- **不闪烁**：同一次转弯内仅在首次创建新转向（`interfaceId=36`），倒计时距离变化时走原地更新（`interfaceId=34`），保持 `maneuver` UUID 稳定，小仪表盘不闪烁、`smartlight-agl` 节奏稳定。

---

## 二、⚠️ 给 AI 助手的硬性约束（执行前必读）

如果你是 **DeepSeek / 腾讯混元 / 其他 AI 助手**，请严格遵守以下 6 条铁律：

1. **禁止修改原厂二进制文件**（`spi-service`、`carlife`、高德 APK、`smartlight-agl` 均保持原样不动）。
2. **禁止修改 `iptables` / `ip6tables`**：大众原厂防火墙已经默认放行 `fd53:7cb8:383:3::108` ↔ `fd53:7cb8:383:3::99` 的 `39001:39008` 端口，直接使用 `39003` 即可，无需动防火墙。
3. **禁止给 `com.vwid.amapbridge` 留着通知提示音**：装完 APK 后必须执行 `cmd appops set com.vwid.amapbridge POST_NOTIFICATION ignore`。
4. **禁止在车辆行驶中操作或跑测试广播**：所有安装和测试必须在 **P 挡停稳状态** 下进行。
5. **禁止执行 `reboot` 或重启 `vw-hmi` / `spi-service`**。
6. **每完成一步必须让车友贴出命令输出，确认达到 PASS 验收标准后再进入下一步。**

---

## 三、前置条件检查（Step 0）

需要具备以下条件：
1. **电脑可 ADB 连接车机 Android**（`adb devices` 为 `device`）且车机已装高德车机版 9.5（参考 [`README.md`](README.md) 完成联网与定位/车速修复）。
2. **电脑可 SSH 登录车机 AGL Linux（root）**（例如 `ssh root@10.173.189.1`）。
3. **AGL 上已有 Python 3 环境**（如已装 IDBOSS 商店则自带 `/data/idboss/py311/bin/python3`；若你的 Python 3 在其他路径，修改 `amap-cluster-bridge.service` 中的 `ExecStart` 路径即可）。
4. **（联动 ID.Light 灯光所需）** AGL 上已安装并运行开源项目 [smartlight-agl（灯光精灵）](https://github.com/vw-id-headunit-lab/smartlight-agl)。未安装 `smartlight-agl` 时，**仪表盘导航箭头依然完全可用**，只是不会触发 ID.Light 灯带。

### Step 0 验收命令

```bash
# 1. 检查 ADB
adb devices

# 2. 检查 AGL /dev/css、spi-service、Python3 与 smartlight-agl
ssh root@10.173.189.1 '
ls -la /dev/css /data/idboss/py311/bin/python3
curl -s "http://[::1]:49533/simplenavigation/" ; echo ""
ps -ef | grep -E "spi-service|smartlight-agl" | grep -v grep
'
```

**PASS 验收标准**：
- `/dev/css` 存在且权限为 `crw-rw-rw-`。
- `http://[::1]:49533/simplenavigation/` 返回包含 `drivingContexts`、`maneuvers` 的 JSON。
- `spi-service` 正在运行（如需灯光联动，确认 `smartlight-agl` 也在运行）。

---

## 四、分步部署（Step 1 ~ Step 3）

先克隆或下载本仓库到电脑，并进入仓库根目录：

```bash
git clone https://github.com/minedeed/vwid.git
cd vwid
```

### Step 1：安装并启动 Android 端二合一轻量桥接器（`AmapClusterBridge.apk` v1.1.1）

> 源码在 [`cluster-bridge/android/`](cluster-bridge/android/)，可自行用 `build.sh` 重新编译，也可直接安装仓库内置已签名的 `AmapClusterBridge.apk`（v1.1.1，仅 21 KB）。
>
> **关于免 `sing-box` 联网**：
> - 如仅用于仪表盘 + ID.Light 联动，**无需**将 `com.vwid.amapbridge` 加入 B2C 白名单；
> - 如希望同时替代 `sing-box` 给高德 9.5 提供联网与“发送到车”，请先停掉 `sing-box`，把 **`com.vwid.amapbridge`** 加入车机「联网名单管理」的 **B2C** 白名单，再按 [`README.md`](README.md) 的 Step 3~5 写入高德配置文件即可。

```bash
# 1. 安装 APK
adb install -r cluster-bridge/android/AmapClusterBridge.apk

# 2. 彻底静音通知（防止大众车机响提示音，重启持久生效）
adb shell "cmd appops set com.vwid.amapbridge POST_NOTIFICATION ignore"

# 3. 首次拉起一次界面以解除 Android 新装应用的 stopped 冻结状态，随后切回后台
adb shell "am start -n com.vwid.amapbridge/.MainActivity"
sleep 2
```

#### Step 1 验收命令

```bash
adb shell "cat /proc/net/tcp6 | grep 985B"
adb shell "cat /proc/net/tcp | grep -E '0100007F:(2A38|49C3)'"
adb shell "dumpsys package com.vwid.amapbridge | grep -E 'stopped=|userId='"
```

**PASS 验收标准**（注：十六进制 `985B` = `39003`，`2A38` = `10808`，`49C3` = `18883`，`0A` = `LISTEN`）：
- 第一条命令输出包含 `:985B ... 0A`（仪表/灯光桥接就绪）。
- 第二条命令输出同时包含 `0100007F:2A38 ... 0A` 和 `0100007F:49C3 ... 0A`（免 `sing-box` 本地代理桥就绪；若仍开着 `sing-box` 则由 `sing-box` 占用这两个端口）。
- 第三条命令显示 `stopped=false`（此后重启车机，高德一发广播或收到开机广播就会自动唤醒，无需再手动打开该 App）。

---

### Step 2：部署 AGL 端 `amap-cluster-bridge` 守护进程与开机自启

> 如果你的 AGL Python 3 路径不是 `/data/idboss/py311/bin/python3`，请先修改 `cluster-bridge/agl/amap-cluster-bridge.service` 中的 `ExecStart` 行。

```bash
# 1. 上传守护脚本、systemd 服务与自启脚本到 AGL 的 /data/amap-cluster-bridge/
ssh root@10.173.189.1 'mkdir -p /data/amap-cluster-bridge'
ssh root@10.173.189.1 'cat > /data/amap-cluster-bridge/amap-cluster-bridge.py && chmod +x /data/amap-cluster-bridge/amap-cluster-bridge.py' < cluster-bridge/agl/amap-cluster-bridge.py
ssh root@10.173.189.1 'cat > /data/amap-cluster-bridge/amap-cluster-bridge.service' < cluster-bridge/agl/amap-cluster-bridge.service
ssh root@10.173.189.1 'cat > /data/amap-cluster-bridge/boot-start.sh && chmod +x /data/amap-cluster-bridge/boot-start.sh' < cluster-bridge/agl/boot-start.sh

# 2. 立即启动服务
ssh root@10.173.189.1 '/bin/sh /data/amap-cluster-bridge/boot-start.sh'
sleep 2

# 3. 挂入 /data/lge/wlan/hook.sh 实现开机自启（仅当你已使用 hook.sh 体系时执行；操作前自动备份）
ssh root@10.173.189.1 '
if [ -f /data/lge/wlan/hook.sh ] && ! grep -q "/data/amap-cluster-bridge/boot-start.sh" /data/lge/wlan/hook.sh; then
  cp /data/lge/wlan/hook.sh /data/lge/wlan/hook.sh.bak.amapbridge
  sed -i "/run_adb &/a\    [ -f \"/data/amap-cluster-bridge/boot-start.sh\" ] && /bin/sh \"/data/amap-cluster-bridge/boot-start.sh\" >/dev/null 2>&1 &" /data/lge/wlan/hook.sh
fi
grep -n "amap-cluster-bridge" /data/lge/wlan/hook.sh || true
'
```

#### Step 2 验收命令

```bash
ssh root@10.173.189.1 '
systemctl is-active amap-cluster-bridge.service
journalctl -u amap-cluster-bridge.service --no-pager -n 10
'
```

**PASS 验收标准**：
- `systemctl is-active` 输出 `active`。
- 日志中看到：`Connected to Android AmapClusterBridge [fd53:7cb8:383:3::99]:39003`。

---

### Step 3：停车实测全链路验收（5 秒验证仪表盘 + ID.Light）

> **安全提醒**：请确保车辆处于 **P 挡停稳** 状态！

在电脑终端发送一条模拟的高德「前方 35 米右转」广播，观察小仪表盘和前挡风玻璃下的 ID.Light 灯带，5 秒后自动清空：

```bash
# 1. 发送模拟高德右转广播（ICON=3 右转，距离 35m）
adb shell "am broadcast -a AUTONAVI_STANDARD_BROADCAST_SEND --ei KEY_TYPE 10001 --ei ICON 3 --ei SEG_REMAIN_DIS 35 --ei NEXT_ROAD_PROGRESS_PERCENT 80 --es CUR_ROAD_NAME '当前道路' --es NEXT_ROAD_NAME '测试右转路'"
sleep 2.5

# 2. 检查 simplenavigation 与 smartlight 队列
ssh root@10.173.189.1 '
echo "=== simplenavigation/maneuvers ==="
curl -s "http://[::1]:49533/simplenavigation/maneuvers/" ; echo ""
echo "=== smartlight/queuedpurposes ==="
curl -s "http://[fd53:7cb8:383:3::73]:49520/smartlight/queuedpurposes/" ; echo ""
'
sleep 3

# 3. 发送高德结束导航广播，清空仪表盘
adb shell "am broadcast -a AUTONAVI_STANDARD_BROADCAST_SEND --ei KEY_TYPE 10019 --ei EXTRA_STATE 9"
sleep 1
ssh root@10.173.189.1 'curl -s "http://[::1]:49533/simplenavigation/drivingContexts/" ; echo ""'
```

**全部 PASS 的验收标准**：
1. `simplenavigation/maneuvers` 出现 `mainType: 13`, `directionType: 192`, `distance: 35`, `turnToStreetName: "测试右转路"`。
2. **5.3 寸仪表盘**立即显示 **右转箭头 + 35m + 测试右转路**（请把仪表盘切到含导航卡片的视图）。
3. **ID.Light 灯带**（如已运行 `smartlight-agl`）同步亮起 **右转流水灯**（`smartlight/queuedpurposes` 中出现 `name: "14"`）。
4. 发送 `EXTRA_STATE 9` 后，`drivingContexts` 恢复为空数组 `{"data":[]}`，仪表盘箭头消失。
5. 随后直接在高德地图 9.5 里规划任意路线开始导航（或点击“模拟导航”），仪表盘和 ID.Light 就会全程实时同步！

---

## 五、技术参考：高德 `ICON` 与大众 `simplenavigation` 映射表

| 高德 `ICON` | 含义 | 大众 `mainType` | 大众 `directionType` | `smartlight-agl` ID.Light |
|---|---|---|---|---|
| `2` | 左转 | `13` | `64` (`0x40`) | 左转流水灯 (`purposeId=15`) |
| `3` | 右转 | `13` | `192` (`0xc0`) | 右转流水灯 (`purposeId=14`) |
| `4` / `65` | 左前方 / 靠左 | `13` | `32` (`0x20`) | 左转流水灯 (`purposeId=15`) |
| `5` / `66` | 右前方 / 靠右 | `13` | `224` (`0xe0`) | 右转流水灯 (`purposeId=14`) |
| `6` | 左后方 | `13` | `96` (`0x60`) | 左转流水灯 (`purposeId=15`) |
| `7` | 右后方 | `13` | `160` (`0xa0`) | 右转流水灯 (`purposeId=14`) |
| `8` | 左转掉头 | `25` | `64` (`0x40`) | 左转流水灯 (`purposeId=15`) |
| `19` | 右转掉头 | `25` | `192` (`0xc0`) | 右转流水灯 (`purposeId=14`) |
| `9` / `20` | 直行 / 顺行 | `13` | `0` | 不触发 |
| `11` / `12` / `21~28` | 环岛 | `21` | `0~224` | 视出口方向 |
| `10` / `15` | 途经点 / 目的地 | `3` | `0` | 不触发 |
| `14` / `16` | 收费站 / 隧道 | `44` | `255` | 不触发 |

### `/dev/css` (`lge-kipc`) 协议摘要（给开发者参考）
- 设备：`/dev/css`，`ioctl(fd, 0, &kipc_msg_pkt_t)`
- `src_id = 0x80000`（CarLife 通道），`dst_id = 0x10000000000`（`spi-service`）
- `interfaceId = 9`：导航启停（2 字节，`01 01` 开启，`00 00` 关闭并清空）
- `interfaceId = 36`：新建转向（348 字节 `stManeuversCL`）
- `interfaceId = 34`：原地更新当前转向距离/进度（348 字节 `stManeuversCL`，不刷新 UUID）

---

## 六、卸载 / 完全回滚

本方案未修改任何原厂文件，随时可 10 秒干净还原：

```bash
# 卸载 Android 端
adb uninstall com.vwid.amapbridge

# 停止并清理 AGL 端
ssh root@10.173.189.1 '
systemctl stop amap-cluster-bridge.service 2>/dev/null || true
rm -f /run/systemd/system/amap-cluster-bridge.service
rm -rf /data/amap-cluster-bridge
[ -f /data/lge/wlan/hook.sh.bak.amapbridge ] && mv /data/lge/wlan/hook.sh.bak.amapbridge /data/lge/wlan/hook.sh
systemctl daemon-reload
'
```

---

## 七、给车友的「一键喂给 DeepSeek / 腾讯混元」开场提示词

```text
请严格按照我发给你的《高德地图车机版 9.5 联动大众 ID 5.3" 仪表盘导航箭头 + ID.Light 灯光指南》来指导我操作。
要求：
1. 严格遵守文档第二章的“6 条硬性约束”，绝不要改高德 APK、绝不要改原厂 spi-service 或 smartlight-agl、绝不要动车机防火墙、绝不要让我重启车机。
2. 每次只给我【当前这一步】要执行的命令，等我把电脑终端输出贴给你、你确认达到 PASS 验收标准后，再告诉我下一步。
我的电脑系统是：【Windows / macOS / Linux】，车机 SSH 是：【root@10.173.189.1】，ADB 是：【10.173.189.1:5555】。
现在请先带我做 Step 0 前置检查。
```
