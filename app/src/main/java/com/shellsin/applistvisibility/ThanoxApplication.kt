package com.shellsin.applistvisibility

import android.app.Application
import android.content.Context
import android.util.Log
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper

class ThanoxApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
            override fun onServiceBind(service: XposedService) {
                ThanoxRemoteConfig.attach(this@ThanoxApplication, service)
            }

            override fun onServiceDied(service: XposedService) {
                ThanoxRemoteConfig.detach(service)
            }
        })
    }
}

object ThanoxRemoteConfig {
    private const val PREFS = "app_list_visibility"
    private const val REMOTE_GROUP = "thanox"
    @Volatile private var service: XposedService? = null
    @Volatile private var pendingJson: String? = null

    fun isConnected(): Boolean = service != null

    fun attach(context: Context, connected: XposedService) {
        service = connected
        val stored = context.createDeviceProtectedStorageContext()
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("feature_config", null)
        val json = pendingJson ?: stored
        if (!json.isNullOrBlank()) publishTo(connected, json)
    }

    fun detach(disconnected: XposedService) {
        if (service === disconnected) service = null
    }

    fun publish(json: String) {
        pendingJson = json
        service?.let { publishTo(it, json) }
    }

    fun requestScope(packageName: String, onResult: (Boolean, String) -> Unit = { _, _ -> }) {
        val connected = service
        if (connected == null) {
            onResult(false, "LSPosed service is not connected")
            return
        }
        runCatching {
            connected.requestScope(listOf(packageName), object : XposedService.OnScopeEventListener {
                override fun onScopeRequestApproved(approved: List<String>) {
                    onResult(packageName in approved, if (packageName in approved) "作用域已授权" else "未获得作用域授权")
                }

                override fun onScopeRequestFailed(message: String) {
                    onResult(false, message)
                }
            })
        }.onFailure { onResult(false, it.message ?: "作用域请求失败") }
    }

    private fun publishTo(connected: XposedService, json: String) {
        runCatching {
            connected.getRemotePreferences(REMOTE_GROUP).edit()
                .putString("feature_config", json)
                .commit()
        }.onFailure { Log.w("ThanoxRemoteConfig", "Remote config publish failed", it) }
    }
}
