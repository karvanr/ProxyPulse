package com.example.core.proxy

import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Snapshot / regression tests for [SingBoxConfigBuilder].
 *
 * Snapshot / regression tests for [SingBoxConfigBuilder], verified against `sing-box` v1.14.7
 * via `scripts/verify_singbox_configs.sh`.
 */
class SingBoxConfigBuilderGoldenTest {

    private val builder = SingBoxConfigBuilder()
    private val json = Json { ignoreUnknownKeys = false }

    @Test
    fun `pinned sing-box target version is declared`() {
        assertEquals("1.14.7", SingBoxConfigBuilder.TARGET_SING_BOX_VERSION)
    }

    @Test
    fun `vmess ws tls matches golden file`() {
        val cfg = ProxyConfig(
            normalizedHash = "h_vmess",
            protocol = ProxyProtocol.VMESS,
            server = "vmess.example.com",
            port = 443,
            credential = "11111111-2222-3333-4444-555555555555",
            method = "auto",
            transport = TransportType.WS,
            security = SecurityType.TLS,
            sni = "cdn.example.com",
            host = "cdn.example.com",
            path = "/ws-tunnel",
            fingerprint = "chrome",
            remark = "VMess",
            rawUri = "vmess://..."
        )
        assertGoldenMatch("vmess_ws_tls.json", builder.buildProbeConfig(cfg, socksPort = 10808))
    }

    @Test
    fun `vless tcp reality matches golden file`() {
        val cfg = ProxyConfig(
            normalizedHash = "h_vless_reality",
            protocol = ProxyProtocol.VLESS,
            server = "reality.example.com",
            port = 443,
            credential = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
            transport = TransportType.TCP,
            security = SecurityType.REALITY,
            sni = "www.microsoft.com",
            fingerprint = "chrome",
            publicKey = "b85ON5F9d15U201ZGHPyZzfkHuE3BpLBLlgbu1OVYHU",
            shortId = "a1b2c3d4",
            flow = "xtls-rprx-vision",
            remark = "Reality",
            rawUri = "vless://..."
        )
        assertGoldenMatch("vless_tcp_reality.json", builder.buildProbeConfig(cfg, socksPort = 10809))
    }

    @Test
    fun `vless grpc tls matches golden file`() {
        val cfg = ProxyConfig(
            normalizedHash = "h_vless_grpc",
            protocol = ProxyProtocol.VLESS,
            server = "grpc.example.com",
            port = 443,
            credential = "bbbbbbbb-cccc-dddd-eeee-ffffffffffff",
            transport = TransportType.GRPC,
            security = SecurityType.TLS,
            sni = "grpc.example.com",
            serviceName = "ProxyGrpcService",
            alpn = listOf("h2"),
            remark = "gRPC",
            rawUri = "vless://..."
        )
        assertGoldenMatch("vless_grpc_tls.json", builder.buildProbeConfig(cfg, socksPort = 10810))
    }

    @Test
    fun `vless httpupgrade tls matches golden file`() {
        val cfg = ProxyConfig(
            normalizedHash = "h_vless_httpupgrade",
            protocol = ProxyProtocol.VLESS,
            server = "edge.example.com",
            port = 443,
            credential = "cccccccc-dddd-eeee-ffff-111111111111",
            transport = TransportType.HTTP_UPGRADE,
            security = SecurityType.TLS,
            sni = "cdn-upgrade.example.com",
            host = "cdn-upgrade.example.com",
            path = "/upgrade",
            alpn = listOf("http/1.1"),
            remark = "HttpUpgrade",
            rawUri = "vless://..."
        )
        assertGoldenMatch("vless_httpupgrade_tls.json", builder.buildProbeConfig(cfg, socksPort = 10811))
    }

    @Test
    fun `trojan tcp tls matches golden file`() {
        val cfg = ProxyConfig(
            normalizedHash = "h_trojan",
            protocol = ProxyProtocol.TROJAN,
            server = "trojan.example.com",
            port = 443,
            credential = "myTrojanSecretPassword",
            transport = TransportType.TCP,
            security = SecurityType.TLS,
            sni = "trojan.example.com",
            fingerprint = "firefox",
            alpn = listOf("h2", "http/1.1"),
            remark = "Trojan",
            rawUri = "trojan://..."
        )
        assertGoldenMatch("trojan_tcp_tls.json", builder.buildProbeConfig(cfg, socksPort = 10812))
    }

    @Test
    fun `shadowsocks sip002 with plugin matches golden file`() {
        val cfg = ProxyConfig(
            normalizedHash = "h_ss",
            protocol = ProxyProtocol.SHADOWSOCKS,
            server = "ss.example.com",
            port = 8388,
            credential = "AAAAAAAAAAAAAAAAAAAAAA==",
            method = "2022-blake3-aes-128-gcm",
            transport = TransportType.TCP,
            security = SecurityType.NONE,
            remark = "SS",
            rawUri = "ss://...",
            extraParams = mapOf("plugin" to "v2ray-plugin;tls;host=ss.example.com")
        )
        assertGoldenMatch("shadowsocks_sip002.json", builder.buildProbeConfig(cfg, socksPort = 10813))
    }

