package now.fortuitous.thanos.privacy

import github.tornaco.android.thanos.BuildProp

internal object AppListVisibilityRules {
    private val protectedPackages = setOf(
        "android",
        "android.media",
        "android.uid.system",
        "android.uid.shell",
        "android.uid.systemui",
        "com.android.permissioncontroller",
        "com.android.providers.downloads",
        "com.android.providers.downloads.ui",
        "com.android.providers.media",
        "com.android.providers.media.module",
        "com.android.providers.settings",
        "com.google.android.webview",
        "com.google.android.providers.media.module"
    )

    fun shouldHide(
        config: AppVisibilityConfig,
        caller: String?,
        target: String?,
        systemApps: Set<String>
    ): Boolean {
        if (caller == null || target == null) return false
        if (caller in protectedPackages || target in protectedPackages) return false
        if ((caller == "com.google.android.gms" || caller == "com.google.android.gsf")
            && target == BuildProp.THANOS_APP_PKG_NAME
        ) return false
        if (caller == target) return false

        val appConfig = config.scope[caller] ?: return false
        if (appConfig.useWhitelist && appConfig.excludeSystemApps && target in systemApps) {
            return false
        }
        if (target in appConfig.extraAppList) return !appConfig.useWhitelist

        for (templateName in appConfig.applyTemplates) {
            val template = config.templates[templateName] ?: continue
            if (target in template.appList) return !appConfig.useWhitelist
        }
        return appConfig.useWhitelist
    }
}
