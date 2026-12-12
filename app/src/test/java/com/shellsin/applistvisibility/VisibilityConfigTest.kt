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
            scope = mapOf("caller.app" to AppRule(useWhitelist = true, applyTemplates = setOf("allowed")))
        )
        assertFalse(VisibilityConfigCodec.shouldHide(config, "caller.app", "visible.app", emptySet()))
        assertTrue(VisibilityConfigCodec.shouldHide(config, "caller.app", "secret.app", emptySet()))
    }

    @Test fun whitelistTemplateCanExcludeSystemAppsFromFiltering() {
        val config = VisibilityConfig(
            templates = mapOf("allowed" to VisibilityTemplate(isWhitelist = true, appList = setOf("visible.app"))),
            scope = mapOf("caller.app" to AppRule(useWhitelist = true, excludeSystemApps = true, applyTemplates = setOf("allowed")))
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

    @Test fun blacklistOppositeListOverridesASelectedTemplate() {
        val config = VisibilityConfig(
            templates = mapOf("blocked" to VisibilityTemplate(appList = setOf("secret.app", "exception.app"))),
            scope = mapOf(
                "caller.app" to AppRule(
                    applyTemplates = setOf("blocked"),
                    extraOppositeAppList = setOf("0:exception.app")
                )
            )
        )
        assertTrue(VisibilityConfigCodec.shouldHide(config, "caller.app", "secret.app", emptySet()))
        assertFalse(VisibilityConfigCodec.shouldHide(config, "caller.app", "exception.app", emptySet()))
    }

    @Test fun whitelistOppositeListOverridesAnAllowedTemplate() {
        val config = VisibilityConfig(
            templates = mapOf("allowed" to VisibilityTemplate(isWhitelist = true, appList = setOf("visible.app", "blocked.app"))),
            scope = mapOf(
                "caller.app" to AppRule(
                    useWhitelist = true,
                    applyTemplates = setOf("allowed"),
                    extraOppositeAppList = setOf("0:blocked.app")
                )
            )
        )
        assertFalse(VisibilityConfigCodec.shouldHide(config, "caller.app", "visible.app", emptySet()))
        assertTrue(VisibilityConfigCodec.shouldHide(config, "caller.app", "blocked.app", emptySet()))
    }

    @Test fun legacyWhitelistTemplateMigratesToWhitelistMode() {
        val legacy = """{
            "configVersion":2,
            "templates":{"allowed":{"isWhitelist":true,"appList":["visible.app"]}},
            "scope":{"caller.app":{"useWhitelist":false,"applyTemplates":["allowed"]}}
        }"""
        val migrated = VisibilityConfigCodec.decode(legacy)
        assertTrue(migrated.scope["0:caller.app"]?.useWhitelist == true)
        assertFalse(VisibilityConfigCodec.shouldHide(migrated, "caller.app", "visible.app", emptySet()))
        assertTrue(VisibilityConfigCodec.shouldHide(migrated, "caller.app", "secret.app", emptySet()))
    }

    @Test fun legacyMixedTemplatesMigrateBlacklistItemsToWhitelistExceptions() {
        val legacy = """{
            "configVersion":2,
            "templates":{
                "allowed":{"isWhitelist":true,"appList":["visible.app"]},
                "blocked":{"isWhitelist":false,"appList":["blocked.app"]}
            },
            "scope":{"caller.app":{
                "useWhitelist":false,
                "applyTemplates":["allowed","blocked"]
            }}
        }"""
        val migrated = VisibilityConfigCodec.decode(legacy)
        val rule = migrated.scope["0:caller.app"]!!
        assertTrue(rule.useWhitelist)
        assertTrue(rule.extraOppositeAppList.contains("0:blocked.app"))
        assertFalse(VisibilityConfigCodec.shouldHide(migrated, "caller.app", "visible.app", emptySet()))
        assertTrue(VisibilityConfigCodec.shouldHide(migrated, "caller.app", "blocked.app", emptySet()))
    }

    @Test fun oppositeExceptionListsSurviveConfigRoundTrip() {
        val config = VisibilityConfig(
            scope = mapOf(
                "caller.app" to AppRule(
                    extraAppList = setOf("0:visible.app"),
                    extraOppositeAppList = setOf("0:blocked.app")
                )
            )
        )
        val decoded = VisibilityConfigCodec.decode(VisibilityConfigCodec.encode(config))
        val rule = decoded.scope["0:caller.app"]!!
        assertTrue(rule.extraAppList.contains("0:visible.app"))
        assertTrue(rule.extraOppositeAppList.contains("0:blocked.app"))
    }

    @Test fun mainSpaceCallerRuleCanTargetAnAppInTheWorkProfile() {
        val config = VisibilityConfig(
            templates = mapOf(
                "work-hidden" to VisibilityTemplate(
                    appList = setOf("10:work.target")
                )
            ),
            scope = mapOf(
                "0:main.caller" to AppRule(applyTemplates = setOf("work-hidden"))
            )
        )
        assertTrue(VisibilityConfigCodec.shouldHide(
            config, "main.caller", "work.target", emptySet(),
            callerUserId = 0, targetUserId = 10
        ))
        assertFalse(VisibilityConfigCodec.shouldHide(
            config, "main.caller", "work.target", emptySet(),
            callerUserId = 0, targetUserId = 0
        ))
        assertFalse(VisibilityConfigCodec.shouldHide(
            config, "main.caller", "work.target", emptySet(),
            callerUserId = 10, targetUserId = 10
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
