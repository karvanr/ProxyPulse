package com.example.core.i18n

import android.content.Context
import android.content.res.Configuration
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.os.LocaleListCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Manages per-app locale switching via [AppCompatDelegate.setApplicationLocales] and creates
 * locale-aware [Context] instances for non-Activity components (VpnService, Notifications,
 * Quick Settings Tile, Glance AppWidget) so translations work reliably even below API 33.
 */
@Singleton
class LocaleManager @Inject constructor(
    @ApplicationContext private val appContext: Context
) {

    /**
     * Applies the chosen [AppLanguage] using AppCompat per-app locales without dropping
     * background services or VPN state.
     */
    fun applyLanguage(language: AppLanguage) {
        val locales = if (language == AppLanguage.SYSTEM) {
            LocaleListCompat.getEmptyLocaleList()
        } else {
            LocaleListCompat.forLanguageTags(language.languageTag)
        }
        AppCompatDelegate.setApplicationLocales(locales)
    }

    /** Returns the currently active [AppLanguage] stored in AppCompatDelegate. */
    fun getCurrentAppliedLanguage(): AppLanguage {
        val tags = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        return if (tags.isBlank()) AppLanguage.SYSTEM else AppLanguage.fromTag(tags.substringBefore(','))
    }

    /** Resolves the concrete [Locale] taking [AppLanguage.SYSTEM] into account. */
    fun resolveLocale(language: AppLanguage): Locale {
        if (language == AppLanguage.SYSTEM) {
            val systemLocales = appContext.resources.configuration.locales
            return if (!systemLocales.isEmpty) systemLocales[0] else Locale.getDefault()
        }
        return language.toLocale()
    }

    /** Resolves explicit Compose [LayoutDirection] for the selected language. */
    fun resolveLayoutDirection(language: AppLanguage): LayoutDirection {
        val locale = resolveLocale(language)
        return language.resolveLayoutDirection(locale)
    }

    /**
     * Builds a [Context] configured with the selected [language]'s [Locale] and layout direction.
     * Essential for Services (VpnService, TileService), Notifications, and Glance Widgets on
     * Android < 13 (API < 33) where AppCompatDelegate does not automatically wrap Service resources.
     */
    fun createLocaleAwareContext(baseContext: Context, language: AppLanguage): Context {
        val targetLocale = resolveLocale(language)
        val config = Configuration(baseContext.resources.configuration)
        config.setLocales(LocaleList(targetLocale))
        config.setLayoutDirection(targetLocale)
        return baseContext.createConfigurationContext(config)
    }
}
