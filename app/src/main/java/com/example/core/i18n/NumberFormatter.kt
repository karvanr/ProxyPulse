package com.example.core.i18n

import android.content.Context
import android.icu.text.DateFormat
import android.icu.text.SimpleDateFormat
import android.icu.util.Calendar
import android.icu.util.ULocale
import com.example.R
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

enum class NumeralsMode {
    AUTO,
    WESTERN,
    LOCAL
}

enum class CalendarMode {
    AUTO,
    JALALI,
    GREGORIAN
}

/**
 * Locale-aware number, technical metric, date/time (including Jalali for Persian),
 * and pluralized relative-time formatter.
 *
 * Technical notes & ICU fallbacks:
 * - Technical metrics (ping ms, IP, ports, speed graph axes) default to Western digits + LTR.
 * - On Android API 24+, `fa` uses ICU `calendar=persian` (`ca=persian`) for Jalali dates by default.
 * - Android/ICU frequently lacks full date/month localization data for `ckb` and `kmr`
 *   (falling back to numeric `yyyy-MM-dd` or English month names). [formatDateTime] detects
 *   root/missing month placeholders and falls back cleanly to ISO-style `yyyy/MM/dd HH:mm`.
 */
object NumberFormatter {

    private val PERSIAN_DIGITS = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')
    private val ARABIC_INDIC_DIGITS = charArrayOf('٠', '١', '٢', '٣', '٤', '٥', '٦', '٧', '٨', '٩')

    fun formatInteger(
        value: Long,
        language: AppLanguage,
        mode: NumeralsMode = NumeralsMode.AUTO,
        systemLocale: Locale = Locale.getDefault()
    ): String {
        val raw = value.toString()
        return applyNumerals(raw, resolveUseLocalDigits(language, mode, systemLocale), language, systemLocale)
    }

    fun formatDecimal(
        value: Double,
        decimals: Int = 1,
        language: AppLanguage,
        mode: NumeralsMode = NumeralsMode.AUTO,
        systemLocale: Locale = Locale.getDefault()
    ): String {
        val raw = String.format(Locale.US, "%.${decimals}f", value)
        return applyNumerals(raw, resolveUseLocalDigits(language, mode, systemLocale), language, systemLocale)
    }

    /** Technical latency always renders with Western digits and LTR isolation. */
    fun formatLatencyMs(latencyMs: Int): String {
        return ltrBidiWrap("$latencyMs ms")
    }

    /** Technical speed string in Mbps/KBps for graphs & badges (always Western digits + LTR). */
    fun formatTechnicalSpeed(bytesPerSec: Long): String {
        val text = when {
            bytesPerSec < 1024L -> "$bytesPerSec B/s"
            bytesPerSec < 1024L * 1024L -> String.format(Locale.US, "%.1f KB/s", bytesPerSec / 1024.0)
            else -> String.format(Locale.US, "%.2f MB/s", bytesPerSec / (1024.0 * 1024.0))
        }
        return ltrBidiWrap(text)
    }

    fun formatBytes(
        bytes: Long,
        language: AppLanguage,
        mode: NumeralsMode = NumeralsMode.AUTO,
        systemLocale: Locale = Locale.getDefault()
    ): String {
        val raw = when {
            bytes < 1024L -> "$bytes B"
            bytes < 1024L * 1024L -> "${(bytes / 1024.0).roundToInt()} KB"
            bytes < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
        }
        val formatted = applyNumerals(raw, resolveUseLocalDigits(language, mode, systemLocale), language, systemLocale)
        return ltrBidiWrap(formatted)
    }

