package com.example.domain.qr

import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.parser.UriParseHelpers
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.charset.StandardCharsets
import java.util.Locale

data class ExportReviewSummary(
    val displayTitle: String,
    val protocolLabel: String,
    val endpoint: String,
    val transportSummary: String,
    val hasSensitiveCredentials: Boolean,
    val redactedUri: String,
    val fullUri: String
)

/**
 * Sanitizes proxy URIs before QR export/sharing so private credentials (UUIDs, passwords,
 * obfs-passwords, legacy base64 passwords) are redacted unless the user explicitly opts in.
 * Also detects redacted placeholders during QR/clipboard import.
 */
object ProxyExportSanitizer {

    const val REDACTED_TOKEN = "REDACTED"

    private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }

    fun prepareExportReview(config: ProxyConfig): ExportReviewSummary {
        val fullUri = config.rawUri.trim()
        val hasCreds = config.credential.isNotBlank() ||
            !config.obfsPassword.isNullOrBlank() ||
            !config.extraParams["tuic_password"].isNullOrBlank()

        val redacted = redactUri(config)
        val transportSummary = buildString {
            append(config.transport.wireValue.uppercase(Locale.ROOT))
            append(" / ")
            append(config.security.wireValue.uppercase(Locale.ROOT))
            config.sni?.takeIf { it.isNotBlank() }?.let { append(" • SNI: $it") }
            config.flow?.takeIf { it.isNotBlank() }?.let { append(" • $it") }
        }
        return ExportReviewSummary(
            displayTitle = config.remark.ifBlank { "${config.server}:${config.port}" },
            protocolLabel = config.protocol.badgeLabel,
            endpoint = "${config.server}:${config.port}",
            transportSummary = transportSummary,
            hasSensitiveCredentials = hasCreds,
            redactedUri = redacted,
            fullUri = fullUri
        )
    }

    fun redactUri(config: ProxyConfig): String {
        val raw = config.rawUri.trim()
        return when (config.protocol) {
            ProxyProtocol.VMESS -> redactVmessUri(raw)
            ProxyProtocol.SHADOWSOCKS -> redactShadowsocksUri(raw, config)
            ProxyProtocol.SHADOWSOCKSR -> redactShadowsocksRUri(raw, config)
            ProxyProtocol.HYSTERIA2 -> redactHysteria2Uri(raw)
            ProxyProtocol.TUIC -> redactTuicUri(raw)
            ProxyProtocol.VLESS,
            ProxyProtocol.TROJAN,
            ProxyProtocol.SOCKS5 -> redactStandardUserInfo(raw)
        }
    }

    fun isRedactedPayload(rawPayload: String): Boolean {
        val trimmed = rawPayload.trim()
        if (trimmed.isEmpty()) return false

        if (trimmed.contains("$REDACTED_TOKEN@", ignoreCase = false) ||
            trimmed.contains(":$REDACTED_TOKEN@", ignoreCase = false) ||
            trimmed.contains("obfs-password=$REDACTED_TOKEN", ignoreCase = true)
        ) {
            return true
        }

        val schemeIdx = trimmed.indexOf("://")
        if (schemeIdx > 0) {
            val scheme = trimmed.substring(0, schemeIdx).lowercase(Locale.ROOT)
            val rest = trimmed.substring(schemeIdx + 3)
            val beforeFrag = rest.substringBefore('#')
            when (scheme) {
                "vmess" -> {
                    if (!beforeFrag.contains('@')) {
                        val decoded = UriParseHelpers.decodeBase64Flexible(beforeFrag)
                        if (decoded != null && decoded.contains("\"$REDACTED_TOKEN\"")) {
                            return true
                        }
                    }
                }
                "ss" -> {
                    val beforeQuery = beforeFrag.substringBefore('?')
                    val atIdx = beforeQuery.lastIndexOf('@')
                    if (atIdx > 0) {
                        val userInfo = beforeQuery.substring(0, atIdx)
                        val decoded = UriParseHelpers.decodeBase64Flexible(userInfo) ?: userInfo
                        val pw = decoded.substringAfter(':', missingDelimiterValue = "")
                        if (pw == REDACTED_TOKEN) return true
                    } else {
                        val decoded = UriParseHelpers.decodeBase64Flexible(beforeQuery)
                        if (decoded != null && decoded.contains(":$REDACTED_TOKEN@")) return true
                    }
                }
                "ssr" -> {
                    val decoded = UriParseHelpers.decodeBase64Flexible(beforeFrag)
                    if (decoded != null) {
                        val mainPart = decoded.substringBefore("/?")
                        val encodedPass = mainPart.split(':').lastOrNull().orEmpty()
                        val pass = UriParseHelpers.decodeBase64Flexible(encodedPass)
                        if (pass == REDACTED_TOKEN) return true
                    }
                }
            }
        }
        return false
    }

    private fun redactStandardUserInfo(raw: String): String {
        val schemeEnd = raw.indexOf("://")
        if (schemeEnd <= 0) return raw
        val afterScheme = raw.substring(schemeEnd + 3)
        val atIdx = afterScheme.indexOf('@')
        if (atIdx < 0) return raw
        return raw.substring(0, schemeEnd + 3) + REDACTED_TOKEN + afterScheme.substring(atIdx)
    }

    private fun redactTuicUri(raw: String): String {
        val schemeEnd = raw.indexOf("://")
        if (schemeEnd <= 0) return raw
        val afterScheme = raw.substring(schemeEnd + 3)
        val atIdx = afterScheme.indexOf('@')
        if (atIdx < 0) return raw
        val userInfo = afterScheme.substring(0, atIdx)
        val replacement = if (userInfo.contains(':')) {
            "$REDACTED_TOKEN:$REDACTED_TOKEN"
        } else {
            REDACTED_TOKEN
        }
        return raw.substring(0, schemeEnd + 3) + replacement + afterScheme.substring(atIdx)
    }

    private fun redactHysteria2Uri(raw: String): String {
        var sanitized = redactStandardUserInfo(raw)
        sanitized = sanitized.replace(
            Regex("""(?i)([?&]obfs-password=)[^&#]*"""),
            "$1$REDACTED_TOKEN"
        )
        return sanitized
    }

    private fun redactShadowsocksUri(raw: String, config: ProxyConfig): String {
        if (!raw.startsWith("ss://", ignoreCase = true)) return raw
        val body = raw.substring(5)
        val fragIdx = body.indexOf('#')
        val fragment = if (fragIdx >= 0) body.substring(fragIdx) else ""
        val beforeFrag = if (fragIdx >= 0) body.substring(0, fragIdx) else body

        val queryIdx = beforeFrag.indexOf('?')
        val query = if (queryIdx >= 0) beforeFrag.substring(queryIdx) else ""
        val authority = if (queryIdx >= 0) beforeFrag.substring(0, queryIdx) else beforeFrag

        val method = config.method?.takeIf { it.isNotBlank() } ?: "chacha20-ietf-poly1305"
        val atIdx = authority.lastIndexOf('@')
        return if (atIdx >= 0) {
            val hostPort = authority.substring(atIdx + 1)
            val encodedCreds = UriParseHelpers.encodeBase64(
                "$method:$REDACTED_TOKEN".toByteArray(StandardCharsets.UTF_8),
                urlSafe = false,
                noPadding = true
            )
            "ss://$encodedCreds@$hostPort$query$fragment"
        } else {
            val legacyInner = "$method:$REDACTED_TOKEN@${config.server}:${config.port}"
            val encodedLegacy = UriParseHelpers.encodeBase64(
                legacyInner.toByteArray(StandardCharsets.UTF_8),
                urlSafe = false,
                noPadding = true
            )
            "ss://$encodedLegacy$fragment"
        }
    }

    private fun redactShadowsocksRUri(raw: String, config: ProxyConfig): String {
        if (!raw.startsWith("ssr://", ignoreCase = true)) return raw
        val body = raw.substring(6)
        val fragIdx = body.indexOf('#')
        val fragment = if (fragIdx >= 0) body.substring(fragIdx) else ""
        val payload = if (fragIdx >= 0) body.substring(0, fragIdx) else body
        val decoded = UriParseHelpers.decodeBase64Flexible(payload) ?: return raw
        val slashIdx = decoded.indexOf("/?")
        val mainPart = if (slashIdx >= 0) decoded.substring(0, slashIdx) else decoded
        val queryPart = if (slashIdx >= 0) decoded.substring(slashIdx) else ""
        val segments = mainPart.split(':').toMutableList()
        if (segments.size < 6) return raw
        val encodedRedactedPass = UriParseHelpers.encodeBase64(
            REDACTED_TOKEN.toByteArray(StandardCharsets.UTF_8),
            urlSafe = true,
            noPadding = true
        )
        segments[segments.lastIndex] = encodedRedactedPass
        val rebuilt = segments.joinToString(":") + queryPart
        val encodedPayload = UriParseHelpers.encodeBase64(
            rebuilt.toByteArray(StandardCharsets.UTF_8),
            urlSafe = true,
            noPadding = true
        )
        return "ssr://$encodedPayload$fragment"
    }

    private fun redactVmessUri(raw: String): String {
        if (!raw.startsWith("vmess://", ignoreCase = true)) return raw
        val body = raw.substring(8)
        val fragIdx = body.indexOf('#')
        val beforeFrag = if (fragIdx >= 0) body.substring(0, fragIdx) else body
        if (beforeFrag.contains('@')) {
            return redactStandardUserInfo(raw)
        }
        val fragment = if (fragIdx >= 0) body.substring(fragIdx) else ""
        val decodedJson = UriParseHelpers.decodeBase64Flexible(beforeFrag) ?: return raw
        val obj = runCatching { lenientJson.parseToJsonElement(decodedJson) as? JsonObject }.getOrNull()
            ?: return raw

        val sanitizedObj = buildJsonObject {
            for ((k, v) in obj) {
                if (k == "id") {
                    put(k, JsonPrimitive(REDACTED_TOKEN))
                } else {
                    put(k, v)
                }
            }
        }
        val reEncoded = UriParseHelpers.encodeBase64(
            sanitizedObj.toString().toByteArray(StandardCharsets.UTF_8),
            urlSafe = false,
            noPadding = true
        )
        return "vmess://$reEncoded$fragment"
    }
}
