# Thanox Lite — Feature Parity Specification

This document is the implementation checklist for the eleven requested Thanox functions. It is based on the public Thanox manager UI, public AIDL contracts, public framework bridge hooks, Chinese resources, and public configuration assets.

**Source limitation:** `Tornaco/Thanox-Internal` is a private submodule. Its repository metadata and contents return HTTP 404 under the currently connected GitHub authorization. Its server-side implementation has not been inspected. The checklist below records publicly verifiable behavior; undocumented private edge cases must be validated through observable tests.

## 1. 后台启动 — Background start control

### Publicly verified contract
- Global enable/disable switch.
- Per-package allow/block state.
- Rule list with independent enable switch.
- Allowed and blocked start records, counters, and per-package details.
- Server decision entry points exposed by the public AIDL:
  - `checkBroadcast(intent, receiverUid, callerUid)`
  - `checkStartActivity(intent, callerUid)`
  - `checkService(intent, component, callerUid, userId)`
  - `checkRestartService(packageName, componentName)`
  - `checkStartProcess(processName, applicationInfo, hostType, hostName)`
- Public bridge hooks show:
  - IntentFirewall `checkBroadcast` and `checkStartActivity` delegate to the policy service.
  - PackageManagerInternal `resolveService` is proxied for service-start decisions.
  - Service-start interception is not done by IntentFirewall because the public source comments that this path can make `bindService` throw and crash callers.

### Required parity
- Preserve caller UID/package, target package/component, user ID, and launch reason where available.
- Distinguish explicit activity start, implicit activity resolution, broadcast delivery, service start/bind, process start, and service restart.
- Rules must be evaluated with a documented priority and deterministic default.
- Blocked and allowed decisions must both be recorded, with resettable global and per-app counters.
- A failed hook or policy-service lookup must fail open rather than crash system_server.

### Acceptance tests
- Allowed app can start an activity, send an allowed broadcast, and start/bind a service.
- Blocked app is rejected on each applicable path.
- Same package/self-start behavior is tested separately from cross-app starts.
- System/privileged callers and core packages are not accidentally blocked.
- Existing foreground work and explicit user launch behavior match intended policy.

## 2. 后台运行 — Screen-off background cleanup / keep-running list

### Publicly verified contract
- Global background-restrict/cleanup switch.
- Per-app keep-running selection. In the public UI the checked state is the inverse of the internal restricted flag.
- Cleanup runs after screen-off, after a configurable delay.
- Public settings include skip conditions for:
  - foreground apps,
  - apps with audio focus,
  - apps with notifications,
  - apps still present in Recents.
- Optional notification when the feature cleans background tasks.
- The user-facing Chinese description says the feature cleans processes after screen-off and preserves selected apps; the keep-running list is also preserved by one-key cleanup.

### Required parity
- Do not implement this as a periodic killer.
- Respect screen-off trigger and configured delay.
- Keep the selected per-app allowlist alive.
- Evaluate every skip condition independently.
- Do not kill system/critical packages, foreground work, foreground services, active audio, VPN, or recently used tasks without an explicit policy.
- Record cleanup decisions and skipped reasons.

### Acceptance tests
- Screen-off starts one cleanup pass after the configured delay.
- Selected keep-running app survives.
- Foreground, audio-focused, notification-bearing, and recent-task apps are each skipped when their option is enabled.
- Turning the global switch off stops cleanup.

## 3. 任务清理 — Clean after task removal

### Publicly verified contract
- Global enable/disable switch.
- Per-app enable/disable selection.
- Public task-removal callback observes `onRecentTaskRemoved` and reports the removed task intent and user ID to the policy service.
- Public settings expose independent skip conditions for:
  - notification-bearing apps,
  - audio-focused apps,
  - VPN apps.

### Required parity
- Run only after a real Recent Task removal callback, not on arbitrary Activity finish.
- Resolve target package from task/base intent with correct user ID.
- Force-stop only if the per-app rule is enabled and no skip condition applies.
- Keep task cleanup independent from screen-off cleanup.

### Acceptance tests
- Swiping a configured app from Recents triggers cleanup.
- Swiping an unconfigured app does not.
- Notification/audio/VPN skip settings work independently.
- A task removed in a secondary user/profile cleans only the matching user package.

## 4. 权限管理 — AppOps permission management

### Publicly verified contract
- This is not limited to Android runtime permissions; it uses AppOps.
- Supported modes: `allowed`, `ignored`, `errored/deny`, `default`, and `foreground`.
- The UI filters to supported AppOps, canonical switch operations (`opToSwitch(op) == op`), and operations declared by the target app (except dummy/system entries).
- Per-app permission view and per-operation app list are both present.
- Public Thanox AppOps extension codes include package-info, installed-packages, intent-activity-query, any-location, brightness, and sensor operations, in addition to Android's standard operations.

### Required parity
- Preserve mode semantics; do not collapse ignore, deny, default, and foreground into one boolean.
- Use operation-to-switch canonicalization to avoid showing duplicates.
- Filter unsupported operations by Android version.
- Display permission/operation label, description, and current effective mode.
- Apply and read back mode through the system AppOps service.

### Acceptance tests
- Each of the five modes round-trips correctly.
- A denied operation is blocked without changing unrelated operations.
- Operations mapped to a switch are not duplicated.
- An undeclared operation is hidden from ordinary app view unless the app entry is a system/dummy item.

## 5. 乖巧模式 — Smart standby

### Publicly verified contract
- Global enable/disable switch and per-app selection.
- A rule list is available separately.
- Public settings provide independent actions:
  - stop services,
  - unbind services,
  - mark package inactive/idle,
  - bypass if the app has a notification,
  - bypass if the app has visible windows,
  - block restart of background services after they are stopped.
