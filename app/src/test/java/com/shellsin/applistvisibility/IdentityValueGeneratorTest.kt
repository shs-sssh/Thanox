package com.shellsin.applistvisibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IdentityValueGeneratorTest {
    @Test
    fun carrierFieldsAreGeneratedAsOneConsistentProfile() {
        repeat(100) {
            val values = IdentityValueGenerator.randomCarrierValues()
            assertEquals(values["sim_country_iso"], values["network_country_iso"])
            assertEquals(values["sim_operator"], values["network_operator"])
            assertEquals(values["sim_operator_name"], values["network_operator_name"])
            assertTrue(values["sim_country_iso"].orEmpty().matches(Regex("[A-Z]{2}")))
            assertTrue(values["sim_operator"].orEmpty().matches(Regex("\\d{5,6}")))
            assertTrue(values["line1_number"].orEmpty().matches(Regex("\\+\\d{8,15}")))
            assertTrue(values["sim_serial"].orEmpty().matches(Regex("\\d{20}")))
            assertEquals(
                IdentityValueGenerator.carrierFields,
                IdentityValueGenerator.carrierFields.intersect(values.keys)
            )
        }
    }

    @Test
    fun selectingAnyCarrierFieldUsesTheCoherentProfileGenerator() {
        repeat(30) {
            val simCountry = IdentityValueGenerator.randomValue("sim_country_iso")
            val mccMnc = IdentityValueGenerator.randomValue("sim_operator")
            val carrierName = IdentityValueGenerator.randomValue("network_operator_name")
            assertTrue(simCountry.matches(Regex("[A-Z]{2}")))
            assertTrue(mccMnc.matches(Regex("\\d{5,6}")))
            assertTrue(carrierName.isNotBlank())
        }
    }

    @Test
    fun deviceIdentifiersKeepTheirExpectedShapes() {
        assertTrue(IdentityValueGenerator.randomValue("android_id").matches(Regex("[0-9a-f]{16}")))
        assertTrue(IdentityValueGenerator.randomValue("imei_0").matches(Regex("\\d{15}")))
        assertTrue(IdentityValueGenerator.randomValue("meid_0").matches(Regex("[0-9A-F]{14}")))
    }
}
