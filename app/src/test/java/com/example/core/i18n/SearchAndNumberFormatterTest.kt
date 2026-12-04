package com.example.core.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class SearchAndNumberFormatterTest {

    @Test
    fun `normalizeForSearch unifies Arabic and Persian variants and strips diacritics`() {
        val arabic = "سِرْفَرْ أَلْمَانِيَا — يـي كـك ١٢٣"
        val persian = "سرفر المانیا — یی کک ۱۲۳"
        assertEquals(
            SearchNormalizer.normalizeForSearch(persian),
            SearchNormalizer.normalizeForSearch(arabic)
        )
        assertEquals("سرفر المانیا — یی کک 123", SearchNormalizer.normalizeForSearch(arabic))
    }

    @Test
    fun `normalizeForSearch preserves Sorani Kurdish letters and normalizes Kurmanji Latin`() {
        val sorani = "سێرڤەری ڕاستەوخۆی کوردستان ڵێرە ۆ"
        val normalizedSorani = SearchNormalizer.normalizeForSearch(sorani)
        assertTrue(normalizedSorani.contains('ە'))
        assertTrue(normalizedSorani.contains('ڕ'))
        assertTrue(normalizedSorani.contains('ڵ'))
        assertTrue(normalizedSorani.contains('ێ'))
        assertTrue(normalizedSorani.contains('ۆ'))
        assertTrue(normalizedSorani.contains('ڤ'))

        val kurmanjiNfc = "Servera ÇÊÎŞÛ çêîşû"
        val kurmanjiAscii = "servera ceisu ceisu"
        assertEquals(kurmanjiAscii, SearchNormalizer.normalizeForSearch(kurmanjiNfc))
        val kurmanjiNfd = "Servera c\u0327e\u0302i\u0302s\u0327u\u0302"
        assertEquals("servera ceisu", SearchNormalizer.normalizeForSearch(kurmanjiNfd))
    }

    @Test
    fun `percentDecodeUtf8 decodes multibyte emojis and handles malformed sequences safely`() {
        val decoded = SearchNormalizer.percentDecodeUtf8("%F0%9F%87%AE%F0%9F%87%B7%20%DA%A9%D9%88%D8%B1%D8%AF%DB%8C")
        assertEquals("🇮🇷 کوردی", decoded)

        val malformed = SearchNormalizer.percentDecodeUtf8("Server%ZZ%20Name%2")
        assertEquals("Server%ZZ Name%2", malformed)
    }

    @Test
    fun `NumberFormatter respects Auto Western and Local numeral modes`() {
        assertEquals("۱۲۳۴۵", NumberFormatter.formatInteger(12345, AppLanguage.FA, NumeralsMode.AUTO))
        assertEquals("12345", NumberFormatter.formatInteger(12345, AppLanguage.FA, NumeralsMode.WESTERN))
        assertEquals("١٢٣٤٥", NumberFormatter.formatInteger(12345, AppLanguage.AR, NumeralsMode.AUTO))
        assertEquals("١٢٣٤٥", NumberFormatter.formatInteger(12345, AppLanguage.CKB, NumeralsMode.AUTO))
        assertEquals("12345", NumberFormatter.formatInteger(12345, AppLanguage.KMR, NumeralsMode.LOCAL))
        assertEquals("12345", NumberFormatter.formatInteger(12345, AppLanguage.EN, NumeralsMode.LOCAL))
    }

    @Test
    fun `technical latency always uses Western digits with LTR isolates`() {
        val formatted = NumberFormatter.formatLatencyMs(120)
        assertEquals("\u2066120 ms\u2069", formatted)
        assertEquals("\u206642 ms\u2069", NumberFormatter.formatLatencyMs(42))
    }

    @Test
    fun `Jalali calendar formats Persian dates by default and supports Gregorian switch`() {
        // 2025-03-21 12:00:00 UTC -> 1404/01/01 in Jalali (Nowruz 1404)
        val epochMs = 1742558400000L
        val jalali = NumberFormatter.formatDateTime(
            epochMs = epochMs,
            language = AppLanguage.FA,
            calendarMode = CalendarMode.AUTO,
            numeralsMode = NumeralsMode.WESTERN
        )
        assertTrue("Expected Jalali year 1404 in '$jalali'", jalali.startsWith("1404/"))

        val gregorian = NumberFormatter.formatDateTime(
            epochMs = epochMs,
            language = AppLanguage.FA,
            calendarMode = CalendarMode.GREGORIAN,
            numeralsMode = NumeralsMode.WESTERN
        )
        assertFalse("Expected Gregorian date, got '$gregorian'", gregorian.startsWith("1404/"))
    }

    @Test
    fun `Kurdish date formatting avoids raw ICU M01 placeholders`() {
        val epochMs = 1742558400000L
        val ckbDate = NumberFormatter.formatDateTime(
            epochMs = epochMs,
            language = AppLanguage.CKB,
            calendarMode = CalendarMode.AUTO,
            numeralsMode = NumeralsMode.WESTERN
        )
        val kmrDate = NumberFormatter.formatDateTime(
            epochMs = epochMs,
            language = AppLanguage.KMR,
            calendarMode = CalendarMode.AUTO,
            numeralsMode = NumeralsMode.WESTERN
        )
        assertFalse(ckbDate.contains("M0"))
        assertFalse(kmrDate.contains("M0"))
        assertTrue(kmrDate.contains("2025-03-21"))
    }
}