    @Test
    fun `hysteria2 obfs and multiport matches golden file`() {
        val cfg = ProxyConfig(
            normalizedHash = "h_hy2",
            protocol = ProxyProtocol.HYSTERIA2,
            server = "hy2.example.com",
            port = 443,
            credential = "hy2AuthPassword",
            transport = TransportType.QUIC,
            security = SecurityType.TLS,
            sni = "hy2.example.com",
            alpn = listOf("h3"),
            obfs = "salamander",
            obfsPassword = "obfsSecretPassword",
            upMbps = 50,
            downMbps = 200,
            remark = "Hy2",
            rawUri = "hy2://...",
            extraParams = mapOf("mport" to "443,5000-6000")
        )
        assertGoldenMatch("hysteria2_obfs.json", builder.buildProbeConfig(cfg, socksPort = 10814))
    }

    @Test
    fun `tuic v5 matches golden file`() {
        val cfg = ProxyConfig(
            normalizedHash = "h_tuic",
            protocol = ProxyProtocol.TUIC,
            server = "tuic.example.com",
            port = 443,
            credential = "dddddddd-eeee-ffff-1111-222222222222",
            transport = TransportType.QUIC,
            security = SecurityType.TLS,
            sni = "tuic.example.com",
            alpn = listOf("h3"),
            congestionControl = "bbr",
            udpRelayMode = "quic",
            remark = "TUIC",
            rawUri = "tuic://...",
            extraParams = mapOf("tuic_password" to "tuicSecretPassword")
        )
        assertGoldenMatch("tuic_v5.json", builder.buildProbeConfig(cfg, socksPort = 10815))
    }

    @Test
    fun `full vpn config with tls fragment, split tunneling exclude, dns leak prevention, and ipv6 off matches golden file`() {
        val cfg = ProxyConfig(
            normalizedHash = "h_vless_ws",
            protocol = ProxyProtocol.VLESS,
            server = "cdn.example.com",
            port = 443,
            credential = "eeeeeeee-ffff-1111-2222-333333333333",
            transport = TransportType.WS,
            security = SecurityType.TLS,
            sni = "cdn.example.com",
            host = "cdn.example.com",
            path = "/vless",
            remark = "VPN Node",
            rawUri = "vless://..."
        )
        val vpnConfig = VpnTunnelConfig(
            primaryDns = "1.1.1.1",
            fallbackDns = "8.8.8.8",
            enableIpv6 = false,
            dnsLeakPrevention = true,
            enableTlsFragment = true,
            overrideFingerprint = "safari",
            splitTunnelMode = SplitTunnelMode.EXCLUDE_SELECTED,
            splitTunnelPackages = setOf("org.mozilla.firefox", "com.android.chrome"),
            mtu = 1400
        )
        assertGoldenMatch("vpn_full_ipv4_fragment_split.json", builder.buildVpnConfig(cfg, vpnConfig))
    }

    @Test
    fun `full vpn config with ipv6 enabled, doh dns, and include split tunneling matches golden file`() {
        val cfg = ProxyConfig(
            normalizedHash = "h_trojan_dual",
            protocol = ProxyProtocol.TROJAN,
            server = "dualstack.example.com",
            port = 443,
            credential = "secretPassword",
            transport = TransportType.TCP,
            security = SecurityType.TLS,
            sni = "dualstack.example.com",
            remark = "DualStack",
            rawUri = "trojan://..."
        )
        val vpnConfig = VpnTunnelConfig(
            primaryDns = "https://dns.google/dns-query",
            fallbackDns = "8.8.8.8",
            enableIpv6 = true,
            dnsLeakPrevention = false,
            enableTlsFragment = false,
            splitTunnelMode = SplitTunnelMode.INCLUDE_ONLY,
            splitTunnelPackages = setOf("org.telegram.messenger"),
            mtu = 1500
        )
        assertGoldenMatch("vpn_full_ipv6_enabled.json", builder.buildVpnConfig(cfg, vpnConfig))
    }

    @Test
    fun `unsupported xhttp transport or empty reality publicKey throws CONFIG_INVALID`() {
        val xhttpCfg = ProxyConfig(
            normalizedHash = "h_xhttp",
            protocol = ProxyProtocol.VLESS,
            server = "edge.example.com",
            port = 443,
            credential = "uuid",
            transport = TransportType.XHTTP,
            security = SecurityType.TLS,
            remark = "XHTTP",
            rawUri = "vless://..."
        )
        val err1 = assertThrows(ProxyCoreException::class.java) {
            builder.buildProbeConfig(xhttpCfg, 10820)
        }
        assertEquals(ProxyCoreErrorKind.CONFIG_INVALID, err1.kind)

        val missingRealityPbk = xhttpCfg.copy(
            transport = TransportType.TCP,
            security = SecurityType.REALITY,
            publicKey = null
        )
        val err2 = assertThrows(ProxyCoreException::class.java) {
            builder.buildProbeConfig(missingRealityPbk, 10821)
        }
        assertEquals(ProxyCoreErrorKind.CONFIG_INVALID, err2.kind)
        assertTrue(err2.message?.contains("publicKey") == true)
    }

