package com.example.domain.parser

import com.example.domain.model.ConfigRiskLevel
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets
import java.util.Base64

class ProxyUriParserTest {

    @Test
    fun `parse standard base64 vmess with string port and Persian percent-encoded remark`() {
        val remarkEncoded = "%F0%9F%87%A9%F0%9F%87%AA%20%D8%B3%D8%B1%D9%88%D8%B1%20%D8%A2%D9%84%D9%85%D8%A7%D9%86"
        val json = """
            {
              "v": "2",
              "ps": "$remarkEncoded",
              "add": "de.example.com",
              "port": "443",
              "id": "11111111-2222-3333-4444-555555555555",
              "aid": "0",
              "scy": "auto",
              "net": "ws",
              "type": "none",
              "host": "cdn.example.com",
              "path": "/ws?ed=2048",
              "tls": "tls",
              "sni": "cdn.example.com",
              "alpn": "h2,http/1.1",
              "fp": "chrome"
            }
        """.trimIndent()
        val b64 = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(json.toByteArray(StandardCharsets.UTF_8))

        val parsed = ProxyUriParser.parseSingle("vmess://$b64")
        assertNotNull(parsed)
        parsed!!
        assertEquals(ProxyProtocol.VMESS, parsed.protocol)
        assertEquals("de.example.com", parsed.server)
        assertEquals(443, parsed.port)
        assertEquals("11111111-2222-3333-4444-555555555555", parsed.credential)
        assertEquals(TransportType.WS, parsed.transport)
        assertEquals(SecurityType.TLS, parsed.security)
        assertEquals("cdn.example.com", parsed.host)
        assertEquals("/ws?ed=2048", parsed.path)
        assertEquals(listOf("h2", "http/1.1"), parsed.alpn)
        assertEquals("chrome", parsed.fingerprint)
        assertEquals("🇩🇪 سرور آلمان", parsed.remark)
        assertEquals("DE", parsed.countryCode)
        assertEquals("🇩🇪", parsed.countryFlag)
        assertEquals(ConfigRiskLevel.PUBLIC_TLS_WARNING, parsed.riskLevel)
    }

    @Test
    fun `parse vmess URI style`() {
        val uri = "vmess://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@1.2.3.4:8443?type=grpc&security=tls&serviceName=grpcSvc&sni=s.example.com#🇺🇸%20US"
        val parsed = ProxyUriParser.parseSingle(uri)
        assertNotNull(parsed)
        parsed!!
        assertEquals(ProxyProtocol.VMESS, parsed.protocol)
        assertEquals(TransportType.GRPC, parsed.transport)
        assertEquals("grpcSvc", parsed.serviceName)
        assertEquals("US", parsed.countryCode)
    }

    @Test
    fun `parse vless reality with ipv6 and flow`() {
        val uri = "vless://12345678-1234-1234-1234-1234567890ab@[2001:db8::1]:443?type=tcp&security=reality&pbk=PUBLICKEY123&sid=a1b2&spx=%2F&fp=firefox&sni=www.microsoft.com&flow=xtls-rprx-vision&encryption=none#%F0%9F%87%AB%F0%9F%87%AE%20Finland%20%2B%20Fast"
        val parsed = ProxyUriParser.parseSingle(uri)
        assertNotNull(parsed)
        parsed!!
        assertEquals(ProxyProtocol.VLESS, parsed.protocol)
        assertEquals("2001:db8::1", parsed.server)
        assertEquals(443, parsed.port)
        assertEquals(SecurityType.REALITY, parsed.security)
        assertEquals("PUBLICKEY123", parsed.publicKey)
        assertEquals("a1b2", parsed.shortId)
        assertEquals("/", parsed.spiderX)
        assertEquals("xtls-rprx-vision", parsed.flow)
        assertEquals("firefox", parsed.fingerprint)
        assertEquals("none", parsed.encryption)
        assertEquals("🇫🇮 Finland + Fast", parsed.remark)
        assertEquals("FI", parsed.countryCode)
        assertEquals(ConfigRiskLevel.PUBLIC_TLS_WARNING, parsed.riskLevel)
    }

    @Test
    fun `parse unencrypted vless flags public unencrypted warning`() {
        val uri = "vless://12345678-1234-1234-1234-1234567890ab@198.51.100.5:80?type=ws&security=none&path=%2Fws#Plain"
        val parsed = ProxyUriParser.parseSingle(uri)
        assertNotNull(parsed)
        assertEquals(ConfigRiskLevel.PUBLIC_UNENCRYPTED_WARNING, parsed!!.riskLevel)
    }

    @Test
    fun `parse trojan defaults to TLS and detects allowInsecure`() {
        val uri = "trojan://pass%40word%3A123@tr.example.org:443?sni=tr.example.org&type=ws&path=%2Ftr&allowInsecure=1#🇹🇷%20TR"
        val parsed = ProxyUriParser.parseSingle(uri)
        assertNotNull(parsed)
        parsed!!
        assertEquals(ProxyProtocol.TROJAN, parsed.protocol)
        assertEquals("pass@word:123", parsed.credential)
        assertEquals(SecurityType.TLS, parsed.security)
        assertTrue(parsed.allowInsecure)
        assertEquals(ConfigRiskLevel.INSECURE_TLS, parsed.riskLevel)
        assertEquals("TR", parsed.countryCode)
    }

