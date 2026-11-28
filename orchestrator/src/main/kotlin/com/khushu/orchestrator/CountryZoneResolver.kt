package com.khushu.orchestrator

import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round

/**
 * Deterministic offline resolver mapping ISO-3166 country codes + longitude to a
 * valid IANA [ZoneId], used when selecting a city abroad without network lookup.
 */
internal object CountryZoneResolver {

    private val singleZoneByCountry = mapOf(
        "AE" to "Asia/Dubai",
        "AF" to "Asia/Kabul",
        "AL" to "Europe/Tirane",
        "AT" to "Europe/Vienna",
        "AZ" to "Asia/Baku",
        "BA" to "Europe/Sarajevo",
        "BD" to "Asia/Dhaka",
        "BE" to "Europe/Brussels",
        "BG" to "Europe/Sofia",
        "BH" to "Asia/Bahrain",
        "BN" to "Asia/Brunei",
        "CH" to "Europe/Zurich",
        "CN" to "Asia/Shanghai",
        "CZ" to "Europe/Prague",
        "DE" to "Europe/Berlin",
        "DK" to "Europe/Copenhagen",
        "DZ" to "Africa/Algiers",
        "EG" to "Africa/Cairo",
        "FI" to "Europe/Helsinki",
        "FR" to "Europe/Paris",
        "GB" to "Europe/London",
        "GR" to "Europe/Athens",
        "HK" to "Asia/Hong_Kong",
        "HR" to "Europe/Zagreb",
        "HU" to "Europe/Budapest",
        "IE" to "Europe/Dublin",
        "IL" to "Asia/Jerusalem",
        "IN" to "Asia/Kolkata",
        "IQ" to "Asia/Baghdad",
        "IR" to "Asia/Tehran",
        "IS" to "Atlantic/Reykjavik",
        "IT" to "Europe/Rome",
        "JO" to "Asia/Amman",
        "JP" to "Asia/Tokyo",
        "KE" to "Africa/Nairobi",
        "KG" to "Asia/Bishkek",
        "KR" to "Asia/Seoul",
        "KW" to "Asia/Kuwait",
        "LB" to "Asia/Beirut",
        "LK" to "Asia/Colombo",
        "LY" to "Africa/Tripoli",
        "MA" to "Africa/Casablanca",
        "MV" to "Indian/Maldives",
        "MY" to "Asia/Kuala_Lumpur",
        "NG" to "Africa/Lagos",
        "NL" to "Europe/Amsterdam",
        "NO" to "Europe/Oslo",
        "NP" to "Asia/Kathmandu",
        "NZ" to "Pacific/Auckland",
        "OM" to "Asia/Muscat",
        "PH" to "Asia/Manila",
        "PK" to "Asia/Karachi",
        "PL" to "Europe/Warsaw",
        "PS" to "Asia/Hebron",
        "QA" to "Asia/Qatar",
        "RO" to "Europe/Bucharest",
        "RS" to "Europe/Belgrade",
        "SA" to "Asia/Riyadh",
        "SD" to "Africa/Khartoum",
        "SE" to "Europe/Stockholm",
        "SG" to "Asia/Singapore",
        "SO" to "Africa/Mogadishu",
        "SY" to "Asia/Damascus",
        "TH" to "Asia/Bangkok",
        "TN" to "Africa/Tunis",
        "TR" to "Europe/Istanbul",
        "TW" to "Asia/Taipei",
        "TZ" to "Africa/Dar_es_Salaam",
        "UA" to "Europe/Kyiv",
        "UG" to "Africa/Kampala",
        "UZ" to "Asia/Tashkent",
        "XK" to "Europe/Belgrade",
        "YE" to "Asia/Aden",
        "ZA" to "Africa/Johannesburg",
    )

    private val multiZonesByCountry = mapOf(
        "AU" to listOf("Australia/Perth", "Australia/Darwin", "Australia/Adelaide", "Australia/Brisbane", "Australia/Sydney"),
        "BR" to listOf("America/Rio_Branco", "America/Manaus", "America/Sao_Paulo", "America/Noronha"),
        "CA" to listOf("America/Vancouver", "America/Edmonton", "America/Winnipeg", "America/Toronto", "America/Halifax", "America/St_Johns"),
        "ES" to listOf("Atlantic/Canary", "Europe/Madrid"),
        "ID" to listOf("Asia/Jakarta", "Asia/Makassar", "Asia/Jayapura"),
        "KZ" to listOf("Asia/Aqtau", "Asia/Aqtobe", "Asia/Almaty"),
        "MX" to listOf("America/Tijuana", "America/Hermosillo", "America/Mexico_City", "America/Cancun"),
        "PT" to listOf("Atlantic/Azores", "Europe/Lisbon"),
        "RU" to listOf(
            "Europe/Kaliningrad", "Europe/Moscow", "Asia/Yekaterinburg", "Asia/Omsk",
            "Asia/Krasnoyarsk", "Asia/Irkutsk", "Asia/Yakutsk", "Asia/Vladivostok", "Asia/Kamchatka",
        ),
        "US" to listOf(
            "Pacific/Honolulu", "America/Anchorage", "America/Los_Angeles",
            "America/Denver", "America/Chicago", "America/New_York",
        ),
    )

    fun resolve(countryCode: String?, longitudeDeg: Double): ZoneId? {
        val code = countryCode?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.length == 2 } ?: return null
        singleZoneByCountry[code]?.let { id ->
            return runCatching { ZoneId.of(id) }.getOrNull()
        }
        val candidates = multiZonesByCountry[code] ?: return null
        val solarOffsetHours = round(longitudeDeg / 15.0)
        val probe = Instant.EPOCH
        val best = candidates.mapNotNull { id ->
            runCatching { ZoneId.of(id) }.getOrNull()
        }.minByOrNull { zone ->
            val stdHours = zone.rules.getStandardOffset(probe).totalSeconds / 3600.0
            abs(stdHours - solarOffsetHours)
        }
        return best
    }
}
