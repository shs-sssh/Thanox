package com.shellsin.applistvisibility.hook

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.shellsin.applistvisibility.ConfigStore
import com.shellsin.applistvisibility.VisibilityConfig
import com.shellsin.applistvisibility.VisibilityConfigCodec
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * ResolverActivity runs in the separate Android UI process. PackageManager sees
 * its system UID, so AppsFilter cannot infer which application launched the share
 * sheet. ResolverListController retains that original UID in mLaunchedFromUid.
 */
internal class ResolverActivityVisibilityHook(private val module: XposedModule) {
    private val config = AtomicReference<VisibilityConfig?>(null)
    private val systemApps = AtomicReference<Set<String>>(emptySet())
    private val observerRegistered = AtomicBoolean(false)
    private val lastLoggedCaller = AtomicReference<String?>(null)

    fun install(loader: ClassLoader) {
        val controller = loader.loadClass("com.android.internal.app.ResolverListController")
        val methods = generateSequence(controller as Class<*>?) { it.superclass }
            .flatMap { it.declaredMethods.asSequence() }
            .filter { method ->
                method.name in setOf(
                    "getResolversForIntent",
                    "getResolversForIntentAsUser",
                    "getResolversForIntentAsUserInternal"
                ) &&
                    java.util.List::class.java.isAssignableFrom(method.returnType) &&
                    !Modifier.isStatic(method.modifiers) &&
                    !Modifier.isAbstract(method.modifiers)
            }
            .distinctBy { it.toGenericString() }
            .toList()
        if (methods.isEmpty()) {
            error("ResolverListController query methods are unavailable")
        }

        methods.forEach { method ->
            method.isAccessible = true
            module.hook(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val result = chain.proceed()
                    runCatching {
                        filterResults(chain.thisObject, result)
                    }.onFailure {
                        Log.w(TAG, "Resolver result filtering failed open in ${method.name}", it)
                    }.getOrDefault(result)
                }
        }
        Log.i(TAG, "ResolverActivity visibility hooks installed: ${methods.size}")
    }

    private fun filterResults(controller: Any?, result: Any?): Any? {
        if (controller == null || result !is List<*> || result.isEmpty()) return result

        val callingUid = readIntField(controller, "mLaunchedFromUid") ?: return result
        if (callingUid < 10_000) return result

        val context = readField(controller, "mContext") as? Context ?: return result
        val cfg = currentConfig(context)
        if (cfg.scope.isEmpty()) return result

        val callerUserId = callingUid / 100_000
        val callers = runCatching {
            context.packageManager.getPackagesForUid(callingUid)?.filter { it.isNotBlank() }.orEmpty()
        }.getOrDefault(emptyList()).ifEmpty {
            listOfNotNull(readField(controller, "mReferrerPackage") as? String)
        }
        if (callers.isEmpty()) return result

        val knownSystemApps = currentSystemApps(context)
        val filtered = ArrayList<Any?>(result.size)
        var removed = 0

        result.forEach { item ->
            val resolveInfo = resolveInfoList(item)
            val hidden = resolveInfo.firstNotNullOfOrNull { info ->
                val activityInfo = info.activityInfo ?: return@firstNotNullOfOrNull null
                val target = activityInfo.packageName?.takeIf { it.isNotBlank() }
                    ?: return@firstNotNullOfOrNull null
                val targetUserId = readIntField(info, "targetUserId")
                    ?.takeIf { it >= 0 } ?: callerUserId
                callers.firstOrNull { caller ->
                    VisibilityConfigCodec.shouldHide(
                        cfg,
                        caller,
                        target,
                        knownSystemApps,
                        callerUserId,
                        targetUserId
                    )
                }?.let { caller -> caller to target }
            }
            if (hidden == null) {
                filtered += item
            } else {
                removed++
                val caller = hidden.first
                val target = hidden.second
                val previous = lastLoggedCaller.getAndSet(caller)
                if (cfg.detailLog || previous != caller) {
                    Log.i(TAG, "Filtered share/intent target: caller=$caller target=$target uid=$callingUid")
                }
            }
        }

        if (removed == 0) return result
        Log.i(TAG, "Filtered $removed ResolverActivity targets for uid=$callingUid")
        return filtered
    }

