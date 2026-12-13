package com.shellsin.applistvisibility

import org.json.JSONArray
import org.json.JSONObject

/**
 * Versioned, device-protected policy model shared by the manager and system_server hooks.
 * Package keys are always paired with Android user IDs to avoid cross-profile leakage.
 */
data class PackageUser(val packageName: String, val userId: Int = 0) {
    init { require(packageName.isNotBlank()); require(userId >= 0) }
    val key: String get() = "$userId:$packageName"
}

data class WakeLockRule(val tag: String, val flags: Int, val blocked: Boolean = true)
data class IdentityProfile(
    val id: String,
    val label: String,
    val values: Map<String, String>,
    val createAt: Long = System.currentTimeMillis(),
    val showN: Boolean = false
)
data class ShortcutRule(val packageName: String, val exactLabels: Set<String>, val labelRegexes: Set<String>)
data class AppOpRule(val op: Int, val mode: Int)

data class ThanoxFeatureConfig(
    val version: Int = CURRENT_VERSION,
    val backgroundStartEnabled: Boolean = false,
    val backgroundStartBlocked: Set<String> = emptySet(),
    val backgroundStartAllowed: Set<String> = emptySet(),
    val backgroundStartRules: List<String> = emptyList(),
    val backgroundStartDisabledRules: Set<String> = emptySet(),
    val backgroundRunningEnabled: Boolean = false,
    val backgroundRunningKeep: Set<String> = emptySet(),
    val backgroundRunningCleanup: Set<String> = emptySet(),
    val backgroundRunningDelayMs: Long = 30_000L,
    val manualCleanupRequestId: Long = 0L,
    val skipForeground: Boolean = true,
    val skipAudioFocus: Boolean = true,
    val skipNotifications: Boolean = true,
    val skipRecentTasks: Boolean = true,
    val skipVpn: Boolean = true,
    val taskCleanupEnabled: Boolean = false,
    val taskCleanupPackages: Set<String> = emptySet(),
    val taskSkipNotifications: Boolean = true,
    val taskSkipAudioFocus: Boolean = true,
    val taskSkipVpn: Boolean = true,
    val appOpsEnabled: Boolean = false,
    val appOps: Map<String, List<AppOpRule>> = emptyMap(),
    val smartStandbyEnabled: Boolean = false,
    val smartStandbyPackages: Set<String> = emptySet(),
    val standbyStopServices: Boolean = true,
    val standbyUnbindServices: Boolean = false,
    val standbyMarkInactive: Boolean = false,
    val standbyBypassNotifications: Boolean = true,
    val standbyBypassVisibleWindows: Boolean = true,
    val standbyBlockServiceRestart: Boolean = false,
    val standbyServiceExceptions: Set<String> = emptySet(),
    val wakeLockEnabled: Boolean = false,
    val wakeLockRules: Map<String, List<WakeLockRule>> = emptyMap(),
    val shortcutCleanerEnabled: Boolean = false,
    val shortcutPackages: Set<String> = emptySet(),
    val shortcutCommonLabels: Set<String> = emptySet(),
    val shortcutCommonRegexes: Set<String> = setOf("卸载", "福气兑红包", "福利"),
    val shortcutRules: List<ShortcutRule> = listOf(
        ShortcutRule("com.tmall.wireless", setOf("一键清理加速"), emptySet()),
        ShortcutRule("com.shizhuang.duapp", setOf("空间清理"), emptySet()),
        ShortcutRule("com.xunmeng.pinduoduo", setOf("现金可提现", "好礼免费拿"), emptySet()),
        ShortcutRule("me.ele", setOf("清理缓存", "桌面组件中心", "我的红包"), emptySet())
    ),
    val privacyEnabled: Boolean = false,
    val identityProfiles: List<IdentityProfile> = emptyList(),
    val identityProfileByPackage: Map<String, String> = emptyMap(),
    val sensorBlockEnabled: Boolean = false,
    val sensorBlockedPackages: Set<String> = emptySet(),
    val appListVisibility: VisibilityConfig = VisibilityConfig()
) {
    companion object { const val CURRENT_VERSION = 4 }
}

