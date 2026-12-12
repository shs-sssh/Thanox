package com.shellsin.applistvisibility

import android.content.Context
import android.net.Uri

object ConfigStore {
    const val AUTHORITY = "com.shellsin.applistvisibility.provider"
    val CONFIG_URI: Uri = Uri.parse("content://$AUTHORITY/config")
    private const val PREFS = "app_list_visibility"

    private fun prefs(context: Context) =
        context.createDeviceProtectedStorageContext()
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): VisibilityConfig =
        VisibilityConfigCodec.decode(prefs(context).getString("config", null))

    fun save(context: Context, config: VisibilityConfig) {
        check(prefs(context).edit()
            .putString("config", VisibilityConfigCodec.encode(config))
            .commit()) { "Unable to persist visibility configuration" }
        context.contentResolver.notifyChange(CONFIG_URI, null)
    }

    fun isHookActive(context: Context): Boolean {
        val values = prefs(context)
        val updatedAt = values.getLong("hook_status_time", 0L)
        return values.getBoolean("hook_active", false) &&
            updatedAt > 0L && System.currentTimeMillis() - updatedAt <= 120_000L
    }

    fun hookStatusMessage(context: Context): String =
        prefs(context).getString("hook_status_message", "").orEmpty()

    fun filterCount(context: Context): Int =
        prefs(context).getInt("filter_count", 0)

    fun readLogs(context: Context): String =
        prefs(context).getString("logs", "").orEmpty()

    fun clearLogs(context: Context) {
        prefs(context).edit().putString("logs", "").apply()
    }
}
