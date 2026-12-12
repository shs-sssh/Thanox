package com.shellsin.applistvisibility.hook

import android.database.ContentObserver
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.app.ActivityManager
import android.app.NotificationManager
import android.media.AudioManager
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.shellsin.applistvisibility.ConfigStore
import com.shellsin.applistvisibility.FeaturePolicyEngine
import com.shellsin.applistvisibility.PackageUser
import com.shellsin.applistvisibility.ThanoxFeatureConfig
import com.shellsin.applistvisibility.ThanoxFeatureConfigCodec
import com.shellsin.applistvisibility.VisibilityConfig
import com.shellsin.applistvisibility.VisibilityConfigCodec
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

internal class SystemServerHook(private val module: XposedModule) {
    private val config = AtomicReference(VisibilityConfig())
    private val featureConfig = AtomicReference(ThanoxFeatureConfig())
    private val filterCount = AtomicInteger(0)
    private val lastLoggedCaller = AtomicReference<String?>(null)
    @Volatile private var installed = false
    @Volatile private var configLoaded = false
    private val cleanupHandler = Handler(Looper.getMainLooper())
    @Volatile private var cleanupRunnable: Runnable? = null
    @Volatile private var featureConfigLoaded = false
    private var systemApps: Set<String> = emptySet()

    fun start(loader: ClassLoader) {
        try {
            install(loader)
        } catch (error: Throwable) {
            log(Log.WARN, "Initial install deferred: $error")
            registerDeferredInstall(loader)
        }
    }

    private fun install(loader: ClassLoader) {
        if (installed) return
        val context = getSystemContext() ?: error("system context is not ready")
        systemApps = loadSystemApps(context)
        installPackageVisibilityHook(loader, context)
        installBackgroundStartHooks(loader, context)
        installArchivedPackageHook(loader, context)
        installPlatformCompatHook(loader, context)
        registerConfigObserver(context)
        registerFeatureConfigObserver(context)
        registerBackgroundCleanupReceiver(context)
        installed = true
        reportHookStatus(context, true)
        log(Log.INFO, "System-server hooks installed")
    }

    private fun getSystemContext(): Context? = runCatching {
        val activityThread = Class.forName("android.app.ActivityThread")
        val thread = activityThread.getDeclaredMethod("currentActivityThread")
            .apply { isAccessible = true }.invoke(null) ?: return null
        activityThread.getDeclaredMethod("getSystemContext")
            .apply { isAccessible = true }.invoke(thread) as? Context
    }.getOrNull()

