package com.example.core.i18n

import androidx.annotation.StringRes
import androidx.compose.ui.unit.LayoutDirection
import androidx.core.text.layoutDirection
import com.example.R
import java.util.Locale

/**
 * Supported application languages in ProxyPulse.
 * Note: ckb (Central Kurdish / Sorani) uses Arabic script and is RTL;
 * kmr (Northern Kurdish / Kurmanji) uses Latin script and is LTR.
 */
enum class AppLanguage(
    val languageTag: String,
    val isRtl: Boolean?,
    @StringRes val nativeNameRes: Int
) {
    SYSTEM(
        languageTag = "",
        isRtl = null,
        nativeNameRes = R.string.language_option_system
    ),
    FA(
        languageTag = "fa",
        isRtl = true,
        nativeNameRes = R.string.language_native_fa
    ),
    EN(
        languageTag = "en",
        isRtl = false,
        nativeNameRes = R.string.language_native_en
    ),
    AR(
        languageTag = "ar",
        isRtl = true,
        nativeNameRes = R.string.language_native_ar
    ),
    CKB(
        languageTag = "ckb",
        isRtl = true,
        nativeNameRes = R.string.language_native_ckb
    ),
    KMR(
        languageTag = "kmr",
        isRtl = false,
        nativeNameRes = R.string.language_native_kmr
    );

    fun toLocale(systemLocale: Locale = Locale.getDefault()): Locale {
        return if (this == SYSTEM) {
            systemLocale
        } else {
            Locale.forLanguageTag(languageTag)
        }
    }

    fun resolveLayoutDirection(systemLocale: Locale = Locale.getDefault()): LayoutDirection {
        val rtl = isRtl ?: isLocaleRtl(systemLocale)
        return if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
    }

    companion object {
        fun fromTag(tag: String?): AppLanguage {
            val normalized = tag?.trim()?.lowercase(Locale.ROOT).orEmpty()
            if (normalized.isEmpty()) return SYSTEM
            return when {
                normalized == "fa" || normalized.startsWith("fa-") -> FA
                normalized == "ar" || normalized.startsWith("ar-") -> AR
                normalized == "ckb" || normalized.startsWith("ckb-") -> CKB
                normalized == "kmr" || normalized.startsWith("kmr-") -> KMR
                normalized == "en" || normalized.startsWith("en-") -> EN
                else -> SYSTEM
            }
        }

        fun isLocaleRtl(locale: Locale): Boolean {
            val lang = locale.language.lowercase(Locale.ROOT)
            if (lang == "fa" || lang == "ar" || lang == "ckb" || lang == "he" || lang == "iw" || lang == "ur") {
                return true
            }
            return locale.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
        }
    }
}
