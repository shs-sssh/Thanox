# App List Visibility

Standalone LSPosed module for per-caller package visibility rules.

This branch is an independent Android project. It contains no Thanox source modules, no Thanox Gradle settings, and no private Thanox-Internal submodule.

## Included in this first port

- LibXposed API 101 module entry, scoped to the special `system` process.
- Android 11–12 `AppsFilter.shouldFilterApplication` hook.
- Android 13+ `AppsFilterBase/AppsFilterImpl.shouldFilterApplication` hook.
- Rule order retained from the current implementation: protected packages, module self-visibility, caller rule lookup, whitelist system-app exception, extra list, templates, final whitelist result.
- Compose manager: installed-app list, caller blacklist/whitelist rules, extra package list, templates, diagnostics, and settings.
- Device-protected configuration store and UID-checked ContentProvider bridge between the manager app and `system_server`.
- Optional archived-package filtering and App Data Isolation compatibility hook.
- GitHub Actions build without private tokens or submodules.

## Build

Requires JDK 21 and Android SDK 36.

```sh
./gradlew :app:assembleDebug
```

APK: `app/build/outputs/apk/debug/app-debug.apk`.

## Activate

1. Install the APK.
2. Enable it in a LibXposed-compatible LSPosed framework.
3. Apply the module to the special `system` scope.
4. Reboot and open the manager app.
5. Add rules under **应用规则**.

This is the first independent port. Build validation and device tests are still required before relying on the filtering behavior.
