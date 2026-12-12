package com.shellsin.applistvisibility

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process

class ConfigProvider : ContentProvider() {
    private fun preferences() = requireNotNull(context)
        .createDeviceProtectedStorageContext()
        .getSharedPreferences("app_list_visibility", Context.MODE_PRIVATE)

    private fun allowedCaller(): Boolean {
        val uid = Binder.getCallingUid()
        return uid == Process.myUid() || uid == 1000
    }

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (!allowedCaller()) return Bundle().apply { putString("error", "caller_not_allowed") }
        val prefs = preferences()
        return when (method) {
            "getConfig" -> Bundle().apply { putString("json", prefs.getString("config", null)) }
            "getFeatureConfig" -> Bundle().apply { putString("json", prefs.getString("feature_config", null)) }
            "getWakeLockSnapshot" -> Bundle().apply {
                putString("json", prefs.getString("wake_lock_snapshot", "[]"))
            }
            "getIdentitySnapshot" -> Bundle().apply {
                putString("json", prefs.getString("identity_snapshot", "{}"))
            }
            "setIdentitySnapshot" -> Bundle().apply {
                if (Binder.getCallingUid() != 1000) {
                    putString("error", "system_server_only")
                } else {
                    val json = extras?.getString("json")
                    if (json.isNullOrBlank()) {
                        putString("error", "empty_snapshot")
                    } else {
                        prefs.edit().putString("identity_snapshot", json).commit()
                        putBoolean("ok", true)
                    }
                }
            }
            "setWakeLockSnapshot" -> Bundle().apply {
                if (Binder.getCallingUid() != 1000) {
                    putString("error", "system_server_only")
                } else {
                    val json = extras?.getString("json")
                    if (json.isNullOrBlank()) {
                        putString("error", "empty_snapshot")
                    } else {
                        prefs.edit().putString("wake_lock_snapshot", json).apply()
                        putBoolean("ok", true)
                    }
                }
            }
            "setFeatureConfig" -> Bundle().apply {
                val json = extras?.getString("json")
                if (json.isNullOrBlank()) {
                    putString("error", "empty_config")
                } else {
                    prefs.edit().putString("feature_config", json).commit()
                    putBoolean("ok", true)
                }
            }
            "setHookStatus" -> Bundle().apply {
                prefs.edit()
                    .putBoolean("hook_active", extras?.getBoolean("active", false) ?: false)
                    .putString("hook_status_message", extras?.getString("message").orEmpty())
                    .putLong("hook_status_time", System.currentTimeMillis())
                    .commit()
                putBoolean("ok", true)
            }
            "setFilterCount" -> Bundle().apply {
                prefs.edit().putInt("filter_count", extras?.getInt("count", 0) ?: 0).apply()
                putBoolean("ok", true)
            }
            "appendLog" -> Bundle().apply {
                val previous = prefs.getString("logs", "").orEmpty()
                val line = extras?.getString("line").orEmpty()
                prefs.edit().putString("logs", (previous + line).takeLast(256 * 1024)).apply()
                putBoolean("ok", true)
            }
            else -> Bundle().apply { putString("error", "unknown_method") }
        }
    }

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(
        uri: Uri, values: ContentValues?, selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0
}
