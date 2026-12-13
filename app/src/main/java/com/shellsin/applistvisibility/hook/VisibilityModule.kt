package com.shellsin.applistvisibility.hook

import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import com.shellsin.applistvisibility.ThanoxFeatureConfigCodec
import github.tornaco.android.thanos.services.xposed.XposedRuntime
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam

class VisibilityModule : XposedModule() {
    @Volatile
    private var systemServerProcess = false

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        systemServerProcess = param.isSystemServer
        XposedRuntime.init(LibXposed102Adapter(this), systemServerProcess)
        log(Log.INFO, TAG, "Module loaded in ${param.processName}; systemServer=$systemServerProcess")
    }

    override fun onPackageLoaded(param: PackageLoadedParam) {
        // Package callbacks may also arrive later in system_server. Do not reset
        // the process-wide Thanox runtime flag to false for those callbacks.
        XposedRuntime.init(LibXposed102Adapter(this), systemServerProcess)
        val pkg = param.packageName
        if (pkg == "com.shellsin.applistvisibility") return

        if (pkg == "android" || pkg == "com.android.intentresolver") {
            runCatching {
                ResolverActivityVisibilityHook(this).install(param.defaultClassLoader)
            }.onFailure {
                log(Log.ERROR, TAG, "Unable to initialize ResolverActivity app-list filtering in $pkg", it)
            }
        }

        runCatching {
            val json = getRemotePreferences("thanox").getString("feature_config", null)
            val config = ThanoxFeatureConfigCodec.decode(json)
            val userId = android.os.Process.myUid() / 100_000
            val packageKey = "$userId:$pkg"
            if (config.privacyEnabled &&
                (packageKey in config.identityProfileByPackage || pkg in config.identityProfileByPackage)
            ) {
                AppProcessHooks(this, pkg, config).install(param.defaultClassLoader)
            }
        }.onFailure { log(Log.WARN, TAG, "App-process hook failed open for $pkg: $it") }
    }

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        // This callback replaces the first package-load phase for system_server.
        // Initialize the compatibility adapter here as well so startup does not
        // depend on callback ordering.
        systemServerProcess = true
        XposedRuntime.init(LibXposed102Adapter(this), true)
        log(Log.INFO, TAG, "system_server starting; API=$apiVersion")
        runCatching { SystemServerHook(this).start(param.classLoader) }
            .onFailure { log(Log.ERROR, TAG, "Unable to initialize system_server hooks", it) }
    }

    companion object {
        const val TAG = "AppListVisibility"
    }
}
