package com.example.core.i18n

import android.content.Context
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.example.R
import com.example.domain.parser.CountryFlagDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [24, 35])
class LocaleQualifierRobolectricTest {

    @Test
    fun `resource qualifiers resolve all 5 languages including values-b+ckb and values-b+kmr`() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val manager = LocaleManager(baseContext)

        assertEquals("en", manager.createLocaleAwareContext(baseContext, AppLanguage.EN).getString(R.string.locale_qualifier_tag))
        assertEquals("fa", manager.createLocaleAwareContext(baseContext, AppLanguage.FA).getString(R.string.locale_qualifier_tag))
        assertEquals("ar", manager.createLocaleAwareContext(baseContext, AppLanguage.AR).getString(R.string.locale_qualifier_tag))
        assertEquals("ckb", manager.createLocaleAwareContext(baseContext, AppLanguage.CKB).getString(R.string.locale_qualifier_tag))
        assertEquals("kmr", manager.createLocaleAwareContext(baseContext, AppLanguage.KMR).getString(R.string.locale_qualifier_tag))
    }

    @Test
    fun `explicit layout direction maps RTL for fa ar ckb and LTR for en kmr`() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val manager = LocaleManager(baseContext)

        assertEquals(LayoutDirection.Rtl, manager.resolveLayoutDirection(AppLanguage.FA))
        assertEquals(LayoutDirection.Rtl, manager.resolveLayoutDirection(AppLanguage.AR))
        assertEquals(LayoutDirection.Rtl, manager.resolveLayoutDirection(AppLanguage.CKB))
        assertEquals(LayoutDirection.Ltr, manager.resolveLayoutDirection(AppLanguage.EN))
        assertEquals(LayoutDirection.Ltr, manager.resolveLayoutDirection(AppLanguage.KMR))
    }

    @Test
    fun `relative time plurals handle Arabic CLDR categories and all supported locales`() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val manager = LocaleManager(baseContext)
        val now = 1_700_000_000_000L

        // Arabic 1 minute (one), 2 minutes (two), 5 minutes (few), 15 minutes (many)
        val arCtx = manager.createLocaleAwareContext(baseContext, AppLanguage.AR)
        val ar1 = NumberFormatter.formatRelativeTime(arCtx, now - 60_000L, now, AppLanguage.AR, NumeralsMode.WESTERN)
        val ar2 = NumberFormatter.formatRelativeTime(arCtx, now - 120_000L, now, AppLanguage.AR, NumeralsMode.WESTERN)
        val ar5 = NumberFormatter.formatRelativeTime(arCtx, now - 300_000L, now, AppLanguage.AR, NumeralsMode.WESTERN)
        val ar15 = NumberFormatter.formatRelativeTime(arCtx, now - 900_000L, now, AppLanguage.AR, NumeralsMode.WESTERN)

        assertEquals("قبل دقيقة واحدة", ar1)
        assertEquals("قبل دقيقتين", ar2)
        assertEquals("قبل 5 دقائق", ar5)
        assertEquals("قبل 15 دقيقة", ar15)

        // Persian, Sorani, Kurmanji, English
        val faCtx = manager.createLocaleAwareContext(baseContext, AppLanguage.FA)
        assertEquals("۵ دقیقه پیش", NumberFormatter.formatRelativeTime(faCtx, now - 300_000L, now, AppLanguage.FA))

        val ckbCtx = manager.createLocaleAwareContext(baseContext, AppLanguage.CKB)
        assertEquals("٥ خولەک لەمەوبەر", NumberFormatter.formatRelativeTime(ckbCtx, now - 300_000L, now, AppLanguage.CKB))

        val kmrCtx = manager.createLocaleAwareContext(baseContext, AppLanguage.KMR)
        assertEquals("Berî 1 deqîqeyê", NumberFormatter.formatRelativeTime(kmrCtx, now - 60_000L, now, AppLanguage.KMR))
        assertEquals("Berî 5 deqîqeyan", NumberFormatter.formatRelativeTime(kmrCtx, now - 300_000L, now, AppLanguage.KMR))
    }

    @Test
    fun `CountryFlagDetector falls back gracefully when Kurdish region names are absent`() {
        val deNameEn = CountryFlagDetector.displayCountryName("DE", Locale.ENGLISH)
        val deNameCkb = CountryFlagDetector.displayCountryName("DE", Locale.forLanguageTag("ckb"))
        val deNameKmr = CountryFlagDetector.displayCountryName("DE", Locale.forLanguageTag("kmr"))

        assertEquals("Germany", deNameEn)
        assertFalse(deNameCkb.isNullOrBlank())
        assertFalse(deNameKmr.isNullOrBlank())
        assertTrue(deNameCkb != "DE" && deNameKmr != "DE")
    }
}
