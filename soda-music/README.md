# 汽水音乐车机版（`com.luna.music.car`）零 Root 本地回环中继补丁

> 完整原理、实车验证记录与排障手册请见仓库根目录 [**`SODA-MUSIC.md`**](../SODA-MUSIC.md)。

## 文件清单
- `soda-music-vw-relay.apk`：已打包并实车验证的成品 APK（基于 v1.0.9 / `versionCode=100009`，内含 `LocalMediaRelay` + `SignatureSpoof`）
  - SHA-256：`eab37d03347d96c86c0873f1184729107d12b17fc0184053bf0096fda4513d31`
- `src/com/vwid/sodaproxy/LocalMediaRelay.java`：嵌入式 `127.0.0.1` 随机端口 HTTP→HTTPS CONNECT 流式中继（主走 `[fd53:7cb8:383:3::108]:50007`，备走 `127.0.0.1:10808`）
- `src/com/vwid/sodaproxy/SignatureSpoof.java`：还原原版 ByteDance 证书指纹，解决重签名后抖音 OAuth / 扫码登录报“授权错误”
- `build.sh`：从原版 `orig-soda.apk` 一键编译、注入 smali、4KB 对齐重打包并签名的构建脚本

## 快速安装
```bash
adb uninstall com.luna.music.car
adb install soda-music-vw-relay.apk
adb shell am start -n com.luna.music.car/.app.framework.ui.MainActivity
```

## 查看运行日志
```bash
adb logcat -d -s SodaSig:I SodaRelay:I
```

## 从源码重建
```bash
# 准备 orig-soda.apk、Android SDK 与 apktool.jar 后执行：
ANDROID_HOME=/path/to/android-sdk APKTOOL_JAR=/path/to/apktool.jar ./build.sh ./orig-soda.apk
```
