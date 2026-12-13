package com.shellsin.applistvisibility

/**
 * Pure policy decisions used by the privileged hook layer.
 * This class intentionally has no Android framework dependencies so rule precedence can be tested.
 */
object FeaturePolicyEngine {
    data class StartRequest(
        val target: PackageUser,
        val callerUid: Int,
        val callerPackage: String?,
        val callerPackages: Set<String> = setOfNotNull(callerPackage),
        val targetUid: Int? = null,
        val targetIsSystemOrCritical: Boolean = false,
        val isExplicitUserLaunch: Boolean = false,
        val isSystemCaller: Boolean = false,
        val targetIsForeground: Boolean = false,
        val targetProcessRunning: Boolean = false,
        val targetHasAccessibilityService: Boolean = false,
        val isDefaultIme: Boolean = false,
        val isDefaultSmsApp: Boolean = false,
        val targetComponentEnabled: Boolean = true
    )

    data class CleanupContext(
        val packageRef: PackageUser,
        val isForeground: Boolean = false,
        val hasAudioFocus: Boolean = false,
        val hasNotification: Boolean = false,
        val hasRecentTask: Boolean = false,
        val hasVpn: Boolean = false,
        val isSystemOrCritical: Boolean = false,
        val hasForegroundService: Boolean = false
    )

    fun shouldBlockBackgroundStart(config: ThanoxFeatureConfig, request: StartRequest): Boolean {
        if (!config.backgroundStartEnabled || request.isExplicitUserLaunch) return false
        val shellOrRoot = request.callerUid == 0 || request.callerUid == 2000
        if (request.isSystemCaller && !shellOrRoot) return false
        if (request.targetIsSystemOrCritical || request.targetUid?.rem(100_000)?.let { it < 10_000 } == true) return false
        if (request.targetUid != null && request.targetUid == request.callerUid) return false
        if (request.targetIsForeground || request.targetHasAccessibilityService ||
            request.isDefaultIme || request.isDefaultSmsApp
        ) return false

        val key = request.target.key
        if (key in config.backgroundStartAllowed || request.target.packageName in config.backgroundStartAllowed) return false
        val callerPackages = request.callerPackages + listOfNotNull(request.callerPackage)
        val rule = config.backgroundStartRules.asSequence()
            .filterNot { it in config.backgroundStartDisabledRules }
            .firstNotNullOfOrNull { raw ->
                val parts = raw.trim().split(Regex("\\s+"))
                if (parts.size != 3) return@firstNotNullOfOrNull null
                val action = parts[0].uppercase()
                if (action != "ALLOW" && action != "DENY") return@firstNotNullOfOrNull null
                val fromMatches = parts[1] == "*" || parts[1] in callerPackages ||
                    (parts[1] == "THIS" && request.target.packageName in callerPackages) ||
                    (parts[1] == "SHELL" && request.callerUid == 2000) ||
                    (parts[1] == "ROOT" && request.callerUid == 0)
                val toMatches = parts[2] == "*" || parts[2] == request.target.packageName ||
                    (parts[2] == "THIS" && request.target.packageName in callerPackages)
                if (fromMatches && toMatches) action else null
            }
        return when (rule) {
            "ALLOW" -> false
            "DENY" -> true
            else -> key in config.backgroundStartBlocked || request.target.packageName in config.backgroundStartBlocked
        }
    }

    fun shouldBlockBackgroundProcessStart(
        config: ThanoxFeatureConfig,
        target: PackageUser,
        isFromBackground: Boolean,
        targetIsForeground: Boolean,
        targetIsSystemOrCritical: Boolean = false
    ): Boolean {
        if (!config.backgroundStartEnabled || !isFromBackground || targetIsForeground ||
            targetIsSystemOrCritical
        ) return false
        if (target.key in config.backgroundStartAllowed || target.packageName in config.backgroundStartAllowed) return false
        return target.key in config.backgroundStartBlocked ||
            target.packageName in config.backgroundStartBlocked
    }

    fun shouldBlockSmartStandbyServiceStart(
        config: ThanoxFeatureConfig,
        target: PackageUser,
        isServiceStart: Boolean
    ): Boolean {
        if (!isServiceStart || !config.smartStandbyEnabled || !config.standbyBlockServiceRestart) {
            return false
        }
        return target.key in config.smartStandbyPackages ||
            target.packageName in config.smartStandbyPackages
    }

    fun shouldRunScreenOffCleanup(
        config: ThanoxFeatureConfig,
        app: CleanupContext,
        includeUnselected: Boolean = false,
        allowWhenFeatureDisabled: Boolean = false,
        ignoreRecentTasks: Boolean = false
    ): Boolean {
        if ((!config.backgroundRunningEnabled && !allowWhenFeatureDisabled) ||
            app.isSystemOrCritical || app.hasForegroundService
        ) return false
        val key = app.packageRef.key
        if (key in config.backgroundRunningKeep || app.packageRef.packageName in config.backgroundRunningKeep) return false
        if (!includeUnselected && key !in config.backgroundRunningCleanup &&
            app.packageRef.packageName !in config.backgroundRunningCleanup
        ) return false
        if (config.skipForeground && app.isForeground) return false
        if (config.skipAudioFocus && app.hasAudioFocus) return false
        if (config.skipNotifications && app.hasNotification) return false
        if (config.skipRecentTasks && !ignoreRecentTasks && app.hasRecentTask) return false
        if (config.skipVpn && app.hasVpn) return false
        return true
    }

