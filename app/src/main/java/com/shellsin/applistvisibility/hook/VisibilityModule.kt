package com.shellsin.applistvisibility.hook

import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import com.shellsin.applistvisibility.ThanoxFeatureConfigCodec
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam

class VisibilityModule : XposedModule() {
    override fun onModuleLoaded(param: ModuleLoadedParam) {
        log(Log.INFO, TAG, "Module loaded in ${param.processName}")
    }

    override fun onPackageLoaded(param: PackageLoadedParam) {
        val pkg = param.packageName
        if (pkg == "com.shellsin.applistvisibility") return
        runCatching {
            val json = getRemotePreferences("thanox").getString("feature_config", null)
            val config = ThanoxFeatureConfigCodec.decode(json)
            val userId = android.os.Process.myUid() / 100_000
            val packageKey = "$userId:$pkg"
            if (config.sensorOffEnabled &&
                (packageKey in config.sensorModes || pkg in config.sensorModes) ||
                config.privacyEnabled &&
                (packageKey in config.identityProfileByPackage || pkg in config.identityProfileByPackage) ||
                config.smartStandbyEnabled && config.standbyUnbindServices &&
                (packageKey in config.smartStandbyPackages || pkg in config.smartStandbyPackages)
            ) {
                AppProcessHooks(this, pkg, config).install(param.defaultClassLoader)
            }
        }.onFailure { log(Log.WARN, TAG, "App-process hook failed open for $pkg: $it") }
    }

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        log(Log.INFO, TAG, "system_server starting; API=$apiVersion")
        SystemServerHook(this).start(param.classLoader)
    }

    companion object {
        const val TAG = "AppListVisibility"
    }
}
