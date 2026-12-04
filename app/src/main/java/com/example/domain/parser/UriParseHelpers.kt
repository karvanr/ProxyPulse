package com.example.domain.parser

import com.example.core.i18n.SearchNormalizer
import com.example.domain.model.ConfigRiskLevel
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale

internal data class ParsedAuthority(
    val userInfo: String,
    val host: String,
    val port: Int
)

internal data class SplitUri(
    val scheme: String,
    val authority: String,
    val path: String,
    val queryParams: Map<String, String>,
    val remark: String
)

internal object UriParseHelpers {

    private val LEGACY_SS_CIPHERS = setOf(
        "none", "plain", "table", "rc4", "rc4-md5",
        "aes-128-cfb", "aes-192-cfb", "aes-256-cfb",
        "aes-128-ctr", "aes-192-ctr", "aes-256-ctr",
        "bf-cfb", "camellia-128-cfb", "camellia-192-cfb", "camellia-256-cfb",
        "salsa20", "chacha20"
    )

    fun splitStandardUri(rawUri: String): SplitUri? {
        val trimmed = rawUri.trim()
        val schemeIdx = trimmed.indexOf("://")
        if (schemeIdx <= 0) return null

        val scheme = trimmed.substring(0, schemeIdx).lowercase(Locale.ROOT)
        var rest = trimmed.substring(schemeIdx + 3)

        val fragmentIdx = rest.indexOf('#')
        val rawRemark = if (fragmentIdx >= 0) {
            val frag = rest.substring(fragmentIdx + 1)
            rest = rest.substring(0, fragmentIdx)
            SearchNormalizer.percentDecodeUtf8(frag, plusAsSpace = false).trim()
        } else {
            ""
        }

        val queryIdx = rest.indexOf('?')
        val queryString = if (queryIdx >= 0) {
            val q = rest.substring(queryIdx + 1)
            rest = rest.substring(0, queryIdx)
            q
        } else {
            ""
        }

        val slashIdx = rest.indexOf('/')
        val authority = if (slashIdx >= 0) rest.substring(0, slashIdx) else rest
        val path = if (slashIdx >= 0) rest.substring(slashIdx) else ""

        val queryParams = parseQueryParams(queryString)
        return SplitUri(
            scheme = scheme,
            authority = authority,
            path = path,
            queryParams = queryParams,
            remark = rawRemark
        )
    }

    fun parseAuthority(authority: String, requireUserInfo: Boolean = true): ParsedAuthority? {
        val atIdx = authority.lastIndexOf('@')
        val userInfo: String
        val hostPort: String
        if (atIdx >= 0) {
            userInfo = SearchNormalizer.percentDecodeUtf8(authority.substring(0, atIdx), plusAsSpace = false)
            hostPort = authority.substring(atIdx + 1)
        } else {
            if (requireUserInfo) return null
            userInfo = ""
            hostPort = authority
        }

        if (requireUserInfo && userInfo.isEmpty()) return null
        val (host, port) = parseHostPort(hostPort) ?: return null
        return ParsedAuthority(userInfo = userInfo, host = host, port = port)
    }

    fun parseHostPort(hostPort: String): Pair<String, Int>? {
        val trimmed = hostPort.trim()
        if (trimmed.isEmpty()) return null

        val host: String
        val portStr: String
        if (trimmed.startsWith("[")) {
            val closeBracket = trimmed.indexOf(']')
            if (closeBracket <= 1) return null
            host = trimmed.substring(1, closeBracket).trim()
            val afterBracket = trimmed.substring(closeBracket + 1)
            if (!afterBracket.startsWith(":")) return null
            portStr = afterBracket.substring(1)
        } else {
            val colonIdx = trimmed.lastIndexOf(':')
            if (colonIdx <= 0) return null
            host = trimmed.substring(0, colonIdx).trim()
            portStr = trimmed.substring(colonIdx + 1).trim()
        }

        if (host.isEmpty() || host.contains(Regex("\\s"))) return null
        val port = portStr.toIntOrNull() ?: return null
        if (port !in 1..65535) return null
        return host to port
    }

    fun parseQueryParams(query: String): Map<String, String> {
        if (query.isEmpty()) return emptyMap()
        val map = linkedMapOf<String, String>()
        for (pair in query.split('&')) {
            if (pair.isEmpty()) continue
            val eqIdx = pair.indexOf('=')
            if (eqIdx < 0) {
                val k = SearchNormalizer.percentDecodeUtf8(pair, plusAsSpace = true).trim()
                if (k.isNotEmpty()) map[k] = ""
            } else {
                val k = SearchNormalizer.percentDecodeUtf8(pair.substring(0, eqIdx), plusAsSpace = true).trim()
                val v = SearchNormalizer.percentDecodeUtf8(pair.substring(eqIdx + 1), plusAsSpace = true).trim()
                if (k.isNotEmpty()) map[k] = v
            }
        }
        return map
    }

    fun parseTruthyBoolean(value: String?): Boolean {
        return when (value?.trim()?.lowercase(Locale.ROOT)) {
            "1", "true", "yes", "on" -> true
            else -> false
        }
    }