    private fun resolveInfoList(item: Any?): List<ResolveInfo> {
        if (item == null) return emptyList()
        if (item is ResolveInfo) return listOf(item)

        val countMethod = findNoArgMethod(item.javaClass, "getCount")
        val resolveMethod = generateSequence(item.javaClass as Class<*>?) { it.superclass }
            .flatMap { it.declaredMethods.asSequence() }
            .firstOrNull {
                it.name == "getResolveInfoAt" &&
                    it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            }
        if (countMethod != null && resolveMethod != null) {
            return runCatching {
                countMethod.isAccessible = true
                resolveMethod.isAccessible = true
                val count = (countMethod.invoke(item) as? Number)?.toInt() ?: 0
                buildList {
                    for (index in 0 until count.coerceAtMost(32)) {
                        (resolveMethod.invoke(item, index) as? ResolveInfo)?.let(::add)
                    }
                }
            }.getOrDefault(emptyList())
        }

        return readField(item, "resolveInfo") as? ResolveInfo
            ?.let(::listOf).orEmpty()
    }

    private fun currentConfig(context: Context): VisibilityConfig {
        config.get()?.let { return it }
        reloadConfig(context)
        registerObserver(context)
        return config.get() ?: VisibilityConfig()
    }

    private fun registerObserver(context: Context) {
        if (!observerRegistered.compareAndSet(false, true)) return
        runCatching {
            context.contentResolver.registerContentObserver(
                ConfigStore.CONFIG_URI,
                true,
                object : ContentObserver(Handler(Looper.getMainLooper())) {
                    override fun onChange(selfChange: Boolean) {
                        reloadConfig(context)
                    }
                }
            )
        }.onFailure {
            observerRegistered.set(false)
            Log.w(TAG, "Unable to observe hidden-app configuration", it)
        }
    }

    private fun reloadConfig(context: Context) {
        runCatching {
            val raw = context.contentResolver.call(
                ConfigStore.CONFIG_URI, "getConfig", null, null
            )?.getString("json")
            config.set(VisibilityConfigCodec.decode(raw))
        }.onFailure {
            Log.w(TAG, "Unable to reload hidden-app configuration", it)
        }
    }

    private fun currentSystemApps(context: Context): Set<String> {
        systemApps.get().takeIf { it.isNotEmpty() }?.let { return it }
        val loaded = runCatching {
            @Suppress("DEPRECATION")
            context.packageManager.getInstalledApplications(PackageManager.GET_META_DATA)
                .asSequence()
                .filter {
                    it.flags and (
                        ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
                    ) != 0
                }
                .map { it.packageName }
                .toSet()
        }.getOrDefault(emptySet())
        if (loaded.isNotEmpty()) systemApps.compareAndSet(systemApps.get(), loaded)
        return systemApps.get().ifEmpty { loaded }
    }

    private fun readIntField(instance: Any, name: String): Int? =
        (readField(instance, name) as? Number)?.toInt()

    private fun readField(instance: Any, name: String): Any? {
        val field: Field = generateSequence(instance.javaClass as Class<*>?) { it.superclass }
            .mapNotNull { type -> runCatching { type.getDeclaredField(name) }.getOrNull() }
            .firstOrNull() ?: return null
        return runCatching {
            field.isAccessible = true
            field.get(instance)
        }.getOrNull()
    }

    private fun findNoArgMethod(type: Class<*>, name: String) =
        generateSequence(type as Class<*>?) { it.superclass }
            .flatMap { it.declaredMethods.asSequence() }
            .firstOrNull { it.name == name && it.parameterTypes.isEmpty() }

    private companion object {
        const val TAG = "AppListVisibility-Resolver"
    }
}
