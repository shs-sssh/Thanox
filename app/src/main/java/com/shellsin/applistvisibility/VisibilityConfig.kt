package com.shellsin.applistvisibility

import org.json.JSONArray
import org.json.JSONObject

data class VisibilityTemplate(
    val isWhitelist: Boolean = false,
    val appList: Set<String> = emptySet()
)

data class AppRule(
    val useWhitelist: Boolean = false,
    val excludeSystemApps: Boolean = true,
    val applyTemplates: Set<String> = emptySet(),
    val extraAppList: Set<String> = emptySet(),
    val extraOppositeAppList: Set<String> = emptySet()
)

data class VisibilityConfig(
    val detailLog: Boolean = false,
    val maxLogSize: Int = 256,
    val forceMountData: Boolean = false,
    val templates: Map<String, VisibilityTemplate> = emptyMap(),
    val scope: Map<String, AppRule> = emptyMap()
)

object VisibilityConfigCodec {
    fun decode(raw: String?): VisibilityConfig {
        if (raw.isNullOrBlank()) return VisibilityConfig()
        return runCatching {
            val root = JSONObject(raw)
            val templates = linkedMapOf<String, VisibilityTemplate>()
            val templateJson = root.optJSONObject("templates") ?: JSONObject()
            templateJson.keys().forEach { name ->
                val item = templateJson.optJSONObject(name) ?: return@forEach
                templates[name] = VisibilityTemplate(
                    item.optBoolean("isWhitelist", false),
                    item.optJSONArray("appList").toStringSet().map { userScoped(it) }.toSet()
                )
            }

            val scope = linkedMapOf<String, AppRule>()
            val scopeJson = root.optJSONObject("scope") ?: JSONObject()
            scopeJson.keys().forEach { packageName ->
                val item = scopeJson.optJSONObject(packageName) ?: return@forEach
                val selectedTemplates = item.optJSONArray("applyTemplates").toStringSet()
                val useWhitelist = item.optBoolean("useWhitelist", false) ||
                    selectedTemplates.any { templates[it]?.isWhitelist == true }
                val legacyOpposite = if (useWhitelist) {
                    selectedTemplates.filter { templates[it]?.isWhitelist == false }
                        .flatMap { templates[it]?.appList.orEmpty() }
                } else emptyList()
                scope[userScoped(packageName)] = AppRule(
                    useWhitelist = useWhitelist,
                    excludeSystemApps = item.optBoolean("excludeSystemApps", true),
                    applyTemplates = selectedTemplates.filter { templates[it]?.isWhitelist == useWhitelist }.toSet(),
                    extraAppList = item.optJSONArray("extraAppList").toStringSet().map { userScoped(it) }.toSet(),
                    extraOppositeAppList = (
                        item.optJSONArray("extraOppositeAppList").toStringSet() + legacyOpposite
                    ).map { userScoped(it) }.toSet()
                )
            }

            VisibilityConfig(
                detailLog = root.optBoolean("detailLog", false),
                maxLogSize = normalizeLogSize(root.optInt("maxLogSize", 256)),
                forceMountData = root.optInt("configVersion", 0) >= 2 &&
                    root.optBoolean("forceMountData", false),
                templates = templates,
                scope = scope
            )
        }.getOrDefault(VisibilityConfig())
    }

    fun encode(config: VisibilityConfig): String {
        val root = JSONObject()
            .put("configVersion", 2)
            .put("detailLog", config.detailLog)
            .put("maxLogSize", normalizeLogSize(config.maxLogSize))
            .put("forceMountData", config.forceMountData)

        val templateJson = JSONObject()
        config.templates.forEach { (name, item) ->
            templateJson.put(name, JSONObject()
                .put("isWhitelist", item.isWhitelist)
                .put("appList", item.appList.toJsonArray()))
        }

        val scopeJson = JSONObject()
        config.scope.forEach { (packageName, item) ->
            scopeJson.put(packageName, JSONObject()
                .put("useWhitelist", item.useWhitelist)
                .put("excludeSystemApps", item.excludeSystemApps)
                .put("applyTemplates", item.applyTemplates.toJsonArray())
                .put("extraAppList", item.extraAppList.toJsonArray())
                .put("extraOppositeAppList", item.extraOppositeAppList.toJsonArray()))
        }

        root.put("templates", templateJson)
        root.put("scope", scopeJson)
        return root.toString()
    }

    fun shouldHide(
        config: VisibilityConfig,
        caller: String,
        target: String,
        systemApps: Set<String>,
        callerUserId: Int = 0,
        targetUserId: Int = 0
    ): Boolean {
        if (caller.isBlank() || target.isBlank()) return false
        if (caller in PROTECTED_PACKAGES || target in PROTECTED_PACKAGES) return false
        if ((caller == "com.google.android.gms" || caller == "com.google.android.gsf") &&
            target == MODULE_PACKAGE
        ) return false
        if (caller == target && callerUserId == targetUserId) return false

        val callerKey = "$callerUserId:$caller"
        val targetKey = "$targetUserId:$target"
        val rule = config.scope[callerKey] ?: config.scope[caller] ?: return false

        // AppsFilter is called throughout PackageManager queries. Avoid allocating
        // a temporary set for every package comparison on this hot system path.
        if (targetKey in rule.extraAppList || target in rule.extraAppList) return !rule.useWhitelist
        if (targetKey in rule.extraOppositeAppList || target in rule.extraOppositeAppList) {
            return rule.useWhitelist
        }

        for (templateName in rule.applyTemplates) {
            val template = config.templates[templateName] ?: continue
            if (template.isWhitelist != rule.useWhitelist) continue
            if (targetKey in template.appList || target in template.appList) return !rule.useWhitelist
        }

        if (rule.useWhitelist && rule.excludeSystemApps &&
            (target in systemApps || targetKey in systemApps)
        ) return false

        return rule.useWhitelist
    }

    private fun userScoped(value: String): String =
        if (':' in value) value else "0:$value"

    private fun normalizeLogSize(value: Int): Int = when {
        value < 384 -> 256
        value < 768 -> 512
        else -> 1024
    }

    private fun JSONArray?.toStringSet(): Set<String> {
        if (this == null) return emptySet()
        return buildSet {
            for (index in 0 until length()) {
                optString(index).takeIf { it.isNotBlank() }?.let(::add)
            }
        }
    }

    private fun Collection<String>.toJsonArray(): JSONArray =
        JSONArray().also { array -> forEach(array::put) }

    private const val MODULE_PACKAGE = "com.shellsin.applistvisibility"
    private val PROTECTED_PACKAGES = setOf(
        "android", "android.media", "android.uid.system", "android.uid.shell",
        "android.uid.systemui", "com.android.permissioncontroller",
        "com.android.providers.downloads", "com.android.providers.downloads.ui",
        "com.android.providers.media", "com.android.providers.media.module",
        "com.android.providers.settings", "com.google.android.webview",
        "com.google.android.providers.media.module",
        "com.google.android.permissioncontroller", "com.miui.securitycenter"
    )
}
