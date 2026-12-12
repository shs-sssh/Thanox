package github.tornaco.android.thanos.services.xposed;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Binder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import github.tornaco.android.thanos.BuildProp;
import github.tornaco.android.thanos.core.app.ThanosManager;
import github.tornaco.android.thanos.core.pref.PrefChangeListener;
import github.tornaco.android.thanos.core.pref.PrefManager;
import github.tornaco.android.thanos.core.pm.PackageManager;
import github.tornaco.android.thanos.services.xposed.XposedAdapter.ExceptionModeCompat;

/**
 * Package visibility filter used by the Thanox built-in app-list visibility screen.
 *
 * The rule evaluation order follows HMA's shouldHide implementation. This class
 * does not alter Android's original filtering result unless an explicit Thanox
 * visibility rule requires an additional hide.
 */
final class AppListVisibilityHook {
    private static final String TAG = "AppListVisibilityHook";
    private static final String CONFIG_KEY = "thanox.app_list_visibility.config";
    private static final String FILTER_COUNT_KEY = "thanox.app_list_visibility.filter_count";
    private static final String HOOK_STATUS_KEY = "thanox.app_list_visibility.hook_status";
    private static final String LOG_KEY = "thanox.app_list_visibility.logs.0";
    private static final String[] LOG_KEYS = {
            LOG_KEY,
            "thanox.app_list_visibility.logs.1",
            "thanox.app_list_visibility.logs.2",
            "thanox.app_list_visibility.logs.3"
    };
    private static final int LOG_CHUNK_CHARS = 256 * 1024;
    private static final int SYSTEM_UID = 1000;
    private static final int DEFAULT_MAX_LOG_KB = 512;
    private static final long APP_DATA_ISOLATION_CHANGE_ID = 143937733L;
    private static final String APP_DATA_ISOLATION_PROPERTY = "persist.zygote.app_data_isolation";
    private static volatile boolean appDataIsolationEnabled = true;

    private static final Set<String> PROTECTED_PACKAGES = Set.of(
            "android",
            "android.media",
            "android.uid.system",
            "android.uid.shell",
            "android.uid.systemui",
            "com.android.permissioncontroller",
            "com.android.providers.downloads",
            "com.android.providers.downloads.ui",
            "com.android.providers.media",
            "com.android.providers.media.module",
            "com.android.providers.settings",
            "com.google.android.webview",
            "com.google.android.providers.media.module"
    );

    private static final AtomicReference<RuleConfig> CONFIG = new AtomicReference<>(new RuleConfig());
    private static final AtomicInteger FILTER_COUNT = new AtomicInteger();
    private static final AtomicReference<String> LAST_LOGGED_CALLER = new AtomicReference<>();
    private static volatile PrefManager prefs;
    private static volatile Set<String> systemApps = new HashSet<>();
    private static volatile boolean installed;

    private AppListVisibilityHook() {}

