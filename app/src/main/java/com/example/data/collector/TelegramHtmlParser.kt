package com.example.data.collector

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.util.Locale

data class TelegramChannelTarget(
    val username: String,
    /** Canonical identifier stored in Room (`https://t.me/s/<username>`) for stable deduplication across mirrors. */
    val baseWebUrl: String,
    /** Effective mirror base URL used when fetching HTML (defaults to `https://t.me`). */
    val mirrorBaseUrl: String = TelegramHtmlParser.DEFAULT_MIRROR_BASE_URL
) {
    fun pageUrl(
        beforeId: Long? = null,
        overrideMirrorBaseUrl: String = mirrorBaseUrl
    ): String {
        val cleanBase = TelegramHtmlParser.normalizeMirrorBaseUrl(overrideMirrorBaseUrl)
            ?: TelegramHtmlParser.DEFAULT_MIRROR_BASE_URL
        val channelEndpoint = "$cleanBase/s/$username"
        return if (beforeId != null && beforeId > 0L) {
            "$channelEndpoint?before=$beforeId"
        } else {
            channelEndpoint
        }
    }
}

data class TelegramMessageChunk(
    val postId: Long?,
    val extractedText: String,
    val publishedAtIso: String?
)

data class TelegramParsedPage(
    val messages: List<TelegramMessageChunk>,
    val nextBeforeId: Long?
)

/**
 * Pure Jsoup parser for public Telegram web preview pages (`https://t.me/s/<channel>` or configured mirror).
 * Supports `?before=<id>` pagination and converts `<br>` tags to newlines before extracting text so
 * adjacent proxy links never merge.
 */
object TelegramHtmlParser {

    const val DEFAULT_MIRROR_BASE_URL = "https://t.me"

    private val USERNAME_REGEX = Regex("^[A-Za-z][A-Za-z0-9_]{3,63}$")
    private val TELEGRAM_URL_REGEX = Regex(
        """^(?:https?://)?(?:www\.)?(?:t\.me|telegram\.me)/(?:s/)?([A-Za-z][A-Za-z0-9_]{3,63})(?:[/?#].*)?$""",
        RegexOption.IGNORE_CASE
    )
    private val GENERIC_CHANNEL_PATH_REGEX = Regex(
        """^/s/([A-Za-z][A-Za-z0-9_]{3,63})(?:[/?#].*)?$""",
        RegexOption.IGNORE_CASE
    )
    private val BEFORE_PARAM_REGEX = Regex("""[?&]before=(\d+)""")
    private val PROXY_HREF_PREFIX = Regex("^(?:vmess|vless|trojan|ss|hysteria2|hy2|tuic)://", RegexOption.IGNORE_CASE)

    /**
     * Validates and normalizes a configurable Telegram mirror base URL (e.g. `"https://t.me"` or `"https://mirror.example.com"`).
     * Requires HTTPS (or loopback HTTP for tests), strips trailing slashes/paths, and returns null if invalid.
     */
    fun normalizeMirrorBaseUrl(rawMirrorUrl: String): String? {
        val trimmed = rawMirrorUrl.trim()
        if (trimmed.isEmpty()) return null
        val withScheme = if (!trimmed.contains("://")) "https://$trimmed" else trimmed
        val parsed = withScheme.toHttpUrlOrNull() ?: return null
        if (parsed.host.isBlank()) return null
        val isHttps = parsed.scheme == "https"
        val isLoopbackHttp = parsed.scheme == "http" && RedirectLimitInterceptor.isLoopbackHost(parsed.host)
        if (!isHttps && !isLoopbackHttp) return null

        val portSuffix = if ((parsed.scheme == "https" && parsed.port != 443) ||
            (parsed.scheme == "http" && parsed.port != 80)
        ) {
            ":${parsed.port}"
        } else {
            ""
        }
        val cleanPath = parsed.encodedPath.trimEnd('/')
        return "${parsed.scheme}://${parsed.host.lowercase(Locale.ROOT)}$portSuffix$cleanPath"
    }

    /**
     * Normalizes `@channel`, `channel`, `t.me/channel`, `https://t.me/s/channel`, or `<mirror>/s/channel`
     * into a canonical [TelegramChannelTarget], returning null if invalid.
     */
    fun normalizeChannel(
        rawInput: String,
        mirrorBaseUrl: String = DEFAULT_MIRROR_BASE_URL
    ): TelegramChannelTarget? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        val normalizedMirror = normalizeMirrorBaseUrl(mirrorBaseUrl) ?: DEFAULT_MIRROR_BASE_URL