    private fun registerDeferredInstall(loader: ClassLoader) {
        runCatching {
            val systemServer = loader.loadClass("com.android.server.SystemServer")
            val methods = systemServer.declaredMethods.filter { it.name == "startOtherServices" }
            if (methods.isEmpty()) {
                log(Log.ERROR, "No SystemServer.startOtherServices method found")
                return
            }
            methods.forEach { method ->
                method.isAccessible = true
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val result = chain.proceed()
                        if (!installed) {
                            runCatching { install(loader) }
                                .onFailure { log(Log.ERROR, "Deferred install failed: $it") }
                        }
                        result
                    }
            }
            log(Log.INFO, "Deferred install hooks registered: ${methods.size}")
        }.onFailure {
            log(Log.ERROR, "Unable to register deferred install: $it")
        }
    }

    private fun installPackageVisibilityHook(loader: ClassLoader, context: Context) {
        val method = findPackageFilterMethod(loader)
            ?: error("AppsFilter.shouldFilterApplication was not found")
        val modern = method.parameterTypes.size == 5
        method.isAccessible = true

        module.hook(method)
            .setPriority(XposedInterface.PRIORITY_HIGHEST)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                try {
                    val args = chain.args
                    val uid = (if (modern) args[1] else args[0]) as? Int
                    if (uid == null || uid == SYSTEM_UID) {
                        chain.proceed()
                    } else {
                        val snapshot = if (modern) args[0] else null
                        val target = packageNameOf(args[if (modern) 3 else 2])
                        val callers = packagesForUid(snapshot, uid, context)
                        val cfg = currentConfig(context)
                        val caller = callers.firstOrNull { name ->
                            target != null && VisibilityConfigCodec.shouldHide(cfg, name, target, systemApps)
                        }
                        if (caller != null && target != null) {
                            onFiltered(context, caller, target, cfg.detailLog)
                            true
                        } else {
                            chain.proceed()
                        }
                    }
                } catch (error: Throwable) {
                    log(Log.ERROR, "Package visibility hook failed: $error")
                    chain.proceed()
                }
            }

        log(Log.INFO, "Hooked ${method.declaringClass.name}.${method.name} (${method.parameterTypes.size} args)")
    }

    private fun findPackageFilterMethod(loader: ClassLoader): Method? {
        val candidates = listOf(
            "com.android.server.pm.AppsFilterBase",
            "com.android.server.pm.AppsFilterImpl",
            "com.android.server.pm.AppsFilter"
        )
        for (name in candidates) {
            val type = runCatching { loader.loadClass(name) }.getOrNull() ?: continue
            for (clazz in generateSequence(type) { it.superclass }) {
                for (method in clazz.declaredMethods) {
                    if (method.name != "shouldFilterApplication" ||
                        method.returnType != Boolean::class.javaPrimitiveType
                    ) continue
                    val p = method.parameterTypes
                    if (p.size == 5 && p[1] == Int::class.javaPrimitiveType &&
                        p[4] == Int::class.javaPrimitiveType
                    ) return method
                    if (p.size == 3 && p[0] == Int::class.javaPrimitiveType) return method
                }
            }
        }
        return null
    }

    private fun packagesForUid(snapshot: Any?, uid: Int, context: Context): Array<String> {
        if (snapshot != null) invokePackagesForUid(snapshot, uid)?.let { return it }
        return runCatching {
            val pm = context.packageManager
            val method = pm.javaClass.getMethod("getPackagesForUid", Int::class.javaPrimitiveType)
            @Suppress("UNCHECKED_CAST")
            method.invoke(pm, uid) as? Array<String>
        }.getOrNull() ?: emptyArray()
    }

    private fun invokePackagesForUid(snapshot: Any, uid: Int): Array<String>? {
        for (type in generateSequence(snapshot.javaClass) { it.superclass }) {
            val method = type.declaredMethods.firstOrNull {
                it.name == "getPackagesForUid" &&
                    it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            } ?: continue
            return runCatching {
                method.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                method.invoke(snapshot, uid) as? Array<String>
            }.getOrNull()
        }
        return null
    }

    private fun packageNameOf(state: Any?): String? {
        if (state == null) return null
        for (type in generateSequence(state.javaClass) { it.superclass }) {
            val method = type.declaredMethods.firstOrNull {
                it.name == "getPackageName" && it.parameterTypes.isEmpty()
            }
            if (method != null) {
                val value = runCatching {
                    method.isAccessible = true
                    method.invoke(state) as? String
                }.getOrNull()
                if (!value.isNullOrBlank()) return value
            }
        }
        for (fieldName in listOf("mName", "name")) {
            for (type in generateSequence(state.javaClass) { it.superclass }) {
                val field: Field = runCatching { type.getDeclaredField(fieldName) }.getOrNull() ?: continue
                val value = runCatching {
                    field.isAccessible = true
                    field.get(state) as? String
                }.getOrNull()
                if (!value.isNullOrBlank()) return value
            }
        }
        return null
    }

    private fun installArchivedPackageHook(loader: ClassLoader, context: Context) {
        runCatching {
            val pms = loader.loadClass("com.android.server.pm.PackageManagerService")
            val method = generateSequence(pms) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .firstOrNull {
                    it.name == "getArchivedPackageInternal" &&
                        it.parameterTypes.isNotEmpty() && it.returnType != Void.TYPE
                } ?: return
            method.isAccessible = true
            module.hook(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    try {
                        val uid = Binder.getCallingUid()
                        val target = chain.args.firstOrNull() as? String
                        val callers = packagesForUid(null, uid, context)
                        val cfg = currentConfig(context)
                        val caller = callers.firstOrNull { name ->
                            uid != SYSTEM_UID && target != null &&
                                VisibilityConfigCodec.shouldHide(cfg, name, target, systemApps)
                        }
                        if (caller != null && target != null) {
                            onFiltered(context, caller, target, cfg.detailLog)
                            null
                        } else {
                            chain.proceed()
                        }
                    } catch (error: Throwable) {
                        log(Log.ERROR, "Archived package hook failed: $error")
                        chain.proceed()
                    }
                }
        }.onFailure {
            log(Log.WARN, "Archived-package hook unavailable: $it")
        }
    }

    private fun installPlatformCompatHook(loader: ClassLoader, context: Context) {
        runCatching {
            val compat = loader.loadClass("com.android.server.compat.PlatformCompat")
            val method = compat.declaredMethods.firstOrNull {
                it.name == "isChangeEnabled" && it.parameterTypes.size >= 2 &&
                    it.parameterTypes[0] == Long::class.javaPrimitiveType &&
                    ApplicationInfo::class.java.isAssignableFrom(it.parameterTypes[1])
            } ?: return
            method.isAccessible = true
            module.hook(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    try {
                        val cfg = currentConfig(context)
                        val changeId = (chain.getArg(0) as Number).toLong()
                        val appInfo = chain.getArg(1) as? ApplicationInfo
                        if (cfg.forceMountData && changeId == APP_DATA_ISOLATION_CHANGE_ID &&
                            appInfo != null
                        ) {
                            val callers = packagesForUid(null, appInfo.uid, context)
                            if (callers.any { it in cfg.scope.keys } &&
                                readSystemProperty(APP_DATA_ISOLATION_PROPERTY, true)
                            ) true else chain.proceed()
                        } else {
                            chain.proceed()
                        }
                    } catch (error: Throwable) {
                        log(Log.ERROR, "PlatformCompat hook failed: $error")
                        chain.proceed()
                    }
                }
        }.onFailure {
            log(Log.WARN, "PlatformCompat hook unavailable: $it")
        }
    }


    private fun installBackgroundStartHooks(loader: ClassLoader, context: Context) {
        val firewall = runCatching { loader.loadClass("com.android.server.firewall.IntentFirewall") }
            .getOrNull() ?: run {
            log(Log.WARN, "IntentFirewall class unavailable; background-start hooks skipped")
            return
        }
        val methods = firewall.declaredMethods.filter { method ->
            ((method.name == "checkBroadcast" && method.parameterTypes.size >= 5) ||
                (method.name == "checkStartActivity" && method.parameterTypes.size >= 2)) &&
                method.returnType == Boolean::class.javaPrimitiveType
        }
        if (methods.isEmpty()) {
            log(Log.WARN, "IntentFirewall start-check methods unavailable")
            return
        }
        methods.forEach { method ->
            runCatching {
                method.isAccessible = true
                module.hook(method)
                    .setPriority(XposedInterface.PRIORITY_HIGHEST)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        try {
                            val args = chain.args
                            val intent = args.firstOrNull { it is android.content.Intent } as? android.content.Intent
                            val callerUid = args.getOrNull(1) as? Int
                            val receiverUid = if (method.name == "checkBroadcast") args.getOrNull(4) as? Int else null
                            val cfg = currentFeatureConfig(context)
                            if (!cfg.backgroundStartEnabled || intent == null || callerUid == null ||
                                callerUid < 10_000 || isHomeCaller(context, callerUid)
                            ) {
                                chain.proceed()
                            } else {
                                val targetPackages = if (receiverUid != null) {
                                    context.packageManager.getPackagesForUid(receiverUid)?.toList().orEmpty()
                                } else {
                                    listOfNotNull(intent.component?.packageName ?: intent.getPackage())
                                }
                                val userId = receiverUid?.let { android.os.UserHandle.getUserId(it) }
                                    ?: android.os.UserHandle.getUserId(callerUid)
                                val blocked = targetPackages.any { target ->
                                    FeaturePolicyEngine.shouldBlockBackgroundStart(
                                        cfg,
                                        FeaturePolicyEngine.StartRequest(
                                            target = PackageUser(target, userId),
                                            callerUid = callerUid,
                                            callerPackage = context.packageManager.getPackagesForUid(callerUid)?.firstOrNull(),
                                            isExplicitUserLaunch = false,
                                            isSystemCaller = false
                                        )
                                    )
                                }
                                if (blocked) {
                                    log(Log.INFO, "Blocked background ${method.name}: callerUid=$callerUid targets=$targetPackages")
                                    false
                                } else {
                                    chain.proceed()
                                }
                            }
                        } catch (error: Throwable) {
                            log(Log.WARN, "Background-start decision failed open: $error")
                            chain.proceed()
                        }
                    }
            }.onFailure { log(Log.WARN, "Unable to hook ${method.name}: $it") }
        }
        log(Log.INFO, "Background-start hooks installed: ${methods.size}")
    }

    private fun isHomeCaller(context: Context, uid: Int): Boolean = runCatching {
        val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
            .addCategory(android.content.Intent.CATEGORY_HOME)
        val home = context.packageManager.resolveActivity(intent, 0)?.activityInfo?.packageName.orEmpty()
        home.isNotBlank() && context.packageManager.getPackageUid(home, 0) == uid
    }.getOrDefault(false)


    private fun registerBackgroundCleanupReceiver(context: Context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiveContext: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        cleanupRunnable?.let(cleanupHandler::removeCallbacks)
                        val cfg = currentFeatureConfig(context)
                        if (cfg.backgroundRunningEnabled) {
                            val work = Runnable { runBackgroundCleanup(context) }
                            cleanupRunnable = work
                            cleanupHandler.postDelayed(work, cfg.backgroundRunningDelayMs)
                            log(Log.INFO, "Screen-off cleanup scheduled in ${cfg.backgroundRunningDelayMs}ms")
                        }
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        cleanupRunnable?.let(cleanupHandler::removeCallbacks)
                        cleanupRunnable = null
                    }
                }
            }
        }
        runCatching {
            context.registerReceiver(receiver, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            })
        }.onFailure { log(Log.WARN, "Unable to register screen state receiver: $it") }
    }

    private fun runBackgroundCleanup(context: Context) {
        val cfg = currentFeatureConfig(context)
        if (!cfg.backgroundRunningEnabled) return
        runCatching {
            val activityManager = context.getSystemService(ActivityManager::class.java)
                ?: error("ActivityManager unavailable")
            val notifications = runCatching {
                val manager = context.getSystemService(NotificationManager::class.java)
                    ?: error("NotificationManager unavailable")
                manager.activeNotifications.mapTo(hashSetOf()) { it.packageName }
            }.getOrNull()
            if (cfg.skipNotifications && notifications == null) {
                log(Log.WARN, "Skip cleanup pass: notification state unavailable")
                return@runCatching
            }
            val recent = runCatching {
                @Suppress("DEPRECATION")
                activityManager.getRecentTasks(200, 0).mapNotNullTo(hashSetOf()) {
                    it.baseIntent?.component?.packageName ?: it.baseIntent?.getPackage()
                }
            }.getOrNull()
            if (cfg.skipRecentTasks && recent == null) {
                log(Log.WARN, "Skip cleanup pass: recent-task state unavailable")
                return@runCatching
            }
            val audioUids = activePlaybackUids(context)
            if (cfg.skipAudioFocus && audioUids == null) {
                log(Log.WARN, "Skip cleanup pass: active-audio state unavailable")
                return@runCatching
            }
            val processes = activityManager.runningAppProcesses ?: return@runCatching
            var cleaned = 0
            processes.filter { it.uid >= 10_000 }.forEach { process ->
                val userId = android.os.UserHandle.getUserId(process.uid)
                process.pkgList.orEmpty().forEach { pkg ->
                    val state = FeaturePolicyEngine.CleanupContext(
                        packageRef = PackageUser(pkg, userId),
                        isForeground = process.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE,
                        hasAudioFocus = process.uid in audioUids.orEmpty(),
                        hasNotification = pkg in notifications.orEmpty(),
                        hasRecentTask = pkg in recent.orEmpty(),
                        isSystemOrCritical = process.uid < 10_000,
                        hasForegroundService = process.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
                    )
                    if (FeaturePolicyEngine.shouldRunScreenOffCleanup(cfg, state)) {
                        activityManager.killBackgroundProcesses(pkg)
                        cleaned++
                    }
                }
            }
            log(Log.INFO, "Screen-off cleanup pass finished; packages requested=$cleaned")
        }.onFailure { log(Log.ERROR, "Screen-off cleanup failed safely: $it") }
    }

    private fun activePlaybackUids(context: Context): Set<Int>? = runCatching {
        val audio = context.getSystemService(AudioManager::class.java) ?: error("AudioManager unavailable")
        val configs = audio.javaClass.getMethod("getActivePlaybackConfigurations").invoke(audio) as? List<*>
            ?: error("Active playback list unavailable")
        configs.mapNotNullTo(hashSetOf()) { item ->
            item?.javaClass?.getMethod("getClientUid")?.invoke(item) as? Int
        }
    }.getOrNull()

    private fun registerFeatureConfigObserver(context: Context) {
        runCatching {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean, uri: Uri?) {
                    reloadFeatureConfig(context)
                }
            }
            context.contentResolver.registerContentObserver(ConfigStore.CONFIG_URI, false, observer)
            reloadFeatureConfig(context)
        }.onFailure { log(Log.WARN, "Unable to observe feature config: $it") }
    }

    private fun currentFeatureConfig(context: Context): ThanoxFeatureConfig {
        if (!featureConfigLoaded) reloadFeatureConfig(context)
        return featureConfig.get()
    }

    private fun reloadFeatureConfig(context: Context) {
        runCatching {
            val result = context.contentResolver.call(ConfigStore.CONFIG_URI, "getFeatureConfig", null, null)
            featureConfig.set(ThanoxFeatureConfigCodec.decode(result?.getString("json")))
            featureConfigLoaded = true
        }.onFailure { log(Log.WARN, "Feature config read failed; will retry: $it") }
    }

    private fun registerConfigObserver(context: Context) {
        runCatching {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean, uri: Uri?) {
                    reloadConfig(context)
                }
            }
            context.contentResolver.registerContentObserver(ConfigStore.CONFIG_URI, false, observer)
            reloadConfig(context)
        }.onFailure {
            log(Log.WARN, "Unable to register config observer: $it")
        }
    }

    private fun currentConfig(context: Context): VisibilityConfig {
        if (!configLoaded) reloadConfig(context)
        return config.get()
    }

    private fun reloadConfig(context: Context) {
        runCatching {
            val result = context.contentResolver.call(ConfigStore.CONFIG_URI, "getConfig", null, null)
            config.set(VisibilityConfigCodec.decode(result?.getString("json")))
            configLoaded = true
        }.onFailure {
            log(Log.WARN, "Configuration read failed; will retry: $it")
        }
    }

    private fun reportHookStatus(context: Context, active: Boolean) {
        runCatching {
            val extras = android.os.Bundle().apply { putBoolean("active", active) }
            context.contentResolver.call(ConfigStore.CONFIG_URI, "setHookStatus", null, extras)
        }.onFailure {
            log(Log.WARN, "Unable to report hook status: $it")
        }
    }

    private fun onFiltered(context: Context, caller: String, target: String, detailed: Boolean) {
        val count = filterCount.incrementAndGet()
        if (count % 100 == 0) {
            runCatching {
                val extras = android.os.Bundle().apply { putInt("count", count) }
                context.contentResolver.call(ConfigStore.CONFIG_URI, "setFilterCount", null, extras)
            }
        }
        val previous = lastLoggedCaller.getAndSet(caller)
        if (detailed || previous != caller) {
            val level = if (detailed) "DEBUG" else "INFO"
            val line = "${System.currentTimeMillis()} [$level] caller=$caller target=$target\n"
            runCatching {
                val extras = android.os.Bundle().apply { putString("line", line) }
                context.contentResolver.call(ConfigStore.CONFIG_URI, "appendLog", null, extras)
            }
        }
    }

    private fun loadSystemApps(context: Context): Set<String> =
        runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getInstalledApplications(0)
                .filter { it.flags and ApplicationInfo.FLAG_SYSTEM != 0 }
                .mapTo(hashSetOf()) { it.packageName }
        }.getOrDefault(emptySet())

    private fun readSystemProperty(key: String, fallback: Boolean): Boolean = runCatching {
        val properties = Class.forName("android.os.SystemProperties")
        val method = properties.getDeclaredMethod(
            "getBoolean", String::class.java, Boolean::class.javaPrimitiveType
        ).apply { isAccessible = true }
        method.invoke(null, key, fallback) as Boolean
    }.getOrDefault(fallback)

    private fun log(priority: Int, message: String) {
        module.log(priority, VisibilityModule.TAG, message)
    }

    companion object {
        private const val SYSTEM_UID = 1000
        private const val APP_DATA_ISOLATION_CHANGE_ID = 143937733L
        private const val APP_DATA_ISOLATION_PROPERTY = "persist.zygote.app_data_isolation"
    }
}