    static void installWhenReady() {
        try {
            install();
            return;
        } catch (Throwable error) {
            XposedRuntime.current().log(TAG + " initial install deferred: " + error);
        }

        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) loader = ClassLoader.getSystemClassLoader();
        try {
            Class<?> systemServer = loader.loadClass("com.android.server.SystemServer");
            int hooked = 0;
            for (String methodName : new String[]{"startBootstrapServices", "startOtherServices"}) {
                for (Method method : systemServer.getDeclaredMethods()) {
                    if (!methodName.equals(method.getName())) continue;
                    method.setAccessible(true);
                    XposedRuntime.current().hookAfter(
                            method,
                            ExceptionModeCompat.PROTECTIVE,
                            param -> {
                                if (installed) return;
                                try {
                                    install();
                                } catch (Throwable error) {
                                    XposedRuntime.current().log(TAG + " deferred install failed after " + methodName + ": " + error);
                                }
                            }
                    );
                    hooked++;
                }
            }
            if (hooked == 0) {
                XposedRuntime.current().log(TAG + " no SystemServer startup methods found for deferred install");
            } else {
                XposedRuntime.current().log(TAG + " deferred install hooks registered: " + hooked);
            }
        } catch (Throwable error) {
            XposedRuntime.current().log(TAG + " unable to register deferred install: " + error);
        }
    }

    static synchronized void install() {
        if (installed) return;
        Context context = getSystemContext();
        if (context == null) throw new IllegalStateException("system context is unavailable");

        ThanosManager manager = ThanosManager.from(context);
        if (!manager.isServiceInstalled()) {
            throw new IllegalStateException("Thanox preference service is unavailable");
        }
        prefs = manager.getPrefManager();
        prefs.putBoolean(HOOK_STATUS_KEY, false);
        reloadConfig();
        FILTER_COUNT.set(prefs.getInt(FILTER_COUNT_KEY, 0));
        loadSystemApps(context);

        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader == null) loader = ClassLoader.getSystemClassLoader();
        PackageManager packageManager = manager.getPkgManager();
        installPackageVisibilityHook(loader, packageManager);
        installArchivedPackageHook(loader, packageManager);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            installPlatformCompatHook(loader, packageManager);
        }
        installed = true;
        try {
            prefs.putBoolean(HOOK_STATUS_KEY, true);
            prefs.registerSettingsChangeListener(new PrefChangeListener() {
                @Override
                public void onPrefChanged(String key) {
                    if (CONFIG_KEY.equals(key)) reloadConfig();
                }
            });
        } catch (Throwable error) {
            XposedRuntime.current().log(TAG + " configuration listener registration failed: " + error);
        }
        XposedRuntime.current().log(TAG + " installed");
    }

    private static Context getSystemContext() {
        try {
            Class<?> activityThread = Class.forName("android.app.ActivityThread");
            Method current = activityThread.getDeclaredMethod("currentActivityThread");
            current.setAccessible(true);
            Object thread = current.invoke(null);
            if (thread == null) return null;
            Method getContext = activityThread.getDeclaredMethod("getSystemContext");
            getContext.setAccessible(true);
            return (Context) getContext.invoke(thread);
        } catch (Throwable error) {
            return null;
        }
    }

    private static void loadSystemApps(Context context) {
        Set<String> result = new HashSet<>();
        try {
            @SuppressWarnings("deprecation")
            java.util.List<ApplicationInfo> installed = context.getPackageManager().getInstalledApplications(0);
            for (ApplicationInfo info : installed) {
                if ((info.flags & ApplicationInfo.FLAG_SYSTEM) != 0) {
                    result.add(info.packageName);
                }
            }
        } catch (Throwable error) {
            XposedRuntime.current().log(TAG + " unable to read system apps: " + error);
        }
        systemApps = result;
    }

    private static void installPackageVisibilityHook(ClassLoader loader, PackageManager packageManager) throws Exception {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            Method shouldFilter = findShouldFilterMethod(loader);
            XposedRuntime.current().hookBefore(
                    shouldFilter,
                    ExceptionModeCompat.PROTECTIVE,
                    param -> {
                        try {
                            int callingUid = (Integer) param.args[1];
                            if (callingUid == SYSTEM_UID) return;
                            String[] callers = getPackagesForUid(param.args[0], callingUid);
                            if (callers == null || callers.length == 0) return;
                            String target = getPackageName(param.args[3]);
                            applyVisibilityRules(param, callers, target);
                        } catch (Throwable error) {
                            XposedRuntime.current().log(TAG + " shouldFilterApplication error: " + error);
                        }
                    }
            );
            return;
        }

        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            Class<?> appsFilter = loader.loadClass("com.android.server.pm.AppsFilter");
            Method shouldFilter = null;
            for (Method method : appsFilter.getDeclaredMethods()) {
                if ("shouldFilterApplication".equals(method.getName())
                        && method.getParameterTypes().length == 3
                        && method.getReturnType() == boolean.class) {
                    method.setAccessible(true);
                    shouldFilter = method;
                    break;
                }
            }
            if (shouldFilter == null) throw new NoSuchMethodException("AppsFilter.shouldFilterApplication(uid, caller, target)");
            Method targetMethod = shouldFilter;
            XposedRuntime.current().hookBefore(
                    targetMethod,
                    ExceptionModeCompat.PROTECTIVE,
                    param -> {
                        try {
                            int callingUid = (Integer) param.args[0];
                            if (callingUid == SYSTEM_UID) return;
                            long identity = Binder.clearCallingIdentity();
                            String[] callers;
                            try {
                                callers = packageManager.getPackagesForUid(callingUid);
                            } finally {
                                Binder.restoreCallingIdentity(identity);
                            }
                            if (callers == null || callers.length == 0) return;
                            String target = getPackageName(param.args[2]);
                            applyVisibilityRules(param, callers, target);
                        } catch (Throwable error) {
                            XposedRuntime.current().log(TAG + " AppsFilter.shouldFilterApplication error: " + error);
                        }
                    }
            );
            return;
        }

        throw new UnsupportedOperationException("App list visibility filtering requires Android 11 or later");
    }

    private static void applyVisibilityRules(ThanoxHookParam param, String[] callers, String target) {
        if (target == null) return;
        RuleConfig config = CONFIG.get();
        for (String caller : callers) {
            if (shouldHide(config, caller, target)) {
                param.setResult(Boolean.TRUE);
                onFiltered(caller, target);
                return;
            }
        }
    }

    private static Method findShouldFilterMethod(ClassLoader loader) throws Exception {
        Class<?> base;
        try {
            base = loader.loadClass("com.android.server.pm.AppsFilterBase");
        } catch (ClassNotFoundException ignored) {
            base = loader.loadClass("com.android.server.pm.AppsFilterImpl");
        }

        for (Class<?> type = base; type != null; type = type.getSuperclass()) {
            for (Method method : type.getDeclaredMethods()) {
                if (!"shouldFilterApplication".equals(method.getName())) continue;
                Class<?>[] parameters = method.getParameterTypes();
                if (parameters.length == 5
                        && parameters[1] == int.class
                        && parameters[4] == int.class
                        && (method.getReturnType() == boolean.class || method.getReturnType() == Boolean.class)) {
                    method.setAccessible(true);
                    return method;
                }
            }
        }
        throw new NoSuchMethodException("AppsFilterBase.shouldFilterApplication(snapshot, uid, caller, target, userId)");
    }

    private static String[] getPackagesForUid(Object snapshot, int uid) throws Exception {
        long identity = Binder.clearCallingIdentity();
        try {
            try {
                Method publicMethod = snapshot.getClass().getMethod("getPackagesForUid", int.class);
                Object result = publicMethod.invoke(snapshot, uid);
                return result instanceof String[] ? (String[]) result : null;
            } catch (NoSuchMethodException ignored) {
                // Fall back to declared methods for non-public Computer implementations.
            }
            for (Class<?> type = snapshot.getClass(); type != null; type = type.getSuperclass()) {
                for (Method method : type.getDeclaredMethods()) {
                    if ("getPackagesForUid".equals(method.getName())
                            && method.getParameterTypes().length == 1
                            && method.getParameterTypes()[0] == int.class) {
                        method.setAccessible(true);
                        Object result = method.invoke(snapshot, uid);
                        return result instanceof String[] ? (String[]) result : null;
                    }
                }
            }
            return null;
        } finally {
            Binder.restoreCallingIdentity(identity);
        }
    }

    private static String getPackageName(Object packageState) {
        if (packageState == null) return null;
        try {
            Method publicMethod = packageState.getClass().getMethod("getPackageName");
            Object result = publicMethod.invoke(packageState);
            if (result instanceof String) return (String) result;
        } catch (Throwable ignored) {
            // Fall back to declared accessors and PackageStateInternal fields.
        }
        for (Class<?> type = packageState.getClass(); type != null; type = type.getSuperclass()) {
            try {
                Method method = type.getDeclaredMethod("getPackageName");
                method.setAccessible(true);
                Object result = method.invoke(packageState);
                if (result instanceof String) return (String) result;
            } catch (Throwable ignored) {
                // Try the next compatible accessor.
            }
        }
        for (String fieldName : new String[]{"mName", "name"}) {
            for (Class<?> type = packageState.getClass(); type != null; type = type.getSuperclass()) {
                try {
                    Field field = type.getDeclaredField(fieldName);
                    field.setAccessible(true);
                    Object result = field.get(packageState);
                    if (result instanceof String) return (String) result;
                } catch (Throwable ignored) {
                    // Try the next field.
                }
            }
        }
        return null;
    }

    private static void installArchivedPackageHook(ClassLoader loader, PackageManager packageManager) {
        try {
            Class<?> pms = loader.loadClass("com.android.server.pm.PackageManagerService");
            Method target = null;
            for (Class<?> type = pms; type != null && target == null; type = type.getSuperclass()) {
                for (Method method : type.getDeclaredMethods()) {
                    if ("getArchivedPackageInternal".equals(method.getName())
                            && method.getParameterTypes().length > 0
                            && method.getReturnType() != void.class) {
                        method.setAccessible(true);
                        target = method;
                        break;
                    }
                }
            }
            if (target == null) return;

            XposedRuntime.current().hookBefore(target, ExceptionModeCompat.PROTECTIVE, param -> {
                try {
                    int uid = Binder.getCallingUid();
                    if (uid == SYSTEM_UID || param.args.length == 0 || param.args[0] == null) return;
                    String targetPackage = String.valueOf(param.args[0]);
                    String[] callers;
                    long identity = Binder.clearCallingIdentity();
                    try {
                        callers = packageManager.getPackagesForUid(uid);
                    } finally {
                        Binder.restoreCallingIdentity(identity);
                    }
                    RuleConfig config = CONFIG.get();
                    if (callers == null) return;
                    for (String caller : callers) {
                        if (shouldHide(config, caller, targetPackage)) {
                            param.setResult(null);
                            onFiltered(caller, targetPackage);
                            return;
                        }
                    }
                } catch (Throwable error) {
                    XposedRuntime.current().log(TAG + " getArchivedPackageInternal error: " + error);
                }
            });
        } catch (Throwable error) {
            XposedRuntime.current().log(TAG + " archived package hook unavailable: " + error);
        }
    }

    private static void installPlatformCompatHook(ClassLoader loader, PackageManager packageManager) {
        try {
            Class<?> platformCompat = loader.loadClass("com.android.server.compat.PlatformCompat");
            Method target = null;
            for (Method method : platformCompat.getDeclaredMethods()) {
                if (!"isChangeEnabled".equals(method.getName())) continue;
                Class<?>[] parameters = method.getParameterTypes();
                if (parameters.length >= 2
                        && parameters[0] == long.class
                        && ApplicationInfo.class.isAssignableFrom(parameters[1])) {
                    method.setAccessible(true);
                    target = method;
                    break;
                }
            }
            if (target == null) throw new NoSuchMethodException("PlatformCompat.isChangeEnabled(long, ApplicationInfo)");
            appDataIsolationEnabled = readSystemProperty(APP_DATA_ISOLATION_PROPERTY, true);

            XposedRuntime.current().hookBefore(
                    target,
                    ExceptionModeCompat.PROTECTIVE,
                    param -> {
                        try {
                            RuleConfig config = CONFIG.get();
                            if (!config.forceMountData || param.args.length < 2) return;
                            long changeId = ((Number) param.args[0]).longValue();
                            if (changeId != APP_DATA_ISOLATION_CHANGE_ID) return;

                            ApplicationInfo appInfo = (ApplicationInfo) param.args[1];
                            if (appInfo == null) return;
                            String[] callingApps;
                            long identity = Binder.clearCallingIdentity();
                            try {
                                callingApps = packageManager.getPackagesForUid(appInfo.uid);
                            } finally {
                                Binder.restoreCallingIdentity(identity);
                            }
                            if (callingApps == null) return;

                            for (String packageName : callingApps) {
                                if (config.scope.containsKey(packageName)) {
                                    if (appDataIsolationEnabled) param.setResult(Boolean.TRUE);
                                    String message = "force mount data: " + appInfo.uid + " " + packageName;
                                    appendLog("INFO", message);
                                    XposedRuntime.current().log(TAG + " " + message);
                                    return;
                                }
                            }
                        } catch (Throwable error) {
                            XposedRuntime.current().log(TAG + " PlatformCompat.isChangeEnabled error: " + error);
                        }
                    }
            );
        } catch (Throwable error) {
            XposedRuntime.current().log(TAG + " PlatformCompat hook unavailable: " + error);
        }
    }

    private static boolean readSystemProperty(String key, boolean defaultValue) {
        try {
            Class<?> properties = Class.forName("android.os.SystemProperties");
            Method getBoolean = properties.getDeclaredMethod("getBoolean", String.class, boolean.class);
            getBoolean.setAccessible(true);
            return (Boolean) getBoolean.invoke(null, key, defaultValue);
        } catch (Throwable error) {
            XposedRuntime.current().log(TAG + " unable to read system property " + key + ": " + error);
            return defaultValue;
        }
    }

    private static void reloadConfig() {
        try {
            String raw = prefs.getString(CONFIG_KEY, "");
            CONFIG.set(RuleConfig.parse(raw));
            XposedRuntime.current().log(TAG + " configuration reloaded");
        } catch (Throwable error) {
            XposedRuntime.current().log(TAG + " configuration reload failed: " + error);
        }
    }

    private static boolean shouldHide(RuleConfig config, String caller, String target) {
        if (caller == null || target == null) return false;
        if (PROTECTED_PACKAGES.contains(caller) || PROTECTED_PACKAGES.contains(target)) return false;
        if (("com.google.android.gms".equals(caller) || "com.google.android.gsf".equals(caller))
                && BuildProp.THANOS_APP_PKG_NAME.equals(target)) return false;
        if (caller.equals(target)) return false;

        AppRule rule = config.scope.get(caller);
        if (rule == null) return false;
        if (rule.useWhitelist && rule.excludeSystemApps && systemApps.contains(target)) return false;
        if (rule.extraAppList.contains(target)) return !rule.useWhitelist;

        for (String templateName : rule.applyTemplates) {
            AppTemplate template = config.templates.get(templateName);
            if (template != null && template.appList.contains(target)) return !rule.useWhitelist;
        }
        return rule.useWhitelist;
    }

    private static void onFiltered(String caller, String target) {
        int count = FILTER_COUNT.incrementAndGet();
        if (count % 100 == 0) {
            try {
                prefs.putInt(FILTER_COUNT_KEY, count);
            } catch (Throwable ignored) {
                // Filtering must not fail because status persistence failed.
            }
        }

        RuleConfig config = CONFIG.get();
        String previous = LAST_LOGGED_CALLER.getAndSet(caller);
        if (config.detailLog || !caller.equals(previous)) {
            appendLog(config.detailLog ? "DEBUG" : "INFO", "caller=" + caller + " target=" + target);
        }
    }

    private static void appendLog(String level, String message) {
        try {
            RuleConfig config = CONFIG.get();
            String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)
                    .format(new Date()) + " [" + level + "] " + message + "\n";
            StringBuilder previous = new StringBuilder();
            for (String key : LOG_KEYS) {
                String chunk = prefs.getString(key, "");
                if (chunk != null) previous.append(chunk);
            }

            String joined = previous.append(line).toString();
            int maxChars = normalizeMaxLogSize(config.maxLogSize) * 1024;
            if (joined.length() > maxChars) {
                joined = joined.substring(joined.length() - maxChars);
            }

            for (int index = 0; index < LOG_KEYS.length; index++) {
                int start = index * LOG_CHUNK_CHARS;
                String chunk = start < joined.length()
                        ? joined.substring(start, Math.min(start + LOG_CHUNK_CHARS, joined.length()))
                        : "";
                prefs.putString(LOG_KEYS[index], chunk);
            }
        } catch (Throwable ignored) {
            // Log storage is best effort and cannot change filtering behavior.
        }
    }

    private static int normalizeMaxLogSize(int value) {
        if (value < 384) return 256;
        if (value < 768) return 512;
        return 1024;
    }

    private static final class RuleConfig {
        boolean detailLog;
        int maxLogSize = DEFAULT_MAX_LOG_KB;
        boolean forceMountData = true;
        final Map<String, AppRule> scope = new HashMap<>();
        final Map<String, AppTemplate> templates = new HashMap<>();

        static RuleConfig parse(String raw) {
            RuleConfig result = new RuleConfig();
            if (raw == null || raw.trim().isEmpty()) return result;
            try {
                JSONObject root = new JSONObject(raw);
                result.detailLog = root.optBoolean("detailLog", false);
                result.maxLogSize = normalizeMaxLogSize(root.optInt("maxLogSize", DEFAULT_MAX_LOG_KB));
                result.forceMountData = root.optBoolean("forceMountData", true);
                JSONObject templateObject = root.optJSONObject("templates");
                if (templateObject != null) {
                    Iterator<String> names = templateObject.keys();
                    while (names.hasNext()) {
                        String name = names.next();
                        JSONObject value = templateObject.optJSONObject(name);
                        if (value == null) continue;
                        AppTemplate template = new AppTemplate();
                        template.isWhitelist = value.optBoolean("isWhitelist", false);
                        template.appList.addAll(readSet(value.optJSONArray("appList")));
                        result.templates.put(name, template);
                    }
                }

                JSONObject scopeObject = root.optJSONObject("scope");
                if (scopeObject != null) {
                    Iterator<String> names = scopeObject.keys();
                    while (names.hasNext()) {
                        String packageName = names.next();
                        JSONObject value = scopeObject.optJSONObject(packageName);
                        if (value == null) continue;
                        AppRule rule = new AppRule();
                        rule.useWhitelist = value.optBoolean("useWhitelist", false);
                        rule.excludeSystemApps = value.optBoolean("excludeSystemApps", true);
                        rule.applyTemplates.addAll(readSet(value.optJSONArray("applyTemplates")));
                        rule.extraAppList.addAll(readSet(value.optJSONArray("extraAppList")));
                        result.scope.put(packageName, rule);
                    }
                }
            } catch (Throwable error) {
                XposedRuntime.current().log(TAG + " invalid config JSON: " + error);
            }
            return result;
        }

        private static Set<String> readSet(JSONArray array) {
            Set<String> values = new LinkedHashSet<>();
            if (array == null) return values;
            for (int i = 0; i < array.length(); i++) {
                String value = array.optString(i);
                if (value != null && !value.isEmpty()) values.add(value);
            }
            return values;
        }
    }

    private static final class AppRule {
        boolean useWhitelist;
        boolean excludeSystemApps = true;
        final Set<String> applyTemplates = new HashSet<>();
        final Set<String> extraAppList = new HashSet<>();
    }

    private static final class AppTemplate {
        boolean isWhitelist;
        final Set<String> appList = new HashSet<>();
    }
}
