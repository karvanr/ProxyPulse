package com.example.data.collector

import com.example.domain.collector.CollectionError
import com.example.domain.model.ConfigSource
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SourceType
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TelegramCollectorTest {

    @Test
    fun `normalizeChannel accepts handle and URLs and rejects invalid inputs`() {
        assertEquals("https://t.me/s/v2ray_configs", TelegramHtmlParser.normalizeChannel("@V2Ray_Configs")?.baseWebUrl)
        assertEquals("v2ray_configs", TelegramHtmlParser.normalizeChannel("v2ray_configs")?.username)
        assertEquals("https://t.me/s/mychannel", TelegramHtmlParser.normalizeChannel("https://t.me/s/mychannel/42")?.baseWebUrl)
        assertEquals("https://t.me/s/mychannel", TelegramHtmlParser.normalizeChannel("http://telegram.me/MyChannel?before=10")?.baseWebUrl)

        assertNull(TelegramHtmlParser.normalizeChannel(""))
        assertNull(TelegramHtmlParser.normalizeChannel("@ab"))
        assertNull(TelegramHtmlParser.normalizeChannel("https://evil.com/s/channel"))
        assertNull(TelegramHtmlParser.normalizeChannel("chan/../../etc"))
    }

    @Test
    fun `parsePage extracts links from text code blocks and hrefs newest-first`() {
        val html = """
            <html><body>
              <a class="tme_messages_more" href="/s/testchan?before=100">Older</a>
              <div class="tgme_widget_message_wrap">
                <div class="tgme_widget_message" data-post="testchan/100">
                  <div class="tgme_widget_message_text">
                    Old node:<br/>
                    <code>vless://11111111-1111-1111-1111-111111111111@old.example.com:443?security=tls#Old</code>
                  </div>
                </div>
              </div>
              <div class="tgme_widget_message_wrap">
                <div class="tgme_widget_message" data-post="testchan/105">
                  <div class="tgme_widget_message_text">
                    New node:<br/>
                    <a href="trojan://secret@new.example.com:443#NewNode">Copy</a><br/>
                    <pre>hy2://auth@hy.example.com:443,5000-5100?sni=hy.example.com#HyNode</pre>
                  </div>
                </div>
              </div>
            </body></html>
        """.trimIndent()

        val parsed = TelegramHtmlParser.parsePage(html)
        assertEquals(100L, parsed.nextBeforeId)
        assertEquals(2, parsed.messages.size)
        // Ordered newest-first (105 then 100)
        assertEquals(105L, parsed.messages[0].postId)
        assertEquals(100L, parsed.messages[1].postId)
        assertTrue(parsed.messages[0].extractedText.contains("trojan://secret@new.example.com:443"))
        assertTrue(parsed.messages[0].extractedText.contains("hy2://auth@hy.example.com:443,5000-5100"))
    }

    @Test
    fun `TelegramChannelCollector paginates using before cursor and enforces recentLimit`() = runTest {
        val page1Html = """
            <div class="tgme_widget_message" data-post="chan/20">
              <div class="tgme_widget_message_text">vless://aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa@p20.example.com:443?security=tls#M20</div>
            </div>
            <div class="tgme_widget_message" data-post="chan/19">
              <div class="tgme_widget_message_text">vless://bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb@p19.example.com:443?security=tls#M19</div>
            </div>
        """.trimIndent()

        val page2Html = """
            <div class="tgme_widget_message" data-post="chan/18">
              <div class="tgme_widget_message_text">vless://cccccccc-cccc-cccc-cccc-cccccccccccc@p18.example.com:443?security=tls#M18</div>
            </div>
            <div class="tgme_widget_message" data-post="chan/17">
              <div class="tgme_widget_message_text">vless://dddddddd-dddd-dddd-dddd-dddddddddddd@p17.example.com:443?security=tls#M17</div>
            </div>
        """.trimIndent()

        val requestedUrls = mutableListOf<String>()
        val fakeFetcher = object : HttpFetcher {
            override suspend fun fetchText(url: String, headers: Map<String, String>, maxBytes: Long): HttpFetchResult {
                requestedUrls.add(url)
                val body = when (url) {
                    "https://t.me/s/chan" -> page1Html
                    "https://t.me/s/chan?before=19" -> page2Html
                    else -> ""
                }
                return HttpFetchResult.Success(HttpFetchResponse(200, emptyMap(), body, url))
            }
        }

        val collector = TelegramChannelCollector(fakeFetcher)
        val source = ConfigSource(
            id = 7L,
            name = "@chan",
            type = SourceType.TELEGRAM_CHANNEL,
            location = "https://t.me/s/chan",
            telegramMaxPages = 3,
            telegramRecentLimit = 3
        )

        val result = collector.collect(source, discoveredAtMs = 123456L)
        assertNull(result.error)
        assertEquals(listOf("https://t.me/s/chan", "https://t.me/s/chan?before=19"), requestedUrls)
        assertEquals(2, result.pagesFetched)
        assertEquals(3, result.messagesScanned)
        assertEquals(3, result.configs.size)
        // M20, M19, M18 included; M17 excluded by recentLimit = 3
        assertEquals(listOf("M20", "M19", "M18"), result.configs.map { it.remark })
        assertTrue(result.configs.all { it.protocol == ProxyProtocol.VLESS && it.sourceId == 7L })
    }

    @Test
    fun `TelegramChannelCollector returns failure when page 1 fails and preserves partial results on page 2 failure`() = runTest {
        val failFetcher = object : HttpFetcher {
            override suspend fun fetchText(url: String, headers: Map<String, String>, maxBytes: Long): HttpFetchResult {
                return HttpFetchResult.Failure(CollectionError.HttpStatus(429))
            }
        }
        val source = ConfigSource(
            id = 1L,
            name = "@chan",
            type = SourceType.TELEGRAM_CHANNEL,
            location = "@chan",
            telegramMaxPages = 2,
            telegramRecentLimit = 20
        )
        val failResult = TelegramChannelCollector(failFetcher).collect(source)
        assertEquals(CollectionError.HttpStatus(429), failResult.error)
        assertTrue(failResult.configs.isEmpty())

        val partialFetcher = object : HttpFetcher {
            override suspend fun fetchText(url: String, headers: Map<String, String>, maxBytes: Long): HttpFetchResult {
                return if (!url.contains("before=")) {
                    HttpFetchResult.Success(
                        HttpFetchResponse(
                            200,
                            emptyMap(),
                            """<div class="tgme_widget_message" data-post="chan/10"><div class="tgme_widget_message_text">trojan://pw@ok.example.com:443#OK</div></div>""",
                            url
                        )
                    )
                } else {
                    HttpFetchResult.Failure(CollectionError.NetworkTimeout)
                }
            }
        }
        val partialResult = TelegramChannelCollector(partialFetcher).collect(source)
        assertNull(partialResult.error)
        assertEquals(1, partialResult.configs.size)
        assertNotNull(partialResult.configs.firstOrNull())
    }

    @Test
    fun `parsePage converts br tags without surrounding whitespace to newlines so adjacent links never merge`() {
        val html = """
            <div class="tgme_widget_message" data-post="chan/42">
              <div class="tgme_widget_message_text">vless://11111111-1111-1111-1111-111111111111@a.example.com:443?security=tls#First<br>trojan://pass@b.example.com:443#Second<br/>ss://YWVzLTI1Ni1nY206cHdk@c.example.com:8388#Third</div>
            </div>
        """.trimIndent()

        val parsed = TelegramHtmlParser.parsePage(html)
        assertEquals(1, parsed.messages.size)
        val lines = parsed.messages.first().extractedText.lines().filter { it.isNotBlank() }
        assertEquals(3, lines.size)
        assertEquals("vless://11111111-1111-1111-1111-111111111111@a.example.com:443?security=tls#First", lines[0])
        assertEquals("trojan://pass@b.example.com:443#Second", lines[1])
        assertEquals("ss://YWVzLTI1Ni1nY206cHdk@c.example.com:8388#Third", lines[2])
    }

    @Test
    fun `TelegramChannelCollector uses configurable mirror base URL while keeping canonical location`() = runTest {
        val requestedUrls = mutableListOf<String>()
        val fakeFetcher = object : HttpFetcher {
            override suspend fun fetchText(url: String, headers: Map<String, String>, maxBytes: Long): HttpFetchResult {
                requestedUrls.add(url)
                return HttpFetchResult.Success(
                    HttpFetchResponse(
                        200,
                        emptyMap(),
                        """<div class="tgme_widget_message" data-post="chan/9"><div class="tgme_widget_message_text">trojan://secret@mirror.node.com:443#MirrorNode</div></div>""",
                        url
                    )
                )
            }
        }

        val collector = TelegramChannelCollector(fakeFetcher) { "https://tg.mirror.example.org/" }
        val source = ConfigSource(
            id = 9L,
            name = "@chan",
            type = SourceType.TELEGRAM_CHANNEL,
            location = "https://t.me/s/chan",
            telegramMaxPages = 2,
            telegramRecentLimit = 10
        )

        val result = collector.collect(source)
        assertNull(result.error)
        assertEquals(listOf("https://tg.mirror.example.org/s/chan", "https://tg.mirror.example.org/s/chan?before=9"), requestedUrls)
        assertEquals(1, result.configs.size)
        assertEquals("MirrorNode", result.configs.first().remark)
    }
}
