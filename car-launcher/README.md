# VW ID 车机应用启动器（`com.vwid.applauncher`）

面向大众 ID 系列（ICAS3 / Android 9）超宽横屏（`1560×588`）的轻量纯原生应用抽屉，**仅 29 KB、无后台常驻服务、无网络权限、零第三方依赖**。

## 核心功能（v1.2.0）

- **聚合全部可启动应用**：6 列深色横屏大图标，自动列出所有带桌面入口的第三方与系统应用（包括大众原厂桌面未显示或同名的多个应用），支持 **全部 / 第三方 / 系统** 一键筛选与手动刷新。
- **一键唤起隐藏的「安卓车载设置」**：大众固件隐藏了 `com.android.car.settings/.common.CarSettingActivity` 的桌面入口，本启动器顶部常驻 **⚙ 设置** 按钮并默认在首位固定「**安卓车载设置 ★**」入口，可直接查看应用信息、强行停止、存储与权限。
- **便捷卸载（需系统确认防误删）**：
  - **长按任意可卸载应用**：直接弹出 Android 系统卸载确认框；
  - **顶部「🗑 卸载模式」**：开启后可卸载卡片带红色边框与 `✕` 标记，单击即可连续批量卸载（系统不可卸载应用自动置灰保护）；
  - 监听 `ACTION_PACKAGE_ADDED / REMOVED / REPLACED` 广播，装卸后返回自动刷新列表。
- **应用置顶**：长按不可卸载的系统应用（如安卓车载设置）可自由置顶/取消置顶。

## 安装

```bash
adb install -r vwid-car-launcher.apk
```

## 本地构建

依赖 JDK 17 与 Android SDK（`android-9/android.jar`、`aapt2`、`d8`、`zipalign`、`apksigner`）：

```bash
TOOLCHAIN=/path/to/android-toolchain ./build.sh
```