    fun shouldRunTaskRemovalCleanup(config: ThanoxFeatureConfig, app: CleanupContext): Boolean {
        if (!config.taskCleanupEnabled || app.isSystemOrCritical || app.hasForegroundService) return false
        val key = app.packageRef.key
        if (key !in config.taskCleanupPackages && app.packageRef.packageName !in config.taskCleanupPackages) return false
        if (app.isForeground || app.hasRecentTask) return false
        if (config.taskSkipNotifications && app.hasNotification) return false
        if (config.taskSkipAudioFocus && app.hasAudioFocus) return false
        if (config.taskSkipVpn && app.hasVpn) return false
        return true
    }

    fun shouldEnterSmartStandby(
        config: ThanoxFeatureConfig,
        app: CleanupContext,
        isTransitioningToBackground: Boolean
    ): Boolean {
        if (!config.smartStandbyEnabled || !isTransitioningToBackground ||
            app.isSystemOrCritical || app.hasForegroundService
        ) return false
        val key = app.packageRef.key
        if (key !in config.smartStandbyPackages && app.packageRef.packageName !in config.smartStandbyPackages) return false
        if (config.standbyBypassNotifications && app.hasNotification) return false
        if (config.standbyBypassVisibleWindows && app.isForeground) return false
        return true
    }

    fun hasStandbyServiceExceptions(
        config: ThanoxFeatureConfig,
        packageRef: PackageUser
    ): Boolean {
        val prefix = packageRef.key + "/"
        val legacyPrefix = packageRef.packageName + "/"
        return config.standbyServiceExceptions.any {
            it.startsWith(prefix) || it.startsWith(legacyPrefix)
        }
    }

    fun isStandbyServiceExcepted(
        config: ThanoxFeatureConfig,
        packageRef: PackageUser,
        componentClassName: String
    ): Boolean {
        val component = if (componentClassName.startsWith(".")) {
            packageRef.packageName + componentClassName
        } else componentClassName
        val full = packageRef.packageName + "/" + component
        return packageRef.userId.toString() + ":" + full in config.standbyServiceExceptions ||
            full in config.standbyServiceExceptions
    }
    fun isWakeLockBlocked(
        config: ThanoxFeatureConfig,
        packageRef: PackageUser,
        tag: String,
        flags: Int
    ): Boolean {
        if (!config.wakeLockEnabled || tag.isBlank()) return false
        val keys = listOf(packageRef.key, packageRef.packageName)
        return keys.asSequence().mapNotNull(config.wakeLockRules::get).flatten()
            .any {
                it.blocked &&
                    (it.tag == "*" || it.tag == tag) &&
                    (it.flags == -1 || it.flags == flags)
            }
    }

    fun shouldRemoveDynamicShortcut(
        config: ThanoxFeatureConfig,
        packageName: String,
        label: CharSequence?
    ): Boolean = shouldRemoveDynamicShortcut(config, packageName, 0, label)

    fun shouldRemoveDynamicShortcut(
        config: ThanoxFeatureConfig,
        packageName: String,
        userId: Int,
        label: CharSequence?
    ): Boolean {
        val packageKey = "$userId:$packageName"
        if (!config.shortcutCleanerEnabled ||
            (packageKey !in config.shortcutPackages && packageName !in config.shortcutPackages)
        ) return false
        val text = label?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return false
        if (config.shortcutCommonLabels.any { it == text }) return true
        if (config.shortcutCommonRegexes.any { pattern -> safeRegex(pattern, text) }) return true
        val appRule = config.shortcutRules.firstOrNull {
            it.packageName == packageKey || it.packageName == packageName
        } ?: return false
        return appRule.exactLabels.any { it == text } ||
            appRule.labelRegexes.any { pattern -> safeRegex(pattern, text) }
    }

    fun identityValue(
        config: ThanoxFeatureConfig,
        packageName: String,
        field: String,
        originalValue: String?
    ): String? = identityValue(config, packageName, 0, field, originalValue)

    fun identityValue(
        config: ThanoxFeatureConfig,
        packageName: String,
        userId: Int,
        field: String,
        originalValue: String?
    ): String? {
        if (!config.privacyEnabled) return originalValue
        val profileId = config.identityProfileByPackage["$userId:$packageName"]
            ?: config.identityProfileByPackage[packageName]
            ?: return originalValue
        val profile = config.identityProfiles.firstOrNull { it.id == profileId } ?: return originalValue
        return profile.values[field] ?: originalValue
    }

    fun appOpMode(config: ThanoxFeatureConfig, packageRef: PackageUser, op: Int): Int? {
        if (!config.appOpsEnabled) return null
        val rules = config.appOps[packageRef.key] ?: config.appOps[packageRef.packageName] ?: return null
        return rules.firstOrNull { it.op == op }?.mode
    }

    fun shouldBlockSensors(config: ThanoxFeatureConfig, packageRef: PackageUser): Boolean {
        if (!config.sensorBlockEnabled) return false
        return packageRef.key in config.sensorBlockedPackages ||
            packageRef.packageName in config.sensorBlockedPackages
    }

    private fun safeRegex(pattern: String, value: String): Boolean =
        runCatching { Regex(pattern).containsMatchIn(value) }.getOrDefault(false)
}