    @Test
    fun `parse shadowsocks SIP002 plaintext and legacy formats`() {
        // 1. SIP002 with colon inside password
        val userInfoB64 = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("chacha20-ietf-poly1305:my:secret:pass".toByteArray(StandardCharsets.UTF_8))
        val sip002 = "ss://$userInfoB64@ss1.example.com:8388?plugin=obfs-local%3Bobfs%3Dtls#🇬🇧%20UK"
        val p1 = ProxyUriParser.parseSingle(sip002)
        assertNotNull(p1)
        assertEquals(ProxyProtocol.SHADOWSOCKS, p1!!.protocol)
        assertEquals("chacha20-ietf-poly1305", p1.method)
        assertEquals("my:secret:pass", p1.credential)
        assertEquals("obfs-local;obfs=tls", p1.extraParams["plugin"])
        assertEquals(ConfigRiskLevel.PUBLIC_TLS_WARNING, p1.riskLevel)

        // 2. Legacy full base64 with weak cipher
        val legacyRaw = Base64.getEncoder().encodeToString("rc4-md5:oldpass@10.0.0.1:1080".toByteArray())
        val p2 = ProxyUriParser.parseSingle("ss://$legacyRaw#Legacy")
        assertNotNull(p2)
        assertEquals("rc4-md5", p2!!.method)
        assertEquals("10.0.0.1", p2.server)
        assertEquals(1080, p2.port)
        assertEquals(ConfigRiskLevel.PUBLIC_UNENCRYPTED_WARNING, p2.riskLevel)

        // 3. Plaintext userinfo
        val p3 = ProxyUriParser.parseSingle("ss://aes-256-gcm:plainpass@[::1]:9000#Local")
        assertNotNull(p3)
        assertEquals("::1", p3!!.server)
        assertEquals(9000, p3.port)
    }

    @Test
    fun `parse hysteria2 and hy2 aliases`() {
        val uri = "hy2://authToken99@hy.example.net:443?sni=bing.com&obfs=salamander&obfs-password=obfsPass&insecure=1&alpn=h3&upmbps=50&downmbps=200#🇳🇱%20NL"
        val parsed = ProxyUriParser.parseSingle(uri)
        assertNotNull(parsed)
        parsed!!
        assertEquals(ProxyProtocol.HYSTERIA2, parsed.protocol)
        assertEquals("authToken99", parsed.credential)
        assertEquals("salamander", parsed.obfs)
        assertEquals("obfsPass", parsed.obfsPassword)
        assertTrue(parsed.allowInsecure)
        assertEquals(50, parsed.upMbps)
        assertEquals(200, parsed.downMbps)
        assertEquals(TransportType.QUIC, parsed.transport)
        assertEquals(ConfigRiskLevel.INSECURE_TLS, parsed.riskLevel)
    }

    @Test
    fun `parse tuic with uuid password congestion control and udp relay`() {
        val uri = "tuic://11111111-1111-1111-1111-111111111111:secretPass@tuic.example.com:8443?congestion_control=bbr&udp_relay_mode=native&alpn=h3&sni=tuic.example.com&allow_insecure=0#🇯🇵%20JP"
        val parsed = ProxyUriParser.parseSingle(uri)
        assertNotNull(parsed)
        parsed!!
        assertEquals(ProxyProtocol.TUIC, parsed.protocol)
        assertEquals("11111111-1111-1111-1111-111111111111", parsed.credential)
        assertEquals("secretPass", parsed.extraParams["tuic_password"])
        assertEquals("bbr", parsed.congestionControl)
        assertEquals("native", parsed.udpRelayMode)
        assertFalse(parsed.allowInsecure)
        assertEquals("JP", parsed.countryCode)
    }

    @Test
    fun `malformed links return null without throwing and batch counts failures and duplicates`() {
        val rawTelegramText = """
            Check these configs:
            (vless://12345678-1234-1234-1234-1234567890ab@host1.com:443?security=tls&type=ws#ChannelA),
            vless://12345678-1234-1234-1234-1234567890ab@host1.com:443?type=ws&security=tls#ChannelB_DifferentRemark
            vmess://not-valid-base64!!!
            vless://missing-port@host2.com
            trojan://pwd@host3.com:99999#BadPort
            ss://bad
            hysteria2://ok@hy.host:443#ValidHy2
        """.trimIndent()

        val result = ProxyUriParser.parseBatch(rawTelegramText)
        assertEquals(2, result.configs.size)
        assertEquals(1, result.duplicateCount)
        assertEquals(4, result.failedCount)
        assertEquals(7, result.totalCandidates)
    }