    fun parseAlpn(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun decodeBase64Flexible(encoded: String): String? {
        val cleaned = encoded.trim()
            .replace("\r", "")
            .replace("\n", "")
            .replace(" ", "")
        if (cleaned.isEmpty()) return null

        val standard = cleaned.replace('-', '+').replace('_', '/')
        val padded = when (standard.length % 4) {
            2 -> "$standard=="
            3 -> "$standard="
            1 -> return null
            else -> standard
        }
        return try {
            val bytes = decodeBase64Bytes(padded) ?: return null
            String(bytes, StandardCharsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private val BASE64_INV = IntArray(128) { -1 }.apply {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        for (i in alphabet.indices) this[alphabet[i].code] = i
    }

    private fun decodeBase64Bytes(input: String): ByteArray? {
        if (input.length % 4 != 0) return null
        val len = input.length
        if (len == 0) return ByteArray(0)
        var padding = 0
        if (input[len - 1] == '=') padding++
        if (input[len - 2] == '=') padding++
        val out = ByteArray((len / 4) * 3 - padding)
        var outIdx = 0
        var i = 0
        while (i < len) {
            val c0 = input[i].code
            val c1 = input[i + 1].code
            val c2 = input[i + 2].code
            val c3 = input[i + 3].code
            if (c0 >= 128 || c1 >= 128 || c2 >= 128 || c3 >= 128) return null
            val b0 = BASE64_INV[c0]
            val b1 = BASE64_INV[c1]
            if (b0 < 0 || b1 < 0) return null
            val b2 = if (c2 == '='.code) 0 else BASE64_INV[c2]
            val b3 = if (c3 == '='.code) 0 else BASE64_INV[c3]
            if (b2 < 0 || b3 < 0) return null

            val triple = (b0 shl 18) or (b1 shl 12) or (b2 shl 6) or b3
            out[outIdx++] = (triple shr 16).toByte()
            if (c2 != '='.code) out[outIdx++] = (triple shr 8).toByte()
            if (c3 != '='.code) out[outIdx++] = triple.toByte()
            i += 4
        }
        return out
    }

    fun assessRiskLevel(
        protocol: ProxyProtocol,
        security: SecurityType,
        allowInsecure: Boolean,
        method: String?
    ): ConfigRiskLevel {
        if (allowInsecure) {
            return ConfigRiskLevel.INSECURE_TLS
        }
        if (protocol == ProxyProtocol.SHADOWSOCKS) {
            val normalizedMethod = method?.lowercase(Locale.ROOT)?.trim().orEmpty()
            return if (normalizedMethod.isEmpty() || normalizedMethod in LEGACY_SS_CIPHERS) {
                ConfigRiskLevel.PUBLIC_UNENCRYPTED_WARNING
            } else {
                ConfigRiskLevel.PUBLIC_TLS_WARNING
            }
        }
        return when (security) {
            SecurityType.TLS, SecurityType.REALITY -> ConfigRiskLevel.PUBLIC_TLS_WARNING
            SecurityType.NONE, SecurityType.UNKNOWN -> ConfigRiskLevel.PUBLIC_UNENCRYPTED_WARNING
        }
    }

    fun computeNormalizedHash(config: ProxyConfig): String {
        val canonical = listOf(
            config.protocol.scheme,
            config.server.lowercase(Locale.ROOT),
            config.port.toString(),
            config.credential,
            config.method.orEmpty().lowercase(Locale.ROOT),
            config.transport.wireValue,
            config.security.wireValue,
            config.sni.orEmpty().lowercase(Locale.ROOT),
            config.host.orEmpty().lowercase(Locale.ROOT),
            config.path.orEmpty(),
            config.serviceName.orEmpty(),
            config.publicKey.orEmpty(),
            config.shortId.orEmpty(),
            config.flow.orEmpty(),
            config.obfs.orEmpty(),
            config.congestionControl.orEmpty()
        ).joinToString("|")

        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonical.toByteArray(StandardCharsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun finalizeConfig(
        partial: ProxyConfig,
        sourceId: Long?,
        sourceName: String,
        discoveredAtMs: Long
    ): ProxyConfig {
        val countryMatch = CountryFlagDetector.detectFromText(partial.remark)
        val effectiveRemark = partial.remark.ifBlank { "${partial.server}:${partial.port}" }
        val risk = assessRiskLevel(
            protocol = partial.protocol,
            security = partial.security,
            allowInsecure = partial.allowInsecure,
            method = partial.method
        )
        val withMeta = partial.copy(
            remark = effectiveRemark,
            countryCode = countryMatch?.countryCode,
            countryFlag = countryMatch?.flagEmoji,
            sourceId = sourceId,
            sourceName = sourceName,
            discoveredAtMs = discoveredAtMs,
            riskLevel = risk
        )
        return withMeta.copy(normalizedHash = computeNormalizedHash(withMeta))
    }

    private val BASE64_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val BASE64_URL_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    fun encodeBase64(bytes: ByteArray, urlSafe: Boolean = false, noPadding: Boolean = true): String {
        val chars = if (urlSafe) BASE64_URL_CHARS else BASE64_CHARS
        val sb = StringBuilder()
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i++].toInt() and 0xFF
            val hasB1 = i < bytes.size
            val b1 = if (hasB1) bytes[i++].toInt() and 0xFF else 0
            val hasB2 = i < bytes.size
            val b2 = if (hasB2) bytes[i++].toInt() and 0xFF else 0

            val o0 = b0 ushr 2
            val o1 = ((b0 and 0x03) shl 4) or (b1 ushr 4)
            val o2 = ((b1 and 0x0F) shl 2) or (b2 ushr 6)
            val o3 = b2 and 0x3F

            sb.append(chars[o0])
            sb.append(chars[o1])
            if (hasB1) {
                sb.append(chars[o2])
            } else if (!noPadding) {
                sb.append('=')
            }
            if (hasB2) {
                sb.append(chars[o3])
            } else if (!noPadding && hasB1) {
                sb.append('=')
            }
        }
        return sb.toString()
    }
}
