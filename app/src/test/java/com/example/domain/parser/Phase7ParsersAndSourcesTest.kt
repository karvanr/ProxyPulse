package com.example.domain.parser

import com.example.core.proxy.SingBoxConfigBuilder
import com.example.data.repository.SourceRepository
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SourceType
import com.example.domain.qr.ProxyExportSanitizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class Phase7ParsersAndSourcesTest {

    @Test
    fun `built-in source definitions seed TGProto and Barry-far feeds with expected defaults`() {
        val defs = SourceRepository.builtInDefinitions()
        val byLocation = defs.associateBy { it.location }

        // TGProto group
        val tgAll = byLocation["https://raw.githubusercontent.com/Surfboardv2ray/TGProto/main/proxies.txt"]
        val tgTested = byLocation["https://raw.githubusercontent.com/Surfboardv2ray/TGProto/main/proxies-tested.txt"]
        assertNotNull(tgAll)
        assertNotNull(tgTested)
        assertTrue(tgAll!!.isBuiltIn && tgAll.isEnabled && tgAll.builtInGroup == SourceRepository.GROUP_TGPROTO)
        assertTrue(tgTested!!.isBuiltIn && tgTested.isEnabled && tgTested.builtInGroup == SourceRepository.GROUP_TGPROTO)

        // Barry-far Sub1..Sub8 enabled by default
        for (i in 1..8) {
            val sub = byLocation["https://raw.githubusercontent.com/barry-far/V2ray-config/main/Sub$i.txt"]
            assertNotNull("Missing Sub$i.txt", sub)
            assertEquals(SourceType.SUBSCRIPTION_URL, sub!!.type)
            assertTrue("Sub$i.txt should be enabled", sub.isEnabled)
            assertTrue(sub.isBuiltIn)
            assertEquals(SourceRepository.GROUP_BARRYFAR, sub.builtInGroup)
        }

        // Barry-far protocol-specific feeds disabled by default
        val disabledFeeds = listOf("vless.txt", "vmess.txt", "trojan.txt", "ss.txt", "ssr.txt")
        for (file in disabledFeeds) {
            val feed = byLocation["https://raw.githubusercontent.com/barry-far/V2ray-config/main/Splitted-By-Protocol/$file"]
            assertNotNull("Missing $file", feed)
            assertFalse("$file should be disabled by default", feed!!.isEnabled)
            assertTrue(feed.isBuiltIn)
        }
    }

    @Test
    fun `TGProto MTProto links are strictly isolated from VPN batch while socks5 parses as SOCKS5 VPN config`() {
        val payload = """
            #profile-title: TGProto Mixed Feed
            #subscription-userinfo: upload=0; download=0; total=1000
            // Ignored comment line vless://ignored@1.1.1.1:443#Ignored
            tg://proxy?server=149.154.167.50&port=443&secret=dd00112233445566778899aabbccddeeff
            https://t.me/proxy?server=149.154.167.51&port=8443&secret=ee00112233445566778899aabbccddeeff
            socks5://user1:secretpass@198.51.100.20:1080#SocksNode
            tg://socks?server=198.51.100.21&port=1081&user=u2&pass=p2
            vless://11111111-2222-3333-4444-555555555555@de.example.com:443?type=tcp&security=tls#DE-VLESS
        """.trimIndent()

        val result = ProxyUriParser.parseBatchWithTelegram(payload, sourceId = 7L, sourceName = "TGProto")

        assertEquals(2, result.telegramProxies.size)
        assertEquals("149.154.167.50", result.telegramProxies[0].server)
        assertEquals(443, result.telegramProxies[0].port)
        assertEquals("149.154.167.51", result.telegramProxies[1].server)

        // VPN batch must contain ONLY the 2 SOCKS5 proxies + 1 VLESS (never MTProto)
        assertEquals(3, result.vpnBatch.configs.size)
        val protocols = result.vpnBatch.configs.map { it.protocol }
        assertEquals(2, protocols.count { it == ProxyProtocol.SOCKS5 })
        assertEquals(1, protocols.count { it == ProxyProtocol.VLESS })
        assertTrue(result.vpnBatch.configs.none { it.server.startsWith("149.154.") })
    }

    @Test
    fun `hash and slash comment lines are stripped even inside Base64-encoded subscription payloads`() {
        val rawText = """
            #profile-title: Barry-far Sub 1
            # vless://99999999-9999-9999-9999-999999999999@commented.example.com:443#ShouldIgnore
            // trojan://pass@commented2.example.com:443#ShouldIgnoreToo
            trojan://realpass@fi.example.com:443?sni=fi.example.com#RealTrojan
        """.trimIndent()
        val encoded = Base64.getEncoder().encodeToString(rawText.toByteArray(StandardCharsets.UTF_8))

        val batch = ProxyUriParser.parseBatch(encoded, sourceId = 1L, sourceName = "Sub1")
        assertEquals(1, batch.configs.size)
        assertEquals("fi.example.com", batch.configs.single().server)
        assertEquals("RealTrojan", batch.configs.single().remark)
    }

    @Test
    fun `ssr URI parses cleanly, is flagged engine-incompatible, and redacts credentials on QR export`() {
        val b64Pass = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("my-ssr-secret".toByteArray(StandardCharsets.UTF_8))
        val b64Remark = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("Tokyo SSR".toByteArray(StandardCharsets.UTF_8))
        val inner = "203.0.113.99:8388:auth_aes128_md5:aes-256-cfb:tls1.2_ticket_auth:$b64Pass/?remarks=$b64Remark"
        val ssrUri = "ssr://" + Base64.getUrlEncoder().withoutPadding()
            .encodeToString(inner.toByteArray(StandardCharsets.UTF_8))

        val parsed = ProxyUriParser.parseSingle(ssrUri)
        assertNotNull(parsed)
        parsed!!
        assertEquals(ProxyProtocol.SHADOWSOCKSR, parsed.protocol)
        assertEquals("203.0.113.99", parsed.server)
        assertEquals(8388, parsed.port)
        assertEquals("Tokyo SSR", parsed.remark)
        assertFalse(SingBoxConfigBuilder.isConfigEngineCompatible(parsed))

        val redactedSsr = ProxyExportSanitizer.redactUri(parsed)
        assertTrue(ProxyExportSanitizer.isRedactedPayload(redactedSsr))
        assertFalse(redactedSsr.contains("my-ssr-secret"))

        val socks = ProxyUriParser.parseSingle("socks5://alice:topsecret@198.51.100.55:1080#Socks")!!
        val redactedSocks = ProxyExportSanitizer.redactUri(socks)
        assertTrue(redactedSocks.startsWith("socks5://${ProxyExportSanitizer.REDACTED_TOKEN}@"))
        assertTrue(ProxyExportSanitizer.isRedactedPayload(redactedSocks))
    }
}
