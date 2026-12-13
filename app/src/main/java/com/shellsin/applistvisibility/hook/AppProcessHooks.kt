package com.shellsin.applistvisibility.hook

import android.os.Handler
import android.os.Looper
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.content.ServiceConnection
import android.provider.Settings
import android.telephony.TelephonyManager
import android.util.Log
import com.shellsin.applistvisibility.FeaturePolicyEngine
import com.shellsin.applistvisibility.ThanoxFeatureConfig
import com.shellsin.applistvisibility.ThanoxFeatureConfigCodec
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.ConcurrentHashMap

internal class AppProcessHooks(
    private val module: XposedModule,
    private val packageName: String,
    private val config: ThanoxFeatureConfig
) {
    private val recordedIdentityValues = ConcurrentHashMap<String, String>()
    private val privacyRecordTimes = ConcurrentHashMap<String, Long>()
    private val activeActivities = AtomicInteger(0)
    private val serviceBindings = Collections.synchronizedMap(IdentityHashMap<ServiceConnection, Context>())
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var pendingUnbind: Runnable? = null
    @Volatile private var cachedConfig: ThanoxFeatureConfig = config
    @Volatile private var lastConfigRefresh = 0L

    private fun currentConfig(): ThanoxFeatureConfig {
        val now = SystemClock.elapsedRealtime()
        if (now - lastConfigRefresh >= 2_000L) {
            synchronized(this) {
                if (now - lastConfigRefresh >= 2_000L) {
                    lastConfigRefresh = now
                    runCatching {
                        val raw = module.getRemotePreferences("thanox").getString("feature_config", null)
                        cachedConfig = ThanoxFeatureConfigCodec.decode(raw)
                    }.onFailure { log(Log.WARN, "Unable to refresh app policy: $it") }
                }
            }
        }
        return cachedConfig
    }

    fun install(loader: ClassLoader) {
        val userId = Process.myUid() / 100_000
        val packageKey = "$userId:$packageName"
        if (config.privacyEnabled &&
            (packageKey in config.identityProfileByPackage || packageName in config.identityProfileByPackage)
        ) installIdentityHooks(loader)
        if (config.sensorBlockEnabled) installSensorBlockHooks(loader)
    }


    private fun installSensorBlockHooks(loader: ClassLoader) {
        runCatching {
            val sensorManager = loader.loadClass("android.hardware.SensorManager")
            val sensorListener = loader.loadClass("android.hardware.SensorEventListener")
            val triggerListener = loader.loadClass("android.hardware.TriggerEventListener")
            val managerMethods = generateSequence(sensorManager as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .filterNot { java.lang.reflect.Modifier.isAbstract(it.modifiers) ||
                    java.lang.reflect.Modifier.isStatic(it.modifiers) }
                .distinctBy { it.toGenericString() }
                .filter { method ->
                    val p = method.parameterTypes
                    when (method.name) {
                        "registerListener" ->
                            method.returnType == Boolean::class.javaPrimitiveType &&
                                p.firstOrNull() == sensorListener
                        "requestTriggerSensor" ->
                            method.returnType == Boolean::class.javaPrimitiveType &&
                                p.firstOrNull() == triggerListener
                        "getDefaultSensor" ->
                            method.returnType.name == "android.hardware.Sensor"
                        "getSensorList", "getDynamicSensorList" ->
                            java.util.List::class.java.isAssignableFrom(method.returnType)
                        "getSensors" -> method.returnType == Int::class.javaPrimitiveType
                        else -> false
                    }
                }.toList()
            if (managerMethods.none { it.name == "registerListener" } ||
                managerMethods.none { it.name == "getSensorList" } ||
                managerMethods.none { it.name == "getDefaultSensor" }
            ) {
                error("Required public SensorManager APIs unavailable")
            }
            var hooked = 0
            managerMethods.forEach { method ->
                method.isAccessible = true
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        if (!FeaturePolicyEngine.shouldBlockSensors(
                                currentConfig(), com.shellsin.applistvisibility.PackageUser(
                                    packageName, Process.myUid() / 100_000
                                )
                            )
                        ) {
                            return@intercept chain.proceed()
                        }
                        when (method.name) {
                            "registerListener" -> {
                                if (chain.args.none { it is android.hardware.Sensor }) chain.proceed() else false
                            }
                            "requestTriggerSensor" -> false
                            "getDefaultSensor" -> null
                            "getSensorList", "getDynamicSensorList" ->
                                java.util.Collections.emptyList<Any>()
                            else -> chain.proceed()
                        }
                    }
                hooked++
            }
            val directChannel = loader.loadClass("android.hardware.SensorDirectChannel")
            val configure = directChannel.declaredMethods.firstOrNull {
                it.name == "configure" && it.returnType == Int::class.javaPrimitiveType &&
                    it.parameterTypes.size == 2 &&
                    it.parameterTypes[0].name == "android.hardware.Sensor" &&
                    it.parameterTypes[1] == Int::class.javaPrimitiveType
            }
            if (configure != null) {
                configure.isAccessible = true
                module.hook(configure)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val rate = chain.args.getOrNull(1) as? Int
                        if (rate == 0 || !FeaturePolicyEngine.shouldBlockSensors(
                                currentConfig(), com.shellsin.applistvisibility.PackageUser(
                                    packageName, Process.myUid() / 100_000
                                )
                            )
                        ) chain.proceed() else 0
                    }
                hooked++
            }
            log(Log.INFO, "Sensor access blocked for $packageName; hooked $hooked SensorManager/direct-channel methods")
        }.onFailure { log(Log.WARN, "Sensor blocking hooks unavailable for $packageName: $it") }
    }

    private fun installSmartStandbyHooks(loader: ClassLoader) {
        runCatching {
            val contextWrapper = loader.loadClass(ContextWrapper::class.java.name)
            contextWrapper.declaredMethods.filter { method ->
                method.name == "bindService" && method.returnType == Boolean::class.javaPrimitiveType &&
                    method.parameterTypes.any { ServiceConnection::class.java.isAssignableFrom(it) }
            }.forEach { method ->
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val result = chain.proceed()
                        if (result == true) {
                            val connection = chain.args.firstOrNull { it is ServiceConnection } as? ServiceConnection
                            val context = chain.thisObject as? Context
                            if (connection != null && context != null) serviceBindings[connection] = context
                        }
                        result
                    }
            }
            contextWrapper.declaredMethods.filter { method ->
                method.name == "unbindService" &&
                    method.parameterTypes.any { ServiceConnection::class.java.isAssignableFrom(it) }
            }.forEach { method ->
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val result = chain.proceed()
                        (chain.args.firstOrNull { it is ServiceConnection } as? ServiceConnection)?.let(serviceBindings::remove)
                        result
                    }
            }

            val activity = loader.loadClass(Activity::class.java.name)
            activity.declaredMethods.filter { it.name == "onStart" && it.parameterTypes.isEmpty() }
                .forEach { method ->
                    module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                        val result = chain.proceed()
                        activeActivities.incrementAndGet()
                        pendingUnbind?.let(mainHandler::removeCallbacks)
                        pendingUnbind = null
                        result
                    }
                }
            activity.declaredMethods.filter { it.name == "onStop" && it.parameterTypes.isEmpty() }
                .forEach { method ->
                    module.hook(method).setExceptionMode(ExceptionMode.PROTECTIVE).intercept { chain ->
                        val result = chain.proceed()
                        val remaining = activeActivities.updateAndGet { (it - 1).coerceAtLeast(0) }
                        if (remaining == 0) {
                            val work = Runnable { unbindStandbyServices() }
                            pendingUnbind = work
                            mainHandler.postDelayed(work, 1_000L)
                        }
                        result
                    }
                }
            log(Log.INFO, "Smart-standby service unbind hooks installed for $packageName")
        }.onFailure { log(Log.WARN, "Smart-standby service unbind hooks unavailable: $it") }
    }

    private fun unbindStandbyServices() {
        if (activeActivities.get() != 0 || serviceBindings.isEmpty()) return
        val entries = synchronized(serviceBindings) { serviceBindings.entries.map { it.key to it.value } }
        val context = entries.firstOrNull()?.second?.applicationContext ?: return
        if (config.standbyBypassNotifications) {
            val hasNotifications = runCatching {
                context.getSystemService(NotificationManager::class.java)?.activeNotifications?.isNotEmpty() == true
            }.getOrDefault(true)
            if (hasNotifications) return
        }
        var count = 0
        entries.forEach { (connection, boundContext) ->
            runCatching {
                boundContext.unbindService(connection)
                count++
            }.onFailure { serviceBindings.remove(connection) }
        }
        log(Log.INFO, "Smart standby unbound $count service connections for $packageName")
    }

    private fun resolveTelephonySlot(telephony: Any, args: Array<Any?>): Int {
        val explicitSlot = args.firstOrNull() as? Int
        if (explicitSlot != null) return explicitSlot
        return runCatching {
            val subId = telephony.javaClass.getMethod("getSubscriptionId").invoke(telephony) as? Int
                ?: return@runCatching 0
            val subscriptionManager = Class.forName("android.telephony.SubscriptionManager")
            val slotMethod = subscriptionManager.methods.firstOrNull {
                it.name == "getSlotIndex" && it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            } ?: subscriptionManager.methods.firstOrNull {
                it.name == "getPhoneId" && it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == Int::class.javaPrimitiveType
            } ?: return@runCatching 0
            (slotMethod.invoke(null, subId) as? Int) ?: 0
        }.getOrDefault(0)
    }

    private fun installIdentityHooks(loader: ClassLoader) {
        runCatching {
            val secure = loader.loadClass("android.provider.Settings\$Secure")
            val androidIdMethods = generateSequence(secure as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .filter { it.name == "getString" || it.name == "getStringForUser" }
                .filter { it.parameterTypes.size >= 2 && it.parameterTypes[1] == String::class.java }
                .toList()
            androidIdMethods.forEach { method ->
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val key = chain.getArg(1) as? String
                        val original = chain.proceed() as? String
                        if (key == Settings.Secure.ANDROID_ID) identity("android_id", original) else original
                    }
            }
        }.onFailure { log(Log.WARN, "Android ID hook unavailable: $it") }

        runCatching {
            val telephony = loader.loadClass(TelephonyManager::class.java.name)
            val fields = mapOf(
                "getDeviceId" to "device_id",
                "getImei" to "imei",
                "getMeid" to "meid",
                "getLine1Number" to "line1_number",
                "getSimSerialNumber" to "sim_serial",
                "getSimCountryIso" to "sim_country_iso",
                "getSimOperator" to "sim_operator",
                "getSimOperatorName" to "sim_operator_name",
                "getNetworkCountryIso" to "network_country_iso",
                "getNetworkOperator" to "network_operator",
                // Thanox's original TelephonyManager proxy also covers this
                // phoneId-specific accessor; it returns the same configured
                // network operator value as the subscription-based APIs.
                "getNetworkOperatorForPhone" to "network_operator",
                "getNetworkOperatorName" to "network_operator_name"
            )
            telephony.declaredMethods.filter { it.name in fields.keys && it.returnType == String::class.java }
                .forEach { method ->
                    module.hook(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .intercept { chain ->
                            val original = chain.proceed() as? String
                            val base = fields.getValue(method.name)
                            val slot = resolveTelephonySlot(chain.thisObject, chain.args.toTypedArray())
                            val key = when (base) {
                                "imei" -> "imei_${slot.coerceIn(0, 2)}"
                                "meid" -> "meid_${slot.coerceIn(0, 2)}"
                                "network_operator" -> "network_operator"
                                else -> base
                            }
                            identity(key, original) ?: original
                        }
                }
            log(Log.INFO, "Identity hooks installed for $packageName")
        }.onFailure { log(Log.WARN, "Telephony identity hooks unavailable: $it") }

        runCatching {
            val systemProperties = loader.loadClass("android.os.SystemProperties")
            systemProperties.declaredMethods.filter { method ->
                method.name == "get" && method.returnType == String::class.java &&
                    method.parameterTypes.firstOrNull() == String::class.java
            }.forEach { method ->
                module.hook(method)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain ->
                        val key = chain.args.firstOrNull() as? String
                        val original = chain.proceed() as? String
                        val field = when (key) {
                            "ro.serialno", "ro.boot.serialno" -> "serial"
                            "gsm.sim.operator.iso-country" -> "sim_country_iso"
                            "gsm.sim.operator.numeric" -> "sim_operator"
                            "gsm.sim.operator.alpha" -> "sim_operator_name"
                            "gsm.operator.numeric" -> "network_operator"
                            "gsm.operator.alpha" -> "network_operator_name"
                            "gsm.operator.iso-country" -> "network_country_iso"
                            else -> null
                        }
                        if (field == null) original else identity(field, original) ?: original
                    }
            }
            log(Log.INFO, "Device serial and telephony system-property identity hooks installed for $packageName")
        }.onFailure { log(Log.WARN, "System-property identity hooks unavailable: $it") }
    }

    private fun identity(field: String, original: String?): String? {
        if (!original.isNullOrBlank()) recordIdentityOriginal(field, original)
        val value = FeaturePolicyEngine.identityValue(
            currentConfig(), packageName, Process.myUid() / 100_000, field, original
        )
        if (value != original && value != null) recordPrivacyUse(field)
        return value
    }

    private fun recordPrivacyUse(field: String) {
        val now = SystemClock.elapsedRealtime()
        val previous = privacyRecordTimes[field]
        if (previous != null && now - previous < 5_000L) return
        privacyRecordTimes[field] = now
        runCatching {
            val activityThread = Class.forName("android.app.ActivityThread")
            val context = activityThread.getMethod("currentApplication").invoke(null) as? Context
                ?: return
            val extras = Bundle().apply {
                putString("packageName", packageName)
                putString("field", field)
            }
            val uri = Uri.parse("content://com.shellsin.applistvisibility.provider/config")
            context.contentResolver.call(uri, "recordPrivacyUse", null, extras)
            val userId = Process.myUid() / 100_000
            val profileId = config.identityProfileByPackage["$userId:$packageName"]
                ?: config.identityProfileByPackage[packageName]
            val showNotification = config.identityProfiles.firstOrNull { it.id == profileId }?.showN == true
            if (showNotification) {
                val manager = context.getSystemService(NotificationManager::class.java) ?: return
                val channelId = "thanox_identity_access"
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                    manager.createNotificationChannel(
                        NotificationChannel(
                            channelId,
                            "隐匿访问提醒",
                            NotificationManager.IMPORTANCE_LOW
                        ).apply { description = "应用读取已由隐匿配置替换的设备身份信息时提醒" }
                    )
                }
                val notification = Notification.Builder(context, channelId)
                    .setSmallIcon(android.R.drawable.ic_lock_lock)
                    .setContentTitle("已替换设备身份信息")
                    .setContentText("$packageName 读取了 ${identityFieldLabel(field)}，已返回配置值")
                    .setAutoCancel(true)
                    .build()
                manager.notify(
                    "thanox-identity-$packageName",
                    31 * packageName.hashCode() + field.hashCode(),
                    notification
                )
            }
        }.onFailure { log(Log.WARN, "Unable to record privacy access for $packageName/$field: $it") }
    }

    private fun identityFieldLabel(field: String): String = when (field) {
        "serial" -> "设备序列号"
        "device_id" -> "Device ID"
        "android_id" -> "Android ID"
        "line1_number" -> "本机号码"
        "sim_serial" -> "SIM 序列号"
        "sim_country_iso" -> "SIM 国家代码"
        "sim_operator" -> "SIM 运营商代码"
        "sim_operator_name" -> "SIM 运营商名称"
        "network_country_iso" -> "网络国家代码"
        "network_operator" -> "网络运营商代码"
        "network_operator_name" -> "网络运营商名称"
        else -> field.uppercase()
    }

    private fun recordIdentityOriginal(field: String, value: String) {
        if (recordedIdentityValues.put(field, value) == value) return
        runCatching {
            val activityThread = Class.forName("android.app.ActivityThread")
            val context = activityThread.getMethod("currentApplication").invoke(null) as? Context
                ?: return
            val extras = Bundle().apply {
                putString("packageName", packageName)
                putString("field", field)
                putString("value", value)
            }
            val uri = Uri.parse("content://com.shellsin.applistvisibility.provider/config")
            val result = context.contentResolver.call(uri, "recordIdentityValue", null, extras)
            check(result?.getBoolean("ok") == true) { result?.getString("error") ?: "recording rejected" }
        }.onFailure {
            recordedIdentityValues.remove(field, value)
            log(Log.WARN, "Unable to record original $field for $packageName: $it")
        }
    }

    private fun log(priority: Int, message: String) {
        module.log(priority, "ThanoxAppHook", message)
    }
}