object ThanoxFeatureConfigCodec {
    fun decode(raw: String?): ThanoxFeatureConfig {
        if (raw.isNullOrBlank()) return ThanoxFeatureConfig()
        return runCatching {
            val o = JSONObject(raw)
            val defaults = ThanoxFeatureConfig()
            val appOps = linkedMapOf<String, List<AppOpRule>>()
            o.optJSONObject("appOps")?.let { root ->
                root.keys().forEach { key ->
                    val rows = root.optJSONArray(key) ?: return@forEach
                    appOps[key] = rows.objects().mapNotNull { row ->
                        val op = row.optInt("op", -1)
                        if (op < 0) null else AppOpRule(op, row.optInt("mode", 3))
                    }
                }
            }
            val wakeLocks = linkedMapOf<String, List<WakeLockRule>>()
            o.optJSONObject("wakeLockRules")?.let { root ->
                root.keys().forEach { key ->
                    wakeLocks[key] = root.optJSONArray(key).objects().mapNotNull { row ->
                        val tag = row.optString("tag")
                        if (tag.isBlank()) null else WakeLockRule(tag, row.optInt("flags"), row.optBoolean("blocked", true))
                    }
                }
            }
            val profiles = o.optJSONArray("identityProfiles").objects().mapNotNull { row ->
                val id = row.optString("id")
                if (id.isBlank()) null else IdentityProfile(
                    id = id,
                    label = row.optString("label", id),
                    values = row.optJSONObject("values").stringMap(),
                    createAt = row.optLong("createAt", 0L),
                    showN = row.optBoolean("showN", false)
                )
            }
            val shortcuts = o.optJSONArray("shortcutRules").objects().mapNotNull { row ->
                val pkg = row.optString("packageName")
                if (pkg.isBlank()) null else ShortcutRule(
                    if (':' in pkg) pkg else "0:$pkg",
                    row.optJSONArray("exactLabels").strings(),
                    row.optJSONArray("labelRegexes").strings()
                )
            }
            ThanoxFeatureConfig(
                version = ThanoxFeatureConfig.CURRENT_VERSION,
                backgroundStartEnabled = o.optBoolean("backgroundStartEnabled", defaults.backgroundStartEnabled),
                backgroundStartBlocked = o.optJSONArray("backgroundStartBlocked").strings().userScoped(),
                backgroundStartAllowed = o.optJSONArray("backgroundStartAllowed").strings().userScoped(),
                backgroundStartRules = o.optJSONArray("backgroundStartRules").stringList(),
                backgroundStartDisabledRules = o.optJSONArray("backgroundStartDisabledRules").strings(),
                backgroundRunningEnabled = o.optBoolean("backgroundRunningEnabled", defaults.backgroundRunningEnabled),
                backgroundRunningKeep = o.optJSONArray("backgroundRunningKeep").strings().userScoped(),
                backgroundRunningCleanup = o.optJSONArray("backgroundRunningCleanup").strings().userScoped(),
                backgroundRunningDelayMs = o.optLong("backgroundRunningDelayMs", defaults.backgroundRunningDelayMs).coerceIn(0, 3_600_000),
                manualCleanupRequestId = o.optLong("manualCleanupRequestId", defaults.manualCleanupRequestId),
                skipForeground = o.optBoolean("skipForeground", defaults.skipForeground),
                skipAudioFocus = o.optBoolean("skipAudioFocus", defaults.skipAudioFocus),
                skipNotifications = o.optBoolean("skipNotifications", defaults.skipNotifications),
                skipRecentTasks = o.optBoolean("skipRecentTasks", defaults.skipRecentTasks),
                skipVpn = o.optBoolean("skipVpn", defaults.skipVpn),
                taskCleanupEnabled = o.optBoolean("taskCleanupEnabled", defaults.taskCleanupEnabled),
                taskCleanupPackages = o.optJSONArray("taskCleanupPackages").strings().userScoped(),
                taskSkipNotifications = o.optBoolean("taskSkipNotifications", defaults.taskSkipNotifications),
                taskSkipAudioFocus = o.optBoolean("taskSkipAudioFocus", defaults.taskSkipAudioFocus),
                taskSkipVpn = o.optBoolean("taskSkipVpn", defaults.taskSkipVpn),
                appOpsEnabled = o.optBoolean("appOpsEnabled", defaults.appOpsEnabled),
                appOps = appOps.userScoped(),
                smartStandbyEnabled = o.optBoolean("smartStandbyEnabled", defaults.smartStandbyEnabled),
                smartStandbyPackages = o.optJSONArray("smartStandbyPackages").strings().userScoped(),
                standbyStopServices = o.optBoolean("standbyStopServices", defaults.standbyStopServices),
                standbyUnbindServices = o.optBoolean("standbyUnbindServices", defaults.standbyUnbindServices),
                standbyMarkInactive = o.optBoolean("standbyMarkInactive", defaults.standbyMarkInactive),
                standbyBypassNotifications = o.optBoolean("standbyBypassNotifications", defaults.standbyBypassNotifications),
                standbyBypassVisibleWindows = o.optBoolean("standbyBypassVisibleWindows", defaults.standbyBypassVisibleWindows),
                standbyBlockServiceRestart = o.optBoolean("standbyBlockServiceRestart", defaults.standbyBlockServiceRestart),
                standbyServiceExceptions = o.optJSONArray("standbyServiceExceptions").strings(),
                wakeLockEnabled = o.optBoolean("wakeLockEnabled", defaults.wakeLockEnabled),
                wakeLockRules = wakeLocks.userScoped(),
                shortcutCleanerEnabled = o.optBoolean("shortcutCleanerEnabled", defaults.shortcutCleanerEnabled),
                shortcutPackages = o.optJSONArray("shortcutPackages").strings().userScoped(),
                shortcutCommonLabels = o.optJSONArray("shortcutCommonLabels").strings(),
                shortcutCommonRegexes = if (o.has("shortcutCommonRegexes")) {
                    o.optJSONArray("shortcutCommonRegexes").strings()
                } else defaults.shortcutCommonRegexes,
                shortcutRules = if (o.has("shortcutRules")) shortcuts else defaults.shortcutRules,
                privacyEnabled = o.optBoolean("privacyEnabled", defaults.privacyEnabled),
                identityProfiles = profiles,
                identityProfileByPackage = o.optJSONObject("identityProfileByPackage").stringMap().userScoped(),
                sensorBlockEnabled = o.optBoolean("sensorBlockEnabled", defaults.sensorBlockEnabled),
                sensorBlockedPackages = o.optJSONArray("sensorBlockedPackages").strings().userScoped(),
                appListVisibility = VisibilityConfigCodec.decode(o.optJSONObject("appListVisibility")?.toString())
            )
        }.getOrDefault(ThanoxFeatureConfig())
    }

