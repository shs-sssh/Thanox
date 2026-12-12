# Thanox Lite

Independent LibXposed module for a selected set of Thanox system-management features.

## Feature scope

1. Background startup blocking
2. Screen-off background cleanup with per-app keep-alive rules
3. Cleanup after removing an app from Recents
4. Per-app AppOps permission control
5. Smart standby for apps moved to the background
6. Wake-lock interception
7. Dynamic shortcut cleanup
8. Per-app sensor blocking (default, first six seconds, or always)
9. Identity masking (Android ID, device identifiers, SIM and network identity)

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
