package com.shellsin.applistvisibility

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisibilityConfigTest {
    @Test fun appDataIsolationIsOffByDefault() {
        assertFalse(VisibilityConfig().forceMountData)
        assertFalse(VisibilityConfigCodec.decode(null).forceMountData)
    }

    @Test fun legacyConfigsMigrateForcedAppDataIsolationToOff() {
        val legacy = """{"configVersion":1,"forceMountData":true}"""
        assertFalse(VisibilityConfigCodec.decode(legacy).forceMountData)
    }

    @Test fun versionTwoCanPersistExplicitOptIn() {
        val encoded = VisibilityConfigCodec.encode(VisibilityConfig(forceMountData = true))
        assertTrue(VisibilityConfigCodec.decode(encoded).forceMountData)
    }

    @Test fun blacklistTemplateHidesOnlyItsSelectedPackages() {
        val config = VisibilityConfig(
            templates = mapOf("blocked" to VisibilityTemplate(isWhitelist = false, appList = setOf("secret.app"))),
            scope = mapOf("caller.app" to AppRule(applyTemplates = setOf("blocked")))
        )
        assertTrue(VisibilityConfigCodec.shouldHide(config, "caller.app", "secret.app", emptySet()))
        assertFalse(VisibilityConfigCodec.shouldHide(config, "caller.app", "visible.app", emptySet()))
    }

    @Test fun whitelistTemplateHidesPackagesOutsideItsSelection() {
        val config = VisibilityConfig(
            templates = mapOf("allowed" to VisibilityTemplate(isWhitelist = true, appList = setOf("visible.app"))),
            scope = mapOf("caller.app" to AppRule(applyTemplates = setOf("allowed")))
        )
        assertFalse(VisibilityConfigCodec.shouldHide(config, "caller.app", "visible.app", emptySet()))
        assertTrue(VisibilityConfigCodec.shouldHide(config, "caller.app", "secret.app", emptySet()))
    }

    @Test fun whitelistTemplateCanExcludeSystemAppsFromFiltering() {
        val config = VisibilityConfig(
            templates = mapOf("allowed" to VisibilityTemplate(isWhitelist = true, appList = setOf("visible.app"))),
            scope = mapOf("caller.app" to AppRule(excludeSystemApps = true, applyTemplates = setOf("allowed")))
        )
        assertFalse(VisibilityConfigCodec.shouldHide(config, "caller.app", "android", setOf("android")))
    }

    @Test fun visibilityRulesAreIsolatedByCallerAndTargetUser() {
        val config = VisibilityConfig(
            templates = mapOf(
                "blocked" to VisibilityTemplate(appList = setOf("13:secret.app"))
            ),
            scope = mapOf("10:caller.app" to AppRule(applyTemplates = setOf("blocked")))
        )
        assertTrue(VisibilityConfigCodec.shouldHide(
            config, "caller.app", "secret.app", emptySet(), callerUserId = 10, targetUserId = 13
        ))
        assertFalse(VisibilityConfigCodec.shouldHide(
            config, "caller.app", "secret.app", emptySet(), callerUserId = 0, targetUserId = 13
        ))
        assertFalse(VisibilityConfigCodec.shouldHide(
            config, "caller.app", "secret.app", emptySet(), callerUserId = 10, targetUserId = 0
        ))
    }

    @Test fun legacyVisibilityPackageNamesMigrateToUserZero() {
        val legacy = VisibilityConfig(
            templates = mapOf("blocked" to VisibilityTemplate(appList = setOf("secret.app"))),
            scope = mapOf("caller.app" to AppRule(applyTemplates = setOf("blocked")))
        )
        val decoded = VisibilityConfigCodec.decode(VisibilityConfigCodec.encode(legacy))
        assertTrue(VisibilityConfigCodec.shouldHide(
            decoded, "caller.app", "secret.app", emptySet(), callerUserId = 0, targetUserId = 0
        ))
    }



}