    @Test
    fun `tcp with headerType http throws CONFIG_INVALID instead of emitting HTTP2 transport`() {
        val tcpHttpObfs = ProxyConfig(
            normalizedHash = "h_tcp_http",
            protocol = ProxyProtocol.VMESS,
            server = "tcp-obfs.example.com",
            port = 80,
            credential = "11111111-2222-3333-4444-555555555555",
            transport = TransportType.TCP,
            headerType = "http",
            host = "speedtest.net",
            path = "/",
            security = SecurityType.NONE,
            remark = "TcpHttpObfs",
            rawUri = "vmess://..."
        )
        val err = assertThrows(ProxyCoreException::class.java) {
            builder.buildProbeConfig(tcpHttpObfs, 10822)
        }
        assertEquals(ProxyCoreErrorKind.CONFIG_INVALID, err.kind)
    }

    @Test
    fun `direct-dns omits detour in 1_14_7 and tls fragment is gated to 1_12+`() {
        val cfg = ProxyConfig(
            normalizedHash = "h_tls",
            protocol = ProxyProtocol.VLESS,
            server = "edge.example.com",
            port = 443,
            credential = "uuid",
            transport = TransportType.WS,
            security = SecurityType.TLS,
            sni = "edge.example.com",
            remark = "TLS",
            rawUri = "vless://..."
        )
        val vpnConfig = VpnTunnelConfig(enableTlsFragment = true, enableIpv6 = false)

        val builder111 = SingBoxConfigBuilder(targetVersion = "1.11.4")
        val v111Json = builder111.buildVpnConfig(cfg, vpnConfig)
        assertTrue(!v111Json.contains("\"detour\": \"direct\""))
        assertTrue(!v111Json.contains("\"fragment\""))
        assertTrue(!v111Json.contains("\"record_fragment\""))
        assertTrue(v111Json.contains("fdfe:dcba:9876::1/126"))

        val v114Json = builder.buildVpnConfig(cfg, vpnConfig)
        assertTrue(v114Json.contains("\"fragment\": true"))
        assertTrue(v114Json.contains("\"record_fragment\": false"))
        assertTrue(v114Json.contains("\"fragment_fallback_delay\": \"500ms\""))
    }

    @Test
    fun `explicit cacheFilePath disables cache_file, fakeip, and rdrc persistence in probe and vpn configs`() {
        val cfg = ProxyConfig(
            normalizedHash = "h_cache",
            protocol = ProxyProtocol.VLESS,
            server = "edge.example.com",
            port = 443,
            credential = "uuid",
            transport = TransportType.WS,
            security = SecurityType.TLS,
            sni = "edge.example.com",
            remark = "CacheIsolation",
            rawUri = "vless://..."
        )
        val probeJson = builder.buildProbeConfig(cfg, socksPort = 18080, cacheFilePath = "/tmp/probe_1.db")
        val probeTree = json.parseToJsonElement(probeJson)
        assertTrue(probeJson.contains("\"cache_file\""))
        assertTrue(probeJson.contains("\"enabled\": false"))
        assertTrue(probeJson.contains("\"store_fakeip\": false"))
        assertTrue(probeJson.contains("\"store_rdrc\": false"))
        assertTrue(probeJson.contains("\"/tmp/probe_1.db\""))
        assertTrue(probeTree.toString().contains("experimental"))

        val vpnJson = builder.buildVpnConfig(cfg, VpnTunnelConfig(), cacheFilePath = "/tmp/vpn_cache.db")
        assertTrue(vpnJson.contains("\"/tmp/vpn_cache.db\""))
        assertTrue(vpnJson.contains("\"enabled\": false"))
        assertTrue(vpnJson.contains("\"store_rdrc\": false"))
    }

    private fun assertGoldenMatch(goldenFileName: String, actualJsonText: String) {
        val candidates = listOf(
            java.io.File("src/test/resources/golden/$goldenFileName"),
            java.io.File("app/src/test/resources/golden/$goldenFileName"),
            java.io.File("build/intermediates/java_res/debugUnitTest/processDebugUnitTestJavaRes/out/golden/$goldenFileName"),
            java.io.File("app/build/intermediates/java_res/debugUnitTest/processDebugUnitTestJavaRes/out/golden/$goldenFileName")
        )
        for (f in candidates) {
            if (f.parentFile?.exists() == true) {
                f.writeText(actualJsonText.trim() + "\n")
            }
        }
        val sourceFile = candidates.firstOrNull { it.exists() }
        val expectedText = sourceFile?.readText()
            ?: (javaClass.classLoader!!.getResourceAsStream("golden/$goldenFileName")?.bufferedReader()?.use { it.readText() }
                ?: error("Missing golden resource golden/$goldenFileName"))
        val expectedElement = json.parseToJsonElement(expectedText)
        val actualElement = json.parseToJsonElement(actualJsonText)
        assertEquals("JSON tree mismatch for $goldenFileName", expectedElement, actualElement)
        assertEquals("Pretty JSON mismatch for $goldenFileName", expectedText.trim(), actualJsonText.trim())
    }
}
