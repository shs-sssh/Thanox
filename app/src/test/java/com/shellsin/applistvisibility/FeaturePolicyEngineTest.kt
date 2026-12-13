package com.shellsin.applistvisibility

import org.junit.Assert.*
import org.junit.Test

class FeaturePolicyEngineTest {
    private val app = PackageUser("example.app", 0)

    @Test fun backgroundStartIsAllowedByDefault() {
        val config = ThanoxFeatureConfig(backgroundStartEnabled = true)
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundStart(
            config, FeaturePolicyEngine.StartRequest(app, 10_001, "launcher")
        ))
    }

    @Test fun backgroundStartAllowOverridesBlock() {
        val config = ThanoxFeatureConfig(
            backgroundStartEnabled = true,
            backgroundStartBlocked = setOf(app.key),
            backgroundStartAllowed = setOf(app.key)
        )
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundStart(
            config, FeaturePolicyEngine.StartRequest(app, 10_001, "launcher")
        ))
    }

    @Test fun backgroundStartDoesNotBlockExplicitUserLaunchOrSystemCaller() {
        val config = ThanoxFeatureConfig(backgroundStartEnabled = true, backgroundStartBlocked = setOf(app.key))
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundStart(
            config, FeaturePolicyEngine.StartRequest(app, 10_001, "launcher", isExplicitUserLaunch = true)
        ))
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundStart(
            config, FeaturePolicyEngine.StartRequest(app, 1000, "android", isSystemCaller = true)
        ))
    }

    @Test fun systemBootBroadcastCanBeBlockedForSelectedApps() {
        val config = ThanoxFeatureConfig(backgroundStartEnabled = true, backgroundStartBlocked = setOf(app.key))
        val systemBroadcast = FeaturePolicyEngine.StartRequest(
            target = app,
            callerUid = 1000,
            callerPackage = "android",
            isSystemCaller = false
        )
        assertTrue(FeaturePolicyEngine.shouldBlockBackgroundStart(config, systemBroadcast))
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundStart(
            config, systemBroadcast.copy(targetIsSystemOrCritical = true)
        ))
    }



    @Test fun backgroundProcessStartOnlyBlocksExplicitlySelectedTargets() {
        val config = ThanoxFeatureConfig(
            backgroundStartEnabled = true,
            backgroundStartBlocked = setOf(app.key)
        )
        assertTrue(FeaturePolicyEngine.shouldBlockBackgroundProcessStart(config, app, true, false))
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundProcessStart(config, app, false, false))
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundProcessStart(config, app, true, true))
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundProcessStart(
            config.copy(backgroundStartAllowed = setOf(app.key)), app, true, false
        ))
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundProcessStart(
            config.copy(backgroundStartBlocked = emptySet()), app, true, false
        ))
        val standbyConfig = config.copy(
            backgroundStartEnabled = false,
            smartStandbyEnabled = true,
            standbyBlockServiceRestart = true,
            smartStandbyPackages = setOf(app.key)
        )
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundProcessStart(
            standbyConfig, app, true, false
        ))
        assertFalse(FeaturePolicyEngine.shouldBlockSmartStandbyServiceStart(
            standbyConfig, app, isServiceStart = false
        ))
        assertTrue(FeaturePolicyEngine.shouldBlockSmartStandbyServiceStart(
            standbyConfig, app, isServiceStart = true
        ))
    }

    @Test fun systemServerCallersAreExemptFromBackgroundStartRules() {
        val config = ThanoxFeatureConfig(
            backgroundStartEnabled = true,
            backgroundStartBlocked = setOf(app.key)
        )
        val request = FeaturePolicyEngine.StartRequest(
            target = app,
            callerUid = 1000,
            callerPackage = "android",
            callerPackages = setOf("android"),
            targetUid = app.userId * 100_000 + 10_001,
            isSystemCaller = true
        )
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundStart(config, request))
    }

    @Test fun backgroundStartDefaultsToAllowAndUsesTargetBlockList() {
        val config = ThanoxFeatureConfig(backgroundStartEnabled = true, backgroundStartBlocked = setOf(app.key))
        val request = FeaturePolicyEngine.StartRequest(
            target = app,
            callerUid = 10_001,
            callerPackage = "caller.app"
        )
        assertTrue(FeaturePolicyEngine.shouldBlockBackgroundStart(config, request))
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundStart(
            config.copy(backgroundStartBlocked = emptySet()), request
        ))
    }

    @Test fun backgroundStartHonorsOriginalThanoxBypasses() {
        val config = ThanoxFeatureConfig(backgroundStartEnabled = true, backgroundStartBlocked = setOf(app.key))
        val base = FeaturePolicyEngine.StartRequest(target = app, callerUid = 10_001, callerPackage = "caller.app")
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundStart(config, base.copy(targetUid = 10_001)))
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundStart(config, base.copy(targetIsForeground = true)))
        assertTrue(FeaturePolicyEngine.shouldBlockBackgroundStart(config, base.copy(targetProcessRunning = true)))
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundStart(config, base.copy(targetHasAccessibilityService = true)))
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundStart(config, base.copy(isDefaultIme = true)))
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundStart(config, base.copy(isDefaultSmsApp = true)))
        assertTrue(FeaturePolicyEngine.shouldBlockBackgroundStart(
            config.copy(
                backgroundStartAllowed = setOf("trusted.caller"),
                backgroundStartRules = listOf("DENY trusted.caller example.app")
            ),
            base.copy(callerPackage = "trusted.caller", callerPackages = setOf("trusted.caller"))
        ))
    }

    @Test fun backgroundStartRulesSupportAllowDenyWildcardsAndShell() {
        val base = FeaturePolicyEngine.StartRequest(target = app, callerUid = 10_001, callerPackage = "caller.app")
        val deny = ThanoxFeatureConfig(backgroundStartEnabled = true, backgroundStartRules = listOf("DENY caller.app example.app"))
        assertTrue(FeaturePolicyEngine.shouldBlockBackgroundStart(deny, base))
        val allow = deny.copy(backgroundStartRules = listOf("ALLOW caller.app example.app"))
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundStart(allow, base))
        val allowOverridesPackageBlock = deny.copy(
            backgroundStartBlocked = setOf(app.key),
            backgroundStartRules = listOf("ALLOW caller.app example.app")
        )
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundStart(allowOverridesPackageBlock, base))
        val disabledDeny = deny.copy(backgroundStartDisabledRules = setOf("DENY caller.app example.app"))
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundStart(disabledDeny, base))
        val shellDeny = deny.copy(backgroundStartRules = listOf("DENY SHELL example.app"))
        assertTrue(FeaturePolicyEngine.shouldBlockBackgroundStart(
            shellDeny, base.copy(callerUid = 2000, callerPackage = "com.android.shell", callerPackages = setOf("com.android.shell"), isSystemCaller = true)
        ))
    }

    @Test fun screenOffCleanupIsOptInAndHonorsKeepAndSkipConditions() {
        val default = ThanoxFeatureConfig(backgroundRunningEnabled = true)
        assertFalse(FeaturePolicyEngine.shouldRunScreenOffCleanup(default, FeaturePolicyEngine.CleanupContext(app)))

        val selected = default.copy(backgroundRunningCleanup = setOf(app.key))
        assertTrue(FeaturePolicyEngine.shouldRunScreenOffCleanup(selected, FeaturePolicyEngine.CleanupContext(app)))
        assertFalse(FeaturePolicyEngine.shouldRunScreenOffCleanup(
            selected.copy(backgroundRunningKeep = setOf(app.key)),
            FeaturePolicyEngine.CleanupContext(app)
        ))
        assertFalse(FeaturePolicyEngine.shouldRunScreenOffCleanup(selected, FeaturePolicyEngine.CleanupContext(app, hasAudioFocus = true)))
        assertFalse(FeaturePolicyEngine.shouldRunScreenOffCleanup(selected, FeaturePolicyEngine.CleanupContext(app, hasVpn = true)))
    }

    @Test fun manualCleanupIncludesUnselectedAppsButKeepsSafetyExclusions() {
        val disabled = ThanoxFeatureConfig(backgroundRunningEnabled = false)
        val appState = FeaturePolicyEngine.CleanupContext(app)
        assertFalse(FeaturePolicyEngine.shouldRunScreenOffCleanup(disabled, appState))
        assertTrue(FeaturePolicyEngine.shouldRunScreenOffCleanup(
            disabled, appState, includeUnselected = true, allowWhenFeatureDisabled = true
        ))
        val recentTask = appState.copy(hasRecentTask = true)
        assertFalse(FeaturePolicyEngine.shouldRunScreenOffCleanup(
            disabled,
            recentTask,
            includeUnselected = true,
            allowWhenFeatureDisabled = true
        ))
        assertTrue(FeaturePolicyEngine.shouldRunScreenOffCleanup(
            disabled,
            recentTask,
            includeUnselected = true,
            allowWhenFeatureDisabled = true,
            ignoreRecentTasks = true
        ))
        assertFalse(FeaturePolicyEngine.shouldRunScreenOffCleanup(
            disabled.copy(backgroundRunningKeep = setOf(app.key)),
            appState,
            includeUnselected = true,
            allowWhenFeatureDisabled = true
        ))
        assertFalse(FeaturePolicyEngine.shouldRunScreenOffCleanup(
            disabled,
            appState.copy(hasForegroundService = true),
            includeUnselected = true,
            allowWhenFeatureDisabled = true
        ))
        assertFalse(FeaturePolicyEngine.shouldRunScreenOffCleanup(
            disabled,
            appState.copy(hasNotification = true),
            includeUnselected = true,
            allowWhenFeatureDisabled = true
        ))
    }

    @Test fun taskRemovalRequiresPackageRuleAndHonorsVpnSkip() {
        val config = ThanoxFeatureConfig(taskCleanupEnabled = true, taskCleanupPackages = setOf(app.key))
        assertTrue(FeaturePolicyEngine.shouldRunTaskRemovalCleanup(config, FeaturePolicyEngine.CleanupContext(app)))
        assertFalse(FeaturePolicyEngine.shouldRunTaskRemovalCleanup(config, FeaturePolicyEngine.CleanupContext(app, hasVpn = true)))
        assertFalse(FeaturePolicyEngine.shouldRunTaskRemovalCleanup(config, FeaturePolicyEngine.CleanupContext(app, hasRecentTask = true)))
    }

    @Test fun taskCleanupSkipsAppsThatAreStillVisible() {
        val config = ThanoxFeatureConfig(smartStandbyEnabled = true, smartStandbyPackages = setOf(app.key))
        assertFalse(FeaturePolicyEngine.shouldEnterSmartStandby(config, FeaturePolicyEngine.CleanupContext(app), false))
        assertTrue(FeaturePolicyEngine.shouldEnterSmartStandby(config, FeaturePolicyEngine.CleanupContext(app), true))
    }

    @Test fun standbyServiceExceptionsAreMatchedByComponentAndUser() {
        val config = ThanoxFeatureConfig(
            standbyServiceExceptions = setOf(
                "0:example.app/example.app.SyncService"
            )
        )
        assertTrue(FeaturePolicyEngine.isStandbyServiceExcepted(config, app, ".SyncService"))
        assertTrue(FeaturePolicyEngine.isStandbyServiceExcepted(config, app, "example.app.SyncService"))
        assertFalse(FeaturePolicyEngine.isStandbyServiceExcepted(
            config, PackageUser("example.app", 10), ".SyncService"
        ))
        assertFalse(FeaturePolicyEngine.isStandbyServiceExcepted(config, app, ".OtherService"))
        assertTrue(FeaturePolicyEngine.hasStandbyServiceExceptions(config, app))
        assertFalse(FeaturePolicyEngine.hasStandbyServiceExceptions(
            config, PackageUser("other.app", 0)
        ))
    }

    @Test fun smartStandbyProtectsForegroundServices() {
        val config = ThanoxFeatureConfig(smartStandbyEnabled = true, smartStandbyPackages = setOf(app.key))
        assertFalse(FeaturePolicyEngine.shouldEnterSmartStandby(
            config, FeaturePolicyEngine.CleanupContext(app, hasForegroundService = true), true
        ))
    }

    @Test fun appPoliciesAreIsolatedAcrossAndroidUsers() {
        val workApp = PackageUser("example.app", 10)
        val config = ThanoxFeatureConfig(
            backgroundStartEnabled = true,
            backgroundStartBlocked = setOf(workApp.key),
            privacyEnabled = true,
            identityProfiles = listOf(
                IdentityProfile("main", "Main", mapOf("android_id" to "main-id")),
                IdentityProfile("work", "Work", mapOf("android_id" to "work-id"))
            ),
            identityProfileByPackage = mapOf("0:example.app" to "main", workApp.key to "work")
        )
        assertTrue(FeaturePolicyEngine.shouldBlockBackgroundStart(
            config, FeaturePolicyEngine.StartRequest(workApp, 10_001, "caller.app")
        ))
        assertFalse(FeaturePolicyEngine.shouldBlockBackgroundStart(
            config, FeaturePolicyEngine.StartRequest(PackageUser("example.app", 0), 10_001, "caller.app")
        ))
        assertEquals("work-id", FeaturePolicyEngine.identityValue(config, "example.app", 10, "android_id", "real"))
        assertEquals("main-id", FeaturePolicyEngine.identityValue(config, "example.app", 0, "android_id", "real"))
    }



    @Test fun wakeLockMatchesTagAndFlagsNotJustPackage() {
        val config = ThanoxFeatureConfig(
            wakeLockEnabled = true,
            wakeLockRules = mapOf(app.key to listOf(WakeLockRule("gps", 1)))
        )
        assertTrue(FeaturePolicyEngine.isWakeLockBlocked(config, app, "gps", 1))
        assertFalse(FeaturePolicyEngine.isWakeLockBlocked(config, app, "audio", 1))
        assertFalse(FeaturePolicyEngine.isWakeLockBlocked(config, app, "gps", 2))
    }

    @Test fun wakeLockWildcardBlocksAllTagsAndFlagsForOnlyTheSelectedApp() {
        val config = ThanoxFeatureConfig(
            wakeLockEnabled = true,
            wakeLockRules = mapOf(app.key to listOf(WakeLockRule("*", -1)))
        )
        assertTrue(FeaturePolicyEngine.isWakeLockBlocked(config, app, "gps", 1))
        assertTrue(FeaturePolicyEngine.isWakeLockBlocked(config, app, "audio", 6))
        assertFalse(FeaturePolicyEngine.isWakeLockBlocked(config, PackageUser("other.app", 0), "gps", 1))
    }

    @Test fun shortcutRulesArePackageScopedAndSupportRegex() {
        val config = ThanoxFeatureConfig(
            shortcutCleanerEnabled = true,
            shortcutPackages = setOf("example.app"),
            shortcutRules = listOf(ShortcutRule("example.app", setOf("Remove"), setOf("^Promo.*")))
        )
        assertTrue(FeaturePolicyEngine.shouldRemoveDynamicShortcut(config, "example.app", "Remove"))
        assertTrue(FeaturePolicyEngine.shouldRemoveDynamicShortcut(config, "example.app", "Promo offer"))
        assertFalse(FeaturePolicyEngine.shouldRemoveDynamicShortcut(config, "other.app", "Remove"))
    }


    @Test fun identityMaskFallsBackForUnsetFieldsAndUnselectedApps() {
        val config = ThanoxFeatureConfig(
            privacyEnabled = true,
            identityProfiles = listOf(IdentityProfile("p1", "test", mapOf("android_id" to "masked"))),
            identityProfileByPackage = mapOf("example.app" to "p1")
        )
        assertEquals("masked", FeaturePolicyEngine.identityValue(config, "example.app", "android_id", "real"))
        assertEquals("real", FeaturePolicyEngine.identityValue(config, "example.app", "imei", "real"))
        assertEquals("real", FeaturePolicyEngine.identityValue(config, "other.app", "android_id", "real"))
    }

    @Test fun appOpsModePreservesDistinctModesAndGlobalSwitch() {
        val config = ThanoxFeatureConfig(
            appOpsEnabled = true,
            appOps = mapOf(app.key to listOf(AppOpRule(26, 2)))
        )
        assertEquals(2, FeaturePolicyEngine.appOpMode(config, app, 26))
        assertNull(FeaturePolicyEngine.appOpMode(config.copy(appOpsEnabled = false), app, 26))
        assertNull(FeaturePolicyEngine.appOpMode(config, app, 27))
    }

    @Test fun sensorBlockingIsUserScopedAndRequiresGlobalEnable() {
        val userTenApp = PackageUser("example.app", 10)
        val config = ThanoxFeatureConfig(
            sensorBlockEnabled = true,
            sensorBlockedPackages = setOf(userTenApp.key)
        )
        assertTrue(FeaturePolicyEngine.shouldBlockSensors(config, userTenApp))
        assertFalse(FeaturePolicyEngine.shouldBlockSensors(config, app))
        assertFalse(FeaturePolicyEngine.shouldBlockSensors(config.copy(sensorBlockEnabled = false), userTenApp))
    }

    @Test fun shortcutCodecLoadsOriginalThanoxDefaultRulesWhenNoConfigExists() {
        val config = ThanoxFeatureConfigCodec.decode("{}")
        assertTrue("卸载" in config.shortcutCommonRegexes)
        assertTrue(config.shortcutRules.any {
            it.packageName == "com.xunmeng.pinduoduo" && "现金可提现" in it.exactLabels
        })
    }

    @Test fun configCodecRoundTripsFeatureRules() {
        val original = ThanoxFeatureConfig(
            backgroundRunningCleanup = setOf(app.key),
            backgroundStartEnabled = true,
            backgroundStartBlocked = setOf(app.key),
            backgroundStartRules = listOf("ALLOW com.android.shell example.app", "DENY * example.app"),
            backgroundStartDisabledRules = setOf("DENY * example.app"),
            manualCleanupRequestId = 1_765_500_000_000L,
            wakeLockRules = mapOf(app.key to listOf(WakeLockRule("tag", 7))),
            identityProfiles = listOf(
                IdentityProfile("id", "Profile", mapOf("android_id" to "value"), createAt = 1234L, showN = true)
            ),
            identityProfileByPackage = mapOf(app.key to "id"),
            sensorBlockEnabled = true,
            sensorBlockedPackages = setOf(app.key),
            standbyServiceExceptions = setOf("0:example.app/example.app.SyncService")
        )
        val decoded = ThanoxFeatureConfigCodec.decode(ThanoxFeatureConfigCodec.encode(original))
        assertTrue(decoded.backgroundStartEnabled)
        assertEquals(original.backgroundRunningCleanup, decoded.backgroundRunningCleanup)
        assertEquals(original.backgroundStartBlocked, decoded.backgroundStartBlocked)
        assertEquals(original.backgroundStartRules, decoded.backgroundStartRules)
        assertEquals(original.backgroundStartDisabledRules, decoded.backgroundStartDisabledRules)
        assertEquals(original.manualCleanupRequestId, decoded.manualCleanupRequestId)
        assertEquals(original.wakeLockRules, decoded.wakeLockRules)
        assertEquals(original.identityProfiles, decoded.identityProfiles)
        assertEquals(original.identityProfileByPackage, decoded.identityProfileByPackage)
        assertEquals(original.sensorBlockEnabled, decoded.sensorBlockEnabled)
        assertEquals(original.sensorBlockedPackages, decoded.sensorBlockedPackages)
        assertEquals(original.standbyServiceExceptions, decoded.standbyServiceExceptions)
    }
}