    @Test
    fun `parseBatch decodes pure base64 subscription payload`() {
        val subText = """
            vless://12345678-1234-1234-1234-1234567890ab@a.example.com:443?security=tls#One
            trojan://pass@b.example.com:443#Two
        """.trimIndent()
        val encoded = Base64.getEncoder().encodeToString(subText.toByteArray(StandardCharsets.UTF_8))

        val result = ProxyUriParser.parseBatch(encoded)
        assertEquals(2, result.configs.size)
        assertEquals(0, result.failedCount)
    }

    @Test
    fun `normalized hash ignores remark and query order but distinguishes ports`() {
        val a = ProxyUriParser.parseSingle("vless://uuid@example.com:443?security=tls&type=ws#RemarkOne")!!
        val b = ProxyUriParser.parseSingle("vless://uuid@EXAMPLE.COM:443?type=ws&security=tls#RemarkTwo")!!
        val c = ProxyUriParser.parseSingle("vless://uuid@example.com:8443?security=tls&type=ws#RemarkOne")!!

        assertEquals(a.normalizedHash, b.normalizedHash)
        assertNotEquals(a.normalizedHash, c.normalizedHash)
    }

    @Test
    fun `extractCandidateUris and parseBatch support bracketed IPv6 hosts`() {
        val rawText = """
            Server 1: vless://12345678-1234-1234-1234-1234567890ab@[2001:db8::1]:443?security=tls&type=ws#IPv6Node
            And wrapped: (trojan://secret@[2a01:4f8:c0c:1234::1]:8443#IPv6Trojan)
        """.trimIndent()

        val result = ProxyUriParser.parseBatch(rawText)
        assertEquals(2, result.configs.size)
        assertEquals(0, result.failedCount)
        assertEquals("2001:db8::1", result.configs[0].server)
        assertEquals(443, result.configs[0].port)
        assertEquals("2a01:4f8:c0c:1234::1", result.configs[1].server)
        assertEquals(8443, result.configs[1].port)
    }

    @Test
    fun `vmess base64 with #@channel remark parses as base64 JSON rather than URI-style`() {
        val json = """
            {
              "v": "2",
              "ps": "",
              "add": "v6.example.com",
              "port": "443",
              "id": "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
              "net": "ws",
              "tls": "tls"
            }
        """.trimIndent()
        val b64 = Base64.getEncoder().withoutPadding()
            .encodeToString(json.toByteArray(StandardCharsets.UTF_8))

        val parsed = ProxyUriParser.parseSingle("vmess://$b64#@my_proxy_channel")
        assertNotNull(parsed)
        parsed!!
        assertEquals(ProxyProtocol.VMESS, parsed.protocol)
        assertEquals("v6.example.com", parsed.server)
        assertEquals(443, parsed.port)
        assertEquals("@my_proxy_channel", parsed.remark)
    }

    @Test
    fun `shadowsocks legacy full base64 containing forward slash parses before path splitting`() {
        // Plaintext "aes-256-gcm:??pass@1.2.3.4:8388" encodes in standard Base64 with '/' ("Pz9w...")
        // Let's assert the payload contains '/' so we know the regression case is exercised.
        val payload = "aes-256-gcm:p>?w@1.2.3.4:8388"
        val stdBase64 = Base64.getEncoder().encodeToString(payload.toByteArray(StandardCharsets.UTF_8))
        assertTrue("Expected '/' in standard Base64 '$stdBase64'", stdBase64.contains('/'))

        val parsed = ProxyUriParser.parseSingle("ss://$stdBase64#SlashTest")
        assertNotNull(parsed)
        parsed!!
        assertEquals(ProxyProtocol.SHADOWSOCKS, parsed.protocol)
        assertEquals("aes-256-gcm", parsed.method)
        assertEquals("p>?w", parsed.credential)
        assertEquals("1.2.3.4", parsed.server)
        assertEquals(8388, parsed.port)
        assertEquals("SlashTest", parsed.remark)
    }

    @Test
    fun `hysteria2 supports port lists and ranges using first port and preserving spec in extraParams`() {
        val uri1 = "hy2://authPass@hy.example.com:443,5000-6000?sni=hy.example.com&obfs=salamander#MultiPort"
        val parsed1 = ProxyUriParser.parseSingle(uri1)
        assertNotNull(parsed1)
        parsed1!!
        assertEquals("hy.example.com", parsed1.server)
        assertEquals(443, parsed1.port)
        assertEquals("443,5000-6000", parsed1.extraParams["mport"])

        val uri2 = "hysteria2://authPass@[2001:db8::42]:5000-6000?sni=hy.example.com#IPv6Hop"
        val parsed2 = ProxyUriParser.parseSingle(uri2)
        assertNotNull(parsed2)
        parsed2!!
        assertEquals("2001:db8::42", parsed2.server)
        assertEquals(5000, parsed2.port)
        assertEquals("5000-6000", parsed2.extraParams["mport"])

        val invalid = ProxyUriParser.parseSingle("hy2://authPass@hy.example.com:443,70000-80000")
        assertNull(invalid)
    }
}
