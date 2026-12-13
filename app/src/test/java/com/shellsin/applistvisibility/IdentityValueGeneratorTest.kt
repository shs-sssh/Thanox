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
            assertTrue(values["sim_country_iso"].orEmpty().matches(Regex("[a-z]{2}")))
            assertTrue(values["sim_operator"].orEmpty().matches(Regex("\\d{5,6}")))
            assertTrue(values["line1_number"].orEmpty().matches(Regex("\\+\\d{8,15}")))
            val simSerial = values["sim_serial"].orEmpty()
            assertTrue(simSerial.matches(Regex("\\d{20}")))
            val dialCode = mapOf(
                "sg" to "65", "us" to "1", "gb" to "44", "au" to "61",
                "jp" to "81", "kr" to "82", "ca" to "1", "fr" to "33",
                "de" to "49", "hk" to "852", "tw" to "886", "cn" to "86"
            ).getValue(values["sim_country_iso"].orEmpty())
            val mnc = values["sim_operator"].orEmpty().drop(3)
            assertTrue(simSerial.startsWith("89$dialCode$mnc"))
            assertTrue(isLuhnValid(simSerial))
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
            assertTrue(simCountry.matches(Regex("[a-z]{2}")))
            assertTrue(mccMnc.matches(Regex("\\d{5,6}")))
            assertTrue(carrierName.isNotBlank())
        }
    }

    private fun isLuhnValid(value: String): Boolean {
        var sum = 0
        value.reversed().forEachIndexed { index, char ->
            var digit = char.digitToInt()
            if (index % 2 == 1) digit *= 2
            sum += digit / 10 + digit % 10
        }
        return sum % 10 == 0
    }

    @Test
    fun deviceIdentifiersKeepTheirExpectedShapes() {
        assertTrue(IdentityValueGenerator.randomValue("android_id").matches(Regex("[0-9a-f]{16}")))
        assertTrue(IdentityValueGenerator.randomValue("imei_0").matches(Regex("\\d{15}")))
        assertTrue(IdentityValueGenerator.randomValue("meid_0").matches(Regex("[0-9A-F]{14}")))
    }
}
