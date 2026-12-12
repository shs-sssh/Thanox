package com.shellsin.applistvisibility.hook

import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam

class VisibilityModule : XposedModule() {
    override fun onModuleLoaded(param: ModuleLoadedParam) {
        log(Log.INFO, TAG, "Module loaded in ${param.processName}")
        if (param.processName != "system_server") detach()
    }

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        log(Log.INFO, TAG, "system_server starting; API=$apiVersion")
        SystemServerHook(this).start(param.classLoader)
    }

    companion object {
        const val TAG = "AppListVisibility"
    }
}
