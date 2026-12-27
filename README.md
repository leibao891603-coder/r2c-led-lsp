# R2C 呼吸灯 LSPosed 模块

夏普 AQUOS R2 compact（R2C）三色呼吸灯自定义控制模块，LSPosed 现代 API 101。

可自定义：通知灯、充电/充满/低电量灯、提醒灯的颜色（预设色 + RGB 滑杆）、
模式（原样/常亮/闪烁/硬件呼吸）、亮/灭间隔、亮度、低电量阈值。
开关关 = 对应灯灭；改完约 3 秒内生效，不用重启。

## 适用范围

- 实测：803SH（软银版）+ MikuUI 安卓 17 + Magisk + LSPosed 2.2.3。
- 理论可用：SH-04L（docomo）、SHV44（au）、SH-M09（无锁）等 R2C 机型，
  刷类原生安卓 10 以上 ROM。硬件三色灯节点相同，未逐一实测。
- 不适用：原厂安卓 9（模块最低安卓 10）；未解锁 BL / 无 Root / 无 LSPosed；
  旧版 LSPosed（需支持 libxposed API 101）；其他机型。

## 安装

1. 下载 Release 里的 APK 并安装。
2. LSPosed 里启用模块，作用域勾选 `system`。
3. 授权写设置（二选一）：
   - Root 终端：`su -c 'pm grant com.longqi.r2cled android.permission.WRITE_SECURE_SETTINGS'`
   - 电脑 ADB：`adb shell pm grant com.longqi.r2cled android.permission.WRITE_SECURE_SETTINGS`
   不授权的话界面开关保存不了，会弹提示。
4. 重启手机。
5. 打开应用「R2C呼吸灯」：总开关和对应灯的开关都要打开。
   通知灯息屏才亮，充电灯亮屏也亮。

## 回滚

LSPosed 里禁用模块并重启，或卸载应用并重启。配置残留无影响。

## 原理

作用域 `system`，在 system_server 钩
`LightsService$LightImpl.setLightLocked(color, mode, onMS, offMS, brightnessMode)`，
按灯类型改写：id=3 电池灯、id=4 通知灯、id=5 提醒灯，背光等其他灯不碰。

- 硬件呼吸：这台 HAL 不认 `FLASH_HARDWARE`，呼吸模式由模块延迟 400ms
  直接写 `/sys/class/leds/{red,green,blue}/breath` 节点。
- 通知灯：部分 ROM 系统不驱动通知灯，模块息屏轮询
  NotificationManagerService 内部通知列表自己驱动，通知优先于充电灯。
- 配置存 `Settings.Global`（`r2cled_*`）。

## 从源码构建

无 Gradle，手工构建：`bash build.sh`（javac + d8 + aapt2 + zipalign + apksigner）。
需要自备工具链放到 `toolchain/`（不随仓库提供）：

- `toolchain/jdk-17*/`：JDK 17
- `toolchain/android-15/`：Android build-tools（d8/aapt2/zipalign/apksigner）
- `toolchain/android-35/android.jar`：Android 15 平台
- `toolchain/libxposed-aar/classes.jar`：libxposed API 101

路径不同就改 `build.sh` 开头几行。签名钥匙 `r2cled.keystore` 不在仓库里，
首次构建会自动生成自己的；自签包与 Release 包签名不同，互装需先卸载。

## 许可

MIT