    /**
     * Formats an epoch timestamp according to [language], [calendarMode], and [numeralsMode].
     * Uses Jalali (`ca=persian`) by default when the effective language is Persian (`fa`).
     */
    fun formatDateTime(
        epochMs: Long,
        language: AppLanguage,
        calendarMode: CalendarMode = CalendarMode.AUTO,
        numeralsMode: NumeralsMode = NumeralsMode.AUTO,
        systemLocale: Locale = Locale.getDefault()
    ): String {
        val effectiveLocale = language.toLocale(systemLocale)
        val useJalali = when (calendarMode) {
            CalendarMode.JALALI -> true
            CalendarMode.GREGORIAN -> false
            CalendarMode.AUTO -> effectiveLocale.language.equals("fa", ignoreCase = true)
        }

        val rawFormatted = try {
            if (useJalali) {
                val baseULocale = ULocale.forLocale(effectiveLocale)
                val persianULocale = ULocale.Builder()
                    .setLocale(baseULocale)
                    .setUnicodeLocaleKeyword("ca", "persian")
                    .build()
                val cal = Calendar.getInstance(persianULocale)
                cal.timeInMillis = epochMs
                String.format(
                    Locale.US,
                    "%04d/%02d/%02d %02d:%02d",
                    cal.get(Calendar.YEAR),
                    cal.get(Calendar.MONTH) + 1,
                    cal.get(Calendar.DAY_OF_MONTH),
                    cal.get(Calendar.HOUR_OF_DAY),
                    cal.get(Calendar.MINUTE)
                )
            } else {
                val langTag = effectiveLocale.language.lowercase(Locale.ROOT)
                // ICU often lacks localized month/weekday data for ckb & kmr; fall back cleanly to
                // unambiguous numeric yyyy-MM-dd HH:mm so M01/M02 root codes never leak to the UI.
                if (langTag == "ckb" || langTag == "kmr") {
                    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(epochMs))
                } else {
                    val df = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, effectiveLocale)
                    val out = df.format(Date(epochMs))
                    if (out.contains("M0") || out.contains("M1")) {
                        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(epochMs))
                    } else {
                        out
                    }
                }
            }
        } catch (_: Throwable) {
            formatDateTimeJvmFallback(epochMs, useJalali, effectiveLocale)
        }

        // Normalize digits first to Western, then apply selected numeral style consistently
        val asciiDigits = toWesternDigits(rawFormatted)
        return applyNumerals(
            asciiDigits,
            resolveUseLocalDigits(language, numeralsMode, systemLocale),
            language,
            systemLocale
        )
    }

    /**
     * Formats a localized relative timestamp ("Just now", "5 minutes ago", etc.) using
     * `<plurals>` on [localeAwareContext].
     *
     * On older Android versions (e.g. API 24), ICU CLDR plural tables lack rules for languages
     * like Kurmanji (`kmr`), causing `Resources.getQuantityString(..., 1)` to fall back to `other`.
     * When `count == 1` and `PluralRules` does not select `"one"`, we format the dedicated singular
     * string resource so singular/plural grammar remains accurate across API 24–36+.
     */
    fun formatRelativeTime(
        localeAwareContext: Context,
        timestampMs: Long,
        nowMs: Long = System.currentTimeMillis(),
        language: AppLanguage,
        numeralsMode: NumeralsMode = NumeralsMode.AUTO,
        systemLocale: Locale = Locale.getDefault()
    ): String {
        val diffMs = (nowMs - timestampMs).coerceAtLeast(0L)
        val minutes = (diffMs / 60_000L).toInt()
        val hours = (diffMs / 3_600_000L).toInt()
        val days = (diffMs / 86_400_000L).toInt()
        val res = localeAwareContext.resources
        val effectiveLocale = language.toLocale(systemLocale)

        fun formatUnit(count: Int, pluralsResId: Int, singularFallbackResId: Int): String {
            val num = formatInteger(count.toLong(), language, numeralsMode, systemLocale)
            if (count == 1 && !icuSelectsOneForSingular(effectiveLocale)) {
                val pattern = res.getString(singularFallbackResId)
                return String.format(effectiveLocale, pattern, num)
            }
            return res.getQuantityString(pluralsResId, count, num)
        }

        return when {
            minutes < 1 -> res.getString(R.string.relative_just_now)
            minutes < 60 -> formatUnit(minutes, R.plurals.relative_minutes_ago, R.string.relative_one_minute_ago)
            hours < 24 -> formatUnit(hours, R.plurals.relative_hours_ago, R.string.relative_one_hour_ago)
            else -> formatUnit(days, R.plurals.relative_days_ago, R.string.relative_one_day_ago)
        }
    }

    private fun icuSelectsOneForSingular(locale: Locale): Boolean {
        return try {
            android.icu.text.PluralRules.forLocale(locale).select(1.0) == "one"
        } catch (_: Throwable) {
            false
        }
    }

    fun toWesternDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            when (ch) {
                in '\u06F0'..'\u06F9' -> sb.append(('0'.code + (ch.code - '\u06F0'.code)).toChar())
                in '\u0660'..'\u0669' -> sb.append(('0'.code + (ch.code - '\u0660'.code)).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private enum class LocalDigitSet { WESTERN, PERSIAN, ARABIC_INDIC }

    private fun resolveUseLocalDigits(
        language: AppLanguage,
        mode: NumeralsMode,
        systemLocale: Locale
    ): LocalDigitSet {
        if (mode == NumeralsMode.WESTERN) return LocalDigitSet.WESTERN
        val effectiveLang = language.toLocale(systemLocale).language.lowercase(Locale.ROOT)
        return when (effectiveLang) {
            "fa" -> LocalDigitSet.PERSIAN
            "ar", "ckb" -> LocalDigitSet.ARABIC_INDIC
            else -> LocalDigitSet.WESTERN
        }
    }

    private fun applyNumerals(
        input: String,
        digitSet: LocalDigitSet,
        @Suppress("UNUSED_PARAMETER") language: AppLanguage,
        @Suppress("UNUSED_PARAMETER") systemLocale: Locale
    ): String {
        if (digitSet == LocalDigitSet.WESTERN) return input
        val table = if (digitSet == LocalDigitSet.PERSIAN) PERSIAN_DIGITS else ARABIC_INDIC_DIGITS
        val sb = StringBuilder(input.length)
        for (ch in input) {
            if (ch in '0'..'9') {
                sb.append(table[ch - '0'])
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun formatDateTimeJvmFallback(
        epochMs: Long,
        useJalali: Boolean,
        effectiveLocale: Locale
    ): String {
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = epochMs
        val hour = cal.get(java.util.Calendar.HOUR_OF_DAY)
        val minute = cal.get(java.util.Calendar.MINUTE)
        return if (useJalali) {
            val gYear = cal.get(java.util.Calendar.YEAR)
            val gMonth = cal.get(java.util.Calendar.MONTH) + 1
            val gDay = cal.get(java.util.Calendar.DAY_OF_MONTH)
            val (jYear, jMonth, jDay) = gregorianToJalali(gYear, gMonth, gDay)
            String.format(Locale.US, "%04d/%02d/%02d %02d:%02d", jYear, jMonth, jDay, hour, minute)
        } else {
            val langTag = effectiveLocale.language.lowercase(Locale.ROOT)
            if (langTag == "ckb" || langTag == "kmr") {
                java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(epochMs))
            } else {
                java.text.DateFormat.getDateTimeInstance(
                    java.text.DateFormat.MEDIUM,
                    java.text.DateFormat.SHORT,
                    effectiveLocale
                ).format(Date(epochMs))
            }
        }
    }

    /** Exact Gregorian-to-Jalali conversion (valid for modern dates 1900–2100+). */
    private fun gregorianToJalali(gy: Int, gm: Int, gd: Int): Triple<Int, Int, Int> {
        val gDaysInMonth = intArrayOf(0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334)
        var gy2 = if (gm > 2) gy + 1 else gy
        var days = 355666 + (365 * gy) + ((gy2 + 3) / 4) - ((gy2 + 99) / 100) + ((gy2 + 399) / 400) +
            gd + gDaysInMonth[gm - 1]
        var jy = -1595 + (33 * (days / 12053))
        days %= 12053
        jy += 4 * (days / 1461)
        days %= 1461
        if (days > 365) {
            jy += (days - 1) / 365
            days = (days - 1) % 365
        }
        val jm: Int
        val jd: Int
        if (days < 186) {
            jm = 1 + (days / 31)
            jd = 1 + (days % 31)
        } else {
            jm = 7 + ((days - 186) / 30)
            jd = 1 + ((days - 186) % 30)
        }
        return Triple(jy, jm, jd)
    }
}
