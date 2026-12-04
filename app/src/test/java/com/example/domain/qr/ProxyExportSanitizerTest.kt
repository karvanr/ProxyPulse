package com.example.domain.qr

import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProxyExportSanitizerTest {

    @Test
    fun testSanitizerRedactsCredentials() {
        val config = ProxyConfig(
            id = 1L,
            normalizedHash = "hash1",
            protocol = ProxyProtocol.VLESS,
            server = "vless.example.com",
            port = 443,
            credential = "secret-uuid-1234-5678",
            transport = TransportType.WS,
            security = SecurityType.TLS,
            sni = "cdn.example.com",
            remark = "Test VLESS",
            rawUri = "vless://secret-uuid-1234-5678@vless.example.com:443?type=ws&security=tls#Test"
        )

        val summary = ProxyExportSanitizer.prepareExportReview(config)
        assertEquals("vless.example.com:443", summary.endpoint)
        assertEquals(true, summary.hasSensitiveCredentials)

        val redacted = ProxyExportSanitizer.redactUri(config)
        assertTrue(redacted.contains("REDACTED"))
        assertTrue(ProxyExportSanitizer.isRedactedPayload(redacted))
    }
}