    fun encode(c: ThanoxFeatureConfig): String {
        val o = JSONObject()
            .put("version", ThanoxFeatureConfig.CURRENT_VERSION)
            .put("backgroundStartEnabled", c.backgroundStartEnabled)
            .put("backgroundStartBlocked", c.backgroundStartBlocked.toJson())
            .put("backgroundStartAllowed", c.backgroundStartAllowed.toJson())
            .put("backgroundStartRules", c.backgroundStartRules.toJsonArray())
            .put("backgroundStartDisabledRules", c.backgroundStartDisabledRules.toJson())
            .put("backgroundRunningEnabled", c.backgroundRunningEnabled)
            .put("backgroundRunningKeep", c.backgroundRunningKeep.toJson())
            .put("backgroundRunningCleanup", c.backgroundRunningCleanup.toJson())
            .put("backgroundRunningDelayMs", c.backgroundRunningDelayMs)
            .put("manualCleanupRequestId", c.manualCleanupRequestId)
            .put("skipForeground", c.skipForeground)
            .put("skipAudioFocus", c.skipAudioFocus)
            .put("skipNotifications", c.skipNotifications)
            .put("skipRecentTasks", c.skipRecentTasks)
            .put("skipVpn", c.skipVpn)
            .put("taskCleanupEnabled", c.taskCleanupEnabled)
            .put("taskCleanupPackages", c.taskCleanupPackages.toJson())
            .put("taskSkipNotifications", c.taskSkipNotifications)
            .put("taskSkipAudioFocus", c.taskSkipAudioFocus)
            .put("taskSkipVpn", c.taskSkipVpn)
            .put("appOpsEnabled", c.appOpsEnabled)
            .put("smartStandbyEnabled", c.smartStandbyEnabled)
            .put("smartStandbyPackages", c.smartStandbyPackages.toJson())
            .put("standbyStopServices", c.standbyStopServices)
            .put("standbyUnbindServices", c.standbyUnbindServices)
            .put("standbyMarkInactive", c.standbyMarkInactive)
            .put("standbyBypassNotifications", c.standbyBypassNotifications)
            .put("standbyBypassVisibleWindows", c.standbyBypassVisibleWindows)
            .put("standbyBlockServiceRestart", c.standbyBlockServiceRestart)
            .put("standbyServiceExceptions", c.standbyServiceExceptions.toJson())
            .put("wakeLockEnabled", c.wakeLockEnabled)
            .put("shortcutCleanerEnabled", c.shortcutCleanerEnabled)
            .put("shortcutPackages", c.shortcutPackages.toJson())
            .put("shortcutCommonLabels", c.shortcutCommonLabels.toJson())
            .put("shortcutCommonRegexes", c.shortcutCommonRegexes.toJson())
            .put("privacyEnabled", c.privacyEnabled)
            .put("identityProfileByPackage", JSONObject().apply { c.identityProfileByPackage.forEach { (k, v) -> put(k, v) } })
            .put("sensorBlockEnabled", c.sensorBlockEnabled)
            .put("sensorBlockedPackages", c.sensorBlockedPackages.toJson())
            .put("appListVisibility", JSONObject(VisibilityConfigCodec.encode(c.appListVisibility)))
        o.put("appOps", JSONObject().apply {
            c.appOps.forEach { (key, rows) ->
                put(key, JSONArray().apply { rows.forEach { put(JSONObject().put("op", it.op).put("mode", it.mode)) } })
            }
        })
        o.put("wakeLockRules", JSONObject().apply {
            c.wakeLockRules.forEach { (key, rows) ->
                put(key, JSONArray().apply { rows.forEach { put(JSONObject().put("tag", it.tag).put("flags", it.flags).put("blocked", it.blocked)) } })
            }
        })
        o.put("identityProfiles", JSONArray().apply {
            c.identityProfiles.forEach { profile ->
                put(JSONObject().put("id", profile.id).put("label", profile.label)
                    .put("createAt", profile.createAt)
                    .put("showN", profile.showN)
                    .put("values", JSONObject().apply { profile.values.forEach { (k, v) -> put(k, v) } }))
            }
        })
        o.put("shortcutRules", JSONArray().apply {
            c.shortcutRules.forEach { rule ->
                put(JSONObject().put("packageName", rule.packageName)
                    .put("exactLabels", rule.exactLabels.toJson())
                    .put("labelRegexes", rule.labelRegexes.toJson()))
            }
        })
        return o.toString()
    }

