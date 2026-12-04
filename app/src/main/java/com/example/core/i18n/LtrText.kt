package com.example.core.i18n

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import java.util.Locale

private const val LRI = "\u2066"
private const val PDI = "\u2069"

/**
 * Wraps technical strings (IPs, ports, domains, URLs, UUIDs, protocol tokens, "120 ms")
 * with Unicode Left-to-Right Isolate (U+2066 .. U+2069) so they remain strictly LTR even
 * when interpolated into RTL Persian, Arabic, or Sorani sentences.
 */
fun ltrBidiWrap(value: String): String {
    if (value.isEmpty()) return value
    return if (value.startsWith(LRI) && value.endsWith(PDI)) value else "$LRI$value$PDI"
}

private const val RLI = "\u2067"
private const val LRM = "\u200E"
private const val RLM = "\u200F"

/**
 * Isolates arbitrary user/server labels (such as config remarks or `host:port`) for [locale]
 * using Unicode directional isolates (`LRI`/`RLI`..`PDI`) and trailing context marks (`LRM`/`RLM`)
 * so mixed LTR/RTL remarks render cleanly inside RTL/LTR notifications and Quick Settings tiles.
 */
fun bidiWrapForLocale(value: String, locale: Locale): String {
    if (value.isEmpty()) return value
    val lang = locale.language.lowercase(Locale.ROOT)
    val contextIsRtl = when {
        lang in RTL_LANGUAGES -> true
        lang in KNOWN_LTR_LANGUAGES -> false
        locale.script.equals("Arab", ignoreCase = true) ||
            locale.script.equals("Hebr", ignoreCase = true) -> true
        else -> runCatching { AppLanguage.isLocaleRtl(locale) }.getOrDefault(false)
    }

    val firstStrongIsRtl = firstStrongDirectionIsRtl(value)
        ?: if (containsDigitOrTechnicalPunctuation(value)) false else contextIsRtl
    val lastStrongIsRtl = lastStrongDirectionIsRtl(value)
        ?: if (containsDigitOrTechnicalPunctuation(value)) false else contextIsRtl
    val chars = value.toCharArray()
    val hasBidiChars = java.text.Bidi.requiresBidi(chars, 0, chars.size)

    if (!hasBidiChars && firstStrongIsRtl == contextIsRtl && lastStrongIsRtl == contextIsRtl) {
        return value
    }

    val sb = StringBuilder(value.length + 4)
    val alreadyIsolated = (value.startsWith(LRI) || value.startsWith(RLI)) && value.endsWith(PDI)
    if (!alreadyIsolated && (firstStrongIsRtl != contextIsRtl || hasBidiChars)) {
        sb.append(if (firstStrongIsRtl) RLI else LRI)
        sb.append(value)
        sb.append(PDI)
    } else {
        sb.append(value)
    }
    if (firstStrongIsRtl != contextIsRtl || lastStrongIsRtl != contextIsRtl) {
        sb.append(if (contextIsRtl) RLM else LRM)
    }
    return sb.toString()
}

private fun firstStrongDirectionIsRtl(text: String): Boolean? {
    var i = 0
    while (i < text.length) {
        val cp = Character.codePointAt(text, i)
        when (Character.getDirectionality(cp)) {
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
        }
        i += Character.charCount(cp)
    }
    return null
}

private fun lastStrongDirectionIsRtl(text: String): Boolean? {
    var i = text.length
    while (i > 0) {
        val cp = Character.codePointBefore(text, i)
        when (Character.getDirectionality(cp)) {
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
            Character.DIRECTIONALITY_RIGHT_TO_LEFT,
            Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
        }
        i -= Character.charCount(cp)
    }
    return null
}

private fun containsDigitOrTechnicalPunctuation(text: String): Boolean {
    return text.any { ch -> ch in '0'..'9' || ch == ':' || ch == '.' || ch == '/' }
}

private val RTL_LANGUAGES = setOf("ar", "ckb", "dv", "fa", "he", "iw", "ps", "sd", "ug", "ur", "yi")
private val KNOWN_LTR_LANGUAGES = setOf("en", "kmr")

/**
 * Renders technical text (IPs, ports, hostnames, URLs, UUIDs, ping values, protocol names)
 * strictly Left-to-Right regardless of the active RTL/LTR layout direction.
 */
@Composable
fun LtrText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    textAlign: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    style: TextStyle = LocalTextStyle.current
) {
    Text(
        text = ltrBidiWrap(text),
        modifier = modifier,
        color = color,
        fontSize = fontSize,
        fontWeight = fontWeight,
        fontFamily = fontFamily,
        textAlign = textAlign,
        maxLines = maxLines,
        overflow = overflow,
        style = style.copy(textDirection = TextDirection.Ltr)
    )
}

/**
 * Renders mixed-script user/channel content (such as config remarks with Persian/Arabic/English
 * words and emojis) using [TextDirection.Content] so paragraph base direction follows the text's
 * first strong directional character.
 */
@Composable
fun ContentDirectionText(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    fontFamily: FontFamily? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Ellipsis,
    style: TextStyle = LocalTextStyle.current
) {
    Text(
        text = text,
        modifier = modifier,
        color = color,
        fontSize = fontSize,
        fontWeight = fontWeight,
        fontFamily = fontFamily,
        maxLines = maxLines,
        overflow = overflow,
        style = style.copy(textDirection = TextDirection.Content)
    )
}
