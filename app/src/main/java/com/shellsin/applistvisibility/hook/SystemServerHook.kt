package com.shellsin.applistvisibility.hook

import github.tornaco.android.thanos.services.patch.common.am.AMSLifeCycleHelper
import github.tornaco.android.thanos.services.patch.common.LocalServicesHelper
import github.tornaco.android.thanos.services.patch.common.wm.XTaskHelper.toXTask
import github.tornaco.android.thanos.services.patch.common.content.pm.PackageManagerInternalHelper
import github.tornaco.android.thanos.services.patch.common.firewall.IFWHelper
import github.tornaco.android.thanos.services.patch.common.wm.ATMLifeCycleHelper
import github.tornaco.android.thanos.services.patch.common.wm.RecentTasksHelper
import android.database.ContentObserver
import android.content.Context
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.IntentFilter
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import com.shellsin.applistvisibility.ConfigStore
import com.shellsin.applistvisibility.FeaturePolicyEngine
import com.shellsin.applistvisibility.PackageUser
import com.shellsin.applistvisibility.WakeLockObservation
import com.shellsin.applistvisibility.WakeLockObservationCodec
import com.shellsin.applistvisibility.ThanoxFeatureConfig
import com.shellsin.applistvisibility.ThanoxFeatureConfigCodec
import com.shellsin.applistvisibility.VisibilityConfig
import com.shellsin.applistvisibility.VisibilityConfigCodec
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONObject

internal class SystemServerHook(private val module: XposedModule) {
    private val config = AtomicReference(VisibilityConfig())
    private val featureConfig = AtomicReference(ThanoxFeatureConfig())
    private val filterCount = AtomicInteger(0)
    private val manualCleanupRequestScheduled = AtomicLong(0L)
    private val visibilityUidPackages = ConcurrentHashMap<Int, Array<String>>()
    private val visibilityHiddenTargets = ConcurrentHashMap<String, String>()
    private val packageLookupMethods = ConcurrentHashMap<Class<*>, Method>()
    private val packageManagerServiceRef = AtomicReference<Any?>()
    private val packageManagerPackagesLookupMethods = ConcurrentHashMap<Class<*>, Method>()
    private val packageNameGetters = ConcurrentHashMap<Class<*>, Method>()
    private val packageNameFields = ConcurrentHashMap<Class<*>, Field>()
    private val visibilityHookActive = ThreadLocal<Boolean>()
    private val visibilityHookedMethods = ConcurrentHashMap.newKeySet<String>()
    private val configuredVisibilityHookInstallLock = Any()
    private val configuredVisibilityHookInstallers = ConcurrentHashMap.newKeySet<String>()
    private val filterCountPublicationPending = java.util.concurrent.atomic.AtomicBoolean(false)
    private val backgroundServiceResolverHookInstalled = java.util.concurrent.atomic.AtomicBoolean(false)
    private val backgroundServiceRegistrationHookInstalled = java.util.concurrent.atomic.AtomicBoolean(false)
    private val userManagerSnapshotRegistrationHookInstalled = java.util.concurrent.atomic.AtomicBoolean(false)
    private val standbyBlockedPackages = ConcurrentHashMap.newKeySet<String>()
    private val standbyPendingTasks = ConcurrentHashMap<String, Runnable>()
    private val allowedProcessStarts = ConcurrentHashMap<String, Long>()
    private val wakeLockStateLock = Any()
    private val wakeLockObservations = LinkedHashMap<String, WakeLockObservation>()
    @Volatile private var activeServicesInstance: Any? = null
    @Volatile private var activeServicesCaptureHookInstalled = false
    @Volatile private var wakeLockSnapshotPending = false
    private val lastLoggedCaller = AtomicReference<String?>(null)
    @Volatile private var systemServerClassLoader: ClassLoader? = null
    @Volatile private var installed = false
    @Volatile private var taskCallbackInstalled = false
    @Volatile private var taskConstructorHooksInstalled = false
    @Volatile private var taskLifecycleHookInstalled = false
    @Volatile private var configLoaded = false
    // Use owned loopers: system-server callbacks may run before the main looper
    // is available, and these observers do not require main-thread dispatch.
    private val cleanupThread = HandlerThread("ThanoxCleanupWorker").apply { start() }
    private val cleanupHandler = Handler(cleanupThread.looper)
    private val featureWorkerThread = HandlerThread("ThanoxFeatureWorker").apply { start() }
    private val featureWorkerHandler = Handler(featureWorkerThread.looper)
    @Volatile private var cleanupRunnable: Runnable? = null
    private val installedAppsSnapshotLock = Any()
    @Volatile private var installedAppsSnapshotRunnable: Runnable? = null
    @Volatile private var lastInstallFailureMessage: String? = null
    @Volatile private var featureConfigLoaded = false
    @Volatile private var platformCompatHookInstalled = false
    private val platformCompatHookInstallLock = Any()
    private var systemApps: Set<String> = emptySet()

    private val startupScheduled = java.util.concurrent.atomic.AtomicBoolean(false)
    private val installInProgress = java.util.concurrent.atomic.AtomicBoolean(false)
    private val deferredInstallHookRegistered = java.util.concurrent.atomic.AtomicBoolean(false)
    private val installRetryScheduled = java.util.concurrent.atomic.AtomicBoolean(false)
    private val hookStatusHeartbeatScheduled = java.util.concurrent.atomic.AtomicBoolean(false)
    private val completedInstallers = ConcurrentHashMap.newKeySet<String>()

    fun start(loader: ClassLoader) {
        systemServerClassLoader = loader
        if (!startupScheduled.compareAndSet(false, true)) return
        Thread({
            log(Log.INFO, "Waiting for Android system services before installing Thanox hooks")
            val ready = ThanoxFrameworkCompat.awaitSystemReady(loader) { elapsed ->
                log(Log.INFO, "Android system not ready after ${elapsed}ms; waiting for core services")
            }
            if (ready) {
                installWhenReady(loader)
            } else {
                log(Log.ERROR, "Core system services did not become ready; hook installation deferred")
                cleanupHandler.postDelayed({
                    startupScheduled.set(false)
                    start(loader)
                }, 15_000L)
            }
        }, "ThanoxSystemServerInit").apply {
            isDaemon = true
            start()
        }
    }

    private fun installWhenReady(loader: ClassLoader) {
        if (installed || !installInProgress.compareAndSet(false, true)) return
        try {
            install(loader)
        } catch (error: Throwable) {
            val statusMessage = "system_server Hook 初始化失败：" + error.javaClass.simpleName + ": " + (error.message ?: "unknown")
            if (lastInstallFailureMessage != statusMessage) {
                lastInstallFailureMessage = statusMessage
                getSystemContext()?.let { reportHookStatus(it, false, statusMessage) }
                log(Log.ERROR, statusMessage)
            }
            log(Log.WARN, "Initial install deferred until system context is ready: $error")
            registerDeferredInstall(loader)
            scheduleInstallRetry(loader)
        } finally {
            installInProgress.set(false)
        }
    }

    private fun install(loader: ClassLoader) {
        if (installed) return
        val context = getSystemContext() ?: error("system context is not ready")
        systemApps = loadSystemApps(context)
        filterCount.set(
            runCatching {
                context.contentResolver.call(
                    ConfigStore.CONFIG_URI, "getFilterCount", null, null
                )?.getInt("count", 0) ?: 0
            }.onFailure { log(Log.WARN, "Unable to read persisted filter count: $it") }
                .getOrDefault(0)
        )
        // Load snapshots before hooks are installed; hook callbacks use memory only.
        reloadConfig(context)
        reloadFeatureConfig(context)
        val installers = listOf<Pair<String, () -> Unit>>(
            "app-list visibility" to { installPackageVisibilityHook(loader, context) },
            // HMA-specific package and UsageStats query hooks are installed only
            // while at least one app has a visibility rule. Do not put broad
            // auxiliary-service hooks on every system_server startup.
            "background start" to { installBackgroundStartHooks(loader, context) },
            "smart standby service restart" to { installStandbyServiceRestartHook(loader, context) },
            "task removal" to { installTaskRemovalHook(loader, context) },
            "wake lock" to { installWakeLockHook(loader, context) },
            "AppOps" to { installAppOpsHook(loader, context) },
            "dynamic shortcuts" to { installShortcutHooks(loader, context) },
            "ActiveServices instance capture" to { installActiveServicesCapture(loader) },
            "smart standby" to { installSmartStandbyHook(loader, context) },
            "archived packages" to { installArchivedPackageHook(loader, context) },
            "HMA package lifecycle events" to { installHmaPackageEventsHook(loader, context) },
            "visibility config observer" to { registerConfigObserver(context) },
            "feature config observer" to { registerFeatureConfigObserver(context) },
            "installed apps snapshot" to { registerInstalledAppsSnapshotObserver(context) },
            "local identity snapshot" to { registerIdentitySnapshotObserver(context) },
            "screen-off cleanup receiver" to { registerBackgroundCleanupReceiver(context) }
        )
        val failedInstallers = mutableListOf<String>()
        installers.forEach { (name, installFeature) ->
            if (name in completedInstallers) return@forEach
            runCatching { installFeature() }
                .onSuccess { completedInstallers += name }
                .onFailure {
                    failedInstallers += name
                    log(Log.ERROR, "Unable to install $name hooks: $it")
                }
        }
        installed = failedInstallers.isEmpty()
        val healthy = installed
        if (healthy) lastInstallFailureMessage = null
        val statusMessage = if (healthy) {
            "system_server Hook 安装检查完成"
        } else {
            "以下 Hook 安装失败，稍后重试：${failedInstallers.joinToString("、")}"
        }
        reportHookStatus(context, healthy, statusMessage)
        log(if (healthy) Log.INFO else Log.ERROR, statusMessage)
        if (healthy) scheduleHookStatusHeartbeat(context)
        if (!healthy) scheduleInstallRetry(loader)
    }

    private fun scheduleHookStatusHeartbeat(context: Context) {
        if (!hookStatusHeartbeatScheduled.compareAndSet(false, true)) return
        val heartbeat = object : Runnable {
            override fun run() {
                if (!installed) {
                    hookStatusHeartbeatScheduled.set(false)
                    return
                }
                reportHookStatus(context, true, "system_server Hook 安装检查完成")
                featureWorkerHandler.postDelayed(this, 60_000L)
            }
        }
        featureWorkerHandler.postDelayed(heartbeat, 60_000L)
    }

    private fun scheduleInstallRetry(loader: ClassLoader) {
        if (installed || !installRetryScheduled.compareAndSet(false, true)) return
        cleanupHandler.postDelayed({
            installRetryScheduled.set(false)
            if (installed) return@postDelayed
            if (!ThanoxFrameworkCompat.isSystemReady(loader)) {
                scheduleInstallRetry(loader)
                return@postDelayed
            }
            installWhenReady(loader)
        }, 5_000L)
    }

    private fun getSystemContext(): Context? = runCatching {
        val activityThread = Class.forName("android.app.ActivityThread")
        val thread = activityThread.getDeclaredMethod("currentActivityThread")
            .apply { isAccessible = true }.invoke(null) ?: return null
        activityThread.getDeclaredMethod("getSystemContext")
            .apply { isAccessible = true }.invoke(thread) as? Context
    }.getOrNull()

