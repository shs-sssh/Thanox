package com.shellsin.applistvisibility.hook

import android.os.SystemClock
import android.provider.Settings
import android.telephony.TelephonyManager
import android.util.Log
import com.shellsin.applistvisibility.FeaturePolicyEngine
import com.shellsin.applistvisibility.ThanoxFeatureConfig
import io.github.libxposed.api.XposedInterface.ExceptionMode
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method

internal class AppProcessHooks(
    private val module: XposedModule,
    private val packageName: String,
    private val config: ThanoxFeatureConfig
) {
    private val processStart = SystemClock.elapsedRealtime()

    fun install(loader: ClassLoader) {
        if (config.sensorOffEnabled && packageName in config.sensorModes) installSensorHooks(loader)
        if (config.privacyEnabled && packageName in config.identityProfileByPackage) installIdentityHooks(loader)
    }

    private fun installSensorHooks(loader: ClassLoader) {
        runCatching {
            val sensorManager = loader.loadClass("android.hardware.SensorManager")
            val methods = sensorManager.declaredMethods.filter { method ->
                method.name == "registerListener" && method.parameterTypes.size >= 3 &&
                    method.parameterTypes[0].name == "android.hardware.SensorEventListener" &&
                    method.parameterTypes[1].name == "android.hardware.Sensor"
            }
            methods.forEach(::hookSensorMethod)
            sensorManager.declaredMethods.filter { method ->
                method.name == "requestTriggerSensor" && method.parameterTypes.size == 2
            }.forEach(::hookSensorMethod)
            log(Log.INFO, "Sensor hooks installed for $packageName (${methods.size} register overloads)")
        }.onFailure { log(Log.WARN, "Sensor hook install failed open: $it") }
    }

    private fun hookSensorMethod(method: Method) {
        runCatching {
            module.hook(method)
                .setExceptionMode(ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val elapsed = SystemClock.elapsedRealtime() - processStart
                    if (FeaturePolicyEngine.shouldBlockSensor(config, packageName, elapsed)) false
                    else chain.proceed()
                }
        }.onFailure { log(Log.WARN, "Unable to hook sensor method ${method.name}: $it") }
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
                "getNetworkOperatorName" to "network_operator_name"
            )
            telephony.declaredMethods.filter { it.name in fields.keys && it.returnType == String::class.java }
                .forEach { method ->
                    module.hook(method)
                        .setExceptionMode(ExceptionMode.PROTECTIVE)
                        .intercept { chain ->
                            val original = chain.proceed() as? String
                            val base = fields.getValue(method.name)
                            val slot = (chain.args.firstOrNull() as? Int) ?: 0
                            val key = when (base) {
                                "imei" -> "imei_${slot.coerceIn(0, 2)}"
                                "meid" -> "meid_${slot.coerceIn(0, 2)}"
                                else -> base
                            }
                            identity(key, original) ?: original
                        }
                }
            log(Log.INFO, "Identity hooks installed for $packageName")
        }.onFailure { log(Log.WARN, "Telephony identity hooks unavailable: $it") }

        runCatching {
            val build = loader.loadClass("android.os.Build")
            val serial = build.declaredMethods.firstOrNull { it.name == "getSerial" && it.parameterTypes.isEmpty() }
            if (serial != null) {
                module.hook(serial)
                    .setExceptionMode(ExceptionMode.PROTECTIVE)
                    .intercept { chain -> identity("device_id", chain.proceed() as? String) }
            }
        }.onFailure { log(Log.WARN, "Build serial hook unavailable: $it") }
    }

    private fun identity(field: String, original: String?): String? =
        FeaturePolicyEngine.identityValue(config, packageName, field, original)

    private fun log(priority: Int, message: String) {
        module.log(priority, "ThanoxAppHook", message)
    }
}
