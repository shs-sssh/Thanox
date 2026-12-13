package com.shellsin.applistvisibility

import java.security.SecureRandom

internal data class CarrierIdentity(
    val countryIso: String,
    val mccMnc: String,
    val operatorName: String,
    val dialCode: String,
    val phoneDigits: Int
)

internal object IdentityValueGenerator {
    private val random = SecureRandom()

    val carrierFields = setOf(
        "sim_country_iso", "sim_operator", "sim_operator_name",
        "network_country_iso", "network_operator", "network_operator_name",
        "line1_number", "sim_serial"
    )

    private val carriers = listOf(
        CarrierIdentity("SG", "52501", "Singtel", "65", 8),
        CarrierIdentity("SG", "52503", "M1", "65", 8),
        CarrierIdentity("SG", "52505", "StarHub", "65", 8),
        CarrierIdentity("SG", "52510", "SIMBA", "65", 8),

        CarrierIdentity("US", "310410", "AT&T", "1", 10),
        CarrierIdentity("US", "310260", "T-Mobile", "1", 10),
        CarrierIdentity("US", "311480", "Verizon", "1", 10),

        CarrierIdentity("GB", "23415", "Vodafone UK", "44", 10),
        CarrierIdentity("GB", "23430", "EE", "44", 10),
        CarrierIdentity("GB", "23410", "O2 UK", "44", 10),
        CarrierIdentity("GB", "23420", "Three UK", "44", 10),

        CarrierIdentity("AU", "50501", "Telstra", "61", 9),
        CarrierIdentity("AU", "50502", "Optus", "61", 9),
        CarrierIdentity("AU", "50503", "Vodafone AU", "61", 9),

        CarrierIdentity("JP", "44010", "NTT DOCOMO", "81", 10),
        CarrierIdentity("JP", "44020", "SoftBank", "81", 10),
        CarrierIdentity("JP", "44050", "KDDI", "81", 10),

        CarrierIdentity("KR", "45005", "SK Telecom", "82", 10),
        CarrierIdentity("KR", "45008", "KT", "82", 10),
        CarrierIdentity("KR", "45006", "LG U+", "82", 10),

        CarrierIdentity("CA", "302720", "Rogers", "1", 10),
        CarrierIdentity("CA", "302610", "Bell", "1", 10),
        CarrierIdentity("CA", "302220", "TELUS", "1", 10),

        CarrierIdentity("FR", "20801", "Orange France", "33", 9),
        CarrierIdentity("FR", "20810", "SFR", "33", 9),
        CarrierIdentity("FR", "20815", "Free Mobile", "33", 9),

        CarrierIdentity("DE", "26201", "Telekom.de", "49", 10),
        CarrierIdentity("DE", "26202", "Vodafone DE", "49", 10),
        CarrierIdentity("DE", "26207", "O2-de", "49", 10),

        CarrierIdentity("HK", "45400", "CSL", "852", 8),
        CarrierIdentity("HK", "45403", "3HK", "852", 8),
        CarrierIdentity("HK", "45406", "SmarTone", "852", 8),

        CarrierIdentity("TW", "46692", "Chunghwa Telecom", "886", 9),
        CarrierIdentity("TW", "46697", "Taiwan Mobile", "886", 9),
        CarrierIdentity("TW", "46601", "FarEasTone", "886", 9),

        CarrierIdentity("CN", "46000", "中国移动", "86", 11),
        CarrierIdentity("CN", "46001", "中国联通", "86", 11),
        CarrierIdentity("CN", "46003", "中国电信", "86", 11)
    )

    fun randomCarrierValues(): Map<String, String> {
        val carrier = carriers[random.nextInt(carriers.size)]
        val values = linkedMapOf(
            // TelephonyManager returns ISO-3166 alpha-2 country codes in lowercase.
            "sim_country_iso" to carrier.countryIso.lowercase(),
            "sim_operator" to carrier.mccMnc,
            "sim_operator_name" to carrier.operatorName,
            "network_country_iso" to carrier.countryIso.lowercase(),
            "network_operator" to carrier.mccMnc,
            "network_operator_name" to carrier.operatorName
        )
        values["line1_number"] = "+${carrier.dialCode}${digits(carrier.phoneDigits)}"
        // ICCID issuer identification is tied to the selected carrier entry.
        // Keep the same country/operator pair rather than deriving the prefix
        // from the telephone country calling code alone.
        val iccidIssuerPrefix = "89${carrier.dialCode}${carrier.mccMnc.drop(3)}"
        val iccidBaseLength = 19
        val iccidBase = iccidIssuerPrefix +
            digits((iccidBaseLength - iccidIssuerPrefix.length).coerceAtLeast(1))
        values["sim_serial"] = iccidBase.take(iccidBaseLength) +
            luhnCheckDigit(iccidBase.take(iccidBaseLength))
        return values
    }

    fun randomValue(field: String): String = when {
        field == "android_id" -> hex(16)
        field == "serial" -> randomString("ABCDEFGHJKLMNPQRSTUVWXYZ0123456789", 12)
        field == "device_id" || field.startsWith("imei_") -> {
            val base = digits(14)
            base + luhnCheckDigit(base)
        }
        field.startsWith("meid_") -> hex(14).uppercase()
        field.endsWith("_country_iso") ||
            field.endsWith("_operator") ||
            field.endsWith("_operator_name") ||
            field == "line1_number" ||
            field == "sim_serial" -> randomCarrierValues()[field].orEmpty()
        else -> hex(12)
    }

    private fun digits(length: Int) = buildString(length) {
        repeat(length) { append(random.nextInt(10)) }
    }

    private fun hex(length: Int) = buildString(length) {
        repeat(length) { append("0123456789abcdef"[random.nextInt(16)]) }
    }

    private fun randomString(alphabet: String, length: Int) = buildString(length) {
        repeat(length) { append(alphabet[random.nextInt(alphabet.length)]) }
    }

    private fun luhnCheckDigit(base: String): String {
        var sum = 0
        base.reversed().forEachIndexed { index, char ->
            var digit = char.digitToInt()
            if (index % 2 == 0) digit *= 2
            sum += digit / 10 + digit % 10
        }
        return ((10 - sum % 10) % 10).toString()
    }
}