        val username = when {
            trimmed.startsWith("@") -> trimmed.substring(1).trim()
            USERNAME_REGEX.matches(trimmed) -> trimmed
            else -> TELEGRAM_URL_REGEX.matchEntire(trimmed)?.groupValues?.getOrNull(1)
                ?: extractFromConfiguredMirror(trimmed, normalizedMirror)
        } ?: return null

        if (!USERNAME_REGEX.matches(username)) return null
        val canonicalHandle = username.lowercase(Locale.ROOT)
        return TelegramChannelTarget(
            username = canonicalHandle,
            baseWebUrl = "$DEFAULT_MIRROR_BASE_URL/s/$canonicalHandle",
            mirrorBaseUrl = normalizedMirror
        )
    }

    private fun extractFromConfiguredMirror(trimmedInput: String, normalizedMirror: String): String? {
        val mirrorHttpUrl = normalizedMirror.toHttpUrlOrNull() ?: return null
        val candidateHttpUrl = (if (trimmedInput.contains("://")) trimmedInput else "https://$trimmedInput")
            .toHttpUrlOrNull() ?: return null
        if (!candidateHttpUrl.host.equals(mirrorHttpUrl.host, ignoreCase = true)) return null
        val match = GENERIC_CHANNEL_PATH_REGEX.matchEntire(candidateHttpUrl.encodedPath) ?: return null
        return match.groupValues.getOrNull(1)
    }

    /**
     * Parses a single `https://t.me/s/<channel>` HTML page. Messages are returned ordered
     * newest-first (descending [TelegramMessageChunk.postId]) so callers slicing by `recentLimit`
     * always keep the freshest posts.
     */
    fun parsePage(html: String): TelegramParsedPage {
        if (html.isBlank()) return TelegramParsedPage(emptyList(), nextBeforeId = null)

        val doc = Jsoup.parse(html)
        val messageNodes = doc.select(".tgme_widget_message[data-post]")
        val chunks = ArrayList<TelegramMessageChunk>(messageNodes.size)
        var minPostId: Long? = null

        for (msgEl in messageNodes) {
            val postId = extractPostId(msgEl)
            if (postId != null) {
                minPostId = if (minPostId == null) postId else minOf(minPostId, postId)
            }

            val textParts = mutableListOf<String>()
            val textEl = msgEl.selectFirst(".tgme_widget_message_text")
            if (textEl != null) {
                textParts.add(extractTextWithLineBreaks(textEl))
                textEl.select("code, pre").forEach { codeEl ->
                    val codeText = extractTextWithLineBreaks(codeEl)
                    if (codeText.isNotEmpty()) textParts.add(codeText)
                }
            }

            msgEl.select("a[href]").forEach { linkEl ->
                val href = linkEl.attr("href").trim()
                if (PROXY_HREF_PREFIX.containsMatchIn(href)) {
                    textParts.add(href)
                }
            }

            val combined = textParts.joinToString("\n").trim()
            val timeIso = msgEl.selectFirst("time[datetime]")?.attr("datetime")?.takeIf { it.isNotBlank() }

            chunks.add(
                TelegramMessageChunk(
                    postId = postId,
                    extractedText = combined,
                    publishedAtIso = timeIso
                )
            )
        }

        val orderedNewestFirst = chunks.sortedWith(
            compareByDescending<TelegramMessageChunk> { it.postId ?: Long.MIN_VALUE }
        )

        val moreLinkBefore = doc.selectFirst("a.tme_messages_more[href], .tgme_widget_message_pager a[href]")
            ?.attr("href")
            ?.let { href -> BEFORE_PARAM_REGEX.find(href)?.groupValues?.getOrNull(1)?.toLongOrNull() }

        val nextBeforeId = moreLinkBefore ?: minPostId
        return TelegramParsedPage(
            messages = orderedNewestFirst,
            nextBeforeId = nextBeforeId
        )
    }

    private fun extractPostId(msgEl: Element): Long? {
        val dataPost = msgEl.attr("data-post").trim()
        val fromDataPost = dataPost.substringAfterLast('/', "").toLongOrNull()
        if (fromDataPost != null) return fromDataPost

        val dateHref = msgEl.selectFirst("a.tgme_widget_message_date[href]")?.attr("href")?.trim().orEmpty()
        return dateHref.substringAfterLast('/', "").substringBefore('?').toLongOrNull()
    }

    private fun extractTextWithLineBreaks(root: Element): String {
        val clone = root.clone()
        clone.select("br").before("\n")
        clone.select("p, div, pre, li").before("\n")
        return clone.wholeText()
            .lines()
            .joinToString("\n") { it.trim() }
            .trim()
    }
}
