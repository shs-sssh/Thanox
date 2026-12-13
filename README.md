# Thanox Lite

Independent LibXposed module for a selected set of Thanox system-management features.

## Feature scope — exactly 10 home entries

1. 后台启动 — Background startup blocking
2. 后台运行 — Screen-off background cleanup and keep-alive rules
3. 任务清理 — Cleanup after removing an app from Recents
4. 权限管理 — Per-app AppOps permission control
5. 乖巧模式 — Smart standby for apps moved to the background
6. 唤醒拦截 — Wake-lock interception
7. 净化快捷方式 — Dynamic shortcut cleanup
8. 隐匿 — Identity masking (Android ID, device identifiers, SIM and network identity)
9. 隐藏应用列表 — Per-caller app visibility rules
10. 查看全部应用 — Installed-app list, launch and App Info

## Architecture

- Manager APK with per-app rules, global controls, identity profiles and logs.
- LibXposed module entry for `system_server` and selected target-app processes; app-list visibility filtering is centralized in system_server.
- Device-protected configuration store and restricted provider bridge.
- Ordinary apps query installed-package information through PackageManager Binder services in system_server; the module therefore uses the `system` scope, not the separate `android` UI-process scope.
- PackageManager query filters include Android 14's three-argument `ComputerEngine.getInstalledApplications(flags, userId, callingUid)` signature and intent-resolution query paths.
- Country/carrier identity generation selects a coherent country, MCC/MNC, operator name, network identity, phone prefix, and SIM serial profile.
- No Thanox private submodule, original Thanox backend service, or app-list-hiding feature is required.

The project is a porting baseline. System hooks must be validated against each Android release and on-device before the corresponding feature is treated as production-ready.

The hook compatibility layer reuses the public Thanox system-ready gate and LocalServices/SystemServiceManager lifecycle lookup patterns, adapted to LibXposed API 102. The public upstream currently builds against SDK 36; it does not provide an Android 17/API 37-specific patch set. Android 17 compatibility therefore still depends on the independent API 37 hooks and device-side validation in this branch.

## Build

Requires JDK 21 and Android 17 SDK 37.2.

```sh
./gradlew :app:assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`.


## Safety and interface corrections

- The manager displays the LSPosed service connection and a system_server hook heartbeat. A status older than two minutes is displayed as stale rather than being treated as healthy.
- App selectors default to third-party apps and provide separate system-app and all-app tabs.
- Background-start policy is allow-by-default. Per-package allow/block settings and ordered caller-to-target rules are applied to activity, broadcast, and service resolution paths.
- Each feature has a per-app settings page. AppOps entries are derived from manifest-declared permissions and mapped to canonical switch operations.
- Force App Data Isolation (compatibility change 143937733) is disabled by default. Legacy version-1 configurations are migrated with this override disabled; explicitly enabling it requires confirmation in the UI.
- Smart-standby service unbinding remains opt-in and is marked as potentially disruptive.

Build success is not a substitute for device testing. In particular, test AppOps mode changes, application-scope approvals, and background cleanup on the target Android build before enabling them globally.

## Hidden-app list deployment

The app-list feature is scoped to `system` (the system_server virtual package in the modern LibXposed API). PackageManager queries from ordinary apps are handled by the system package manager; a separate `android` scope is not part of the base HMA-style filtering path. In modern LibXposed, `android` is a separate target for system UI processes such as Resolver/Chooser and must not be confused with the legacy Xposed package name used by older HMA code.

Package-list rules synchronize through the configuration provider and do not require a restart. Installing a new APK does not replace classes already loaded in `system_server`; reload the system_server process with an LSPosed soft reboot or a device reboot. The manager compares its APK version with the version reported by `system_server` and displays a stale-hook/reload warning when they differ.

The identity editor's carrier randomizer generates the SIM and network country/operator fields as a linked preset rather than independent random strings.
