# R2C 小白条 · 指纹键 · 呼吸灯 LSPosed 模块

夏普 AQUOS R2 compact（803SH / R2C，MikuUI 安卓 17）三合一模块，
LSPosed 现代 API 101。原「R2C呼吸灯」仓库升级为合并版，呼吸灯功能完整保留。

## 功能

1. **小白条**：抬高底部手势小白条避开前面指纹凸起，可调离底高度、
   长度（原厂百分比）、底部手势区高度（防上滑误触）。拖动即时生效。
   可见小白条由 Launcher3 Taskbar 的 `StashedHandleView` 绘制，
   模块钩其 `setTranslationY/setScaleX` 并监听配置实时重应用。
2. **指纹键轻触回主页**：前面指纹键只保留轻触回主屏幕，
   左右滑切多任务、长按取消，息屏轻触唤醒保留。
   在 system_server 钩 `InputManagerService` 与 `PhoneWindowManager`
   的 `interceptKeyBeforeQueueing`，轻触（scancode 304）直接发 HOME
   intent 并吞掉原事件，左右滑（105/106）/长按（305）吞掉。
   需系统设置「AQUOS 特性 → 主屏幕键手势导航」保持开启。
3. **上滑不弹出任务栏**：在应用里上滑不再弹出底部任务栏，
   钩 Launcher3 `TaskbarStashController.createAnimToIsStashed`
   强制收起，小白条保留。
4. **呼吸灯**：通知/充电/充满/低电量/提醒灯颜色（预设 + RGB）、
   常亮/闪烁/硬件呼吸、间隔、亮度、低电量阈值，开关关 = 灯灭，
   改完约 3 秒生效。模块设置页内「呼吸灯设置」进入。

配置存 Settings.Global（`r2chandle_*` / `r2cled_*`）。

## 安装

1. 下载 Release 里的 APK 安装。
2. LSPosed 启用模块，作用域勾选 `system`、`com.android.systemui`、
   `com.android.launcher3`。
3. 授权写设置：`pm grant com.longqi.r2chandle android.permission.WRITE_SECURE_SETTINGS`
4. 重启手机。之后调滑杆即时生效，不用重启。

旧版呼吸灯模块（com.longqi.r2cled）请在 LSPosed 里禁用，避免重复驱动。

## 状态

2026-12-28 v2.2 在 803SH 实测：四钩（小白条、任务栏、指纹键、呼吸灯）
重启后日志确认挂上；指纹轻触回主页、左右滑无反应、上滑不弹任务栏。
