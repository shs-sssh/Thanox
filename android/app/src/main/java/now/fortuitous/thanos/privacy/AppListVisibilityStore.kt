package now.fortuitous.thanos.privacy

import android.content.Context
import github.tornaco.android.thanos.core.app.ThanosManager
import org.json.JSONArray
import org.json.JSONObject

internal data class AppVisibilityTemplate(
    var isWhitelist: Boolean = false,
    val appList: MutableSet<String> = linkedSetOf()
)

internal data class AppVisibilityAppConfig(
    var useWhitelist: Boolean = false,
    var excludeSystemApps: Boolean = true,
    val applyTemplates: MutableSet<String> = linkedSetOf(),
    val extraAppList: MutableSet<String> = linkedSetOf()
)

internal data class AppVisibilityConfig(
    var detailLog: Boolean = false,
    var maxLogSize: Int = 512,
    var forceMountData: Boolean = true,
    val templates: LinkedHashMap<String, AppVisibilityTemplate> = linkedMapOf(),
    val scope: LinkedHashMap<String, AppVisibilityAppConfig> = linkedMapOf()
)

internal object AppListVisibilityStore {
    const val CONFIG_KEY = "thanox.app_list_visibility.config"
    const val FILTER_COUNT_KEY = "thanox.app_list_visibility.filter_count"
    const val HOOK_STATUS_KEY = "thanox.app_list_visibility.hook_status"
    const val LOG_KEY = "thanox.app_list_visibility.logs.0"
    private val logKeys = listOf(
        LOG_KEY,
        "thanox.app_list_visibility.logs.1",
        "thanox.app_list_visibility.logs.2",
        "thanox.app_list_visibility.logs.3"
    )

    fun readLogs(context: Context): String {
        val prefs = ThanosManager.from(context).prefManager
        return logKeys.joinToString(separator = "") { prefs.getString(it, "") ?: "" }
    }

    fun clearLogs(context: Context) {
        val prefs = ThanosManager.from(context).prefManager
        logKeys.forEach { prefs.putString(it, "") }
    }

    fun isServiceAvailable(context: Context): Boolean =
        runCatching { ThanosManager.from(context).isServiceInstalled }.getOrDefault(false)

    fun load(context: Context): AppVisibilityConfig {
        val raw = ThanosManager.from(context).prefManager.getString(CONFIG_KEY, "")
        if (raw.isNullOrBlank()) return AppVisibilityConfig()
        return decode(raw)
    }

    fun save(context: Context, config: AppVisibilityConfig) {
        val json = encode(config)
        check(ThanosManager.from(context).prefManager.putString(CONFIG_KEY, json)) {
            "Thanox preference service rejected the app visibility configuration"
        }
    }

    fun exportConfig(context: Context): String = encode(load(context))

    fun importConfig(context: Context, json: String) {
        save(context, decode(json))
    }

    fun filterCount(context: Context): Int =
        runCatching {
            ThanosManager.from(context).prefManager.getInt(FILTER_COUNT_KEY, 0)
        }.getOrDefault(0)

    fun hookActive(context: Context): Boolean =
        runCatching {
            ThanosManager.from(context).prefManager.getBoolean(HOOK_STATUS_KEY, false)
        }.getOrDefault(false)

    private fun decode(raw: String): AppVisibilityConfig {
        val root = JSONObject(raw)
        val result = AppVisibilityConfig(
            detailLog = root.optBoolean("detailLog", false),
            maxLogSize = normalizeMaxLogSize(root.optInt("maxLogSize", 512)),
            forceMountData = root.optBoolean("forceMountData", true)
        )
        val templates = root.optJSONObject("templates") ?: JSONObject()
        templates.keys().forEach { name ->
            val item = templates.optJSONObject(name) ?: return@forEach
            val apps = item.optJSONArray("appList") ?: JSONArray()
            result.templates[name] = AppVisibilityTemplate(
                isWhitelist = item.optBoolean("isWhitelist", false),
                appList = apps.toStringSet()
            )
        }

        val scope = root.optJSONObject("scope") ?: JSONObject()
        scope.keys().forEach { packageName ->
            val item = scope.optJSONObject(packageName) ?: return@forEach
            result.scope[packageName] = AppVisibilityAppConfig(
                useWhitelist = item.optBoolean("useWhitelist", false),
                excludeSystemApps = item.optBoolean("excludeSystemApps", true),
                applyTemplates = item.optJSONArray("applyTemplates").toStringSet(),
                extraAppList = item.optJSONArray("extraAppList").toStringSet()
            )
        }
        return result
    }

    private fun encode(config: AppVisibilityConfig): String {
        val root = JSONObject()
            .put("configVersion", 1)
            .put("detailLog", config.detailLog)
            .put("maxLogSize", normalizeMaxLogSize(config.maxLogSize))
            .put("forceMountData", config.forceMountData)
        val templates = JSONObject()
        config.templates.forEach { (name, item) ->
            templates.put(
                name,
                JSONObject()
                    .put("isWhitelist", item.isWhitelist)
                    .put("appList", item.appList.toJsonArray())
            )
        }
        val scope = JSONObject()
        config.scope.forEach { (packageName, item) ->
            scope.put(
                packageName,
                JSONObject()
                    .put("useWhitelist", item.useWhitelist)
                    .put("excludeSystemApps", item.excludeSystemApps)
                    .put("applyTemplates", item.applyTemplates.toJsonArray())
                    .put("extraAppList", item.extraAppList.toJsonArray())
            )
        }
        root.put("templates", templates)
        root.put("scope", scope)
        return root.toString()
    }

    private fun normalizeMaxLogSize(value: Int): Int = when {
        value < 384 -> 256
        value < 768 -> 512
        else -> 1024
    }

    private fun JSONArray?.toStringSet(): MutableSet<String> {
        if (this == null) return linkedSetOf()
        return linkedSetOf<String>().apply {
            for (index in 0 until length()) {
                optString(index).takeIf { it.isNotBlank() }?.let(::add)
            }
        }
    }

    private fun Collection<String>.toJsonArray(): JSONArray =
        JSONArray().also { array -> forEach(array::put) }
}
