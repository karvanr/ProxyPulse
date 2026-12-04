package com.example.domain.parser

import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol

data class BatchParseResult(
    val configs: List<ProxyConfig>,
    val totalCandidates: Int,
    val failedCount: Int,
    val duplicateCount: Int
)

data class BatchParseResultWithTelegram(
    val vpnBatch: BatchParseResult,
    val telegramProxies: List<com.example.domain.model.TelegramProxy>
)

/**
 * Extracts and parses proxy URIs (`vmess`, `vless`, `trojan`, `ss`, `ssr`, `hysteria2`/`hy2`, `tuic`,
 * `socks`/`socks5`, and `tg://socks` / `https://t.me/socks`) from arbitrary text, HTML snippets,
 * or Base64-encoded subscription payloads.
 * Never throws on malformed links; invalid items are counted in [BatchParseResult.failedCount].
 */
object ProxyUriParser {

    private val URI_REGEX = Regex(
        """(?i)(?:(?:vmess|vless|trojan|ss|ssr|hysteria2|hy2|tuic|socks|socks5|socks5h)://|tg://socks\?|https?://t\.me/socks\?)[^\s<>"'`{}|\\^]+"""
    )

    private val SCHEME_PREFIX_REGEX = Regex(
        "(?i)(?:(?:vmess|vless|trojan|ss|ssr|hysteria2|hy2|tuic|socks|socks5|socks5h)://|tg://(?:socks|proxy)\\?|https?://t\\.me/(?:socks|proxy)\\?)"
    )

    /**
     * Strips subscription header/comment lines (`#profile-title:`, `#subscription-userinfo:`, `// ...`)
     * before extracting candidate proxy URIs. If no scheme markers are found directly, attempts
     * to Base64-decode [rawInput] as a subscription payload first.
     */
    fun extractCandidateUris(rawInput: String): List<String> {
        if (rawInput.isBlank()) return emptyList()
        val rawOrDecoded = if (SCHEME_PREFIX_REGEX.containsMatchIn(rawInput)) {
            rawInput
        } else {
            val decoded = UriParseHelpers.decodeBase64Flexible(rawInput)
            if (decoded != null && SCHEME_PREFIX_REGEX.containsMatchIn(decoded)) decoded else rawInput
        }
        val textToScan = stripCommentLines(rawOrDecoded)

        return URI_REGEX.findAll(textToScan)
            .map { match -> trimTrailingPunctuation(match.value) }
            .filter { it.isNotEmpty() }
            .toList()
    }

    /** Parses a single proxy URI string, returning null if unsupported or malformed. */
    fun parseSingle(
        uri: String,
        sourceId: Long? = null,
        sourceName: String = "",
        discoveredAtMs: Long = System.currentTimeMillis()
    ): ProxyConfig? {
        val trimmed = uri.trim()
        val lower = trimmed.lowercase()
        if (lower.startsWith("tg://socks") ||
            lower.startsWith("https://t.me/socks") ||
            lower.startsWith("http://t.me/socks")
        ) {
            return try {
                Socks5Parser.parse(trimmed, sourceId, sourceName, discoveredAtMs)
            } catch (_: Exception) {
                null
            }
        }

        val schemeIdx = trimmed.indexOf("://")
        if (schemeIdx <= 0) return null
        val protocol = ProxyProtocol.fromScheme(trimmed.substring(0, schemeIdx)) ?: return null

        return try {
            when (protocol) {
                ProxyProtocol.VMESS -> VmessParser.parse(trimmed, sourceId, sourceName, discoveredAtMs)
                ProxyProtocol.VLESS -> VlessParser.parse(trimmed, sourceId, sourceName, discoveredAtMs)
                ProxyProtocol.TROJAN -> TrojanParser.parse(trimmed, sourceId, sourceName, discoveredAtMs)
                ProxyProtocol.SHADOWSOCKS -> ShadowsocksParser.parse(trimmed, sourceId, sourceName, discoveredAtMs)
                ProxyProtocol.SHADOWSOCKSR -> ShadowsocksRParser.parse(trimmed, sourceId, sourceName, discoveredAtMs)
                ProxyProtocol.HYSTERIA2 -> Hysteria2Parser.parse(trimmed, sourceId, sourceName, discoveredAtMs)
                ProxyProtocol.TUIC -> TuicParser.parse(trimmed, sourceId, sourceName, discoveredAtMs)
                ProxyProtocol.SOCKS5 -> Socks5Parser.parse(trimmed, sourceId, sourceName, discoveredAtMs)
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Extracts, parses, and deduplicates all VPN/proxy configs found in [rawInput].
     */
    fun parseBatch(
        rawInput: String,
        sourceId: Long? = null,
        sourceName: String = "",
        discoveredAtMs: Long = System.currentTimeMillis()
    ): BatchParseResult {
        val candidates = extractCandidateUris(rawInput)
        if (candidates.isEmpty()) {
            return BatchParseResult(emptyList(), totalCandidates = 0, failedCount = 0, duplicateCount = 0)
        }

        val seenHashes = HashSet<String>(candidates.size)
        val configs = ArrayList<ProxyConfig>(candidates.size)
        var failed = 0
        var duplicates = 0

        for (candidate in candidates) {
            val parsed = parseSingle(candidate, sourceId, sourceName, discoveredAtMs)
            if (parsed == null) {
                failed++
            } else if (!seenHashes.add(parsed.normalizedHash)) {
                duplicates++
            } else {
                configs.add(parsed)
            }
        }

        return BatchParseResult(
            configs = configs,
            totalCandidates = candidates.size,
            failedCount = failed,
            duplicateCount = duplicates
        )
    }

    /**
     * Extracts and parses both standard VPN/proxy configs and Telegram MTProto proxies (`tg://proxy`),
     * keeping Telegram MTProto proxies strictly separate from VPN configs.
     */
    fun parseBatchWithTelegram(
        rawInput: String,
        sourceId: Long? = null,
        sourceName: String = "",
        discoveredAtMs: Long = System.currentTimeMillis()
    ): BatchParseResultWithTelegram {
        val decodedOrRaw = if (SCHEME_PREFIX_REGEX.containsMatchIn(rawInput)) {
            rawInput
        } else {
            val decoded = UriParseHelpers.decodeBase64Flexible(rawInput)
            if (decoded != null && SCHEME_PREFIX_REGEX.containsMatchIn(decoded)) decoded else rawInput
        }
        val cleaned = stripCommentLines(decodedOrRaw)
        val vpnBatch = parseBatch(cleaned, sourceId, sourceName, discoveredAtMs)
        val telegramProxies = TelegramMtProtoParser.extractAll(cleaned, sourceId, sourceName, discoveredAtMs)
        return BatchParseResultWithTelegram(vpnBatch = vpnBatch, telegramProxies = telegramProxies)
    }

    private fun stripCommentLines(text: String): String {
        if (!text.contains('#') && !text.contains("//")) return text
        return text.lineSequence()
            .filter { line ->
                val trimmed = line.trimStart()
                !trimmed.startsWith('#') && !trimmed.startsWith("//")
            }
            .joinToString("\n")
    }

    private fun trimTrailingPunctuation(uri: String): String {
        var end = uri.length
        while (end > 0) {
            val ch = uri[end - 1]
            if (ch == ')' || ch == ',' || ch == ';' || ch == '.') {
                end--
            } else {
                break
            }
        }
        return uri.substring(0, end)
    }
}
