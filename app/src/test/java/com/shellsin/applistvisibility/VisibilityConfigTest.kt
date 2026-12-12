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
}