- Public Chinese description: when the selected app returns to background, Thanox stops all services or marks it standby; custom rules can protect exception services.

### Required parity
- Trigger on transition to background, not merely on process creation or screen-off.
- Respect visible-window and notification bypasses.
- Support service-level exceptions/rules.
- If background service restart blocking is enabled, connect it to the background-start record/blocking mechanism.
- Stop-service, unbind-service, and mark-inactive options must remain independently configurable.

### Acceptance tests
- Selected background app receives the configured action.
- Foreground app is untouched.
- Notification and visible-window bypasses work independently.
- An allowed service exception survives while other services are acted on.
- Service restart block is effective only when enabled.

## 6. 唤醒锁拦截 — Wake-lock blocker

### Publicly verified contract
- Global blocker switch.
- Lists seen wake locks and history by app/package set.
- Supports held-only filtering.
- A wake-lock row includes tag, flags, owner package, user ID, held state, and blocked state.
- Each individual wake lock can be blocked/unblocked; batch select toggles all locks for one app.

### Required parity
- Identify a wake lock by more than package name: preserve tag, flags, owner package and user.
- Distinguish currently held from historical locks.
- Allow per-lock block policy and batch per-app operation.
- Do not block unrelated wake locks belonging to another app sharing a UID.

### Acceptance tests
- A specific tag can be blocked while another tag from the same app is allowed.
- Batch operation applies to all listed locks for that app.
- Held-only filter hides historical, released locks.
- Global disable restores normal acquisition behavior.

## 7. 净化快捷方式 — Dynamic shortcut cleanup

### Publicly verified contract
- Per-app enable/disable state is stored by package.
- Public description says clean and manage application shortcuts; Chinese detail says remove unnecessary launcher dynamic shortcuts.
- Public default asset includes common label regular expressions and per-app exact labels/regular expressions. Examples include generic promotional/uninstall labels and package-specific labels.

### Required parity
- Preserve both per-app enable state and label matching rules.
- Support common exact/regex rules plus package-specific exact/regex rules.
- Filter only matching dynamic shortcuts; do not indiscriminately erase every launcher shortcut.
- Preserve static manifest shortcuts and user-pinned shortcuts unless the actual target behavior explicitly requires otherwise.
- Make default rule list editable/exportable.

### Acceptance tests
- Matching dynamic shortcut from an enabled app is removed/blocked.
- Nonmatching shortcut remains.
- Same shortcut label in a different package follows that package's rule.
- Static/pinned shortcuts remain unaffected unless an explicit matching policy is added.

## 8. 关闭传感器 — Per-app sensor blocking

### Publicly verified contract
- Global enable/disable switch.
- Per-app mode:
  - default,
  - disable for the first six seconds after app start,
  - always disable.
- Public UI calls for LSPosed/Xposed scope to be enabled for the target app.

### Required parity
- Implement in the target app process, not only in system_server.
- Apply first-six-seconds timing from process/app startup and stop blocking after six seconds.
- Always mode remains active for the process lifetime.
- Default mode must preserve Android behavior.
- Scope absence or hook failure must be reported clearly.

### Acceptance tests
- Default mode produces no change.
- First-six-seconds mode blocks only during the six-second window.
- Always mode blocks throughout the process.
- A non-scoped app is not affected.

## 9. 隐匿 — Identity data masking

### Publicly verified contract
- Global privacy/identity masking switch.
- Reusable field profiles with label, ID and creation timestamp.
- A profile can set:
  - device ID,
  - Android ID,
  - line-1 phone number,
  - SIM serial,
  - SIM country ISO,
  - SIM operator code/name,
  - network country ISO,
  - network operator code/name,
  - IMEI for slots 0, 1 and 2,
  - MEID for slots 0, 1 and 2.
- A profile is selected per package. Public UI requests Xposed scope for the target app when a profile is applied.
- Public APIs expose privacy records and profile usage information.

### Required parity
- Preserve per-package profile selection and reusable templates.
- Keep all supported fields and multi-SIM slots; do not reduce identity masking to IMEI only.
- An unset field must fall back to the original value.
- Apply values consistently across all relevant telephony/settings APIs.
- Keep an audit record of masked reads, with a way to clear records.
- Scope must be granted for the target app; do not claim masking works when the target is not hooked.

### Acceptance tests
- Each field returns the configured value only for the selected app.
- An unset field returns the device's original value.
- Different apps can use different profiles.
- SIM slots 0, 1 and 2 map to the correct per-slot values.
- Privacy records include package, requested field and time.


## 10. 隐藏应用列表 — App list visibility
- Preserve the independent feature already ported in this branch: per-caller app visibility rules, whitelist/blacklist, templates, additional package entries, logs, and App Data Isolation compatibility handling.
- The hook runs in system_server and must fail open if Android's AppsFilter signatures differ.
- Acceptance: configured caller sees only the intended package set; unconfigured callers retain normal visibility; system/critical packages are never hidden.

## 11. 查看全部应用 — All-app manager
- Display installed user and system applications with label and package name.
- Support search, launch, and open Android App Info.
- This is a manager navigation page, not a privileged process-management feature.
- Acceptance: all packages visible to the manager's package-query scope are listed; filtering and launch/App Info actions target the selected package.

## Cross-feature requirements

- Persistent, versioned configuration with safe migration.
- System-server and app-process hooks fail open on missing classes/signatures.
- User ID must be included in package keys where Android multi-user behavior applies.
- Every global and per-app control needs read-back validation.
- Logs must record decisions and reasons without leaking identity values.
- Build success is only a compile check; each feature requires device acceptance tests.
