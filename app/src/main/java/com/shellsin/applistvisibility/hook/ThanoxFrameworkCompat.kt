package com.shellsin.applistvisibility.hook

import github.tornaco.android.thanos.services.patch.common.LocalServices
import github.tornaco.android.thanos.services.patch.common.LocalServicesHelper
import github.tornaco.android.thanos.services.patch.common.am.AMSLifeCycleHelper
import github.tornaco.android.thanos.services.patch.common.content.ContentServiceLifeCycleHelper
import github.tornaco.android.thanos.services.patch.common.wm.ATMLifeCycleHelper
import android.os.Process
import android.os.SystemClock
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * Reflection and system-server lifecycle compatibility helpers ported from the public
 * Thanox patch-common implementation:
 * - LocalServicesHelper
 * - LocalServices
 * - AMSLifeCycleHelper
 * - ATMLifeCycleHelper
 *
 * Implemented against LibXposed's current ClassLoader / XposedModule environment.
 */
internal object ThanoxFrameworkCompat {
    private val requiredBinderServices = listOf("package", "activity", "user", "appops")

    fun findField(type: Class<*>, name: String): Field? =
        generateSequence(type as Class<*>?) { it.superclass }
            .mapNotNull { current ->
                runCatching { current.getDeclaredField(name) }.getOrNull()
            }
            .firstOrNull()

    fun readField(instance: Any?, name: String): Any? {
        if (instance == null) return null
        val field = findField(instance.javaClass, name) ?: return null
        field.isAccessible = true
        return field.get(instance)
    }

    fun findNoArgMethod(type: Class<*>, name: String): Method? =
        generateSequence(type as Class<*>?) { it.superclass }
            .flatMap { it.declaredMethods.asSequence() }
            .firstOrNull { it.name == name && it.parameterTypes.isEmpty() }

    fun invokeNoArg(instance: Any?, name: String): Any? {
        if (instance == null) return null
        val method = findNoArgMethod(instance.javaClass, name) ?: return null
        method.isAccessible = true
        return method.invoke(instance)
    }

    fun localService(loader: ClassLoader, serviceClass: Class<*>): Any? =
        runCatching { LocalServicesHelper.getService(serviceClass, loader) }.getOrNull()

    /**
     * Mirrors Thanox's LocalServices scan: lifecycle instances live in
     * SystemServiceManager.mServices, rather than necessarily being registered
     * as ordinary LocalServices.
     */
    fun findStartedSystemService(
        loader: ClassLoader,
        lifecycleClassName: String,
        onError: (String) -> Unit = {}
    ): Any? = runCatching {
        val lifecycleType = loader.loadClass(lifecycleClassName)
        val lifecycle = LocalServices(loader).getServices().firstOrNull(lifecycleType::isInstance)
            ?: localService(loader, lifecycleType)
            ?: return@runCatching null
        val resolved = when {
            lifecycleClassName.contains("ActivityManagerService\\$Lifecycle") ->
                runCatching { AMSLifeCycleHelper.getService(lifecycle) }.getOrNull()
            lifecycleClassName.contains("ActivityTaskManagerService\\$Lifecycle") ->
                runCatching { ATMLifeCycleHelper.getService(lifecycle) }.getOrNull()
            lifecycleClassName.contains("ContentService\\$Lifecycle") ->
                runCatching { ContentServiceLifeCycleHelper.getService(lifecycle) }.getOrNull()
            else -> null
        }
        resolved ?: lifecycleService(lifecycle)
    }.onFailure {
        onError("Unable to discover $lifecycleClassName: $it")
    }.getOrNull()

    /**
     * Mirrors AMSLifeCycleHelper / ATMLifeCycleHelper. Android releases differ
     * between exposing getService() and retaining the service in mService.
     */
    fun lifecycleService(lifecycle: Any?): Any? {
        if (lifecycle == null) return null
        return runCatching { invokeNoArg(lifecycle, "getService") }.getOrNull()
            ?: runCatching { readField(lifecycle, "mService") }.getOrNull()
    }

    /**
     * Ports the system-ready gate used by the original Thanox hook entry:
     * wait until system_server, core binder services and ActivityManagerInternal
     * report readiness before installing feature hooks.
     */
    fun isSystemReady(loader: ClassLoader): Boolean = runCatching {
        val activityThread = loader.loadClass("android.app.ActivityThread")
        val isSystem = findNoArgMethod(activityThread, "isSystem")
            ?.let { method ->
                method.isAccessible = true
                method.invoke(null) as? Boolean
            } ?: (Process.myUid() == 1000)
        if (!isSystem) return@runCatching false

        val serviceManager = loader.loadClass("android.os.ServiceManager")
        val checkService = serviceManager.methods.firstOrNull {
            it.name == "checkService" && it.parameterTypes.contentEquals(arrayOf(String::class.java))
        } ?: serviceManager.methods.firstOrNull {
            it.name == "getService" && it.parameterTypes.contentEquals(arrayOf(String::class.java))
        } ?: return@runCatching false

        val bindersReady = requiredBinderServices.all { serviceName ->
            runCatching {
                checkService.isAccessible = true
                checkService.invoke(null, serviceName) != null
            }.getOrDefault(false)
        }
        if (!bindersReady) return@runCatching false

        val amInternalType = loader.loadClass("android.app.ActivityManagerInternal")
        val amInternal = localService(loader, amInternalType) ?: return@runCatching false
        val readyMethod = findNoArgMethod(amInternal.javaClass, "isSystemReady")
            ?: return@runCatching false
        readyMethod.isAccessible = true
        readyMethod.invoke(amInternal) == true
    }.getOrDefault(false)

    fun awaitSystemReady(
        loader: ClassLoader,
        timeoutMillis: Long = 180_000L,
        pollIntervalMillis: Long = 250L,
        onWait: (Long) -> Unit = {}
    ): Boolean {
        val startedAt = SystemClock.elapsedRealtime()
        var lastNotice = 0L
        while (SystemClock.elapsedRealtime() - startedAt < timeoutMillis) {
            if (isSystemReady(loader)) return true
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            if (elapsed - lastNotice >= 10_000L) {
                lastNotice = elapsed
                onWait(elapsed)
            }
            try {
                Thread.sleep(pollIntervalMillis)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return isSystemReady(loader)
    }
}
