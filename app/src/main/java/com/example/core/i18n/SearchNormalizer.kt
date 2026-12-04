package com.example.core.i18n

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * Search normalization and UTF-8 percent-decoding utilities for multilingual proxy configs
 * (Persian, Arabic, Sorani Kurdish, Kurmanji Kurdish, English, and emoji remarks).
 */
object SearchNormalizer {

    private val DIACRITICS_AND_FORMAT_REGEX = Regex(
        "[\\u0300-\\u036F\\u0610-\\u061A\\u064B-\\u065F\\u0670\\u06D6-\\u06DC\\u06DF-\\u06E8\\u06EA-\\u06ED\\u0640\\u200C-\\u200F\\u202A-\\u202E\\u2066-\\u2069]"
    )
    private val WHITESPACE_REGEX = Regex("\\s+")

    /**
     * Normalizes text for case-insensitive, script-variant-tolerant search:
     * 1. Unifies Arabic/Persian Yeh variants (`ي`, `ى`, `ؠ`, `ؽ`, `ؾ`, `ؿ` -> `ی`) and Kaf (`ك` -> `ک`).
     * 2. Unifies Alef variants (`أ`, `إ`, `آ`, `ٱ` -> `ا`). Preserves Sorani vowel `ە` (\u06D5) distinct from `ه`.
     * 3. Strips Arabic/Persian diacritics (harakat), combining Latin marks, tatweel (`ـ`), and bidi control characters.
     * 4. Folds Kurmanji Latin diacritics (`ç`->`c`, `ê`->`e`, `î`->`i`, `ş`->`s`, `û`->`u`).
     * 5. Converts Persian (`۰-۹`), Arabic-Indic (`٠-٩`), and fullwidth (`０-９`) digits to ASCII `0-9`.
     * 6. Lowercases using [Locale.ROOT] and collapses whitespace.
     */
    fun normalizeForSearch(input: String): String {
        if (input.isEmpty()) return ""
        val withoutMarks = DIACRITICS_AND_FORMAT_REGEX.replace(input, "")
        val sb = StringBuilder(withoutMarks.length)
        for (ch in withoutMarks) {
            val mapped = when (ch) {
                // Arabic/Persian Yeh variants -> Persian Yeh (ی)
                '\u064A', // ي
                '\u0649', // ى
                '\u0620', // ؠ
                '\u063D', // ؽ
                '\u063E', // ؾ
                '\u063F'  // ؿ
                -> '\u06CC'

                // Arabic Kaf -> Persian/Kurdish Kaf (ک)
                '\u0643' -> '\u06A9'

                // Alef with hamza/madda/wasla -> plain Alef (ا)
                '\u0622', '\u0623', '\u0625', '\u0671' -> '\u0627'

                // Kurmanji Latin diacritics -> ASCII base letters
                'ç', 'Ç' -> 'c'
                'ê', 'Ê' -> 'e'
                'î', 'Î' -> 'i'
                'ş', 'Ş' -> 's'
                'û', 'Û' -> 'u'

                // Persian digits ۰-۹ -> 0-9
                in '\u06F0'..'\u06F9' -> ('0'.code + (ch.code - '\u06F0'.code)).toChar()

                // Arabic-Indic digits ٠-٩ -> 0-9
                in '\u0660'..'\u0669' -> ('0'.code + (ch.code - '\u0660'.code)).toChar()

                // Fullwidth digits ０-９ -> 0-9
                in '\uFF10'..'\uFF19' -> ('0'.code + (ch.code - '\uFF10'.code)).toChar()

                else -> ch
            }
            sb.append(mapped)
        }
        return WHITESPACE_REGEX.replace(sb.toString().lowercase(Locale.ROOT), " ").trim()
    }

    /**
     * Safely percent-decodes UTF-8 strings (e.g., proxy remarks containing Persian/Arabic/Kurdish
     * text and multi-byte UTF-8 flag emojis). Never throws on malformed `%` sequences; invalid
     * percent sequences are preserved verbatim.
     *
     * @param plusAsSpace true for URL query parameters, false for URI `#fragment` remarks.
     */
    fun percentDecodeUtf8(raw: String, plusAsSpace: Boolean = false): String {
        if (!raw.contains('%') && (!plusAsSpace || !raw.contains('+'))) {
            return raw
        }
        val out = ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '+' && plusAsSpace) {
                out.write(' '.code)
                i++
            } else if (ch == '%' && i + 2 < raw.length) {
                val hi = raw[i + 1].digitToIntOrNull(16)
                val lo = raw[i + 2].digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    out.write((hi shl 4) or lo)
                    i += 3
                } else {
                    val bytes = ch.toString().toByteArray(StandardCharsets.UTF_8)
                    out.write(bytes, 0, bytes.size)
                    i++
                }
            } else if (Character.isHighSurrogate(ch) && i + 1 < raw.length && Character.isLowSurrogate(raw[i + 1])) {
                val pair = raw.substring(i, i + 2).toByteArray(StandardCharsets.UTF_8)
                out.write(pair, 0, pair.size)
                i += 2
            } else {
                val bytes = ch.toString().toByteArray(StandardCharsets.UTF_8)
                out.write(bytes, 0, bytes.size)
                i++
            }
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }
}
