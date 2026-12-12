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

    override fun onPackageLoaded(param: PackageLoadedParam) {\n        val pkg = param.packageName\n        if (pkg == "com.shellsin.applistvisibility") return\n        runCatching {\n            val json = getRemotePreferences("thanox").getString("feature_config", null)\n            val config = ThanoxFeatureConfigCodec.decode(json)\n            if (config.sensorOffEnabled && pkg in config.sensorModes ||\n                config.privacyEnabled && pkg in config.identityProfileByPackage\n            ) {\n                AppProcessHooks(this, pkg, config).install(param.defaultClassLoader)\n            }\n        }.onFailure { log(Log.WARN, TAG, "App-process hook failed open for $pkg: $it") }\n    }\n\n    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        log(Log.INFO, TAG, "system_server starting; API=$apiVersion")
        SystemServerHook(this).start(param.classLoader)
    }

    companion object {
        const val TAG = "AppListVisibility"
    }
}
