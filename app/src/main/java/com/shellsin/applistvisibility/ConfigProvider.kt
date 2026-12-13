package com.shellsin.applistvisibility

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import org.json.JSONArray
import org.json.JSONObject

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
        if (!allowedCaller() && method !in setOf("recordIdentityValue", "recordPrivacyUse")) {
            return Bundle().apply { putString("error", "caller_not_allowed") }
        }
        val prefs = preferences()
        return when (method) {
            "getConfig" -> Bundle().apply { putString("json", prefs.getString("config", null)) }
            "getFeatureConfig" -> Bundle().apply { putString("json", prefs.getString("feature_config", null)) }
            "getWakeLockSnapshot" -> Bundle().apply {
                putString("json", prefs.getString("wake_lock_snapshot", "[]"))
            }
            "recordIdentityValue" -> Bundle().apply {
                val callerUid = Binder.getCallingUid()
                val packageName = extras?.getString("packageName").orEmpty()
                val field = extras?.getString("field").orEmpty()
                val value = extras?.getString("value").orEmpty()
                val validFields = setOf(
                    "serial", "device_id", "android_id", "line1_number", "sim_serial",
                    "sim_country_iso", "sim_operator", "sim_operator_name",
                    "network_country_iso", "network_operator", "network_operator_name",
                    "imei_0", "imei_1", "imei_2", "meid_0", "meid_1", "meid_2"
                )
                val verified = runCatching {
                    require(callerUid >= 10_000)
                    require(packageName.isNotBlank() && field in validFields && value.isNotBlank())
                    requireNotNull(requireNotNull(context).getSystemService(android.app.AppOpsManager::class.java))
                        .checkPackage(callerUid, packageName)
                }.isSuccess
                if (!verified) {
                    putString("error", "identity_caller_or_value_invalid")
                } else {
                    val snapshot = runCatching {
                        JSONObject(prefs.getString("identity_snapshot", "{}"))
                    }.getOrDefault(JSONObject())
                    snapshot.put("${callerUid / 100_000}:$packageName:$field", value)
                    check(prefs.edit().putString("identity_snapshot", snapshot.toString()).commit())
                    putBoolean("ok", true)
                }
            }
            "recordPrivacyUse" -> Bundle().apply {
                val callerUid = Binder.getCallingUid()
                val packageName = extras?.getString("packageName").orEmpty()
                val field = extras?.getString("field").orEmpty()
                val verified = runCatching {
                    require(callerUid >= 10_000)
                    require(packageName.isNotBlank() && field.isNotBlank())
                    requireNotNull(requireNotNull(context).getSystemService(android.app.AppOpsManager::class.java))
                        .checkPackage(callerUid, packageName)
                }.isSuccess
                if (!verified) {
                    putString("error", "privacy_record_caller_invalid")
                } else {
                    val config = ThanoxFeatureConfigCodec.decode(prefs.getString("feature_config", null))
                    val profileId = config.identityProfileByPackage["${callerUid / 100_000}:$packageName"]
                        ?: config.identityProfileByPackage[packageName]
                    val profile = config.identityProfiles.firstOrNull { it.id == profileId }
                    val records = runCatching {
                        JSONArray(prefs.getString("privacy_cheat_records", "[]"))
                    }.getOrDefault(JSONArray())
                    records.put(
                        JSONObject()
                            .put("packageName", packageName)
                            .put("userId", callerUid / 100_000)
                            .put("field", field)
                            .put("timeMills", System.currentTimeMillis())
                    )
                    while (records.length() > 500) records.remove(0)
                    check(prefs.edit().putString("privacy_cheat_records", records.toString()).commit())

                    if (profile?.showN == true) {
                        runCatching {
                            val notificationContext = requireNotNull(context)
                            val notificationManager = requireNotNull(
                                notificationContext.getSystemService(NotificationManager::class.java)
                            )
                            val channelId = "identity_privacy_access"
                            if (android.os.Build.VERSION.SDK_INT >= 26) {
                                notificationManager.createNotificationChannel(
                                    NotificationChannel(
                                        channelId,
                                        "隐匿访问通知",
                                        NotificationManager.IMPORTANCE_LOW
                                    )
                                )
                            }
                            val notificationBuilder = if (android.os.Build.VERSION.SDK_INT >= 26) {
                                Notification.Builder(notificationContext, channelId)
                            } else {
                                Notification.Builder(notificationContext)
                            }
                            val notification = notificationBuilder
                                .setSmallIcon(android.R.drawable.stat_notify_more)
                                .setContentTitle("隐匿访问已生效")
                                .setContentText("$packageName 读取了 $field")
                                .setAutoCancel(true)
                                .build()
                            notificationManager.notify(
                                "$packageName:$field",
                                (packageName + field).hashCode(),
                                notification
                            )
                        }
                    }
                    putBoolean("ok", true)
                }
            }
            "getPrivacyCheatRecords" -> Bundle().apply {
                putString("json", prefs.getString("privacy_cheat_records", "[]"))
            }
            "clearPrivacyCheatRecords" -> Bundle().apply {
                check(prefs.edit().putString("privacy_cheat_records", "[]").commit())
                putBoolean("ok", true)
            }
            "getInstalledAppsSnapshot" -> Bundle().apply {
                putString("json", prefs.getString("installed_apps_snapshot", "[]"))
            }
            "getInstalledAppsSnapshotStatus" -> Bundle().apply {
                putIntegerArrayList("userIds", ArrayList(
                    prefs.getStringSet("installed_apps_user_ids", emptySet()).orEmpty()
                        .mapNotNull { it.toIntOrNull() }.sorted()
                ))
                putIntegerArrayList("failedUserIds", ArrayList(
                    prefs.getStringSet("installed_apps_failed_user_ids", emptySet()).orEmpty()
                        .mapNotNull { it.toIntOrNull() }.sorted()
                ))
                putString("userLabelsJson", prefs.getString("installed_apps_user_labels", "{}"))
            }
            "setInstalledAppsSnapshot" -> Bundle().apply {
                if (Binder.getCallingUid() != 1000) {
                    putString("error", "system_server_only")
                } else {
                    val json = extras?.getString("json")
                    if (json.isNullOrBlank()) {
                        putString("error", "empty_snapshot")
                    } else {
                        val userIds = extras?.getIntegerArrayList("userIds").orEmpty()
                            .map { it.toString() }.toSet()
                        val failedUserIds = extras?.getIntegerArrayList("failedUserIds").orEmpty()
                            .map { it.toString() }.toSet()
                        val userLabelsJson = extras?.getString("userLabelsJson").orEmpty()
                            .ifBlank { "{}" }
                        // This is a rebuildable UI cache, not authoritative config.
                        // Avoid synchronous disk I/O on the provider Binder thread when
                        // uninstall/update broadcasts trigger a full snapshot refresh.
                        prefs.edit()
                            .putString("installed_apps_snapshot", json)
                            .putStringSet("installed_apps_user_ids", userIds)
                            .putStringSet("installed_apps_failed_user_ids", failedUserIds)
                            .putString("installed_apps_user_labels", userLabelsJson)
                            .apply()
                        requireNotNull(context).contentResolver.notifyChange(ConfigStore.CONFIG_URI, null)
                        putBoolean("ok", true)
                    }
                }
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
                    .putInt("hook_version_code", extras?.getInt("versionCode", 0) ?: 0)
                    .putLong("hook_status_time", System.currentTimeMillis())
                    .commit()
                putBoolean("ok", true)
            }
            "getCleanupStatus" -> Bundle().apply {
                putLong("requestId", prefs.getLong("last_cleanup_request_id", 0L))
                putString("message", prefs.getString("last_cleanup_message", "").orEmpty())
                putLong("time", prefs.getLong("last_cleanup_time", 0L))
            }
            "setCleanupStatus" -> Bundle().apply {
                if (Binder.getCallingUid() != 1000) {
                    putString("error", "system_server_only")
                } else {
                    val requestId = extras?.getLong("requestId", 0L) ?: 0L
                    val message = extras?.getString("message").orEmpty()
                    if (requestId <= 0L || message.isBlank()) {
                        putString("error", "invalid_cleanup_status")
                    } else {
                        val previous = prefs.getLong("last_cleanup_request_id", 0L)
                        if (requestId >= previous) {
                            check(prefs.edit()
                                .putLong("last_cleanup_request_id", requestId)
                                .putString("last_cleanup_message", message)
                                .putLong("last_cleanup_time", System.currentTimeMillis())
                                .commit())
                        }
                        putBoolean("ok", true)
                    }
                }
            }
            "getFilterCount" -> Bundle().apply {
                putInt("count", prefs.getInt("filter_count", 0))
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
