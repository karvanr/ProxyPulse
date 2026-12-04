package com.example.domain.parser

import java.util.Locale

data class CountryMatch(
    val countryCode: String,
    val flagEmoji: String
)

/**
 * Detects country ISO codes from flag emojis in proxy remarks and resolves localized
 * country display names with graceful fallback when ICU lacks Kurdish region data.
 */
object CountryFlagDetector {

    private const val REGIONAL_INDICATOR_START = 0x1F1E6
    private const val REGIONAL_INDICATOR_END = 0x1F1FF

    /**
     * Extracts the first valid two-letter Regional Indicator flag emoji (e.g. 🇩🇪 -> DE)
     * from [text], or returns null if none is found.
     */
    fun detectFromText(text: String): CountryMatch? {
        if (text.isEmpty()) return null
        val codePoints = mutableListOf<Int>()
        var offset = 0
        while (offset < text.length) {
            val cp = text.codePointAt(offset)
            codePoints.add(cp)
            offset += Character.charCount(cp)
        }

        for (i in 0 until codePoints.size - 1) {
            val first = codePoints[i]
            val second = codePoints[i + 1]
            if (first in REGIONAL_INDICATOR_START..REGIONAL_INDICATOR_END &&
                second in REGIONAL_INDICATOR_START..REGIONAL_INDICATOR_END
            ) {
                val c1 = ('A'.code + (first - REGIONAL_INDICATOR_START)).toChar()
                val c2 = ('A'.code + (second - REGIONAL_INDICATOR_START)).toChar()
                val iso = "$c1$c2"
                val emoji = String(intArrayOf(first, second), 0, 2)
                return CountryMatch(countryCode = iso, flagEmoji = emoji)
            }
        }
        return null
    }

    /** Converts a 2-letter ISO 3166-1 alpha-2 code (e.g. "IR") into a flag emoji ("🇮🇷"). */
    fun flagForCountryCode(countryCode: String?): String? {
        val code = countryCode?.trim()?.uppercase(Locale.ROOT) ?: return null
        if (code.length != 2 || !code[0].isLetter() || !code[1].isLetter()) return null
        val cp1 = REGIONAL_INDICATOR_START + (code[0].code - 'A'.code)
        val cp2 = REGIONAL_INDICATOR_START + (code[1].code - 'A'.code)
        return String(intArrayOf(cp1, cp2), 0, 2)
    }

    /**
     * Resolves a localized country name for [countryCode] in [appLocale].
     * Falls back to English if ICU lacks localized country names (commonly the case for ckb/kmr
     * on older Android/ICU builds) so raw two-letter codes are avoided where possible.
     */
    fun displayCountryName(countryCode: String?, appLocale: Locale): String? {
        val code = countryCode?.trim()?.uppercase(Locale.ROOT) ?: return null
        if (code.length != 2) return null
        val regionLocale = Locale.Builder().setRegion(code).build()
        val localized = regionLocale.getDisplayCountry(appLocale)
        if (localized.isNotBlank() && !localized.equals(code, ignoreCase = true)) {
            return localized
        }
        val english = regionLocale.getDisplayCountry(Locale.ENGLISH)
        return english.takeIf { it.isNotBlank() } ?: code
    }
}