    private fun JSONArray?.stringList(): List<String> = buildList {
        if (this@stringList == null) return@buildList
        for (i in 0 until this@stringList.length()) {
            val value = this@stringList.optString(i).trim()
            if (value.isNotEmpty()) add(value)
        }
    }

    private fun Set<String>.userScoped(): Set<String> =
        mapTo(linkedSetOf()) { key -> if (':' in key) key else "0:$key" }

    private fun <T> Map<String, T>.userScoped(): Map<String, T> =
        entries.associate { (key, value) -> (if (':' in key) key else "0:$key") to value }

    private fun Collection<String>.toJsonArray() = JSONArray().also { array -> forEach(array::put) }

    private fun JSONArray?.strings(): Set<String> = buildSet {
        if (this@strings == null) return@buildSet
        for (i in 0 until this@strings.length()) this@buildSet.add(this@strings.optString(i))
    }.filterTo(linkedSetOf()) { it.isNotBlank() }

    private fun JSONArray?.objects(): List<JSONObject> = buildList {
        if (this@objects == null) return@buildList
        for (i in 0 until this@objects.length()) this@objects.optJSONObject(i)?.let(::add)
    }

    private fun JSONObject?.stringMap(): Map<String, String> = buildMap {
        if (this@stringMap == null) return@buildMap
        this@stringMap.keys().forEach { key -> put(key, this@stringMap.optString(key)) }
    }

    private fun JSONObject?.intMap(): Map<String, Int> = buildMap {
        if (this@intMap == null) return@buildMap
        this@intMap.keys().forEach { key -> put(key, this@intMap.optInt(key)) }
    }

    private fun Collection<String>.toJson() = JSONArray().also { array -> forEach(array::put) }
}
