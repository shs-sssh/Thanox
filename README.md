# Thanox Lite

Independent LibXposed module for a selected set of Thanox system-management features.

## Feature scope — exactly 11 home entries

1. 后台启动 — Background startup blocking
2. 后台运行 — Screen-off background cleanup and keep-alive rules
3. 任务清理 — Cleanup after removing an app from Recents
4. 权限管理 — Per-app AppOps permission control
5. 乖巧模式 — Smart standby for apps moved to the background
6. 唤醒拦截 — Wake-lock interception
7. 净化快捷方式 — Dynamic shortcut cleanup
8. 关闭传感器 — Per-app sensor blocking (default, first six seconds, or always)
9. 隐匿 — Identity masking (Android ID, device identifiers, SIM and network identity)
10. 隐藏应用列表 — Per-caller app visibility rules
11. 查看全部应用 — Installed-app list, launch and App Info

## Architecture

- Manager APK with per-app rules, global controls, identity profiles and logs.
- LibXposed module entry for system_server and selected app processes.
- Device-protected configuration store and restricted provider bridge.
- No Thanox private submodule, original Thanox backend service, or app-list-hiding feature is required.

The project is a porting baseline. System hooks must be validated against each Android release and on-device before the corresponding feature is treated as production-ready.

## Build

Requires JDK 21 and Android SDK 36.

```sh
./gradlew :app:assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`.
