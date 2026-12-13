package com.shellsin.applistvisibility

import android.content.Context
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject

data class InstalledAppsSnapshotStatus(
    val userIds: List<Int> = emptyList(),
    val failedUserIds: List<Int> = emptyList(),
    val userLabels: Map<Int, String> = emptyMap()
)
data class InstalledAppSnapshot(
    val packageName: String,
    val label: String,
    val uid: Int,
    val userId: Int,
    val system: Boolean
) {
    val key: String get() = "$userId:$packageName"
}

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

    fun installedApps(context: Context): List<InstalledAppSnapshot> {
        val raw = runCatching {
            context.contentResolver.call(CONFIG_URI, "getInstalledAppsSnapshot", null, null)
                ?.getString("json")
        }.getOrNull() ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (index in 0 until array.length()) {
                    val row = array.optJSONObject(index) ?: continue
                    val packageName = row.optString("packageName")
                    if (packageName.isBlank()) continue
                    val uid = row.optInt("uid", -1)
                    if (uid < 0) continue
                    add(
                        InstalledAppSnapshot(
                            packageName = packageName,
                            label = row.optString("label", packageName).ifBlank { packageName },
                            uid = uid,
                            userId = row.optInt("userId", uid / 100_000),
                            system = row.optBoolean("system", false)
                        )
                    )
                }
            }.distinctBy { it.key }.sortedWith(compareBy<InstalledAppSnapshot>({ it.userId }, { it.label.lowercase() }))
        }.getOrDefault(emptyList())
    }

    fun installedAppsStatus(context: Context): InstalledAppsSnapshotStatus =
        runCatching {
            val result = context.contentResolver.call(
                CONFIG_URI, "getInstalledAppsSnapshotStatus", null, null
            ) ?: return@runCatching InstalledAppsSnapshotStatus()
            val labels = runCatching {
                val json = JSONObject(result.getString("userLabelsJson").orEmpty())
                buildMap {
                    json.keys().forEach { key ->
                        key.toIntOrNull()?.let { id -> put(id, json.optString(key, "用户 $id")) }
                    }
                }
            }.getOrDefault(emptyMap())
            InstalledAppsSnapshotStatus(
                userIds = result.getIntegerArrayList("userIds").orEmpty().distinct().sorted(),
                failedUserIds = result.getIntegerArrayList("failedUserIds").orEmpty().distinct().sorted(),
                userLabels = labels
            )
        }.getOrDefault(InstalledAppsSnapshotStatus())

    fun isHookActive(context: Context): Boolean {
        val store = prefs(context)
        val loadedVersion = store.getInt("hook_version_code", 0)
        val reportedAt = store.getLong("hook_status_time", 0L)
        return store.getBoolean("hook_active", false) &&
            loadedVersion == BuildConfig.VERSION_CODE &&
            reportedAt > 0L &&
            System.currentTimeMillis() - reportedAt < 120_000L
    }

    fun hookStatusMessage(context: Context): String {
        val store = prefs(context)
        val loadedVersion = store.getInt("hook_version_code", 0)
        if (loadedVersion != BuildConfig.VERSION_CODE) {
            return if (loadedVersion > 0) {
                "模块已更新至 v${BuildConfig.VERSION_NAME}，system_server 仍加载 v$loadedVersion；需要重新加载 system_server Hook（重启或 LSPosed 软重启）。仅修改规则无需重启。"
            } else {
                "尚未确认当前版本 Hook 已加载；安装或更新模块后，需要重新加载 system_server（重启或 LSPosed 软重启）。"
            }
        }
        val reportedAt = store.getLong("hook_status_time", 0L)
        if (reportedAt == 0L || System.currentTimeMillis() - reportedAt >= 120_000L) {
            return "system_server Hook 状态已过期，尚未收到当前系统进程的最新状态。"
        }
        return store.getString("hook_status_message", "").orEmpty()
    }

    fun filterCount(context: Context): Int =
        prefs(context).getInt("filter_count", 0)

    fun readLogs(context: Context): String =
        prefs(context).getString("logs", "").orEmpty()

    fun clearLogs(context: Context) {
        prefs(context).edit().putString("logs", "").apply()
    }
}