    private fun registerDeferredInstall(loader: ClassLoader) {
        if (!deferredInstallHookRegistered.compareAndSet(false, true)) return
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
                        if (!installed) installWhenReady(loader)
                        result
                    }
            }
            log(Log.INFO, "Deferred install hooks registered: ${methods.size}")
        }.onFailure {
            deferredInstallHookRegistered.set(false)
            log(Log.ERROR, "Unable to register deferred install: $it")
        }
    }

    private fun scheduleInstalledAppsSnapshotRefresh(context: Context) {
        synchronized(installedAppsSnapshotLock) {
            installedAppsSnapshotRunnable?.let(featureWorkerHandler::removeCallbacks)
            lateinit var work: Runnable
            work = Runnable {
                synchronized(installedAppsSnapshotLock) {
                    if (installedAppsSnapshotRunnable !== work) return@Runnable
                    installedAppsSnapshotRunnable = null
                }
                publishInstalledAppsSnapshot(context)
            }
            installedAppsSnapshotRunnable = work
            // Package manager sends several package/user broadcasts during one
            // uninstall or update. Coalesce them so a bulk operation only triggers
            // one full multi-user snapshot rebuild after the package state settles.
            featureWorkerHandler.postDelayed(work, 2_000L)
        }
    }

    private fun installHmaPackageEventsHook(loader: ClassLoader, context: Context) {
        fun installBroadcastHelper(): Boolean {
            val helper = runCatching {
                loader.loadClass("com.android.server.pm.BroadcastHelper")
            }.getOrNull() ?: return false
            val methods = generateSequence(helper as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .filter { it.name == "sendPackageBroadcastAndNotify" }
                .distinctBy { it.toGenericString() }
                .toList()
            if (methods.isEmpty()) return false
            methods.forEach { method ->
                val stringArgs = method.parameterTypes.indices.filter {
                    method.parameterTypes[it] == String::class.java
                }
                val bundleIndex = method.parameterTypes.indexOfFirst {
                    android.os.Bundle::class.java.isAssignableFrom(it)
                }
                if (stringArgs.size < 2 || bundleIndex < 0) return@forEach
                method.isAccessible = true
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val args = chain.args
                        val action = args.getOrNull(stringArgs[0]) as? String
                        val packageName = args.getOrNull(stringArgs[1]) as? String
                        val extras = args.getOrNull(bundleIndex) as? android.os.Bundle
                        invalidateVisibilityPackagesForEvent(action, extras, context)
                        chain.proceed()
                    }
                log(Log.INFO, "Hooked HMA BroadcastHelper package event: ${method.toGenericString()}")
            }
            return methods.isNotEmpty()
        }

        fun installPackageMonitorFallback(): Boolean {
            val monitor = runCatching {
                loader.loadClass("com.android.internal.content.PackageMonitor")
            }.getOrNull() ?: return false
            val methods = generateSequence(monitor as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .filter { method ->
                    method.name == "onReceive" &&
                        method.parameterTypes.any { Intent::class.java.isAssignableFrom(it) }
                }
                .distinctBy { it.toGenericString() }
                .toList()
            if (methods.isEmpty()) return false
            methods.forEach { method ->
                val intentIndex = method.parameterTypes.indexOfFirst {
                    Intent::class.java.isAssignableFrom(it)
                }
                if (intentIndex < 0) return@forEach
                method.isAccessible = true
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val intent = chain.args.getOrNull(intentIndex) as? Intent
                        invalidateVisibilityPackagesForEvent(
                            intent?.action,
                            intent?.extras,
                            context
                        )
                        chain.proceed()
                    }
                log(Log.INFO, "Hooked HMA PackageMonitor fallback: ${method.toGenericString()}")
            }
            return methods.isNotEmpty()
        }

        val installed = if (android.os.Build.VERSION.SDK_INT >= 33) {
            installBroadcastHelper() || installPackageMonitorFallback()
        } else {
            val pms = runCatching {
                loader.loadClass("com.android.server.pm.PackageManagerService")
            }.getOrNull() ?: error("PackageManagerService unavailable")
            val methods = generateSequence(pms as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .filter { it.name == "sendPackageBroadcast" }
                .distinctBy { it.toGenericString() }
                .toList()
            methods.forEach { method ->
                val strings = method.parameterTypes.indices.filter {
                    method.parameterTypes[it] == String::class.java
                }
                val bundleIndex = method.parameterTypes.indexOfFirst {
                    android.os.Bundle::class.java.isAssignableFrom(it)
                }
                if (strings.size < 2 || bundleIndex < 0) return@forEach
                method.isAccessible = true
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val args = chain.args
                        invalidateVisibilityPackagesForEvent(
                            args.getOrNull(strings[0]) as? String,
                            args.getOrNull(bundleIndex) as? android.os.Bundle,
                            context
                        )
                        chain.proceed()
                    }
            }
            methods.isNotEmpty()
        }
        check(installed) { "HMA package lifecycle event hook unavailable" }
    }

    private fun invalidateVisibilityPackagesForEvent(
        action: String?,
        extras: android.os.Bundle?,
        context: Context
    ) {
        if (action != Intent.ACTION_PACKAGE_ADDED &&
            action != Intent.ACTION_PACKAGE_REMOVED
        ) return
        if (action == Intent.ACTION_PACKAGE_REMOVED &&
            extras?.getBoolean(Intent.EXTRA_REPLACING, false) == true
        ) return
        // The framework hook sees package events for secondary users and work
        // profiles as well; the app-process receiver alone is not sufficient.
        visibilityUidPackages.clear()
        visibilityHiddenTargets.clear()
        scheduleInstalledAppsSnapshotRefresh(context)
        log(Log.DEBUG, "Invalidated HMA UID visibility caches after $action")
    }

    private fun registerInstalledAppsSnapshotObserver(context: Context) {
        installUserManagerSnapshotRegistrationHook(context)
        publishInstalledAppsSnapshot(context)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiveContext: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_PACKAGE_REMOVED &&
                    intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                ) return
                if (intent.action == Intent.ACTION_PACKAGE_ADDED ||
                    intent.action == Intent.ACTION_PACKAGE_REMOVED
                ) {
                    // A shared UID may gain or lose a package. Invalidate the HMA-style
                    // UID -> package cache and positive UID/target hide decisions.
                    visibilityUidPackages.clear()
                    visibilityHiddenTargets.clear()
                }
                scheduleInstalledAppsSnapshotRefresh(context)
            }
        }
        runCatching {
            context.registerReceiver(
                receiver,
                IntentFilter().apply {
                    addAction(Intent.ACTION_PACKAGE_ADDED)
                    addAction(Intent.ACTION_PACKAGE_REMOVED)
                    addDataScheme("package")
                },
                null,
                featureWorkerHandler,
                Context.RECEIVER_EXPORTED
            )
            context.registerReceiver(
                receiver,
                IntentFilter().apply {
                    addAction("android.intent.action.USER_ADDED")
                    addAction("android.intent.action.USER_REMOVED")
                    addAction("android.intent.action.USER_UNLOCKED")
                    addAction("android.intent.action.MANAGED_PROFILE_ADDED")
                    addAction("android.intent.action.MANAGED_PROFILE_REMOVED")
                    addAction("android.intent.action.MANAGED_PROFILE_AVAILABLE")
                    addAction("android.intent.action.MANAGED_PROFILE_UNAVAILABLE")
                    addAction("android.intent.action.PROFILE_ADDED")
                    addAction("android.intent.action.PROFILE_REMOVED")
                },
                null,
                featureWorkerHandler,
                Context.RECEIVER_EXPORTED
            )
        }.onFailure { log(Log.WARN, "Unable to observe package/user changes for app snapshot: $it") }
    }

    private fun installUserManagerSnapshotRegistrationHook(context: Context) {
        runCatching {
            val loader = systemServerClassLoader ?: context.classLoader
            val localServices = loader.loadClass("com.android.server.LocalServices")
            val userManagerInternal = loader.loadClass("com.android.server.pm.UserManagerInternal")
            val getService = localServices.getDeclaredMethod("getService", Class::class.java)
                .apply { isAccessible = true }
            if (getService.invoke(null, userManagerInternal) != null) return
            if (!userManagerSnapshotRegistrationHookInstalled.compareAndSet(false, true)) return
            val addServiceMethods = localServices.declaredMethods.filter { method ->
                method.name == "addService" && method.parameterTypes.size == 2 &&
                    method.parameterTypes[0] == Class::class.java
            }
            if (addServiceMethods.isEmpty()) error("LocalServices.addService(Class, Object) not found")
            addServiceMethods.forEach { method ->
                method.isAccessible = true
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val args = chain.args
                        val result = chain.proceed()
                        if (args.getOrNull(0) == userManagerInternal) {
                            featureWorkerHandler.postDelayed({
                                publishInstalledAppsSnapshot(context)
                                publishIdentitySnapshot(context)
                            }, 1_500L)
                            log(Log.INFO, "UserManagerInternal registered; refreshing multi-user app and identity snapshots")
                        }
                        result
                    }
            }
            log(Log.INFO, "Waiting for UserManagerInternal registration before final multi-user snapshot")
        }.onFailure {
            userManagerSnapshotRegistrationHookInstalled.set(false)
            log(Log.WARN, "Unable to hook UserManagerInternal registration: $it")
        }
    }

    private fun publishInstalledAppsSnapshot(context: Context) {
        runCatching {
            val userIds = resolveAllUserIds(context)
            val packagesByUid = LinkedHashMap<Int, LinkedHashSet<String>>()

            val pm = context.packageManager
            val installedMethod = generateSequence(pm.javaClass as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .firstOrNull { method ->
                    method.name == "getInstalledApplicationsAsUser" &&
                        method.parameterTypes.size == 2 &&
                        method.parameterTypes[0] == Int::class.javaPrimitiveType &&
                        method.parameterTypes[1] == Int::class.javaPrimitiveType
                }?.apply { isAccessible = true }
                ?: error("PackageManager.getInstalledApplicationsAsUser unavailable")

            val snapshot = JSONArray()
            val failedUserIds = ArrayList<Int>()
            userIds.forEach { userId ->
                runCatching {
                    val installed = installedMethod.invoke(pm, PackageManager.GET_META_DATA, userId) as? List<*>
                        ?: error("No application list for user=$userId")
                    installed.filterIsInstance<ApplicationInfo>().forEach { info ->
                        val packageName = info.packageName ?: return@forEach
                        packagesByUid.getOrPut(info.uid) { linkedSetOf() }.add(packageName)
                        val label = runCatching { info.loadLabel(pm).toString() }
                            .getOrDefault(packageName)
                        val system = info.flags and (
                            ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
                        ) != 0
                        snapshot.put(
                            JSONObject()
                                .put("packageName", packageName)
                                .put("label", label)
                                .put("uid", info.uid)
                                .put("userId", userId)
                                .put("system", system)
                        )
                    }
                }.onFailure {
                    failedUserIds += userId
                    log(Log.WARN, "Unable to enumerate installed apps for user=$userId: $it")
                }
            }
            visibilityUidPackages.clear()
            packagesByUid.forEach { (uid, packages) ->
                visibilityUidPackages[uid] = packages.toTypedArray()
            }
            val extras = android.os.Bundle().apply {
                putString("json", snapshot.toString())
                putIntegerArrayList("userIds", ArrayList(userIds))
                putIntegerArrayList("failedUserIds", failedUserIds)
                putString("userLabelsJson", userLabelsJson(userIds, context).toString())
            }
            val result = context.contentResolver.call(
                ConfigStore.CONFIG_URI, "setInstalledAppsSnapshot", null, extras
            )
            check(result?.getBoolean("ok") == true) {
                result?.getString("error") ?: "Unable to publish installed-app snapshot"
            }
            log(
                Log.INFO,
                "Published installed-app snapshot: users=$userIds apps=${snapshot.length()} failedUsers=$failedUserIds"
            )
        }.onFailure { log(Log.WARN, "Unable to publish installed-app snapshot: $it") }
    }

    private fun registerIdentitySnapshotObserver(context: Context) {
        publishIdentitySnapshot(context)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiveContext: Context, intent: Intent) {
                featureWorkerHandler.postDelayed({
                    publishIdentitySnapshot(context)
                }, 2_000L)
            }
        }
        runCatching {
            context.registerReceiver(
                receiver,
                IntentFilter().apply {
                    addAction("android.intent.action.SIM_STATE_CHANGED")
                    addAction("android.telephony.action.DEFAULT_SUBSCRIPTION_CHANGED")
                    addAction("android.telephony.action.SUBSCRIPTION_CARRIER_IDENTITY_CHANGED")
                    addAction("android.telephony.action.MULTI_SIM_CONFIG_CHANGED")
                },
                null,
                featureWorkerHandler,
                Context.RECEIVER_EXPORTED
            )
        }.onFailure { log(Log.WARN, "Unable to observe SIM/subscription changes: $it") }
    }

    private fun userLabelsJson(userIds: List<Int>, context: Context): JSONObject {
        val labels = JSONObject()
        val loader = systemServerClassLoader ?: context.classLoader
        val userManager = runCatching {
            val localServices = loader.loadClass("com.android.server.LocalServices")
            val internalClass = loader.loadClass("com.android.server.pm.UserManagerInternal")
            val getService = localServices.getDeclaredMethod("getService", Class::class.java)
                .apply { isAccessible = true }
            getService.invoke(null, internalClass) ?: error("UserManagerInternal unavailable")
        }.getOrNull()
        val getUserInfo = userManager?.let { service ->
            generateSequence(service.javaClass as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .firstOrNull { method ->
                    method.name == "getUserInfo" && method.parameterTypes.size == 1 &&
                        method.parameterTypes[0] == Int::class.javaPrimitiveType
                }?.apply { isAccessible = true }
        }
        userIds.forEach { userId ->
            val info = runCatching { getUserInfo?.invoke(userManager, userId) }.getOrNull()
            val userType = info?.let { readStringField(it, "userType") }.orEmpty()
            val main = info?.let { invokeBooleanNoArg(it, "isMain") } == true
            val managed = info?.let { invokeBooleanNoArg(it, "isManagedProfile") } == true
            val privateProfile = info?.let { invokeBooleanNoArg(it, "isPrivateProfile") } == true
            val clone = info?.let { invokeBooleanNoArg(it, "isCloneProfile") } == true
            val label = when {
                userId == 0 || main -> "主空间"
                managed || userType.contains("profile.MANAGED", ignoreCase = true) -> "工作空间"
                privateProfile || userType.contains("profile.PRIVATE", ignoreCase = true) -> "私密空间"
                clone || userType.contains("profile.CLONE", ignoreCase = true) -> "分身空间"
                else -> "用户 $userId"
            }
            labels.put(userId.toString(), label)
        }
        return labels
    }

    private fun readStringField(instance: Any, name: String): String? {
        for (type in generateSequence(instance.javaClass as Class<*>?) { it.superclass }) {
            val field = runCatching { type.getDeclaredField(name) }.getOrNull() ?: continue
            val value = runCatching {
                field.isAccessible = true
                field.get(instance) as? String
            }.getOrNull()
            if (!value.isNullOrBlank()) return value
        }
        return null
    }

    private fun invokeBooleanNoArg(instance: Any, name: String): Boolean =
        runCatching {
            val method = generateSequence(instance.javaClass as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .firstOrNull { it.name == name && it.parameterTypes.isEmpty() }
                ?: return@runCatching false
            method.isAccessible = true
            method.invoke(instance) as? Boolean ?: false
        }.getOrDefault(false)

    private fun publishIdentitySnapshot(context: Context) {
        runCatching {
            val values = JSONObject()
            fun put(key: String, value: String?) {
                val normalized = value?.trim()
                if (!normalized.isNullOrEmpty() && normalized != "unknown") {
                    values.put(key, normalized)
                }
            }
            fun property(key: String): String? = runCatching {
                val type = Class.forName("android.os.SystemProperties")
                type.getMethod("get", String::class.java, String::class.java)
                    .invoke(null, key, "") as? String
            }.getOrNull()

            put("serial", property("ro.serialno"))
            put(
                "android_id",
                android.provider.Settings.Secure.getString(
                    context.contentResolver,
                    android.provider.Settings.Secure.ANDROID_ID
                )
            )
            runCatching {
                val userIds = resolveAllUserIds(context)
                val secure = Class.forName("android.provider.Settings\$Secure")
                val getter = secure.getDeclaredMethod(
                    "getStringForUser",
                    android.content.ContentResolver::class.java,
                    String::class.java,
                    Int::class.javaPrimitiveType
                ).apply { isAccessible = true }
                userIds.forEach { userId ->
                    put(
                        "android_id_user_$userId",
                        getter.invoke(
                            null,
                            context.contentResolver,
                            android.provider.Settings.Secure.ANDROID_ID,
                            userId
                        ) as? String
                    )
                }
            }.onFailure { log(Log.WARN, "Unable to read per-user Android IDs: $it") }

            val telephony = context.getSystemService(android.telephony.TelephonyManager::class.java)
            if (telephony != null) {
                fun read(manager: android.telephony.TelephonyManager, name: String, vararg args: Any): String? = runCatching {
                    val types = args.map { value ->
                        when (value) {
                            is Int -> Int::class.javaPrimitiveType!!
                            is Long -> Long::class.javaPrimitiveType!!
                            else -> value.javaClass
                        }
                    }.toTypedArray()
                    manager.javaClass.getMethod(name, *types).invoke(manager, *args) as? String
                }.getOrNull()

                put("device_id", read(telephony, "getDeviceId"))
                put("line1_number", read(telephony, "getLine1Number"))
                put("sim_serial", read(telephony, "getSimSerialNumber"))
                put("sim_country_iso", read(telephony, "getSimCountryIso"))
                put("network_country_iso", read(telephony, "getNetworkCountryIso"))

                val subscriptions = runCatching {
                    context.getSystemService(android.telephony.SubscriptionManager::class.java)
                        ?.activeSubscriptionInfoList.orEmpty()
                }.getOrDefault(emptyList())
                subscriptions.forEach { subscription ->
                    val subId = subscription.subscriptionId
                    val slot = subscription.simSlotIndex
                    val forSubscription = runCatching { telephony.createForSubscriptionId(subId) }
                        .getOrDefault(telephony)
                    fun putSubscription(name: String, method: String) {
                        put("subscription_${subId}_$name", read(forSubscription, method))
                    }
                    values.put("subscription_${subId}_slot", slot)
                    putSubscription("sim_operator", "getSimOperator")
                    putSubscription("sim_operator_name", "getSimOperatorName")
                    putSubscription("network_operator", "getNetworkOperator")
                    putSubscription("network_operator_name", "getNetworkOperatorName")
                    putSubscription("network_country_iso", "getNetworkCountryIso")
                    putSubscription("sim_country_iso", "getSimCountryIso")
                    put("imei_$slot", read(forSubscription, "getImei"))
                    put("meid_$slot", read(forSubscription, "getMeid"))
                    if (slot == 0 || !values.has("sim_operator")) {
                        put("sim_operator", read(forSubscription, "getSimOperator"))
                        put("sim_operator_name", read(forSubscription, "getSimOperatorName"))
                        put("network_operator", read(forSubscription, "getNetworkOperator"))
                        put("network_operator_name", read(forSubscription, "getNetworkOperatorName"))
                    }
                }
                if (subscriptions.isEmpty()) {
                    put("sim_operator", read(telephony, "getSimOperator"))
                    put("sim_operator_name", read(telephony, "getSimOperatorName"))
                    put("network_operator", read(telephony, "getNetworkOperator"))
                    put("network_operator_name", read(telephony, "getNetworkOperatorName"))
                    for (slot in 0..2) {
                        put("imei_$slot", read(telephony, "getImei", slot))
                        put("meid_$slot", read(telephony, "getMeid", slot))
                    }
                }
            }

            val extras = android.os.Bundle().apply { putString("json", values.toString()) }
            val result = context.contentResolver.call(
                ConfigStore.CONFIG_URI, "setIdentitySnapshot", null, extras
            )
            check(result?.getBoolean("ok") == true) {
                result?.getString("error") ?: "Unable to publish identity snapshot"
            }
            log(Log.INFO, "Published local identity snapshot fields=${values.length()}")
        }.onFailure { log(Log.WARN, "Unable to read/publish local identity snapshot: $it") }
    }

    private fun installPackageVisibilityHook(loader: ClassLoader, context: Context) {
        val method = findPackageFilterMethod(loader)
            ?: error("AppsFilter.shouldFilterApplication was not found")
        val parameterCount = method.parameterTypes.size
        val modern = parameterCount == 5
        val uidIndex = if (modern) 1 else 0
        val targetIndex = if (modern) 3 else 1
        val userIndex = if (modern) 4 else parameterCount - 1
        method.isAccessible = true

        module.hook(method)
            .setPriority(XposedInterface.PRIORITY_HIGHEST)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                if (visibilityHookActive.get() == true) {
                    chain.proceed()
                } else {
                    visibilityHookActive.set(true)
                    try {
                        // Keep the decision phase separate from proceed(): invoking
                        // proceed() from a catch block can consume the same native
                        // HookBridge invocation twice and crash system_server.
                        val shouldHide = try {
                            val args = chain.args
                            val uid = args.getOrNull(uidIndex) as? Int
                            if (uid == null || uid == SYSTEM_UID) {
                                false
                            } else {
                                val snapshot = if (modern) args.getOrNull(0) else null
                                // Android 17's third argument is callingSetting (PackageSetting
                                // or SharedUserSetting), not a user id.
                                val callingSetting = if (modern) args.getOrNull(2) else null
                                val cfg = currentConfig(context)
                                if (cfg.scope.isEmpty()) {
                                    false
                                } else {
                                    val callerUserId = userIdFromUid(uid)
                                    val callers = packagesForUid(snapshot, uid, callingSetting).also { resolved ->
                                        if (resolved.isNotEmpty()) visibilityUidPackages[uid] = resolved
                                    }
                                    if (!hasCallerVisibilityRule(callers, callerUserId, cfg)) {
                                        false
                                    } else {
                                        val target = packageNameOf(args.getOrNull(targetIndex))
                                        val targetUserId = (args.getOrNull(userIndex) as? Int)
                                            ?: callerUserId
                                        val caller = callers.firstOrNull { name ->
                                            target != null && VisibilityConfigCodec.shouldHide(
                                                cfg, name, target, systemApps, callerUserId, targetUserId
                                            )
                                        }
                                        if (caller != null && target != null) {
                                            onFiltered(context, caller, target, cfg.detailLog)
                                            true
                                        } else false
                                    }
                                }
                            }
                        } catch (error: Throwable) {
                            log(Log.ERROR, "Package visibility hook decision failed open: $error")
                            false
                        }
                        if (shouldHide) true else chain.proceed()
                    } finally {
                        visibilityHookActive.remove()
                    }
                }
            }

        log(Log.INFO, "Hooked ${method.declaringClass.name}.${method.name} (${method.parameterTypes.size} args)")
    }

    private fun findPackageFilterMethod(loader: ClassLoader): Method? {
        // Match HMA's API 34+ strategy: start from AppsFilterImpl and search its
        // inheritance chain. Prefer the current snapshot-based signature so an
        // older overload can never win simply because reflection returned it first.
        val candidates = listOf(
            "com.android.server.pm.AppsFilterImpl",
            "com.android.server.pm.AppsFilterBase",
            "com.android.server.pm.AppsFilter"
        )
        for (name in candidates) {
            val type = runCatching { loader.loadClass(name) }.getOrNull() ?: continue
            val methods = generateSequence(type as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .filter {
                    it.name == "shouldFilterApplication" &&
                        it.returnType == Boolean::class.javaPrimitiveType &&
                        !Modifier.isAbstract(it.modifiers) &&
                        !Modifier.isStatic(it.modifiers)
                }
                .distinctBy { it.toGenericString() }
                .toList()

            val modern = methods.firstOrNull { method ->
                val p = method.parameterTypes
                p.size == 5 &&
                    p[0].name == "com.android.server.pm.snapshot.PackageDataSnapshot" &&
                    p[1] == Int::class.javaPrimitiveType &&
                    p[2] == Any::class.java &&
                    p[3].name == "com.android.server.pm.pkg.PackageStateInternal" &&
                    p[4] == Int::class.javaPrimitiveType
            }
            if (modern != null) return modern

            val legacy = methods.firstOrNull { method ->
                val p = method.parameterTypes
                (p.size == 4 &&
                    p[0] == Int::class.javaPrimitiveType &&
                    p[3] == Int::class.javaPrimitiveType) ||
                    (p.size == 3 && p[0] == Int::class.javaPrimitiveType)
            }
            if (legacy != null) return legacy
        }
        return null
    }

    private fun packagesForUid(
        snapshot: Any?,
        uid: Int,
        callingSetting: Any? = null
    ): Array<String> {
        // Android 14+ exposes Computer.getPackagesForUid on the immutable snapshot.
        // Prefer that indexed lookup; inspecting PackageSetting's object graph on
        // every AppsFilter call adds repeated reflection to a very hot system path.
        if (snapshot != null) invokePackagesForUid(snapshot, uid)
            ?.takeIf { it.isNotEmpty() }?.let { return it }
        if (callingSetting != null) {
            val settingPackages = packageNamesFromSetting(callingSetting)
            if (settingPackages.isNotEmpty()) return settingPackages
        }
        // HMA resolves caller packages from the local IPackageManager service and
        // caches them by UID. This is a dedicated PMS lookup, not a PackageManager
        // public query, so it does not recurse through AppsFilter.
        return visibilityUidPackages[uid] ?: getPackagesForUidLocal(uid)
    }

    private fun packageNamesFromSetting(setting: Any): Array<String> {
        val names = linkedSetOf<String>()
        packageNameOf(setting)?.takeIf { it.isNotBlank() }?.let(names::add)

        fun collect(value: Any?) {
            when (value) {
                is String -> value.takeIf { it.contains('.') }?.let(names::add)
                is Iterable<*> -> value.forEach { collect(it) }
                is Array<*> -> value.forEach { collect(it) }
                is Map<*, *> -> value.forEach { (key, item) ->
                    collect(key)
                    collect(item)
                }
                null -> Unit
                else -> packageNameOf(value)?.takeIf { it.isNotBlank() }?.let(names::add)
            }
        }

        for (type in generateSequence(setting.javaClass as Class<*>?) { it.superclass }) {
            type.declaredMethods.filter {
                it.parameterTypes.isEmpty() && it.name in setOf("getPackages", "getPackageStates")
            }.forEach { method ->
                runCatching {
                    method.isAccessible = true
                    collect(method.invoke(setting))
                }
            }
            type.declaredFields.filter {
                it.name in setOf("packages", "mPackages", "packageStates", "mPackageStates")
            }.forEach { field ->
                runCatching {
                    field.isAccessible = true
                    collect(field.get(setting))
                }
            }
        }
        return names.toTypedArray()
    }

    private fun invokePackagesForUid(snapshot: Any, uid: Int): Array<String>? {
        val snapshotClass = snapshot.javaClass
        val method = packageLookupMethods[snapshotClass] ?: run {
            val candidate = generateSequence(snapshotClass as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .firstOrNull {
                    it.name == "getPackagesForUid" &&
                        it.parameterTypes.size == 1 &&
                        it.parameterTypes[0] == Int::class.javaPrimitiveType
                }
            val found = candidate?.takeIf {
                runCatching { it.isAccessible = true }.isSuccess
            }
            if (found != null) packageLookupMethods.putIfAbsent(snapshotClass, found)
            found
        } ?: return null
        return runCatching {
            val identity = Binder.clearCallingIdentity()
            try {
                @Suppress("UNCHECKED_CAST")
                method.invoke(snapshot, uid) as? Array<String>
            } finally {
                Binder.restoreCallingIdentity(identity)
            }
        }.getOrNull()
    }

    private fun packageNameOf(state: Any?): String? {
        if (state == null) return null
        val concreteClass = state.javaClass
        val getter = packageNameGetters[concreteClass] ?: run {
            val candidate = generateSequence(concreteClass as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .firstOrNull { it.name == "getPackageName" && it.parameterTypes.isEmpty() }
            val found = candidate?.takeIf {
                runCatching { it.isAccessible = true }.isSuccess
            }
            if (found != null) packageNameGetters.putIfAbsent(concreteClass, found)
            found
        }
        val fromGetter = getter?.let {
            runCatching { it.invoke(state) as? String }.getOrNull()
        }
        if (!fromGetter.isNullOrBlank()) return fromGetter

        val field = packageNameFields[concreteClass] ?: run {
            val found = generateSequence(concreteClass as Class<*>?) { it.superclass }
                .flatMap { type -> listOf("mName", "name").mapNotNull { fieldName ->
                    runCatching {
                        type.getDeclaredField(fieldName).apply { isAccessible = true }
                    }.getOrNull()
                }.asSequence() }
                .firstOrNull()
            if (found != null) packageNameFields.putIfAbsent(concreteClass, found)
            found
        }
        return field?.let { runCatching { it.get(state) as? String }.getOrNull() }
            ?.takeIf { it.isNotBlank() }
    }

    private fun installConfiguredVisibilityQueryHooks(loader: ClassLoader, context: Context) {
        if (config.get().scope.isEmpty()) return
        synchronized(configuredVisibilityHookInstallLock) {
            val installers = listOf(
                "HMA PackageManager query visibility" to {
                    installPackageManagerQueryHooks(loader, context)
                },
                "HMA UsageStats visibility" to {
                    installUsageStatsVisibilityHooks(loader, context)
                }
            )
            installers.forEach { (name, installFeature) ->
                if (name in configuredVisibilityHookInstallers) return@forEach
                runCatching { installFeature() }
                    .onSuccess {
                        configuredVisibilityHookInstallers += name
                        log(Log.INFO, "$name enabled because visibility rules are configured")
                    }
                    .onFailure {
                        // These are optional compatibility hooks. A signature change
                        // must not fail the core AppsFilter or other Thanox installers.
                        log(Log.WARN, "Unable to install $name: $it")
                    }
            }
        }
    }

    private fun installPackageManagerQueryHooks(loader: ClassLoader, context: Context) {
        val computerEngine = loader.loadClass("com.android.server.pm.ComputerEngine")
        val methods = generateSequence(computerEngine as Class<*>?) { it.superclass }
            .flatMap { it.declaredMethods.asSequence() }
            .distinctBy { it.toGenericString() }
            .toList()

        val packageInfo = methods.firstOrNull { method ->
            val p = method.parameterTypes
            method.name == "getPackageInfoInternal" && p.size == 5 &&
                p[0] == String::class.java &&
                p[1] == Long::class.javaPrimitiveType &&
                p[2] == Long::class.javaPrimitiveType &&
                p[3] == Int::class.javaPrimitiveType &&
                p[4] == Int::class.javaPrimitiveType
        } ?: error("ComputerEngine.getPackageInfoInternal(String,long,long,int,int) unavailable")
        hookSinglePackageQuery(packageInfo, "getPackageInfoInternal", context, 0, 3, 4)

        val applicationInfo = methods.firstOrNull { method ->
            val p = method.parameterTypes
            method.name == "getApplicationInfoInternal" && p.size == 4 &&
                p[0] == String::class.java &&
                p[1] == Long::class.javaPrimitiveType &&
                p[2] == Int::class.javaPrimitiveType &&
                p[3] == Int::class.javaPrimitiveType
        } ?: error("ComputerEngine.getApplicationInfoInternal(String,long,int,int) unavailable")
        hookSinglePackageQuery(applicationInfo, "getApplicationInfoInternal", context, 0, 2, 3)

        // Match HMA-OSS PmsHookTarget33's API 33+ vendor branch.
        val samsung = android.os.Build.MANUFACTURER.equals("samsung", ignoreCase = true)
        val vendorPackageMethod = if (samsung) {
            methods.firstOrNull { method ->
                method.name == "generatePackageInfo" && method.parameterTypes.size >= 2
            }?.let { method ->
                hookPackageSettingQuery(method, "ComputerEngine.generatePackageInfo", context, 1, true)
            }
        } else {
            methods.firstOrNull { method ->
                method.name == "addPackageHoldingPermissions" && method.parameterTypes.size >= 3
            }?.let { method ->
                hookPackageSettingQuery(method, "ComputerEngine.addPackageHoldingPermissions", context, 2, false)
            }
        }
        if (vendorPackageMethod == null) {
            log(Log.WARN, "HMA vendor package query hook unavailable for samsung=$samsung")
        }

        val installedApplicationMethods = methods.filter { method ->
            val p = method.parameterTypes
            method.name == "getInstalledApplications" &&
                p.size >= 2 &&
                p[0] == Long::class.javaPrimitiveType &&
                p[1] == Int::class.javaPrimitiveType &&
                (List::class.java.isAssignableFrom(method.returnType) ||
                    method.returnType.name.contains("ParceledListSlice"))
        }
        installedApplicationMethods.forEach { method ->
            val callingUidIndex = method.parameterTypes.indices.lastOrNull {
                it != 1 && method.parameterTypes[it] == Int::class.javaPrimitiveType
            }
            hookPackageListQuery(
                method,
                "getInstalledApplications",
                context,
                targetUserArgIndex = 1,
                callingUidArgIndex = callingUidIndex
            )
        }
        if (installedApplicationMethods.isEmpty()) {
            log(Log.WARN, "ComputerEngine.getInstalledApplications overloads unavailable")
        }

        val intentActivityMethods = methods.filter { method ->
            val p = method.parameterTypes
            method.name == "queryIntentActivitiesInternal" &&
                p.size >= 4 &&
                p[0] == Intent::class.java &&
                p[1] == String::class.java &&
                p[2] == Long::class.javaPrimitiveType &&
                List::class.java.isAssignableFrom(method.returnType)
        }
        intentActivityMethods.forEach { method ->
            val intIndices = method.parameterTypes.indices.filter {
                method.parameterTypes[it] == Int::class.javaPrimitiveType
            }
            val targetUserIndex = intIndices.lastOrNull()
            // Android 17 adds callingPid between filterCallingUid and userId.
            // The caller UID is the first int after the flags; the penultimate
            // int is callingPid on the expanded overload.
            val callingUidIndex = intIndices.firstOrNull()?.takeIf { intIndices.size >= 2 }
            if (targetUserIndex != null) {
                hookPackageListQuery(
                    method,
                    "queryIntentActivitiesInternal",
                    context,
                    targetUserArgIndex = targetUserIndex,
                    callingUidArgIndex = callingUidIndex
                )
            }
        }
        if (intentActivityMethods.isEmpty()) {
            log(Log.WARN, "ComputerEngine.queryIntentActivitiesInternal overloads unavailable")
        }

        var optionalHooks = 0
        methods.firstOrNull { method ->
            val p = method.parameterTypes
            method.name == "getInstalledPackages" && p.size == 2 &&
                p[0] == Long::class.javaPrimitiveType && p[1] == Int::class.javaPrimitiveType
        }?.let {
            hookPackageListQuery(it, "getInstalledPackages", context, 1, null)
            optionalHooks++
        }


        methods.firstOrNull { method ->
            val p = method.parameterTypes
            method.name == "getPackagesHoldingPermissions" && p.size == 3 &&
                p[0].isArray && p[0].componentType == String::class.java &&
                p[1] == Long::class.javaPrimitiveType && p[2] == Int::class.javaPrimitiveType
        }?.let {
            hookPackageListQuery(it, "getPackagesHoldingPermissions", context, 2, null)
            optionalHooks++
        }

        methods.firstOrNull { method ->
            val p = method.parameterTypes
            method.name == "getAppOpPermissionPackages" && p.size == 2 &&
                p[0] == String::class.java && p[1] == Int::class.javaPrimitiveType
        }?.let {
            hookPackageNameArrayQuery(it, "getAppOpPermissionPackages", context, 1)
            optionalHooks++
        }

        methods.firstOrNull { method ->
            val p = method.parameterTypes
            method.name == "getNamesForUids" && p.size == 1 &&
                p[0] == IntArray::class.java
        }?.let {
            hookNamesForUidsQuery(it, "getNamesForUids", context)
            optionalHooks++
        }

        methods.firstOrNull { method ->
            val p = method.parameterTypes
            method.name == "getNameForUid" && p.size == 1 &&
                p[0] == Int::class.javaPrimitiveType
        }?.let {
            hookNameForUidQuery(it, "getNameForUid", context)
            optionalHooks++
        }

        runCatching {
            val nativePms = loader.loadClass("com.android.server.pm.PackageManagerNative")
            val nativeMethod = nativePms.declaredMethods.firstOrNull { method ->
                method.name == "getNamesForUids" && method.parameterTypes.size == 1 &&
                    method.parameterTypes[0] == IntArray::class.java
            }
            if (nativeMethod != null) {
                hookNamesForUidsQuery(
                    nativeMethod, "PackageManagerNative.getNamesForUids", context, emptyStringWhenHidden = true
                )
                optionalHooks++
            }
        }.onFailure {
            log(Log.WARN, "PackageManagerNative.getNamesForUids unavailable: $it")
        }

        log(Log.INFO, "PackageManager query hooks installed: required=2 optional=$optionalHooks")
    }

    private fun hookSinglePackageQuery(
        method: Method,
        name: String,
        context: Context,
        packageArgIndex: Int,
        callingUidArgIndex: Int,
        targetUserArgIndex: Int
    ) {
        if (name in visibilityHookedMethods) return
        method.isAccessible = true
        module.hook(method)
            .setPriority(XposedInterface.PRIORITY_HIGHEST)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val decision = runCatching {
                    val args = chain.args
                    val target = args.getOrNull(packageArgIndex) as? String
                    val callingUid = args.getOrNull(callingUidArgIndex) as? Int
                    val targetUserId = args.getOrNull(targetUserArgIndex) as? Int
                    val caller = if (target != null && callingUid != null &&
                        hasVisibilityRuleForUid(callingUid, config.get(), context)
                    ) {
                        hiddenCallerForUid(callingUid, target, targetUserId ?: userIdFromUid(callingUid), context)
                    } else null
                    if (caller != null && target != null) {
                        onFiltered(context, caller, target, config.get().detailLog)
                        true
                    } else false
                }.onFailure { log(Log.WARN, "$name visibility check failed open: $it") }
                    .getOrDefault(false)
                if (decision) null else chain.proceed()
            }
        visibilityHookedMethods += name
        log(Log.INFO, "Hooked visibility query: $name")
    }

    private fun hookPackageSettingQuery(
        method: Method,
        name: String,
        context: Context,
        packageSettingArgIndex: Int,
        filterAfterOriginal: Boolean
    ) {
        val hookKey = "$name:${method.toGenericString()}"
        if (hookKey in visibilityHookedMethods) return
        method.isAccessible = true
        module.hook(method)
            .setPriority(XposedInterface.PRIORITY_HIGHEST)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val uid = Binder.getCallingUid()
                val target = packageNameOf(chain.args.getOrNull(packageSettingArgIndex))
                val caller = if (target != null && uid != SYSTEM_UID) {
                    hiddenCallerForUid(uid, target, userIdFromUid(uid), context)
                } else null
                if (filterAfterOriginal) {
                    val result = chain.proceed()
                    if (caller != null && target != null) {
                        onFiltered(context, caller, target, config.get().detailLog)
                        null
                    } else result
                } else if (caller != null && target != null) {
                    onFiltered(context, caller, target, config.get().detailLog)
                    null
                } else {
                    chain.proceed()
                }
            }
        visibilityHookedMethods += hookKey
        log(Log.INFO, "Hooked HMA package-setting query: $name")
    }

    private fun hookPackageListQuery(
        method: Method,
        name: String,
        context: Context,
        targetUserArgIndex: Int,
        callingUidArgIndex: Int?
    ) {
        // Multiple overloads may share a method name; keep one hook per signature.
        val hookKey = "${name}:${method.toGenericString()}"
        if (hookKey in visibilityHookedMethods) return
        method.isAccessible = true
        module.hook(method)
            .setPriority(XposedInterface.PRIORITY_HIGHEST)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val callingUid = callingUidArgIndex?.let { chain.args.getOrNull(it) as? Int }
                    ?: Binder.getCallingUid()
                if (!hasVisibilityRuleForUid(callingUid, config.get(), context)) {
                    return@intercept chain.proceed()
                }
                val args = chain.args
                val targetUserId = args.getOrNull(targetUserArgIndex) as? Int
                    ?: userIdFromUid(callingUid)
                val result = chain.proceed()
                runCatching { filterPackageListResult(result, callingUid, targetUserId, context) }
                    .onFailure { log(Log.WARN, "$name result filtering failed open: $it") }
                    .getOrDefault(result)
            }
        visibilityHookedMethods += hookKey
        log(Log.INFO, "Hooked ComputerEngine.$name uidArg=$callingUidArgIndex userArg=$targetUserArgIndex signature=${method.toGenericString()}")
    }

    private fun hookPackageNameArrayQuery(
        method: Method,
        name: String,
        context: Context,
        targetUserArgIndex: Int
    ) {
        if (name in visibilityHookedMethods) return
        method.isAccessible = true
        module.hook(method)
            .setPriority(XposedInterface.PRIORITY_HIGHEST)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val callingUid = Binder.getCallingUid()
                if (!hasVisibilityRuleForUid(callingUid, config.get(), context)) {
                    return@intercept chain.proceed()
                }
                val args = chain.args
                val targetUserId = args.getOrNull(targetUserArgIndex) as? Int
                    ?: userIdFromUid(callingUid)
                val result = chain.proceed()
                val names = result as? Array<*> ?: return@intercept result
                val callers = visibilityPackagesForUid(callingUid, context)
                if (callers.isEmpty()) return@intercept result
                val filtered = ArrayList<String>(names.size)
                names.forEach { item ->
                    val target = item as? String ?: return@forEach
                    val caller = callers.firstOrNull {
                        VisibilityConfigCodec.shouldHide(
                            config.get(), it, target, systemApps,
                            userIdFromUid(callingUid), targetUserId
                        )
                    }
                    if (caller != null) {
                        onFiltered(context, caller, target, config.get().detailLog)
                    } else {
                        filtered += target
                    }
                }
                if (filtered.size == names.size) result else {
                    val output = arrayOfNulls<String>(filtered.size)
                    filtered.forEachIndexed { index, value -> output[index] = value }
                    output
                }
            }
        visibilityHookedMethods += name
        log(Log.INFO, "Hooked ComputerEngine.$name")
    }

    private fun hookNamesForUidsQuery(
        method: Method, name: String, context: Context, emptyStringWhenHidden: Boolean = false
    ) {
        if (name in visibilityHookedMethods) return
        method.isAccessible = true
        module.hook(method)
            .setPriority(XposedInterface.PRIORITY_HIGHEST)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val callingUid = Binder.getCallingUid()
                if (!hasVisibilityRuleForUid(callingUid, config.get(), context)) {
                    return@intercept chain.proceed()
                }
                val args = chain.args
                val queriedUids = args.firstOrNull() as? IntArray
                val result = chain.proceed()
                val names = result as? Array<*> ?: return@intercept result
                if (queriedUids == null || names.isEmpty()) return@intercept result
                val output = arrayOfNulls<String>(names.size)
                for (index in names.indices) {
                    output[index] = names[index] as? String
                    if (output[index].isNullOrEmpty()) continue
                    val targetUid = queriedUids.getOrNull(index) ?: continue
                    val targetPackages = visibilityPackagesForUid(targetUid, context)
                    if (targetPackages.isEmpty()) continue
                    var hiddenCaller: String? = null
                    var hiddenTarget: String? = null
                    for (target in targetPackages) {
                        val caller = hiddenCallerForUid(
                            callingUid, target, userIdFromUid(targetUid), context
                        )
                        if (caller != null) {
                            hiddenCaller = caller
                            hiddenTarget = target
                            break
                        }
                    }
                    if (hiddenCaller != null && hiddenTarget != null) {
                        output[index] = ""
                        onFiltered(context, hiddenCaller, hiddenTarget, config.get().detailLog)
                    }
                }
                output
            }
        visibilityHookedMethods += name
        log(Log.INFO, "Hooked ComputerEngine.$name")
    }

    private fun hookNameForUidQuery(method: Method, name: String, context: Context) {
        if (name in visibilityHookedMethods) return
        method.isAccessible = true
        module.hook(method)
            .setPriority(XposedInterface.PRIORITY_HIGHEST)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val callingUid = Binder.getCallingUid()
                if (!hasVisibilityRuleForUid(callingUid, config.get(), context)) {
                    return@intercept chain.proceed()
                }
                val targetUid = chain.args.firstOrNull() as? Int
                val result = chain.proceed()
                if (targetUid == null || result !is String) return@intercept result
                val targetPackages = visibilityPackagesForUid(targetUid, context)
                val candidates = targetPackages.ifEmpty { arrayOf(result.removePrefix("shared:")) }
                var hiddenCaller: String? = null
                var hiddenTarget: String? = null
                for (target in candidates) {
                    val caller = hiddenCallerForUid(
                        callingUid, target, userIdFromUid(targetUid), context
                    )
                    if (caller != null) {
                        hiddenCaller = caller
                        hiddenTarget = target
                        break
                    }
                }
                if (hiddenCaller != null && hiddenTarget != null) {
                    onFiltered(context, hiddenCaller, hiddenTarget, config.get().detailLog)
                    null
                } else result
            }
        visibilityHookedMethods += name
        log(Log.INFO, "Hooked ComputerEngine.$name")
    }

    private fun filterPackageListResult(
        result: Any?,
        callingUid: Int,
        targetUserId: Int,
        context: Context
    ): Any? {
        if (result == null) return null
        val list = if (result is List<*>) {
            result
        } else {
            val methods = generateSequence(result.javaClass as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .toList()
            val getter = methods.firstOrNull {
                it.name == "getList" && it.parameterTypes.isEmpty() &&
                    List::class.java.isAssignableFrom(it.returnType)
            }
            val extractor = methods.firstOrNull {
                it.name == "extractFrom" && Modifier.isStatic(it.modifiers) &&
                    it.parameterTypes.size == 1 &&
                    it.parameterTypes[0].isAssignableFrom(result.javaClass) &&
                    List::class.java.isAssignableFrom(it.returnType)
            }
            runCatching {
                when {
                    getter != null -> {
                        getter.isAccessible = true
                        getter.invoke(result) as? List<*>
                    }
                    extractor != null -> {
                        extractor.isAccessible = true
                        extractor.invoke(null, result) as? List<*>
                    }
                    else -> null
                }
            }.getOrNull() ?: return result
        }
        if (list.isEmpty()) return result
        val filtered = ArrayList<Any?>(list.size)
        list.forEach { item ->
            val target = packageNameFromInfo(item)
            if (target == null) {
                filtered += item
            } else {
                val actualUserId = userIdFromInfo(item) ?: targetUserId
                val caller = hiddenCallerForUid(callingUid, target, actualUserId, context)
                if (caller == null) {
                    filtered += item
                } else {
                    onFiltered(context, caller, target, config.get().detailLog)
                }
            }
        }
        if (filtered.size == list.size) return result
        if (result is List<*>) return filtered
        return runCatching {
            val methods = generateSequence(result.javaClass as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .toList()
            val factory = methods.firstOrNull { method ->
                method.name == "create" && Modifier.isStatic(method.modifiers) &&
                    method.parameterTypes.size == 1 &&
                    java.util.List::class.java.isAssignableFrom(method.parameterTypes[0])
            }
            if (factory != null) {
                factory.isAccessible = true
                factory.invoke(null, filtered)
            } else {
                val constructor = result.javaClass.declaredConstructors.firstOrNull { ctor ->
                    ctor.parameterTypes.size == 1 &&
                        java.util.List::class.java.isAssignableFrom(ctor.parameterTypes[0])
                } ?: return@runCatching result
                constructor.isAccessible = true
                constructor.newInstance(filtered)
            }
        }.getOrDefault(result)
    }

    private fun packageNameFromInfo(info: Any?, depth: Int = 0): String? {
        if (info == null || depth > 4) return null
        when (info) {
            is String -> return info.takeIf { it.contains('.') }
            is ApplicationInfo -> return info.packageName
            is android.content.pm.PackageInfo -> return info.packageName
            is android.content.pm.ComponentInfo -> return info.packageName
            is android.content.ComponentName -> return info.packageName
            is android.content.pm.ResolveInfo -> {
                return info.activityInfo?.packageName
                    ?: info.serviceInfo?.packageName
                    ?: info.providerInfo?.packageName
            }
        }
        val type = info.javaClass
        if (type.name == "android.content.ComponentName") {
            val method = runCatching { type.getMethod("getPackageName") }.getOrNull()
            return runCatching { method?.invoke(info) as? String }.getOrNull()
        }

        val getter = generateSequence(type as Class<*>?) { it.superclass }
            .flatMap { it.declaredMethods.asSequence() }
            .firstOrNull { it.name == "getPackageName" && it.parameterTypes.isEmpty() }
        if (getter != null) {
            val value = runCatching {
                getter.isAccessible = true
                getter.invoke(info) as? String
            }.getOrNull()
            if (!value.isNullOrBlank()) return value
        }

        for (fieldName in listOf("packageName", "mPackageName", "resolvePackageName")) {
            val field = generateSequence(type as Class<*>?) { it.superclass }
                .mapNotNull { candidate -> runCatching { candidate.getDeclaredField(fieldName) }.getOrNull() }
                .firstOrNull() ?: continue
            val value = runCatching {
                field.isAccessible = true
                field.get(info) as? String
            }.getOrNull()
            if (!value.isNullOrBlank()) return value
        }

        for (fieldName in listOf(
            "serviceInfo", "activityInfo", "providerInfo", "applicationInfo",
            "resolveInfo", "componentName", "mServiceInfo", "mApplicationInfo", "mResolveInfo"
        )) {
            val field = generateSequence(type as Class<*>?) { it.superclass }
                .mapNotNull { candidate -> runCatching { candidate.getDeclaredField(fieldName) }.getOrNull() }
                .firstOrNull()
            val nested = if (field != null) {
                runCatching {
                    field.isAccessible = true
                    field.get(info)
                }.getOrNull()
            } else {
                val getterName = "get" + fieldName.removePrefix("m").replaceFirstChar { it.uppercase() }
                val getter = generateSequence(type as Class<*>?) { it.superclass }
                    .flatMap { it.declaredMethods.asSequence() }
                    .firstOrNull { it.name == getterName && it.parameterTypes.isEmpty() }
                runCatching {
                    getter?.isAccessible = true
                    getter?.invoke(info)
                }.getOrNull()
            } ?: continue
            packageNameFromInfo(nested, depth + 1)?.let { return it }
        }
        return null
    }

    private fun userIdFromInfo(info: Any?, depth: Int = 0): Int? {
        if (info == null || depth > 4) return null
        val knownUid = when (info) {
            is ApplicationInfo -> info.uid
            is android.content.pm.PackageInfo -> info.applicationInfo?.uid
            is android.content.pm.ComponentInfo -> info.applicationInfo?.uid
            is android.content.pm.ResolveInfo -> info.activityInfo?.applicationInfo?.uid
                ?: info.serviceInfo?.applicationInfo?.uid
                ?: info.providerInfo?.applicationInfo?.uid
            else -> null
        }
        if (knownUid != null && knownUid >= 0) return userIdFromUid(knownUid)
        for (fieldName in listOf(
            "applicationInfo", "serviceInfo", "activityInfo", "providerInfo",
            "resolveInfo", "mApplicationInfo", "mServiceInfo"
        )) {
            val field = generateSequence(info.javaClass as Class<*>?) { it.superclass }
                .mapNotNull { candidate -> runCatching { candidate.getDeclaredField(fieldName) }.getOrNull() }
                .firstOrNull()
            val nested = if (field != null) {
                runCatching {
                    field.isAccessible = true
                    field.get(info)
                }.getOrNull()
            } else {
                val getterName = "get" + fieldName.removePrefix("m").replaceFirstChar { it.uppercase() }
                val getter = generateSequence(info.javaClass as Class<*>?) { it.superclass }
                    .flatMap { it.declaredMethods.asSequence() }
                    .firstOrNull { it.name == getterName && it.parameterTypes.isEmpty() }
                runCatching {
                    getter?.isAccessible = true
                    getter?.invoke(info)
                }.getOrNull()
            } ?: continue
            userIdFromInfo(nested, depth + 1)?.let { return it }
        }
        val uidField = generateSequence(info.javaClass as Class<*>?) { it.superclass }
            .mapNotNull { candidate -> runCatching { candidate.getDeclaredField("uid") }.getOrNull() }
            .firstOrNull()
        val uid = runCatching {
            uidField?.isAccessible = true
            uidField?.get(info) as? Int
        }.getOrNull()
        return uid?.takeIf { it >= 0 }?.let(::userIdFromUid)
    }

    private fun hasCallerVisibilityRule(
        callers: Array<String>,
        callerUserId: Int,
        cfg: VisibilityConfig
    ): Boolean = callers.any { caller ->
        "$callerUserId:$caller" in cfg.scope || caller in cfg.scope
    }

    private fun hasVisibilityRuleForUid(
        callingUid: Int,
        cfg: VisibilityConfig,
        context: Context
    ): Boolean {
        if (callingUid == SYSTEM_UID || callingUid < 0 || cfg.scope.isEmpty()) return false
        val callers = visibilityPackagesForUid(callingUid, context)
        return callers.isNotEmpty() &&
            hasCallerVisibilityRule(callers, userIdFromUid(callingUid), cfg)
    }

    private fun hiddenCallerForUid(
        callingUid: Int,
        target: String,
        targetUserId: Int,
        context: Context
    ): String? {
        if (callingUid == SYSTEM_UID || target.isBlank()) return null
        val cacheKey = "$callingUid:$targetUserId:$target"
        visibilityHiddenTargets[cacheKey]?.let { return it }
        val callers = visibilityPackagesForUid(callingUid, context)
        if (callers.isEmpty()) return null
        val cfg = config.get()
        val callerUserId = userIdFromUid(callingUid)
        val hiddenCaller = callers.firstOrNull { caller ->
            VisibilityConfigCodec.shouldHide(
                cfg, caller, target, systemApps, callerUserId, targetUserId
            )
        }
        if (hiddenCaller != null) {
            if (visibilityHiddenTargets.size >= 4096) visibilityHiddenTargets.clear()
            visibilityHiddenTargets.putIfAbsent(cacheKey, hiddenCaller)
        }
        return hiddenCaller
    }

    private fun visibilityPackagesForUid(uid: Int, context: Context): Array<String> {
        if (uid == SYSTEM_UID || uid < 0) return emptyArray()
        visibilityUidPackages[uid]?.let { return it }
        val loaded = getPackagesForUidLocal(uid)
        if (loaded.isEmpty()) return loaded
        return visibilityUidPackages.putIfAbsent(uid, loaded) ?: loaded
    }

    private fun getPackagesForUidLocal(callingUid: Int): Array<String> {
        if (callingUid == SYSTEM_UID || callingUid < 0) return emptyArray()
        val loader = systemServerClassLoader ?: return emptyArray()
        val service = packageManagerServiceRef.get() ?: run {
            val resolved = runCatching {
                val serviceManager = Class.forName("android.os.ServiceManager", false, loader)
                val binder = serviceManager.getDeclaredMethod("getService", String::class.java)
                    .invoke(null, "package") as? android.os.IBinder ?: return@runCatching null
                val stub = loader.loadClass("android.content.pm.IPackageManager\$Stub")
                val asInterface = stub.getDeclaredMethod("asInterface", android.os.IBinder::class.java)
                    .apply { isAccessible = true }
                asInterface.invoke(null, binder)
            }.getOrNull() ?: return emptyArray()
            packageManagerServiceRef.compareAndSet(null, resolved)
            packageManagerServiceRef.get()
        } ?: return emptyArray()

        val method = packageManagerPackagesLookupMethods[service.javaClass] ?: run {
            val found = generateSequence(service.javaClass as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .firstOrNull {
                    it.name == "getPackagesForUid" &&
                        it.parameterTypes.size == 1 &&
                        it.parameterTypes[0] == Int::class.javaPrimitiveType
                }?.takeIf { runCatching { it.isAccessible = true }.isSuccess }
            if (found != null) packageManagerPackagesLookupMethods.putIfAbsent(service.javaClass, found)
            found
        } ?: return emptyArray()

        return runCatching {
            val identity = Binder.clearCallingIdentity()
            try {
                @Suppress("UNCHECKED_CAST")
                method.invoke(service, callingUid) as? Array<String> ?: emptyArray()
            } finally {
                Binder.restoreCallingIdentity(identity)
            }
        }.getOrDefault(emptyArray())
    }

    private fun installUsageStatsVisibilityHooks(loader: ClassLoader, context: Context) {
        val serviceClass = loader.loadClass("com.android.server.usage.UsageStatsService\$BinderService")
        val methods = generateSequence(serviceClass as Class<*>?) { it.superclass }
            .flatMap { it.declaredMethods.asSequence() }
            .distinctBy { it.toGenericString() }
            .toList()

        val queryStats = methods.firstOrNull {
            it.name == "queryUsageStats" && it.returnType.name.contains("ParceledListSlice")
        } ?: error("UsageStatsService.queryUsageStats unavailable")
        hookPackageListQuery(
            queryStats, "UsageStats.queryUsageStats", context, 4, null
        )

        val eventHelper = methods.firstOrNull {
            it.name == "queryEventsHelper" && it.returnType.name == "android.app.usage.UsageEvents"
        }
        if (eventHelper != null) {
            hookUsageEventsQuery(eventHelper, "UsageStats.queryEventsHelper", context)
        } else {
            listOf(
                "queryEvents",
                "queryEventsForUser",
                "queryEventsWithFilter",
                "queryEventsForPackageForUser"
            ).forEach { methodName ->
                methods.firstOrNull {
                    it.name == methodName && it.returnType.name == "android.app.usage.UsageEvents"
                }?.let { hookUsageEventsQuery(it, "UsageStats.$methodName", context) }
            }
        }

        methods.firstOrNull {
            it.name == "getAppStandbyBuckets" && it.returnType.name.contains("ParceledListSlice")
        }?.let {
            hookPackageListQuery(
                it, "UsageStats.getAppStandbyBuckets", context, 1, null
            )
        }

        methods.firstOrNull { it.name == "getAppStandbyBucket" }?.let { method ->
            hookSingleUsagePackageQuery(method, "UsageStats.getAppStandbyBucket", context, false)
        }
        methods.firstOrNull { it.name == "isAppInactive" }?.let { method ->
            hookSingleUsagePackageQuery(method, "UsageStats.isAppInactive", context, true)
        }

        log(Log.INFO, "UsageStats visibility hooks installed")
    }

    private fun usageQueryUserId(args: List<Any?>, fallback: Int): Int {
        val query = args.firstOrNull { it != null && it.javaClass.name.endsWith("UsageEventsQuery") }
            ?: return args.filterIsInstance<Int>().lastOrNull() ?: fallback
        val method = generateSequence(query.javaClass as Class<*>?) { it.superclass }
            .flatMap { it.declaredMethods.asSequence() }
            .firstOrNull { it.name == "getUserId" && it.parameterTypes.isEmpty() }
        val userId = runCatching {
            method?.isAccessible = true
            method?.invoke(query) as? Int
        }.getOrNull()
        return userId?.takeIf { it >= 0 } ?: fallback
    }

    private fun hookUsageEventsQuery(method: Method, name: String, context: Context) {
        if (name in visibilityHookedMethods) return
        method.isAccessible = true
        module.hook(method)
            .setPriority(XposedInterface.PRIORITY_HIGHEST)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val callingUid = Binder.getCallingUid()
                if (!hasVisibilityRuleForUid(callingUid, config.get(), context)) {
                    return@intercept chain.proceed()
                }
                val targetUserId = usageQueryUserId(chain.args, userIdFromUid(callingUid))
                val result = chain.proceed()
                runCatching {
                    filterUsageEventsResult(result, callingUid, targetUserId, context)
                }.onFailure {
                    log(Log.WARN, "$name event filtering failed open: $it")
                }.getOrDefault(result)
            }
        visibilityHookedMethods += name
        log(Log.INFO, "Hooked visibility query: $name")
    }

    private fun hookSingleUsagePackageQuery(
        method: Method,
        name: String,
        context: Context,
        inactiveQuery: Boolean
    ) {
        if (name in visibilityHookedMethods) return
        method.isAccessible = true
        module.hook(method)
            .setPriority(XposedInterface.PRIORITY_HIGHEST)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val callingUid = Binder.getCallingUid()
                if (!hasVisibilityRuleForUid(callingUid, config.get(), context)) {
                    return@intercept chain.proceed()
                }
                val args = chain.args
                val target = args.firstOrNull { it is String } as? String
                val targetUserId = args.filterIsInstance<Int>().lastOrNull()
                    ?: userIdFromUid(callingUid)
                val caller = if (target != null) {
                    hiddenCallerForUid(callingUid, target, targetUserId, context)
                } else null
                if (caller != null && target != null) {
                    onFiltered(context, caller, target, config.get().detailLog)
                    if (inactiveQuery) false
                    else throw IllegalArgumentException(
                        "Cannot get standby bucket for non existent package ($target)"
                    )
                } else {
                    chain.proceed()
                }
            }
        visibilityHookedMethods += name
        log(Log.INFO, "Hooked visibility query: $name")
    }

    private fun filterUsageEventsResult(
        result: Any?,
        callingUid: Int,
        targetUserId: Int,
        context: Context
    ): Any? {
        if (result == null || callingUid == SYSTEM_UID) return result
        val eventsField = findField(result.javaClass, "mEventsToWrite") ?: return result
        @Suppress("UNCHECKED_CAST")
        val events = runCatching {
            eventsField.isAccessible = true
            eventsField.get(result) as? List<Any?>
        }.getOrNull() ?: return result
        if (events.isEmpty()) return result

        val filtered = ArrayList<Any?>(events.size)
        var removed = 0
        events.forEach { event ->
            if (event == null) {
                filtered += event
            } else {
                val targets = listOfNotNull(
                    usageEventString(event, "getPackageName", "mPackage"),
                    usageEventString(event, "getTaskRootPackage", "mTaskRootPackage")
                ).distinct()
                var matchedCaller: String? = null
                var matchedTarget: String? = null
                for (target in targets) {
                    val caller = hiddenCallerForUid(callingUid, target, targetUserId, context)
                    if (caller != null) {
                        matchedCaller = caller
                        matchedTarget = target
                        break
                    }
                }
                if (matchedCaller == null || matchedTarget == null) {
                    filtered += event
                } else {
                    removed++
                    onFiltered(context, matchedCaller, matchedTarget, config.get().detailLog)
                }
            }
        }
        if (removed == 0) return result

        runCatching {
            eventsField.set(result, filtered)
            findField(result.javaClass, "mEventCount")?.let { countField ->
                countField.isAccessible = true
                countField.setInt(result, filtered.size)
            }

            val poolField = findField(result.javaClass, "mStringPool")
            val oldPool = poolField?.let {
                it.isAccessible = true
                it.get(result) as? Array<*>
            }
            if (poolField != null && oldPool != null) {
                val referenced = HashSet<String>()
                filtered.forEach { event ->
                    if (event != null) {
                        usageEventString(event, "getPackageName", "mPackage")?.let(referenced::add)
                        usageEventString(event, "getClassName", "mClass")?.let(referenced::add)
                        usageEventString(event, "getTaskRootPackage", "mTaskRootPackage")?.let(referenced::add)
                        usageEventString(event, "getTaskRootClass", "mTaskRootClass")?.let(referenced::add)
                    }
                }
                val retained = oldPool.mapNotNull { it as? String }.filter { it in referenced }
                val newPool = arrayOfNulls<String>(retained.size)
                retained.forEachIndexed { index, value -> newPool[index] = value }
                poolField.isAccessible = true
                poolField.set(result, newPool)
            }
        }.onFailure {
            log(Log.WARN, "Unable to update UsageEvents result: $it")
            return result
        }
        log(Log.DEBUG, "Filtered $removed UsageEvents entries for uid=$callingUid")
        return result
    }

    private fun usageEventString(event: Any, getterName: String, fieldName: String): String? {
        val getter = generateSequence(event.javaClass as Class<*>?) { it.superclass }
            .flatMap { it.declaredMethods.asSequence() }
            .firstOrNull { it.name == getterName && it.parameterTypes.isEmpty() }
        if (getter != null) {
            val value = runCatching {
                getter.isAccessible = true
                getter.invoke(event) as? String
            }.getOrNull()
            if (!value.isNullOrBlank()) return value
        }
        val field = findField(event.javaClass, fieldName) ?: return null
        return runCatching {
            field.isAccessible = true
            field.get(event) as? String
        }.getOrNull()
    }

    private fun findField(type: Class<*>, name: String): Field? =
        generateSequence(type) { it.superclass }
            .mapNotNull { candidate -> runCatching { candidate.getDeclaredField(name) }.getOrNull() }
            .firstOrNull()

    private fun installAuxiliaryVisibilityHooks(loader: ClassLoader, context: Context) {
        var installedCount = 0

        fun hookClassMethods(
            className: String,
            methodNames: Set<String>,
            label: String,
            accept: (Method) -> Boolean = { true }
        ) {
            val type = runCatching { loader.loadClass(className) }.getOrNull()
            if (type == null) {
                log(Log.WARN, "$label service unavailable: $className")
                return
            }
            val methods = generateSequence(type as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .filter {
                    it.name in methodNames && accept(it) &&
                        !Modifier.isAbstract(it.modifiers) && !Modifier.isStatic(it.modifiers)
                }
                .distinctBy { it.toGenericString() }
                .toList()
            methods.forEach { method ->
                runCatching {
                    if (method.returnType.isArray) {
                        hookPackageArrayQuery(method, "$label.${method.name}(${method.parameterTypes.joinToString { it.simpleName }})", context)
                    } else if (List::class.java.isAssignableFrom(method.returnType) ||
                        method.returnType.name.contains("ParceledListSlice") ||
                        method.returnType.simpleName.endsWith("SafeList")
                    ) {
                        val intIndices = method.parameterTypes.indices.filter {
                            method.parameterTypes[it] == Int::class.javaPrimitiveType
                        }
                        val callingUidIndex = when (method.name) {
                            "applyPostResolutionFilter", "queryContentProviders" -> intIndices.firstOrNull()
                            else -> null
                        }
                        hookPackageListQuery(
                            method, "$label.${method.name}(${method.parameterTypes.joinToString { it.simpleName }})", context,
                            (if (label == "InputMethodManager") intIndices.firstOrNull() else intIndices.lastOrNull()) ?: -1,
                            callingUidIndex
                        )
                    } else if (method.returnType == Boolean::class.javaPrimitiveType ||
                        method.returnType == Boolean::class.java
                    ) {
                        hookBooleanPackageQuery(method, "$label.${method.name}(${method.parameterTypes.joinToString { it.simpleName }})", context)
                    } else if (method.returnType == String::class.java) {
                        hookStringPackageQuery(method, "$label.${method.name}(${method.parameterTypes.joinToString { it.simpleName }})", context)
                    } else if (method.returnType.name == "android.content.ComponentName") {
                        hookComponentPackageQuery(method, "$label.${method.name}(${method.parameterTypes.joinToString { it.simpleName }})", context)
                    } else {
                        return@forEach
                    }
                    installedCount++
                }.onFailure {
                    log(Log.WARN, "Unable to hook $label.${method.name}(${method.parameterTypes.joinToString { it.simpleName }}): $it")
                }
            }
            log(Log.INFO, "$label visibility methods hooked=${methods.size}")
        }

        hookClassMethods(
            "com.android.server.devicepolicy.DevicePolicyManagerService",
            setOf(
                "getActiveAdmins", "isAdminActive",
                "getDeviceOwnerPackageName", "getProfileOwnerPackage",
                "getDeviceOwnerComponent", "getProfileOwnerComponent"
            ),
            "DevicePolicyManager"
        )
        hookClassMethods(
            "com.android.server.devicepolicy.Owners",
            setOf("getDeviceOwnerComponent", "getProfileOwnerComponent", "getDeviceOwnerPackageName", "getProfileOwnerPackage"),
            "DevicePolicyOwners"
        )
        hookClassMethods(
            "com.android.server.accessibility.AccessibilityManagerService",
            setOf(
                "getInstalledAccessibilityServiceList",
                "getEnabledAccessibilityServiceList"
            ),
            "AccessibilityManager"
        )
        hookClassMethods(
            "com.android.server.accounts.AccountManagerService",
            setOf("getAuthenticatorTypes"),
            "AccountManager"
        )
        hookClassMethods(
            "com.android.server.content.SyncManager",
            setOf("getSyncAdapterTypes"),
            "SyncManager"
        )
        hookClassMethods(
            "com.android.server.inputmethod.InputMethodManagerService",
            setOf("getInputMethodList", "getEnabledInputMethodList"),
            "InputMethodManager"
        )
        hookClassMethods(
            "com.android.server.pm.ComputerEngine",
            setOf("applyPostResolutionFilter", "queryContentProviders"),
            "PackageResolution"
        )
        if (installedCount == 0) {
            error("No auxiliary app visibility query methods could be hooked")
        }
        log(Log.INFO, "Auxiliary app visibility hooks installed=$installedCount")
    }

    private fun hookPackageArrayQuery(method: Method, name: String, context: Context) {
        if (name in visibilityHookedMethods) return
        method.isAccessible = true
        module.hook(method)
            .setPriority(XposedInterface.PRIORITY_HIGHEST)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val callingUid = Binder.getCallingUid()
                if (!hasVisibilityRuleForUid(callingUid, config.get(), context)) {
                    return@intercept chain.proceed()
                }
                val targetUserId = chain.args.filterIsInstance<Int>().lastOrNull()
                    ?: userIdFromUid(callingUid)
                val result = chain.proceed()
                runCatching {
                    filterPackageArrayResult(result, callingUid, targetUserId, context)
                }.onFailure {
                    log(Log.WARN, "$name result filtering failed open: $it")
                }.getOrDefault(result)
            }
        visibilityHookedMethods += name
        log(Log.INFO, "Hooked visibility query: $name")
    }

    private fun filterPackageArrayResult(
        result: Any?,
        callingUid: Int,
        targetUserId: Int,
        context: Context
    ): Any? {
        if (result == null || !result.javaClass.isArray) return result
        val length = java.lang.reflect.Array.getLength(result)
        if (length == 0) return result
        val retained = ArrayList<Any?>(length)
        for (index in 0 until length) {
            val item = java.lang.reflect.Array.get(result, index)
            if (item == null) {
                retained += null
                continue
            }
            val target = packageNameFromInfo(item)
            if (target == null) {
                retained += item
                continue
            }
            val actualUserId = userIdFromInfo(item) ?: targetUserId
            val caller = hiddenCallerForUid(callingUid, target, actualUserId, context)
            if (caller == null) retained += item
            else onFiltered(context, caller, target, config.get().detailLog)
        }
        if (retained.size == length) return result
        val output = java.lang.reflect.Array.newInstance(result.javaClass.componentType, retained.size)
        retained.forEachIndexed { index, item ->
            java.lang.reflect.Array.set(output, index, item)
        }
        return output
    }

    private fun hookBooleanPackageQuery(method: Method, name: String, context: Context) {
        if (name in visibilityHookedMethods) return
        method.isAccessible = true
        module.hook(method)
            .setPriority(XposedInterface.PRIORITY_HIGHEST)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val callingUid = Binder.getCallingUid()
                if (!hasVisibilityRuleForUid(callingUid, config.get(), context)) {
                    return@intercept chain.proceed()
                }
                val original = chain.proceed()
                if (original != true) return@intercept original
                val target = chain.args.firstOrNull { it != null && it.javaClass.name == "android.content.ComponentName" }
                    ?.let(::packageNameFromInfo)
                    ?: chain.args.firstOrNull { it is String } as? String
                    ?: return@intercept original
                val targetUserId = chain.args.filterIsInstance<Int>().lastOrNull()
                    ?: userIdFromUid(callingUid)
                val caller = hiddenCallerForUid(
                    callingUid, target, targetUserId, context
                )
                if (caller != null) {
                    onFiltered(context, caller, target, config.get().detailLog)
                    false
                } else original
            }
        visibilityHookedMethods += name
        log(Log.INFO, "Hooked visibility query: $name")
    }

    private fun hookStringPackageQuery(method: Method, name: String, context: Context) {
        if (name in visibilityHookedMethods) return
        method.isAccessible = true
        module.hook(method)
            .setPriority(XposedInterface.PRIORITY_HIGHEST)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val callingUid = Binder.getCallingUid()
                if (!hasVisibilityRuleForUid(callingUid, config.get(), context)) {
                    return@intercept chain.proceed()
                }
                val original = chain.proceed()
                val result = original as? String ?: return@intercept original
                val caller = hiddenCallerForUid(
                    callingUid, result, userIdFromUid(callingUid), context
                )
                if (caller != null) {
                    onFiltered(context, caller, result, config.get().detailLog)
                    null
                } else result
            }
        visibilityHookedMethods += name
        log(Log.INFO, "Hooked visibility query: $name")
    }

    private fun hookComponentPackageQuery(method: Method, name: String, context: Context) {
        if (name in visibilityHookedMethods) return
        method.isAccessible = true
        module.hook(method)
            .setPriority(XposedInterface.PRIORITY_HIGHEST)
            .setExceptionMode(ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val callingUid = Binder.getCallingUid()
                if (!hasVisibilityRuleForUid(callingUid, config.get(), context)) {
                    return@intercept chain.proceed()
                }
                val result = chain.proceed() ?: return@intercept null
                val target = packageNameFromInfo(result) ?: return@intercept result
                val caller = hiddenCallerForUid(
                    callingUid, target, userIdFromUid(callingUid), context
                )
                if (caller != null) {
                    onFiltered(context, caller, target, config.get().detailLog)
                    null
                } else result
            }
        visibilityHookedMethods += name
        log(Log.INFO, "Hooked visibility query: $name")
    }

    private fun installArchivedPackageHook(loader: ClassLoader, context: Context) {
        runCatching {
            val candidates = listOf(
                "com.android.server.pm.PackageManagerService",
                "com.android.server.pm.PackageManagerService\$IPackageManagerImpl"
            )
            val methods = candidates.flatMap { className ->
                val type = runCatching { loader.loadClass(className) }.getOrNull()
                    ?: return@flatMap emptyList()
                generateSequence(type as Class<*>?) { it.superclass }
                    .flatMap { it.declaredMethods.asSequence() }
                    .filter {
                        it.name in setOf("getArchivedPackageInternal", "getArchivedPackage") &&
                            it.parameterTypes.isNotEmpty() && it.returnType != Void.TYPE
                    }.toList()
            }.distinctBy { it.toGenericString() }
            if (methods.isEmpty()) error("Archived package query methods unavailable")
            methods.forEach { method ->
                method.isAccessible = true
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val hidden = runCatching {
                            val uid = Binder.getCallingUid()
                            val target = chain.args.firstOrNull { it is String } as? String
                            val callers = packagesForUid(null, uid)
                            val cfg = currentConfig(context)
                            val targetUserId = chain.args.filterIsInstance<Int>().lastOrNull()
                                ?: userIdFromUid(uid)
                            val callerUserId = userIdFromUid(uid)
                            val caller = callers.firstOrNull { name ->
                                uid != SYSTEM_UID && target != null &&
                                    VisibilityConfigCodec.shouldHide(
                                        cfg, name, target, systemApps, callerUserId, targetUserId
                                    )
                            }
                            if (caller != null && target != null) {
                                onFiltered(context, caller, target, cfg.detailLog)
                                true
                            } else false
                        }.onFailure { log(Log.ERROR, "Archived package hook decision failed open: $it") }
                            .getOrDefault(false)
                        if (hidden) null else chain.proceed()
                    }
            }
            log(Log.INFO, "Archived package hooks installed: ${methods.size}")
        }.onFailure {
            log(Log.WARN, "Archived-package hook unavailable: $it")
            throw it
        }
    }

    private fun installPlatformCompatHook(loader: ClassLoader, context: Context) {
        if (!currentConfig(context).forceMountData || platformCompatHookInstalled) return
        synchronized(platformCompatHookInstallLock) {
            if (!currentConfig(context).forceMountData || platformCompatHookInstalled) return
            runCatching {
                val compat = loader.loadClass("com.android.server.compat.PlatformCompat")
                val method = compat.declaredMethods.firstOrNull {
                    it.name == "isChangeEnabled" && it.parameterTypes.size >= 2 &&
                        it.parameterTypes[0] == Long::class.javaPrimitiveType &&
                        ApplicationInfo::class.java.isAssignableFrom(it.parameterTypes[1])
                } ?: return@runCatching
                method.isAccessible = true
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val forceEnabled = runCatching {
                            val cfg = currentConfig(context)
                            val changeId = (chain.getArg(0) as Number).toLong()
                            val appInfo = chain.getArg(1) as? ApplicationInfo
                            cfg.forceMountData &&
                                changeId == APP_DATA_ISOLATION_CHANGE_ID &&
                                appInfo != null &&
                                packagesForUid(null, appInfo.uid).any { it in cfg.scope.keys } &&
                                readSystemProperty(APP_DATA_ISOLATION_PROPERTY, true)
                        }.onFailure {
                            log(Log.ERROR, "PlatformCompat hook decision failed open: $it")
                        }.getOrDefault(false)
                        if (forceEnabled) true else chain.proceed()
                    }
                platformCompatHookInstalled = true
            }.onFailure {
                log(Log.WARN, "PlatformCompat hook unavailable: $it")
            }
        }
    }


    private fun processStartAllowanceKey(packageName: String, userId: Int, hostingType: String): String =
        "$userId:$packageName:$hostingType"

    private fun markAllowedProcessStart(packageName: String, userId: Int, hostingType: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (allowedProcessStarts.size >= 512) {
            allowedProcessStarts.forEach { (key, deadline) ->
                if (deadline <= now) allowedProcessStarts.remove(key, deadline)
            }
        }
        allowedProcessStarts[processStartAllowanceKey(packageName, userId, hostingType)] =
            now + 10_000L
    }

    private fun consumeAllowedProcessStart(packageName: String, userId: Int, hostingType: String?): Boolean {
        if (hostingType.isNullOrBlank()) return false
        val types = when (hostingType) {
            "top-activity", "next-activity", "next-top-activity" -> listOf(hostingType, "activity")
            else -> listOf(hostingType)
        }
        val now = android.os.SystemClock.elapsedRealtime()
        return types.any { type ->
            val deadline = allowedProcessStarts.remove(
                processStartAllowanceKey(packageName, userId, type)
            )
            deadline != null && now <= deadline
        }
    }
    private fun installBackgroundStartHooks(loader: ClassLoader, context: Context) {
        val firewall = runCatching { loader.loadClass("com.android.server.firewall.IntentFirewall") }
            .getOrNull() ?: error("IntentFirewall class unavailable; background-start hooks skipped")
        val methods = firewall.declaredMethods.filter { method ->
            val p = method.parameterTypes
            val supported = when (method.name) {
                "checkBroadcast" -> p.size >= 5 && p[0] == Intent::class.java &&
                    p[1] == Int::class.javaPrimitiveType
                else -> false
            }
            supported && method.returnType == Boolean::class.javaPrimitiveType &&
                !Modifier.isAbstract(method.modifiers)
        }
        val hookedNames = methods.map { it.name }.toSet()
        val requiredHooks = setOf("checkBroadcast")
        if (!hookedNames.containsAll(requiredHooks)) {
            error("IntentFirewall requires $requiredHooks; found=$hookedNames")
        }
        methods.forEach { method ->
            runCatching {
                method.isAccessible = true
                module.hook(method)
                    .setPriority(XposedInterface.PRIORITY_HIGHEST)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val blocked = runCatching {
                            val args = chain.args
                            val isBroadcast = method.name == "checkBroadcast"
                            val intent = args.firstOrNull { it is Intent } as? Intent
                            val callerUid = args.getOrNull(1) as? Int
                            val resolvedApp = args.filterIsInstance<ApplicationInfo>().firstOrNull()
                            val receiverUid = if (isBroadcast) args.getOrNull(4) as? Int else null
                            val resolvedComponent = args.filterIsInstance<android.content.ComponentName>().firstOrNull()
                            val cfg = currentFeatureConfig(context)

                            if (!cfg.backgroundStartEnabled || intent == null || callerUid == null ||
                                (callerUid < 10_000 && callerUid != 0 && callerUid != 2000 &&
                                    method.name == "checkStartActivity") ||
                                (method.name == "checkStartActivity" && isHomeCaller(context, callerUid))
                            ) {
                                false
                            } else {
                                val callerPackages = context.packageManager.getPackagesForUid(callerUid)?.toSet().orEmpty()
                                val resolvedActivity = args.filterIsInstance<android.content.pm.ActivityInfo>().firstOrNull()
                                    ?: if (method.name == "checkStartActivity" && resolvedApp == null &&
                                        intent.component == null && intent.getPackage() == null
                                    ) {
                                        runCatching { context.packageManager.resolveActivity(intent, 0)?.activityInfo }.getOrNull()
                                    } else null

                                val targetPackages = if (isBroadcast && receiverUid != null) {
                                    context.packageManager.getPackagesForUid(receiverUid)?.toList().orEmpty()
                                        .ifEmpty { listOfNotNull(resolvedApp?.packageName, resolvedComponent?.packageName) }
                                } else {
                                    listOfNotNull(
                                        resolvedComponent?.packageName ?: intent.component?.packageName
                                            ?: intent.getPackage() ?: resolvedActivity?.packageName
                                            ?: resolvedApp?.packageName
                                    )
                                }
                                val targetUid = receiverUid ?: resolvedApp?.uid ?: resolvedActivity?.applicationInfo?.uid
                                val callerUserId = userIdFromUid(callerUid)
                                val userId = targetUid?.let(::userIdFromUid) ?: callerUserId
                                val running = context.getSystemService(ActivityManager::class.java)?.runningAppProcesses.orEmpty()
                                val component = resolvedComponent ?: intent.component

                                targetPackages.any { target ->
                                    val uid = targetUid ?: packageUidForUser(context, target, userId)
                                    val process = running.firstOrNull { row ->
                                        (uid == null || row.uid == uid) && target in row.pkgList.orEmpty()
                                    }
                                    val componentEnabled = component?.let { item ->
                                        runCatching {
                                            val state = context.packageManager.getComponentEnabledSetting(item)
                                            state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED &&
                                                state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER &&
                                                state != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
                                        }.getOrDefault(true)
                                    } ?: true
                                    val systemCaller = callerUid < 10_000 &&
                                        callerUid != 0 && callerUid != 2000
                                    FeaturePolicyEngine.shouldBlockBackgroundStart(
                                        cfg,
                                        FeaturePolicyEngine.StartRequest(
                                            target = PackageUser(target, userId),
                                            callerUid = callerUid,
                                            callerPackage = callerPackages.firstOrNull(),
                                            callerPackages = callerPackages,
                                            targetUid = uid,
                                            targetIsSystemOrCritical = uid?.let { isSystemOrCritical(context, it, target) } ?: false,
                                            isExplicitUserLaunch = false,
                                            isSystemCaller = systemCaller,
                                            targetIsForeground = process?.importance?.let {
                                                it <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
                                            } == true,
                                            targetProcessRunning = process != null,
                                            targetHasAccessibilityService = hasEnabledAccessibilityService(context, target, userId),
                                            isDefaultIme = isDefaultInputMethod(context, target, userId),
                                            isDefaultSmsApp = isDefaultSmsApplication(context, target, userId),
                                            targetComponentEnabled = componentEnabled
                                        )
                                    )
                                }.also { shouldBlock ->
                                    if (shouldBlock) {
                                        log(Log.INFO, "Blocked background ${method.name}: callerUid=$callerUid targets=$targetPackages")
                                    } else {
                                        targetPackages.forEach { markAllowedProcessStart(it, userId, "broadcast") }
                                    }
                                }
                            }
                        }.onFailure {
                            log(Log.WARN, "Background-start decision failed open: $it")
                        }.getOrDefault(false)

                        if (blocked) false else chain.proceed()
                    }
            }.onFailure { log(Log.WARN, "Unable to hook ${method.name}: $it"); throw it }
        }
        installActivityStarterTargetHook(loader, context)
        installBackgroundServiceResolveHook(loader, context)
        installBackgroundProcessStartHook(loader, context)
        log(Log.INFO, "Background-start hooks installed: IntentFirewall broadcasts=${methods.size}, ActivityStarter targets, PackageManagerInternal services and ProcessList starts")
    }

    private fun installActivityStarterTargetHook(loader: ClassLoader, context: Context) {
        val starter = loader.loadClass("com.android.server.wm.ActivityStarter")
        val activityRecord = loader.loadClass("com.android.server.wm.ActivityRecord")
        val methods = starter.declaredMethods.filter { method ->
            method.name == "startActivityInner" &&
                method.returnType == Int::class.javaPrimitiveType &&
                method.parameterTypes.firstOrNull() == activityRecord &&
                !Modifier.isAbstract(method.modifiers) &&
                !Modifier.isStatic(method.modifiers)
        }
        if (methods.isEmpty()) error("ActivityStarter.startActivityInner(ActivityRecord, ...) not found")
        methods.forEach { method ->
            method.isAccessible = true
            module.hook(method)
                .setPriority(XposedInterface.PRIORITY_HIGHEST)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val denied = runCatching {
                        val record = chain.args.firstOrNull()
                        val packageName = record?.let(::activityPackageName)
                        val targetUid = record?.let(::activityUid)
                        if (record == null || packageName.isNullOrBlank() || targetUid == null) {
                            false
                        } else {
                            val userId = readIntField(record, "mUserId") ?: userIdFromUid(targetUid)
                            val callerUid = readIntField(record, "launchedFromUid")
                                ?: readIntField(record, "mLaunchedFromUid")
                            val callerPackage = readStringField(record, "launchedFromPackage")
                                ?: readStringField(record, "mLaunchedFromPackage")
                            val cfg = currentFeatureConfig(context)
                            if (!cfg.backgroundStartEnabled || callerUid == null) {
                                false
                            } else if (
                                (callerUid < 10_000 && callerUid != 0 && callerUid != 2000) ||
                                isHomeCaller(context, callerUid)
                            ) {
                                // Preserve the exemption through ProcessList's later
                                // process-start check; otherwise the second layer could
                                // reject a system- or launcher-originated activity.
                                markAllowedProcessStart(packageName, userId, "activity")
                                false
                            } else {
                                val callerPackages = context.packageManager.getPackagesForUid(callerUid)?.toSet().orEmpty() +
                                    listOfNotNull(callerPackage)
                                val running = context.getSystemService(ActivityManager::class.java)
                                    ?.runningAppProcesses.orEmpty()
                                val process = running.firstOrNull { row ->
                                    row.uid == targetUid && packageName in row.pkgList.orEmpty()
                                }
                                val blocked = FeaturePolicyEngine.shouldBlockBackgroundStart(
                                    cfg,
                                    FeaturePolicyEngine.StartRequest(
                                        target = PackageUser(packageName, userId),
                                        callerUid = callerUid,
                                        callerPackage = callerPackage ?: callerPackages.firstOrNull(),
                                        callerPackages = callerPackages,
                                        targetUid = targetUid,
                                        targetIsSystemOrCritical = isSystemOrCritical(context, targetUid, packageName),
                                        isExplicitUserLaunch = false,
                                        isSystemCaller = callerUid < 10_000 && callerUid != 0 && callerUid != 2000,
                                        targetIsForeground = process?.importance?.let {
                                            it <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
                                        } == true,
                                        targetProcessRunning = process != null,
                                        targetHasAccessibilityService = hasEnabledAccessibilityService(context, packageName, userId),
                                        isDefaultIme = isDefaultInputMethod(context, packageName, userId),
                                        isDefaultSmsApp = isDefaultSmsApplication(context, packageName, userId)
                                    )
                                )
                                if (!blocked) markAllowedProcessStart(packageName, userId, "activity")
                                blocked
                            }
                        }
                    }.onFailure {
                        log(Log.WARN, "ActivityStarter background-start decision failed open: " + it)
                    }.getOrDefault(false)

                    if (!denied) {
                        chain.proceed()
                    } else {
                        val aborted = runCatching {
                            ActivityManager::class.java.getDeclaredField("START_ABORTED")
                                .apply { isAccessible = true }.getInt(null)
                        }.getOrNull()
                        if (aborted == null) {
                            log(Log.WARN, "START_ABORTED is unavailable; activity start passed through")
                            chain.proceed()
                        } else {
                            log(Log.INFO, "Blocked background ActivityStarter target")
                            aborted
                        }
                    }
                }
        }
        log(Log.INFO, "ActivityStarter target-aware background-start hooks installed: ${methods.size}")
    }

    private fun activityUid(record: Any): Int? = runCatching {
        val info = generateSequence(record.javaClass as Class<*>?) { it.superclass }
            .mapNotNull { type -> runCatching { type.getDeclaredField("info") }.getOrNull() }
            .firstOrNull()?.apply { isAccessible = true }?.get(record)
            ?: return@runCatching null
        val appInfo = info.javaClass.getField("applicationInfo").get(info) as? ApplicationInfo
            ?: return@runCatching null
        appInfo.uid
    }.getOrNull()

    private fun installBackgroundServiceResolveHook(loader: ClassLoader, context: Context) {
        val localServices = loader.loadClass("com.android.server.LocalServices")
        val pmiClass = PackageManagerInternalHelper.packageManagerInternalClass(loader)
        val existing = LocalServicesHelper.getService(pmiClass, loader)
        if (existing != null) {
            hookPackageManagerInternalResolvers(existing, context)
            return
        }
        if (!backgroundServiceRegistrationHookInstalled.compareAndSet(false, true)) return
        val addServiceMethods = localServices.declaredMethods.filter { method ->
            method.name == "addService" && method.parameterTypes.size == 2 &&
                method.parameterTypes[0] == Class::class.java
        }
        if (addServiceMethods.isEmpty()) error("LocalServices.addService(Class, Object) not found")
        addServiceMethods.forEach { method ->
            method.isAccessible = true
            module.hook(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val args = chain.args
                    val result = chain.proceed()
                    if (args.getOrNull(0) == pmiClass) {
                        val service = args.getOrNull(1)
                        if (service != null) {
                            runCatching { hookPackageManagerInternalResolvers(service, context) }
                                .onFailure { log(Log.ERROR, "Unable to hook newly registered PackageManagerInternal: $it") }
                        }
                    }
                    result
                }
        }
        log(Log.INFO, "PackageManagerInternal registration hook installed; waiting for service registration")
    }

    private fun hookPackageManagerInternalResolvers(pmi: Any, context: Context) {
        if (backgroundServiceResolverHookInstalled.get()) return
        val resolveMethods = generateSequence(pmi.javaClass as Class<*>?) { it.superclass }
            .flatMap { it.declaredMethods.asSequence() }
            .filter { method ->
                val p = method.parameterTypes
                method.name == "resolveService" && p.size >= 5 && p[0] == Intent::class.java &&
                    p[1] == String::class.java && p[3] == Int::class.javaPrimitiveType &&
                    p[4] == Int::class.javaPrimitiveType &&
                    method.returnType.name == "android.content.pm.ResolveInfo" &&
                    !Modifier.isAbstract(method.modifiers) &&
                    !Modifier.isStatic(method.modifiers)
            }.distinctBy { it.toGenericString() }.toList()
        if (resolveMethods.isEmpty()) {
            // Android 17 exposes an abstract API declaration on PackageManagerInternal.
            // LibXposed cannot hook that declaration. IntentFirewall and ProcessList
            // still enforce background-start policy, so do not fail the whole installer
            // and trigger a five-second retry loop that repeatedly hooks prior methods.
            log(Log.WARN, "No concrete PackageManagerInternal.resolveService implementation; resolver sub-hook skipped")
            backgroundServiceResolverHookInstalled.set(true)
            return
        }
        resolveMethods.forEach { method ->
            method.isAccessible = true
            module.hook(method)
                .setPriority(XposedInterface.PRIORITY_HIGHEST)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val cfg = currentFeatureConfig(context)
                    val needsBackgroundPolicy = cfg.backgroundStartEnabled
                    val needsStandbyPolicy = cfg.smartStandbyEnabled &&
                        cfg.standbyBlockServiceRestart && standbyBlockedPackages.isNotEmpty()
                    if (!needsBackgroundPolicy && !needsStandbyPolicy) {
                        return@intercept chain.proceed()
                    }
                    val intent = chain.args.firstOrNull() as? Intent
                    val rawResult = chain.proceed()
                    val result = rawResult as? android.content.pm.ResolveInfo ?: return@intercept rawResult
                    val serviceInfo = result.serviceInfo ?: return@intercept result
                    try {
                        if (intent == null) return@intercept result
                        val userId = chain.args.getOrNull(3) as? Int ?: return@intercept result
                        val callerUid = chain.args.getOrNull(4) as? Int ?: return@intercept result
                        val packageName = serviceInfo.packageName
                        val serviceExcepted = FeaturePolicyEngine.isStandbyServiceExcepted(
                            cfg, PackageUser(packageName, userId), serviceInfo.name.orEmpty()
                        )
                        val blockedByStandby = cfg.smartStandbyEnabled && cfg.standbyBlockServiceRestart &&
                            "$userId:$packageName" in standbyBlockedPackages && !serviceExcepted
                        if (!cfg.backgroundStartEnabled && !blockedByStandby) return@intercept result
                        val uid = serviceInfo.applicationInfo?.uid
                        val running = context.getSystemService(ActivityManager::class.java)?.runningAppProcesses.orEmpty()
                        val process = running.firstOrNull { it.uid == uid && packageName in it.pkgList.orEmpty() }
                        val callerPackages = context.packageManager.getPackagesForUid(callerUid)?.toSet().orEmpty()
                        val systemCaller = callerUid < 10_000 && callerUid != 0 && callerUid != 2000
                        val denied = blockedByStandby || FeaturePolicyEngine.shouldBlockBackgroundStart(
                            cfg,
                            FeaturePolicyEngine.StartRequest(
                                target = PackageUser(packageName, userId),
                                callerUid = callerUid,
                                callerPackage = callerPackages.firstOrNull(),
                                callerPackages = callerPackages,
                                targetUid = uid,
                                targetIsSystemOrCritical = uid?.let { isSystemOrCritical(context, it, packageName) } ?: false,
                                isExplicitUserLaunch = false,
                                isSystemCaller = systemCaller,
                                targetIsForeground = process?.importance?.let {
                                    it <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
                                } == true,
                                targetProcessRunning = process != null,
                                targetHasAccessibilityService = hasEnabledAccessibilityService(context, packageName, userId),
                                isDefaultIme = isDefaultInputMethod(context, packageName, userId),
                                isDefaultSmsApp = isDefaultSmsApplication(context, packageName, userId)
                            )
                        )
                        if (denied) {
                            log(Log.INFO, "Blocked background service resolution: callerUid=$callerUid target=$userId:$packageName")
                            null
                        } else {
                            markAllowedProcessStart(packageName, userId, "service")
                            result
                        }
                    } catch (error: Throwable) {
                        log(Log.WARN, "Background service resolution decision failed open: $error")
                        rawResult
                    }
                }
        }
        backgroundServiceResolverHookInstalled.set(true)
        log(Log.INFO, "PackageManagerInternal.resolveService hooks installed: ${resolveMethods.size}")
    }
    private fun hostingServiceClassName(hostingRecord: Any?, packageName: String): String? {
        if (hostingRecord == null) return null
        val rawName = runCatching {
            val getter = hostingRecord.javaClass.methods.firstOrNull {
                it.name == "getName" && it.parameterTypes.isEmpty()
            }
            getter?.invoke(hostingRecord) as? String
        }.getOrNull() ?: readStringField(hostingRecord, "mHostingName") ?: return null
        val name = rawName.substringAfter('{', rawName).substringBefore('}').trim()
        val className = if ('/' in name) name.substringAfter('/') else name
        if (className.isBlank()) return null
        return if (className.startsWith(".")) packageName + className else className
    }

    private fun installBackgroundProcessStartHook(loader: ClassLoader, context: Context) {
        runCatching {
            val processList = loader.loadClass("com.android.server.am.ProcessList")
            val methods = processList.declaredMethods.filter { method ->
                val p = method.parameterTypes
                method.name == "startProcessLocked" &&
                    method.returnType.name == "com.android.server.am.ProcessRecord" &&
                    p.size >= 5 && p[0] == String::class.java &&
                    ApplicationInfo::class.java.isAssignableFrom(p[1]) &&
                    p[2] == Boolean::class.javaPrimitiveType &&
                    p[3] == Int::class.javaPrimitiveType &&
                    p[4].name == "com.android.server.am.HostingRecord"
            }
            if (methods.isEmpty()) error("ProcessList.startProcessLocked(ApplicationInfo, HostingRecord) overload not found")
            methods.forEach { method ->
                method.isAccessible = true
                module.hook(method)
                    .setPriority(XposedInterface.PRIORITY_HIGHEST)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val policy = currentFeatureConfig(context)
                        val backgroundPolicyActive = policy.backgroundStartEnabled
                        val standbyPolicyActive = policy.smartStandbyEnabled &&
                            policy.standbyBlockServiceRestart && policy.smartStandbyPackages.isNotEmpty()
                        if (!backgroundPolicyActive && !standbyPolicyActive) {
                            return@intercept chain.proceed()
                        }
                        val blocked = runCatching {
                            val info = chain.args.getOrNull(1) as? ApplicationInfo
                            val intentFlags = chain.args.getOrNull(3) as? Int
                            if (info == null || intentFlags == null ||
                                intentFlags and 0x00000004 == 0 ||
                                isSystemOrCritical(context, info.uid, info.packageName)
                            ) {
                                false
                            } else {
                                val userId = userIdFromUid(info.uid)
                                val isForeground = context.getSystemService(ActivityManager::class.java)
                                    ?.runningAppProcesses.orEmpty().any { process ->
                                        process.uid == info.uid &&
                                            process.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
                                    }
                                val hostingRecord = chain.args.getOrNull(4)
                                val hostingType = hostingRecord?.let { record ->
                                    runCatching {
                                        val getter = record.javaClass.methods.firstOrNull {
                                            it.name == "getType" && it.parameterTypes.isEmpty()
                                        }
                                        getter?.invoke(record) as? String
                                    }.getOrNull() ?: readStringField(record, "mHostingType")
                                }
                                val target = PackageUser(info.packageName, userId)
                                val priorDecisionAllowed = consumeAllowedProcessStart(info.packageName, userId, hostingType)
                                val backgroundStartBlocked = !priorDecisionAllowed &&
                                    FeaturePolicyEngine.shouldBlockBackgroundProcessStart(
                                        policy,
                                        target,
                                        isFromBackground = true,
                                        targetIsForeground = isForeground
                                    )
                                val serviceClassName = hostingServiceClassName(hostingRecord, info.packageName)
                                val standbyException = serviceClassName?.let {
                                    FeaturePolicyEngine.isStandbyServiceExcepted(policy, target, it)
                                } == true
                                val unknownServiceWithException = hostingType == "service" &&
                                    serviceClassName == null &&
                                    FeaturePolicyEngine.hasStandbyServiceExceptions(policy, target)
                                val standbyServiceBlocked = !standbyException && !unknownServiceWithException &&
                                    FeaturePolicyEngine.shouldBlockSmartStandbyServiceStart(
                                        policy, target, isServiceStart = hostingType == "service"
                                    )
                                backgroundStartBlocked || standbyServiceBlocked
                            }
                        }.onFailure {
                            log(Log.WARN, "ProcessList background-start decision failed open: " + it)
                        }.getOrDefault(false)
                        if (blocked) {
                            val info = chain.args.getOrNull(1) as? ApplicationInfo
                            val flags = chain.args.getOrNull(3) as? Int ?: 0
                            log(Log.INFO, "Blocked background process start: package=" + info?.packageName +
                                " flags=0x" + flags.toString(16))
                            null
                        } else {
                            chain.proceed()
                        }
                    }
            }
            log(Log.INFO, "Background process-start hooks installed: ${methods.size}")
        }.onFailure { log(Log.WARN, "Background process-start hook unavailable: $it"); throw it }
    }

    private fun contextForUser(context: Context, userId: Int): Context =
        runCatching {
            val userHandleClass = Class.forName("android.os.UserHandle")
            val handle = userHandleClass.getDeclaredMethod(
                "of", Int::class.javaPrimitiveType
            ).apply { isAccessible = true }.invoke(null, userId)
            Context::class.java.getDeclaredMethod(
                "createContextAsUser",
                userHandleClass,
                Int::class.javaPrimitiveType
            ).apply { isAccessible = true }.invoke(context, handle, 0) as Context
        }.getOrDefault(context)

    private fun secureSettingForUser(context: Context, key: String, userId: Int): String? =
        runCatching {
            val secureClass = Class.forName("android.provider.Settings\$Secure")
            secureClass.getDeclaredMethod(
                "getStringForUser",
                android.content.ContentResolver::class.java,
                String::class.java,
                Int::class.javaPrimitiveType
            ).apply { isAccessible = true }
                .invoke(null, context.contentResolver, key, userId) as? String
        }.getOrNull()

    private fun hasEnabledAccessibilityService(context: Context, packageName: String, userId: Int): Boolean {
        val enabled = secureSettingForUser(
            context, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, userId
        ).orEmpty()
        return enabled.split(':').any { raw ->
            android.content.ComponentName.unflattenFromString(raw)?.packageName == packageName
        }
    }

    private fun isDefaultInputMethod(context: Context, packageName: String, userId: Int): Boolean {
        val value = secureSettingForUser(
            context, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD, userId
        ) ?: return false
        return android.content.ComponentName.unflattenFromString(value)?.packageName == packageName
    }

    private fun isDefaultSmsApplication(context: Context, packageName: String, userId: Int): Boolean =
        runCatching {
            android.provider.Telephony.Sms.getDefaultSmsPackage(contextForUser(context, userId)) == packageName
        }.getOrDefault(false)

    private fun isHomeCaller(context: Context, uid: Int): Boolean = runCatching {
        val userId = userIdFromUid(uid)
        val userContext = contextForUser(context, userId)
        val intent = android.content.Intent(android.content.Intent.ACTION_MAIN)
            .addCategory(android.content.Intent.CATEGORY_HOME)
        val home = userContext.packageManager.resolveActivity(intent, 0)?.activityInfo?.packageName.orEmpty()
        home.isNotBlank() && packageUidForUser(context, home, userId) == uid
    }.getOrDefault(false)








    private fun installStandbyServiceRestartHook(loader: ClassLoader, context: Context) {
        runCatching {
            val activeServices = loader.loadClass("com.android.server.am.ActiveServices")
            val methods = activeServices.declaredMethods.filter {
                it.name == "startServiceLocked" &&
                    it.returnType.name == "android.content.ComponentName" &&
                    it.parameterTypes.any { type -> type.name == "android.content.Intent" }
            }
            if (methods.isEmpty()) error("ActiveServices.startServiceLocked not found")
            methods.forEach { method ->
                method.isAccessible = true
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val cfg = currentFeatureConfig(context)
                        if (!cfg.smartStandbyEnabled || !cfg.standbyBlockServiceRestart ||
                            standbyBlockedPackages.isEmpty()
                        ) {
                            return@intercept chain.proceed()
                        }
                        val blocked = runCatching {
                            val args = chain.args
                            val intent = args.firstOrNull { it is Intent } as? Intent
                            val firstBooleanIndex = method.parameterTypes.indices.firstOrNull {
                                method.parameterTypes[it] == Boolean::class.javaPrimitiveType
                            }
                            val userIdIndex = if (firstBooleanIndex != null) {
                                method.parameterTypes.indices.firstOrNull {
                                    it > firstBooleanIndex &&
                                        method.parameterTypes[it] == Int::class.javaPrimitiveType
                                }
                            } else {
                                method.parameterTypes.indices.lastOrNull {
                                    method.parameterTypes[it] == Int::class.javaPrimitiveType
                                }
                            }
                            val userId = userIdIndex?.let { args.getOrNull(it) as? Int }
                            val resolvedComponent = intent?.component ?: if (intent != null && userId != null) {
                                resolveServiceComponentAsUser(context, intent, userId)
                            } else null
                            val target = resolvedComponent?.packageName ?: intent?.getPackage()
                            val key = if (target.isNullOrBlank() || userId == null) "" else "$userId:$target"
                            val targetRef = if (!target.isNullOrBlank() && userId != null) {
                                PackageUser(target, userId)
                            } else null
                            val serviceExcepted = targetRef != null && resolvedComponent != null &&
                                FeaturePolicyEngine.isStandbyServiceExcepted(
                                    cfg, targetRef, resolvedComponent.className
                                )
                            val unknownServiceWithException = targetRef != null && resolvedComponent == null &&
                                FeaturePolicyEngine.hasStandbyServiceExceptions(cfg, targetRef)
                            val selectedForStandby = !target.isNullOrBlank() &&
                                (target in cfg.smartStandbyPackages || "$userId:$target" in cfg.smartStandbyPackages)
                            cfg.smartStandbyEnabled && cfg.standbyBlockServiceRestart &&
                                selectedForStandby && key.isNotBlank() && key in standbyBlockedPackages &&
                                !serviceExcepted && !unknownServiceWithException
                        }.onFailure {
                            log(Log.WARN, "Smart-standby restart decision failed open: " + it)
                        }.getOrDefault(false)
                        if (blocked) {
                            log(Log.INFO, "Blocked background service restart")
                            null
                        } else {
                            chain.proceed()
                        }
                    }
            }
            log(Log.INFO, "Smart-standby service restart hooks installed: ${methods.size}")
        }.onFailure { log(Log.WARN, "Smart-standby service restart hook unavailable: $it"); throw it }
    }

    private fun resolveServiceComponentAsUser(
        context: Context,
        intent: Intent,
        userId: Int
    ): android.content.ComponentName? = runCatching {
        val method = context.packageManager.javaClass.methods.firstOrNull {
            it.name == "resolveServiceAsUser" && it.parameterTypes.size == 3 &&
                it.parameterTypes[0] == Intent::class.java &&
                it.parameterTypes[1] == Int::class.javaPrimitiveType &&
                it.parameterTypes[2] == Int::class.javaPrimitiveType
        }
        val resolved = method?.invoke(context.packageManager, intent, 0, userId)
            as? android.content.pm.ResolveInfo
        resolved?.serviceInfo?.let {
            android.content.ComponentName(it.packageName, it.name)
        }
    }.getOrNull()

    private fun resolveServicePackageAsUser(context: Context, intent: Intent, userId: Int): String? =
        runCatching {
            val method = context.packageManager.javaClass.methods.firstOrNull {
                it.name == "resolveServiceAsUser" && it.parameterTypes.size == 3 &&
                    it.parameterTypes[0] == Intent::class.java &&
                    it.parameterTypes[1] == Int::class.javaPrimitiveType &&
                    it.parameterTypes[2] == Int::class.javaPrimitiveType
            }
            val resolved = method?.invoke(context.packageManager, intent, 0, userId)
                as? android.content.pm.ResolveInfo
            resolved?.serviceInfo?.packageName
        }.recoverCatching {
            if (userId == 0) context.packageManager.resolveService(intent, 0)?.serviceInfo?.packageName
            else throw IllegalStateException("Cannot resolve service for user $userId")
        }.getOrNull()

    private fun findStartedSystemService(loader: ClassLoader, lifecycleClassName: String): Any? =
        ThanoxFrameworkCompat.findStartedSystemService(loader, lifecycleClassName) {
            log(Log.WARN, it)
        }

    private fun installActiveServicesCapture(loader: ClassLoader) {
        val existingAms = findStartedSystemService(
            loader, "com.android.server.am.ActivityManagerService\$Lifecycle"
        )
        if (existingAms != null) {
            val servicesField = generateSequence(existingAms.javaClass as Class<*>?) { it.superclass }
                .mapNotNull { type -> runCatching { type.getDeclaredField("mServices") }.getOrNull() }
                .firstOrNull()
            servicesField?.let { field ->
                field.isAccessible = true
                activeServicesInstance = field.get(existingAms)
            }
        }
        if (activeServicesCaptureHookInstalled) return
        val type = loader.loadClass("com.android.server.am.ActiveServices")
        val constructors = type.declaredConstructors
        if (constructors.isEmpty()) error("ActiveServices constructors unavailable")
        constructors.forEach { constructor ->
            constructor.isAccessible = true
            module.hook(constructor)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val result = chain.proceed()
                    activeServicesInstance = chain.thisObject
                    log(Log.INFO, "Captured ActiveServices instance for system-side service unbinding")
                    result
                }
        }
        activeServicesCaptureHookInstalled = true
    }

    private fun unbindClientServiceConnections(packageName: String, userId: Int, cfg: ThanoxFeatureConfig): Int {
        val activeServices = activeServicesInstance ?: error("ActiveServices instance not captured")
        val amField = generateSequence(activeServices.javaClass as Class<*>?) { it.superclass }
            .mapNotNull { runCatching { it.getDeclaredField("mAm") }.getOrNull() }
            .firstOrNull() ?: error("ActiveServices.mAm unavailable")
        amField.isAccessible = true
        val am = amField.get(activeServices) ?: error("ActivityManagerService unavailable")

        val connectionsField = generateSequence(activeServices.javaClass as Class<*>?) { it.superclass }
            .mapNotNull { runCatching { it.getDeclaredField("mServiceConnections") }.getOrNull() }
            .firstOrNull() ?: error("ActiveServices.mServiceConnections unavailable")
        connectionsField.isAccessible = true
        val connectionMap = connectionsField.get(activeServices) as? Map<*, *>
            ?: error("ActiveServices.mServiceConnections is not a map")

        val unbind = generateSequence(activeServices.javaClass as Class<*>?) { it.superclass }
            .flatMap { it.declaredMethods.asSequence() }
            .firstOrNull {
                it.name == "unbindServiceLocked" && it.parameterTypes.size == 1 &&
                    it.parameterTypes[0].name == "android.app.IServiceConnection"
            }?.apply { isAccessible = true }
            ?: error("ActiveServices.unbindServiceLocked(IServiceConnection) unavailable")

        val connections = connectionMap.values.flatMap { value ->
            (value as? Iterable<*>)?.filterNotNull().orEmpty()
        }
        val targets = connections.filter { record ->
            val recordUid = runCatching {
                record.javaClass.getDeclaredField("clientUid").apply { isAccessible = true }
                    .getInt(record)
            }.getOrNull()
            val clientPackage = runCatching {
                record.javaClass.getDeclaredField("clientPackageName").apply { isAccessible = true }
                    .get(record) as? String
            }.getOrNull()
            recordUid?.let { userIdFromUid(it) == userId } == true && clientPackage == packageName
        }
        val hasComponentExceptions = cfg.standbyServiceExceptions.any { key ->
            key.startsWith("$userId:$packageName/") || key.startsWith("$packageName/")
        }
        val serviceConnections = targets.filter { record ->
            val componentClass = serviceClassForConnectionRecord(record)
            when {
                componentClass == null -> !hasComponentExceptions
                else -> !FeaturePolicyEngine.isStandbyServiceExcepted(
                    cfg, PackageUser(packageName, userId), componentClass
                )
            }
        }.mapNotNull { record ->
            runCatching {
                record.javaClass.getDeclaredField("conn").apply { isAccessible = true }.get(record)
            }.getOrNull()
        }.distinctBy { connection ->
            runCatching {
                connection.javaClass.getMethod("asBinder").invoke(connection)
            }.getOrNull() ?: connection
        }

        var count = 0
        synchronized(am) {
            serviceConnections.forEach { connection ->
                runCatching {
                    unbind.invoke(activeServices, connection)
                    count++
                }.onFailure { log(Log.WARN, "Unable to unbind service connection for $packageName user=$userId: $it") }
            }
        }
        return count
    }

    private fun readObjectField(instance: Any?, name: String): Any? {
        if (instance == null) return null
        for (type in generateSequence(instance.javaClass as Class<*>?) { it.superclass }) {
            val field = runCatching { type.getDeclaredField(name) }.getOrNull() ?: continue
            val value = runCatching {
                field.isAccessible = true
                field.get(instance)
            }.getOrNull()
            if (value != null) return value
        }
        return null
    }

    private fun serviceClassForConnectionRecord(record: Any): String? {
        val binding = readObjectField(record, "binding") ?: return null
        val service = readObjectField(binding, "service") ?: return null
        val component = readObjectField(service, "name") as? android.content.ComponentName
            ?: readObjectField(service, "componentName") as? android.content.ComponentName
        return component?.className
            ?: readStringField(service, "shortInstanceName")
            ?.substringAfter('/', missingDelimiterValue = "")
            ?.takeIf { it.isNotBlank() }
    }

    private fun installSmartStandbyHook(loader: ClassLoader, context: Context) {
        runCatching {
            val activityRecord = loader.loadClass("com.android.server.wm.ActivityRecord")
            val methods = activityRecord.declaredMethods.filter {
                it.name == "setState" && it.parameterTypes.size == 2 &&
                    it.parameterTypes[0].isEnum && it.parameterTypes[1] == String::class.java
            }
            if (methods.isEmpty()) error("ActivityRecord.setState(State, String) not found")
            methods.forEach { method ->
                method.isAccessible = true
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val result = chain.proceed()
                        val state = chain.args.getOrNull(0)?.toString()
                        val record = chain.thisObject
                        if (record != null && state == "RESUMED") {
                            val packageName = activityPackageName(record)
                            val userId = readIntField(record, "mUserId")
                                ?: readIntField(record, "mUid")?.let(::userIdFromUid)
                                ?: readIntField(record, "uid")?.let(::userIdFromUid)
                            if (!packageName.isNullOrBlank() && userId != null) {
                                val key = "$userId:$packageName"
                                standbyPendingTasks.remove(key)?.let(cleanupHandler::removeCallbacks)
                                standbyBlockedPackages.remove(key)
                            }
                        } else if (record != null && (state == "STOPPED" || state == "STOPPING")) {
                            val packageName = activityPackageName(record)
                            val userId = readIntField(record, "mUserId")
                            if (!packageName.isNullOrBlank() && userId != null) {
                                val key = "$userId:$packageName"
                                standbyPendingTasks.remove(key)?.let(cleanupHandler::removeCallbacks)
                                val work = Runnable {
                                    if (standbyPendingTasks.remove(key) != null) {
                                        featureWorkerHandler.post {
                                            runSmartStandby(context, packageName, userId, record)
                                        }
                                    }
                                }
                                standbyPendingTasks[key] = work
                                cleanupHandler.postDelayed(work, 1_000L)
                            }
                        }
                        result
                    }
            }
            log(Log.INFO, "Smart-standby activity-state hooks installed: ${methods.size}")
        }.onFailure { log(Log.WARN, "Smart-standby hooks unavailable: $it"); throw it }
    }

    private fun runSmartStandby(context: Context, packageName: String, userId: Int, record: Any) {
        val cfg = currentFeatureConfig(context)
        if (!cfg.smartStandbyEnabled ||
            (packageName !in cfg.smartStandbyPackages && "$userId:$packageName" !in cfg.smartStandbyPackages)
        ) return
        runCatching {
            val visible = readBooleanField(record, "mVisibleRequested")
                ?: readBooleanField(record, "visibleIgnoringKeyguard")
                ?: false
            val notificationKeys = if (cfg.standbyBypassNotifications) {
                activeNotificationKeys(context) ?: return
            } else emptySet()
            val activityManager = context.getSystemService(ActivityManager::class.java)
                ?: error("ActivityManager unavailable")
            val uid = packageUidForUser(context, packageName, userId) ?: return
            val process = activityManager.runningAppProcesses.orEmpty().firstOrNull { it.uid == uid }
            val state = FeaturePolicyEngine.CleanupContext(
                packageRef = PackageUser(packageName, userId),
                isForeground = visible || process?.importance?.let {
                    it <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
                } == true,
                hasNotification = "$userId:$packageName" in notificationKeys,
                isSystemOrCritical = isSystemOrCritical(context, uid, packageName),
                hasForegroundService = process?.importance?.let {
                    it <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
                } == true
            )
            if (!FeaturePolicyEngine.shouldEnterSmartStandby(cfg, state, true)) return

            if (cfg.standbyBlockServiceRestart) {
                standbyBlockedPackages.add("$userId:$packageName")
            }
            if (cfg.standbyStopServices) {
                @Suppress("DEPRECATION")
                activityManager.getRunningServices(1000).orEmpty()
                    .filter { it.service.packageName == packageName && it.uid == uid && !it.foreground }
                    .filterNot { service ->
                        FeaturePolicyEngine.isStandbyServiceExcepted(
                            cfg, PackageUser(packageName, userId), service.service.className
                        )
                    }
                    .forEach { service ->
                        val serviceIntent = Intent().setComponent(service.service)
                        if (userId == 0) context.stopService(serviceIntent)
                        else stopServiceAsUser(context, serviceIntent, userId)
                    }
            }
            if (cfg.standbyUnbindServices) {
                runCatching {
                    val count = unbindClientServiceConnections(packageName, userId, cfg)
                    log(Log.INFO, "Smart standby unbound $count client service connections for $packageName user=$userId")
                }.onFailure { log(Log.WARN, "Unable to unbind client services for $packageName user=$userId: $it") }
            }
            if (cfg.standbyMarkInactive) {
                runCatching { setAppInactiveForUser(context, packageName, userId) }
                    .onFailure { log(Log.WARN, "Unable to mark $packageName user=$userId inactive: $it") }
            }

            log(Log.INFO, "Smart standby applied to $packageName user=$userId")
        }.onFailure { log(Log.WARN, "Smart standby failed safely for $packageName: $it") }
    }

    private fun setAppInactiveForUser(context: Context, packageName: String, userId: Int) {
        val usage = context.getSystemService(android.app.usage.UsageStatsManager::class.java)
            ?: error("UsageStatsManager unavailable")
        val serviceField = generateSequence(usage.javaClass as Class<*>?) { it.superclass }
            .mapNotNull { type -> runCatching { type.getDeclaredField("mService") }.getOrNull() }
            .firstOrNull() ?: error("UsageStatsManager.mService unavailable")
        serviceField.isAccessible = true
        val service = serviceField.get(usage) ?: error("UsageStats service binder unavailable")
        val method = generateSequence(service.javaClass as Class<*>?) { it.superclass }
            .flatMap { it.declaredMethods.asSequence() }
            .firstOrNull {
                it.name == "setAppInactive" && it.parameterTypes.size == 3 &&
                    it.parameterTypes[0] == String::class.java &&
                    it.parameterTypes[1] == Boolean::class.javaPrimitiveType &&
                    it.parameterTypes[2] == Int::class.javaPrimitiveType
            } ?: error("IUsageStatsManager.setAppInactive(package, idle, userId) unavailable")
        method.isAccessible = true
        method.invoke(service, packageName, true, userId)
    }

    private fun activityPackageName(record: Any): String? = runCatching {
        val info = generateSequence(record.javaClass as Class<*>?) { it.superclass }
            .mapNotNull { type -> runCatching { type.getDeclaredField("info") }.getOrNull() }
            .firstOrNull()?.apply { isAccessible = true }?.get(record)
        val appInfo = info?.javaClass?.getField("applicationInfo")?.get(info)
        appInfo?.javaClass?.getField("packageName")?.get(appInfo) as? String
    }.getOrNull()

    private fun readBooleanField(instance: Any, name: String): Boolean? = runCatching {
        generateSequence(instance.javaClass as Class<*>?) { it.superclass }
            .mapNotNull { type -> runCatching { type.getDeclaredField(name) }.getOrNull() }
            .firstOrNull()?.apply { isAccessible = true }?.getBoolean(instance)
    }.getOrNull()

    private fun readIntField(instance: Any, name: String): Int? = runCatching {
        generateSequence(instance.javaClass as Class<*>?) { it.superclass }
            .mapNotNull { type -> runCatching { type.getDeclaredField(name) }.getOrNull() }
            .firstOrNull()?.apply { isAccessible = true }?.getInt(instance)
    }.getOrNull()

    private fun installShortcutHooks(loader: ClassLoader, context: Context) {
        runCatching {
            val service = loader.loadClass("com.android.server.pm.ShortcutService")
            val serviceTypes = listOfNotNull(
                service,
                runCatching { loader.loadClass("com.android.server.pm.ShortcutService\$LocalService") }.getOrNull()
            ).distinct()
            val methods = serviceTypes.flatMap { type ->
                type.declaredMethods.filter {
                    it.name == "getShortcuts" && it.parameterTypes.isNotEmpty() &&
                        (List::class.java.isAssignableFrom(it.returnType) ||
                            it.returnType.name == "android.content.pm.ParceledListSlice")
                }
            }.distinct()
            if (methods.isEmpty()) error("ShortcutService/LocalService.getShortcuts not found")
            methods.forEach { method ->
                method.isAccessible = true
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val cfg = currentFeatureConfig(context)
                        if (!cfg.shortcutCleanerEnabled) return@intercept chain.proceed()
                        val result = chain.proceed()
                        if (result == null) {
                            result
                        } else {
                            val args = chain.args
                            val strings = args.filterIsInstance<String>()
                            val intIndices = method.parameterTypes.indices.filter {
                                method.parameterTypes[it] == Int::class.javaPrimitiveType
                            }
                            val userIdIndex = when {
                                intIndices.size >= 3 -> intIndices[intIndices.size - 3]
                                else -> intIndices.lastOrNull()
                            }
                            val userId = userIdIndex?.let { args.getOrNull(it) as? Int } ?: 0
                            val targetPackage = when {
                                method.parameterTypes.getOrNull(0) == String::class.java &&
                                    method.parameterTypes.getOrNull(1) == Int::class.javaPrimitiveType ->
                                    args.getOrNull(0) as? String
                                method.parameterTypes.getOrNull(1) == String::class.java &&
                                    method.parameterTypes.getOrNull(3) == String::class.java ->
                                    args.getOrNull(3) as? String
                                else -> strings.firstOrNull { candidate ->
                                    "$userId:$candidate" in cfg.shortcutPackages || candidate in cfg.shortcutPackages
                                } ?: strings.getOrNull(1)
                            }
                            val packageKey = targetPackage?.let { "$userId:$it" }
                            if (targetPackage.isNullOrBlank() ||
                                (packageKey?.let { it in cfg.shortcutPackages } != true &&
                                    targetPackage !in cfg.shortcutPackages)
                            ) {
                                result
                            } else {
                                val list = if (result is List<*>) result else runCatching {
                                    result.javaClass.getMethod("getList").invoke(result) as? List<*>
                                }.getOrNull()
                                if (list == null) result else {
                                    val filtered = list.filterNot { shortcut ->
                                        if (shortcut == null) false else {
                                            val dynamic = runCatching {
                                                shortcut.javaClass.getMethod("isDynamic").invoke(shortcut) as Boolean
                                            }.getOrDefault(false)
                                            val label = runCatching {
                                                shortcut.javaClass.getMethod("getShortLabel").invoke(shortcut) as? CharSequence
                                            }.getOrNull()
                                            dynamic && FeaturePolicyEngine.shouldRemoveDynamicShortcut(
                                                cfg, targetPackage, userId, label
                                            )
                                        }
                                    }
                                    if (filtered.size == list.size) result
                                    else if (result is List<*>) filtered
                                    else runCatching {
                                        result.javaClass.getConstructor(List::class.java).newInstance(filtered)
                                    }.getOrDefault(result)
                                }
                            }
                        }
                    }
            }
            log(Log.INFO, "Dynamic shortcut filtering hooks installed: ${methods.size}")
        }.onFailure { log(Log.WARN, "Dynamic shortcut hooks unavailable: $it"); throw it }
    }

    private fun installAppOpsHook(loader: ClassLoader, context: Context) {
        runCatching {
            val service = loader.loadClass("com.android.server.appop.AppOpsService")
            val methods = service.declaredMethods.filter { method ->
                method.name in setOf("checkOperation", "checkOperationUnchecked", "checkOperationRaw", "noteOperation") &&
                    method.returnType == Int::class.javaPrimitiveType &&
                    method.parameterTypes.size >= 3 &&
                    method.parameterTypes[0] == Int::class.javaPrimitiveType &&
                    method.parameterTypes[1] == Int::class.javaPrimitiveType &&
                    method.parameterTypes[2] == String::class.java
            }
            if (methods.isEmpty()) error("No compatible AppOps check methods found")
            methods.forEach { method ->
                method.isAccessible = true
                module.hook(method)
                    .setPriority(XposedInterface.PRIORITY_HIGHEST)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val cfg = currentFeatureConfig(context)
                        if (!cfg.appOpsEnabled) return@intercept chain.proceed()
                        val args = chain.args
                        val op = args.getOrNull(0) as? Int
                        val uid = args.getOrNull(1) as? Int
                        val pkg = args.getOrNull(2) as? String
                        val mode = if (op != null && uid != null && !pkg.isNullOrBlank()) {
                            FeaturePolicyEngine.appOpMode(
                                cfg,
                                PackageUser(pkg, userIdFromUid(uid)),
                                canonicalAppOp(op)
                            )
                        } else null
                        if (mode != null) mode else chain.proceed()
                    }
            }
            log(Log.INFO, "AppOps permission hooks installed: ${methods.size}")
        }.onFailure { log(Log.WARN, "AppOps hooks unavailable: $it"); throw it }
    }

    private fun installWakeLockHook(loader: ClassLoader, context: Context) {
        runCatching {
            val service = loader.loadClass("com.android.server.power.PowerManagerService")
            val acquireMethods = service.declaredMethods.filter {
                it.name == "acquireWakeLockInternal" && it.returnType == Void.TYPE &&
                    it.parameterTypes.firstOrNull()?.name == "android.os.IBinder"
            }
            if (acquireMethods.isEmpty()) error("PowerManagerService.acquireWakeLockInternal not found")

            acquireMethods.forEach { method ->
                method.isAccessible = true
                module.hook(method)
                    .setPriority(XposedInterface.PRIORITY_HIGHEST)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val cfg = currentFeatureConfig(context)
                        // This is a hot PowerManager path. If the feature is off,
                        // return to the original implementation without inspecting
                        // arguments, recording requests, or touching snapshot state.
                        if (!cfg.wakeLockEnabled) return@intercept chain.proceed()

                        val args = chain.args
                        val modern = args.getOrNull(2) is Int &&
                            args.getOrNull(3) is String && args.getOrNull(4) is String
                        val flags = args.getOrNull(if (modern) 2 else 1) as? Int
                        val tag = args.getOrNull(if (modern) 3 else 2) as? String
                        val pkg = args.getOrNull(if (modern) 4 else 3) as? String
                        val uid = args.getOrNull(if (modern) 7 else 6) as? Int

                        if (flags == null || tag.isNullOrBlank() ||
                            pkg.isNullOrBlank() || uid == null
                        ) {
                            return@intercept chain.proceed()
                        }

                        val userId = userIdFromUid(uid)
                        val packageRef = PackageUser(pkg, userId)
                        // Do not observe every application's wake-lock traffic.
                        // Only applications with an explicit wake-lock rule are
                        // relevant to this feature; all others pass through.
                        val hasPackageRules = cfg.wakeLockRules.containsKey(packageRef.key) ||
                            cfg.wakeLockRules.containsKey(packageRef.packageName)
                        if (!hasPackageRules) return@intercept chain.proceed()

                        val blocked = FeaturePolicyEngine.isWakeLockBlocked(
                            cfg, packageRef, tag, flags
                        )
                        if (blocked) {
                            recordWakeLockObservation(context, tag, flags, pkg, userId, blocked = true)
                            log(Log.INFO, "Blocked wake lock request: package=$pkg tag=$tag flags=0x${flags.toString(16)}")
                            null
                        } else {
                            val result = chain.proceed()
                            recordWakeLockObservation(context, tag, flags, pkg, userId, blocked = false)
                            result
                        }
                    }
            }
            log(
                Log.INFO,
                "Wake-lock request hooks installed: acquire=${acquireMethods.size}; " +
                    acquireMethods.joinToString { method ->
                        "${method.name}(${method.parameterTypes.joinToString { it.simpleName }})"
                    }
            )
        }.onFailure { log(Log.WARN, "Wake-lock hooks unavailable: $it"); throw it }
    }

    private fun recordWakeLockObservation(
        context: Context,
        tag: String,
        flags: Int,
        packageName: String,
        userId: Int,
        blocked: Boolean
    ) {
        val now = System.currentTimeMillis()
        synchronized(wakeLockStateLock) {
            val key = "$userId:$packageName:$flags:$tag"
            val previous = wakeLockObservations[key]
            wakeLockObservations[key] = WakeLockObservation(
                tag = tag,
                flags = flags,
                packageName = packageName,
                userId = userId,
                firstSeenAt = previous?.firstSeenAt ?: now,
                lastSeenAt = now,
                requestCount = ((previous?.requestCount ?: 0) + 1).coerceAtMost(Int.MAX_VALUE),
                blocked = blocked
            )
            trimWakeLockHistoryLocked()
        }
        scheduleWakeLockSnapshot(context)
    }

    private fun trimWakeLockHistoryLocked() {
        while (wakeLockObservations.size > 300) {
            val oldest = wakeLockObservations.values.minByOrNull { it.lastSeenAt } ?: break
            wakeLockObservations.remove(oldest.key)
        }
    }

    private fun scheduleWakeLockSnapshot(context: Context) {
        synchronized(wakeLockStateLock) {
            if (wakeLockSnapshotPending) return
            wakeLockSnapshotPending = true
        }
        featureWorkerHandler.postDelayed({
            val snapshot = synchronized(wakeLockStateLock) {
                wakeLockSnapshotPending = false
                wakeLockObservations.values.sortedByDescending { it.lastSeenAt }
            }
            runCatching {
                val extras = android.os.Bundle().apply {
                    putString("json", WakeLockObservationCodec.encode(snapshot))
                }
                val result = context.contentResolver.call(
                    ConfigStore.CONFIG_URI, "setWakeLockSnapshot", null, extras
                )
                check(result?.getBoolean("ok") == true) {
                    result?.getString("error") ?: "Unable to publish wake-lock snapshot"
                }
            }.onFailure { log(Log.WARN, "Unable to publish wake-lock snapshot: $it") }
        }, 1_000L)
    }

    private fun installTaskRemovalHook(loader: ClassLoader, context: Context?) {
        runCatching {
            val currentContext = context ?: getSystemContext()
            if (!taskCallbackInstalled && currentContext != null) {
                val existingAtm = findStartedSystemService(
                    loader, "com.android.server.wm.ActivityTaskManagerService\$Lifecycle"
                )
                if (existingAtm != null) {
                    runCatching { registerTaskCallback(existingAtm, loader, currentContext) }
                        .onFailure { log(Log.WARN, "Recent-task callback registration from SystemServiceManager failed: $it") }
                }
            }
            val lifecycleClass = ATMLifeCycleHelper.lifeCycleClass(loader)
            val onStartMethods = lifecycleClass.declaredMethods.filter {
                it.name == "onStart" && it.parameterTypes.isEmpty()
            }
            if (onStartMethods.isEmpty()) error("ActivityTaskManagerService.Lifecycle.onStart not found")
            onStartMethods.forEach { method ->
                if (!taskLifecycleHookInstalled) {
                    method.isAccessible = true
                    module.hook(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .intercept { chain ->
                            val result = chain.proceed()
                            if (!taskCallbackInstalled) {
                                val lifecycle = chain.thisObject
                                val service = runCatching {
                                    lifecycle?.let(ATMLifeCycleHelper::getService)
                                }.getOrNull()
                                val currentContext = context ?: getSystemContext()
                                if (service != null && currentContext != null) {
                                    runCatching { registerTaskCallback(service, loader, currentContext) }
                                        .onFailure { log(Log.WARN, "Recent-task callback registration from lifecycle failed: $it") }
                                }
                            }
                            result
                        }
                }
            }
            taskLifecycleHookInstalled = true
            val atmClass = loader.loadClass("com.android.server.wm.ActivityTaskManagerService")
            if (taskConstructorHooksInstalled) return@runCatching
            atmClass.declaredConstructors.forEach { constructor ->
                constructor.isAccessible = true
                module.hook(constructor)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val result = chain.proceed()
                        val instance = chain.thisObject
                        if (instance != null && !taskCallbackInstalled) {
                            val currentContext = context ?: getSystemContext()
                            if (currentContext != null) {
                                runCatching { registerTaskCallback(instance, loader, currentContext) }
                                    .onFailure { log(Log.WARN, "Recent-task callback registration deferred: $it") }
                            } else {
                                cleanupHandler.postDelayed({
                                    val retryContext = getSystemContext()
                                    if (retryContext != null && !taskCallbackInstalled) {
                                        runCatching { registerTaskCallback(instance, loader, retryContext) }
                                    }
                                }, 1_000L)
                            }
                        }
                        result
                    }
            }
            taskConstructorHooksInstalled = true
            log(Log.INFO, "ActivityTaskManager constructor hooks installed")
        }.onFailure { log(Log.WARN, "Task-removal hook unavailable: $it"); throw it }
    }

    private fun registerTaskCallback(atm: Any, loader: ClassLoader, context: Context) {
        val recentField = generateSequence(atm.javaClass as Class<*>?) { it.superclass }
            .mapNotNull { type -> runCatching { type.getDeclaredField("mRecentTasks") }.getOrNull() }
            .firstOrNull() ?: error("ActivityTaskManagerService.mRecentTasks not found")
        recentField.isAccessible = true
        val recentTasks = recentField.get(atm) ?: error("mRecentTasks is null")
        val callbackType = RecentTasksHelper.recentTaskCallbacksClass(loader)
        val callback = Proxy.newProxyInstance(callbackType.classLoader, arrayOf(callbackType)) { proxy, method, args ->
            when (method.name) {
                "onRecentTaskRemoved" -> {
                    val removedTask = args?.firstOrNull()
                    val wasTrimmed = args?.getOrNull(1) as? Boolean ?: false
                    val systemWillKillProcess = args?.getOrNull(2) as? Boolean ?: false
                    if (removedTask != null && !wasTrimmed && !systemWillKillProcess) {
                        featureWorkerHandler.post {
                            onRecentTaskRemoved(context, removedTask)
                        }
                    }
                    null
                }
                "toString" -> "ThanoxRecentTaskCallback"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.firstOrNull()
                else -> defaultValue(method.returnType)
            }
        }
        val register = recentTasks.javaClass.methods.firstOrNull {
            it.name == "registerCallback" && it.parameterTypes.size == 1 &&
                it.parameterTypes[0].isAssignableFrom(callbackType)
        } ?: recentTasks.javaClass.declaredMethods.firstOrNull {
            it.name == "registerCallback" && it.parameterTypes.size == 1
        } ?: error("RecentTasks.registerCallback not found")
        register.isAccessible = true
        register.invoke(recentTasks, callback)
        taskCallbackInstalled = true
        log(Log.INFO, "Recent-task removal callback registered")
    }

    private fun onRecentTaskRemoved(context: Context, task: Any?) {
        if (task == null) return
        runCatching {
            val taskInfo = task.toXTask()
            val intent = taskInfo.intent
            val pkg = intent.component?.packageName ?: intent.getPackage() ?: return
            val userId = taskInfo.userId
            val cfg = currentFeatureConfig(context)
            if (!cfg.taskCleanupEnabled ||
                (pkg !in cfg.taskCleanupPackages && "$userId:$pkg" !in cfg.taskCleanupPackages)
            ) return

            val notifications = if (cfg.taskSkipNotifications) activeNotificationKeys(context) else emptySet()
            if (cfg.taskSkipNotifications && notifications == null) return
            val audioUids = activeAudioFocusUids(context)
            if (cfg.taskSkipAudioFocus && audioUids == null) return
            val vpnUids = if (cfg.taskSkipVpn) activeVpnUids(context) else emptySet()
            if (cfg.taskSkipVpn && vpnUids == null) return
            val activityManager = context.getSystemService(ActivityManager::class.java) ?: return
            val remainingTasks = recentTaskKeys(context, listOf(userId)) ?: return
            val packageUid = packageUidForUser(context, pkg, userId) ?: return
            val process = activityManager.runningAppProcesses
                ?.firstOrNull { it.uid == packageUid }
            val state = FeaturePolicyEngine.CleanupContext(
                packageRef = PackageUser(pkg, userId),
                isForeground = process?.importance?.let {
                    it <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
                } == true,
                hasAudioFocus = packageUid in audioUids.orEmpty(),
                hasNotification = "$userId:$pkg" in notifications.orEmpty(),
                hasRecentTask = "$userId:$pkg" in remainingTasks,
                hasVpn = packageUid in vpnUids.orEmpty(),
                isSystemOrCritical = isSystemOrCritical(context, packageUid, pkg),
                hasForegroundService = process?.importance?.let { it <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE } == true
            )
            if (FeaturePolicyEngine.shouldRunTaskRemovalCleanup(cfg, state)) {
                forceStopPackage(pkg, userId)
                log(Log.INFO, "Task-removal cleanup requested for $pkg user=$userId")
            }
        }.onFailure { log(Log.WARN, "Task-removal cleanup failed safely: $it") }
    }

    private fun packageUidForUser(context: Context, packageName: String, userId: Int): Int? =
        runCatching {
            context.packageManager.javaClass.getMethod(
                "getPackageUidAsUser", String::class.java, Int::class.javaPrimitiveType
            ).invoke(context.packageManager, packageName, userId) as Int
        }.recoverCatching {
            if (userId == 0) context.packageManager.getPackageUid(packageName, 0)
            else throw IllegalStateException("PackageManager cannot resolve $packageName for user $userId")
        }.getOrNull()

    private fun stopServiceAsUser(context: Context, intent: Intent, userId: Int) {
        val userHandleClass = Class.forName("android.os.UserHandle")
        val userHandle = userHandleClass.getMethod("of", Int::class.javaPrimitiveType).invoke(null, userId)
        val method = Context::class.java.getDeclaredMethod("stopServiceAsUser", Intent::class.java, userHandleClass)
            .apply { isAccessible = true }
        method.invoke(context, intent, userHandle)
    }

    private fun forceStopPackage(packageName: String, userId: Int) {
        val service = Class.forName("android.app.ActivityManager")
            .getDeclaredMethod("getService").apply { isAccessible = true }.invoke(null)
            ?: error("ActivityManager service unavailable")
        val method = service.javaClass.methods.firstOrNull {
            it.name == "forceStopPackage" && it.parameterTypes.size == 2 &&
                it.parameterTypes[0] == String::class.java &&
                it.parameterTypes[1] == Int::class.javaPrimitiveType
        } ?: error("IActivityManager.forceStopPackage(String, int) unavailable")
        method.invoke(service, packageName, userId)
    }

    private fun canonicalAppOp(op: Int): Int = runCatching {
        val type = Class.forName("android.app.AppOpsManager")
        val method = type.getDeclaredMethod("opToSwitch", Int::class.javaPrimitiveType)
            .apply { isAccessible = true }
        (method.invoke(null, op) as Number).toInt()
    }.getOrDefault(op)

    private fun userIdFromUid(uid: Int): Int = uid / 100_000

    private fun defaultValue(type: Class<*>): Any? = when (type) {
        java.lang.Boolean.TYPE -> false
        java.lang.Byte.TYPE -> 0.toByte()
        java.lang.Short.TYPE -> 0.toShort()
        java.lang.Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        java.lang.Character.TYPE -> 0.toChar()
        else -> null
    }

    private fun registerBackgroundCleanupReceiver(context: Context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiveContext: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        cleanupRunnable?.let(cleanupHandler::removeCallbacks)
                        val cfg = currentFeatureConfig(context)
                        if (cfg.backgroundRunningEnabled) {
                            val work = Runnable {
                                featureWorkerHandler.post { runBackgroundCleanup(context) }
                            }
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
        }.onFailure { log(Log.WARN, "Unable to register screen state receiver: $it"); throw it }
    }

    private fun runBackgroundCleanup(context: Context, manualRequestId: Long? = null) {
        val cfg = currentFeatureConfig(context)
        val manual = manualRequestId != null

        fun finish(message: String) {
            log(if (manual && message.startsWith("一键清理失败")) Log.ERROR else Log.INFO, message)
            manualRequestId?.let { requestId -> publishCleanupStatus(context, requestId, message) }
        }

        if (!cfg.backgroundRunningEnabled && !manual) return

        try {
            val activityManager = context.getSystemService(ActivityManager::class.java)
                ?: error("ActivityManager unavailable")
            val notifications = if (cfg.skipNotifications) activeNotificationKeys(context) else emptySet()
            if (cfg.skipNotifications && notifications == null) {
                finish("一键清理未执行：无法读取通知状态，已按保护策略停止本次清理。")
                return
            }
            val recent = if (cfg.skipRecentTasks) recentTaskKeys(context, androidUserIds(context)) else emptySet()
            if (cfg.skipRecentTasks && recent == null) {
                finish("一键清理未执行：无法读取最近任务状态，已按保护策略停止本次清理。")
                return
            }
            val audioUids = activeAudioFocusUids(context)
            if (cfg.skipAudioFocus && audioUids == null) {
                finish("一键清理未执行：无法读取音频焦点状态，已按保护策略停止本次清理。")
                return
            }
            val vpnUids = if (cfg.skipVpn) activeVpnUids(context) else emptySet()
            if (cfg.skipVpn && vpnUids == null) {
                finish("一键清理未执行：无法读取 VPN 状态，已按保护策略停止本次清理。")
                return
            }

            val processes = activityManager.runningAppProcesses
            if (processes == null) {
                finish("一键清理未执行：系统未返回运行进程列表。")
                return
            }

            var candidates = 0
            var cleaned = 0
            var failed = 0
            val visited = HashSet<String>()
            processes.filter { it.uid >= 10_000 }.forEach { process ->
                val userId = userIdFromUid(process.uid)
                process.pkgList.orEmpty().forEach packageLoop@{ pkg ->
                    val key = "$userId:$pkg"
                    if (!visited.add(key)) return@packageLoop

                    val state = FeaturePolicyEngine.CleanupContext(
                        packageRef = PackageUser(pkg, userId),
                        isForeground = process.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE,
                        hasAudioFocus = process.uid in audioUids.orEmpty(),
                        hasNotification = "$userId:$pkg" in notifications.orEmpty(),
                        hasRecentTask = "$userId:$pkg" in recent.orEmpty(),
                        hasVpn = process.uid in vpnUids.orEmpty(),
                        isSystemOrCritical = isSystemOrCritical(context, process.uid, pkg),
                        hasForegroundService = process.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE
                    )
                    val eligible = FeaturePolicyEngine.shouldRunScreenOffCleanup(
                        cfg,
                        state,
                        includeUnselected = manual,
                        allowWhenFeatureDisabled = manual,
                        ignoreRecentTasks = manual
                    )
                    if (!eligible) return@packageLoop

                    candidates++
                    runCatching { forceStopPackage(pkg, userId) }
                        .onSuccess { cleaned++ }
                        .onFailure {
                            failed++
                            log(Log.WARN, "Unable to stop background app $key: $it")
                        }
                }
            }

            val message = if (manual) {
                "一键清理完成：符合条件 $candidates 个，已提交停止 $cleaned 个，失败 $failed 个。"
            } else {
                "息屏后台清理完成：已提交停止 $cleaned 个应用。"
            }
            finish(message)
        } catch (error: Throwable) {
            log(Log.ERROR, "Screen-off cleanup failed safely: $error")
            finish("一键清理失败：${error.javaClass.simpleName} ${error.message.orEmpty()}".trim())
        }
    }

    private fun publishCleanupStatus(context: Context, requestId: Long, message: String) {
        runCatching {
            val extras = android.os.Bundle().apply {
                putLong("requestId", requestId)
                putString("message", message)
            }
            val result = context.contentResolver.call(
                ConfigStore.CONFIG_URI, "setCleanupStatus", null, extras
            )
            check(result?.getBoolean("ok") == true) {
                result?.getString("error") ?: "Unable to publish cleanup result"
            }
        }.onFailure { log(Log.WARN, "Unable to publish one-time cleanup result: $it") }
    }

    private fun resolveAllUserIds(context: Context): List<Int> {
        val userIds = linkedSetOf(0)
        val loader = systemServerClassLoader ?: context.classLoader

        fun addIds(value: Any?) {
            when (value) {
                is IntArray -> value.filterTo(userIds) { it >= 0 }
                is Iterable<*> -> value.forEach { item ->
                    when (item) {
                        is Number -> item.toInt().takeIf { it >= 0 }?.let(userIds::add)
                        null -> Unit
                        else -> readIntField(item, "id")?.takeIf { it >= 0 }?.let(userIds::add)
                    }
                }
            }
        }

        var userManagerInternal: Any? = null
        runCatching {
            val localServices = loader.loadClass("com.android.server.LocalServices")
            val internalClass = loader.loadClass("com.android.server.pm.UserManagerInternal")
            val getService = localServices.getDeclaredMethod("getService", Class::class.java)
                .apply { isAccessible = true }
            userManagerInternal = getService.invoke(null, internalClass)
                ?: error("UserManagerInternal local service unavailable")
            val getUserIds = generateSequence(userManagerInternal!!.javaClass as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .firstOrNull { it.name == "getUserIds" && it.parameterTypes.isEmpty() }
                ?.apply { isAccessible = true }
                ?: error("UserManagerInternal.getUserIds unavailable")
            addIds(getUserIds.invoke(userManagerInternal))
            val getUsersMethods = generateSequence(userManagerInternal!!.javaClass as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .filter { method ->
                    method.name == "getUsers" &&
                        method.parameterTypes.all { it == Boolean::class.javaPrimitiveType } &&
                        method.parameterTypes.size in setOf(1, 3)
                }.distinctBy { it.toGenericString() }.toList()
            getUsersMethods.forEach { method ->
                runCatching {
                    method.isAccessible = true
                    val args = when (method.parameterTypes.size) {
                        1 -> arrayOf(false)
                        3 -> arrayOf(false, false, false)
                        else -> emptyArray<Boolean>()
                    }
                    addIds(method.invoke(userManagerInternal, *args))
                }.onFailure { error ->
                    log(Log.WARN, "UserManagerInternal getUsers failed: " + error)
                }
            }
        }.onFailure { log(Log.WARN, "UserManagerInternal user enumeration unavailable: $it") }

        if (userManagerInternal != null) {
            val getProfileIds = generateSequence(userManagerInternal!!.javaClass as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .firstOrNull { method ->
                    method.name == "getProfileIds" && method.parameterTypes.size == 2 &&
                        method.parameterTypes[0] == Int::class.javaPrimitiveType &&
                        method.parameterTypes[1] == Boolean::class.javaPrimitiveType
                }?.apply { isAccessible = true }
            if (getProfileIds != null) {
                userIds.toList().forEach { parentId ->
                    runCatching { addIds(getProfileIds.invoke(userManagerInternal, parentId, false)) }
                        .onFailure { log(Log.WARN, "Unable to enumerate profiles for user=$parentId: $it") }
                }
            } else {
                log(Log.WARN, "UserManagerInternal.getProfileIds(userId, enabledOnly) unavailable")
            }
        }

        runCatching {
            val userManager = context.getSystemService(android.os.UserManager::class.java)
                ?: error("UserManager unavailable")
            val getProfileIds = generateSequence(userManager.javaClass as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .firstOrNull { method ->
                    method.name == "getProfileIds" && method.parameterTypes.size == 2 &&
                        method.parameterTypes[0] == Int::class.javaPrimitiveType &&
                        method.parameterTypes[1] == Boolean::class.javaPrimitiveType
                }?.apply { isAccessible = true }
            val getUsersMethods = generateSequence(userManager.javaClass as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .filter { method ->
                    method.name == "getUsers" &&
                        (method.parameterTypes.isEmpty() ||
                            method.parameterTypes.all { it == Boolean::class.javaPrimitiveType } &&
                            method.parameterTypes.size in setOf(1, 3))
                }.distinctBy { it.toGenericString() }.toList()
            getUsersMethods.forEach { method ->
                runCatching {
                    method.isAccessible = true
                    val args = when (method.parameterTypes.size) {
                        1 -> arrayOf(false)
                        3 -> arrayOf(false, false, false)
                        else -> emptyArray<Boolean>()
                    }
                    addIds(method.invoke(userManager, *args))
                }.onFailure { error ->
                    log(Log.WARN, "UserManager getUsers failed: " + error)
                }
            }
            if (getProfileIds != null) {
                userIds.toList().forEach { parentId ->
                    runCatching { addIds(getProfileIds.invoke(userManager, parentId, false)) }
                        .onFailure { log(Log.WARN, "UserManager.getProfileIds failed for user=$parentId: $it") }
                }
            }
            val getProfiles = generateSequence(userManager.javaClass as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .firstOrNull { method ->
                    method.name == "getProfiles" && method.parameterTypes.size == 1 &&
                        method.parameterTypes[0] == Int::class.javaPrimitiveType
                }?.apply { isAccessible = true }
            if (getProfiles != null) {
                userIds.toList().forEach { parentId ->
                    runCatching { addIds(getProfiles.invoke(userManager, parentId)) }
                        .onFailure { log(Log.WARN, "UserManager.getProfiles failed for user=$parentId: $it") }
                }
            }
        }.onFailure { log(Log.WARN, "UserManager fallback enumeration unavailable: $it") }

        return userIds.sorted().also { ids ->
            log(Log.INFO, "Resolved Android users and profiles: $ids")
        }
    }

    private fun isSystemOrCritical(context: Context, uid: Int, packageName: String): Boolean {
        if (uid < 0 || uid % 100_000 < 10_000 || packageName in systemApps) return true
        return runCatching {
            val pm = context.packageManager
            val appInfoMethod = pm.javaClass.methods.firstOrNull {
                it.name == "getApplicationInfoAsUser" && it.parameterTypes.size == 3 &&
                    it.parameterTypes[0] == String::class.java &&
                    it.parameterTypes[1] == Int::class.javaPrimitiveType &&
                    it.parameterTypes[2] == Int::class.javaPrimitiveType
            }
            val info = appInfoMethod?.invoke(pm, packageName, 0, userIdFromUid(uid))
                as? ApplicationInfo
            if (info != null && info.flags and (
                    ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
                ) != 0
            ) return@runCatching true
            val packages = pm.getPackagesForUid(uid) ?: return@runCatching true
            packages.any { it in systemApps }
        }.getOrDefault(true)
    }

    private fun activeNotificationKeys(context: Context): Set<String>? = runCatching {
        val manager = context.getSystemService(NotificationManager::class.java)
            ?: error("NotificationManager unavailable")
        manager.activeNotifications.mapTo(hashSetOf()) { notification ->
            "${userIdFromUid(notification.uid)}:${notification.packageName}"
        }
    }.getOrNull()

    private fun androidUserIds(context: Context): List<Int> = resolveAllUserIds(context)

    private fun recentTaskKeys(context: Context, userIds: List<Int>): Set<String>? = runCatching {
        val service = Class.forName("android.app.ActivityManager")
            .getDeclaredMethod("getService").apply { isAccessible = true }.invoke(null)
            ?: error("ActivityManager service unavailable")
        val method = service.javaClass.methods.firstOrNull {
            it.name == "getRecentTasks" && it.parameterTypes.size == 3 &&
                it.parameterTypes.all { type -> type == Int::class.javaPrimitiveType }
        } ?: error("IActivityManager.getRecentTasks(maxNum, flags, userId) unavailable")
        val result = hashSetOf<String>()
        userIds.forEach { userId ->
            val response = method.invoke(service, 200, 0, userId)
                ?: error("Recent-task query returned null for user=$userId")
            val tasks = if (response is List<*>) response else {
                response.javaClass.getMethod("getList").invoke(response) as? List<*>
                    ?: error("Recent-task list unavailable for user=$userId")
            }
            tasks.forEach { task ->
                if (task == null) return@forEach
                val packageName = runCatching {
                    task.javaClass.getField("baseIntent").get(task) as? Intent
                }.getOrNull()?.let { intent ->
                    intent.component?.packageName ?: intent.getPackage()
                }
                if (!packageName.isNullOrBlank()) {
                    val taskUserId = readIntField(task, "userId")
                        ?: readIntField(task, "mUserId")
                        ?: userId
                    result += "$taskUserId:$packageName"
                }
            }
        }
        result
    }.getOrNull()

    private fun activeVpnUids(context: Context): Set<Int>? = runCatching {
        val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
            ?: error("ConnectivityManager unavailable")
        manager.allNetworks.mapNotNullTo(hashSetOf()) { network ->
            val capabilities = manager.getNetworkCapabilities(network) ?: return@mapNotNullTo null
            if (!capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN)) {
                null
            } else {
                val ownerUid = capabilities.javaClass.getMethod("getOwnerUid").invoke(capabilities) as? Int
                    ?: error("VPN owner UID unavailable")
                if (ownerUid < 0) error("VPN owner UID invalid")
                ownerUid
            }
        }
    }.getOrNull()

    private fun activeAudioFocusUids(context: Context): Set<Int>? = runCatching {
        val serviceManager = Class.forName("android.os.ServiceManager")
        val binder = serviceManager.getDeclaredMethod("getService", String::class.java)
            .invoke(null, "audio") ?: error("Audio service unavailable")
        val audioService = binder.javaClass.getMethod("queryLocalInterface", String::class.java)
            .invoke(binder, "android.media.IAudioService")
            ?: error("AudioService local interface unavailable")
        val focusField = generateSequence(audioService.javaClass as Class<*>?) { it.superclass }
            .flatMap { it.declaredFields.asSequence() }
            .firstOrNull { it.name == "mMediaFocusControl" || it.type.name.endsWith("MediaFocusControl") }
            ?: error("AudioService MediaFocusControl unavailable")
        focusField.isAccessible = true
        val focusController = focusField.get(audioService) ?: error("MediaFocusControl is null")
        val stackMethod = generateSequence(focusController.javaClass as Class<*>?) { it.superclass }
            .flatMap { it.declaredMethods.asSequence() }
            .firstOrNull { it.name == "getFocusStack" && it.parameterTypes.isEmpty() }
            ?.apply { isAccessible = true }
            ?: error("MediaFocusControl.getFocusStack unavailable")
        val stack = stackMethod.invoke(focusController) as? List<*>
            ?: error("Audio focus stack unavailable")
        if (stack.isEmpty()) return@runCatching emptySet()
        stack.mapNotNullTo(hashSetOf()) { owner ->
            if (owner == null) return@mapNotNullTo null
            val uidMethod = generateSequence(owner.javaClass as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .firstOrNull { it.name == "getClientUid" && it.parameterTypes.isEmpty() }
                ?.apply { isAccessible = true }
                ?: return@mapNotNullTo null
            (uidMethod.invoke(owner) as? Int)?.takeIf { it >= 0 }
        }
    }.getOrNull()

    private fun registerFeatureConfigObserver(context: Context) {
        runCatching {
            val observer = object : ContentObserver(cleanupHandler) {
                override fun onChange(selfChange: Boolean, uri: Uri?) {
                    reloadFeatureConfig(context)
                }
            }
            context.contentResolver.registerContentObserver(ConfigStore.CONFIG_URI, false, observer)
            reloadFeatureConfig(context)
        }.onFailure {
            log(Log.WARN, "Unable to observe feature config: $it")
            throw it
        }
    }

    private fun currentFeatureConfig(context: Context): ThanoxFeatureConfig = featureConfig.get()

    private fun reloadFeatureConfig(context: Context) {
        runCatching {
            val result = context.contentResolver.call(ConfigStore.CONFIG_URI, "getFeatureConfig", null, null)
            val next = ThanoxFeatureConfigCodec.decode(result?.getString("json"))
            featureConfig.set(next)
            featureConfigLoaded = true

            val requestId = next.manualCleanupRequestId
            if (requestId > 0L) {
                val status = context.contentResolver.call(ConfigStore.CONFIG_URI, "getCleanupStatus", null, null)
                val completedId = status?.getLong("requestId", 0L) ?: 0L
                val scheduled = manualCleanupRequestScheduled.get()
                if (requestId > completedId && requestId > scheduled &&
                    manualCleanupRequestScheduled.compareAndSet(scheduled, requestId)
                ) {
                    featureWorkerHandler.post {
                        runBackgroundCleanup(context, requestId)
                    }
                    log(Log.INFO, "Manual one-time cleanup queued: requestId=$requestId")
                }
            }
        }.onFailure { log(Log.WARN, "Feature config read failed; will retry: $it") }
    }

    private fun registerConfigObserver(context: Context) {
        runCatching {
            val observer = object : ContentObserver(cleanupHandler) {
                override fun onChange(selfChange: Boolean, uri: Uri?) {
                    reloadConfig(context)
                }
            }
            context.contentResolver.registerContentObserver(ConfigStore.CONFIG_URI, false, observer)
            reloadConfig(context)
        }.onFailure {
            log(Log.WARN, "Unable to register config observer: $it")
            throw it
        }
    }

    private fun currentConfig(context: Context): VisibilityConfig = config.get()

    private fun reloadConfig(context: Context) {
        runCatching {
            val result = context.contentResolver.call(ConfigStore.CONFIG_URI, "getConfig", null, null)
            val next = VisibilityConfigCodec.decode(result?.getString("json"))
            config.set(next)
            configLoaded = true
            visibilityHiddenTargets.clear()
            if (next.scope.isNotEmpty()) {
                systemServerClassLoader?.let { loader ->
                    installConfiguredVisibilityQueryHooks(loader, context)
                }
            }
            if (next.forceMountData) {
                systemServerClassLoader?.let { loader ->
                    installPlatformCompatHook(loader, context)
                }
            }
        }.onFailure {
            log(Log.WARN, "Configuration read failed; will retry: $it")
        }
    }

    private fun reportHookStatus(context: Context, active: Boolean, message: String) {
        runCatching {
            val extras = android.os.Bundle().apply {
                putBoolean("active", active)
                putString("message", message)
                putInt("versionCode", com.shellsin.applistvisibility.BuildConfig.VERSION_CODE)
            }
            context.contentResolver.call(ConfigStore.CONFIG_URI, "setHookStatus", null, extras)
        }.onFailure {
            log(Log.WARN, "Unable to report hook status: $it")
        }
    }

    private fun onFiltered(context: Context, caller: String, target: String, detailed: Boolean) {
        // Never call the config provider from PackageManager/AppOps hook callbacks:
        // provider access re-enters those services and can recurse indefinitely.
        val count = filterCount.incrementAndGet()
        val previous = lastLoggedCaller.getAndSet(caller)
        if (count % 100 == 0 || detailed || previous != caller) {
            log(if (detailed) Log.DEBUG else Log.INFO,
                "Filtered app visibility: caller=$caller target=$target count=$count")
        }
        if (count % 100 == 0 && filterCountPublicationPending.compareAndSet(false, true)) {
            cleanupHandler.post {
                try {
                    val extras = android.os.Bundle().apply { putInt("count", filterCount.get()) }
                    context.contentResolver.call(ConfigStore.CONFIG_URI, "setFilterCount", null, extras)
                } catch (error: Throwable) {
                    log(Log.WARN, "Unable to publish app visibility filter count: $error")
                } finally {
                    filterCountPublicationPending.set(false)
                }
            }
        }
    }

    private fun loadSystemApps(context: Context): Set<String> =
        runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getInstalledApplications(0)
                .filter {
                    it.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                }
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
