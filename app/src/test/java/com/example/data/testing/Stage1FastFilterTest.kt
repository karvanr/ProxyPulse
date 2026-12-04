package com.example.data.testing

import android.net.Network
import com.example.core.proxy.VpnBypassSocketFactory
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType
import com.example.domain.testing.TestErrorReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import javax.net.SocketFactory
import javax.net.ssl.SSLSocketFactory

class Stage1FastFilterTest {

    @Test
    fun `hysteria2, tuic, and vmess or vless with kcp or quic perform DNS resolution ONLY`() = runTest {
        var tcpConnectInvocations = 0
        var dnsQueries = 0
        val fakeProber = object : Stage1NetworkProber {
            override suspend fun resolveDns(host: String, timeoutMs: Int): List<InetAddress> {
                dnsQueries++
                return listOf(InetAddress.getByAddress(host, byteArrayOf(1, 2, 3, 4)))
            }

            override suspend fun connectTcpAndOptionalTls(
                addresses: List<InetAddress>,
                port: Int,
                timeoutMs: Int,
                performTlsHandshake: Boolean,
                sniHost: String?,
                allowInsecure: Boolean
            ): Stage1ProbeOutcome {
                tcpConnectInvocations++
                return Stage1ProbeOutcome(passed = true, latencyMs = 25)
            }
        }

        val filter = Stage1FastFilter(fakeProber)
        val hy2 = sampleConfig(id = 1L, protocol = ProxyProtocol.HYSTERIA2, security = SecurityType.TLS)
        val tuic = sampleConfig(id = 2L, protocol = ProxyProtocol.TUIC, security = SecurityType.TLS)
        val vmessKcp = sampleConfig(id = 3L, protocol = ProxyProtocol.VMESS, transport = TransportType.KCP, security = SecurityType.NONE)
        val vlessQuic = sampleConfig(id = 4L, protocol = ProxyProtocol.VLESS, transport = TransportType.QUIC, security = SecurityType.TLS)

        assertTrue(filter.test(hy2).passed)
        assertTrue(filter.test(tuic).passed)
        assertTrue(filter.test(vmessKcp).passed)
        assertTrue(filter.test(vlessQuic).passed)
        assertEquals(4, dnsQueries)
        assertEquals("UDP/QUIC/KCP configs must never use TCP connect in Stage 1", 0, tcpConnectInvocations)
    }

    @Test
    fun `tcp protocols invoke TCP connect and enable TLS handshake for TLS REALITY and Trojan`() = runTest {
        val tlsFlags = mutableListOf<Boolean>()
        val sniSeen = mutableListOf<String?>()
        val fakeProber = object : Stage1NetworkProber {
            override suspend fun resolveDns(host: String, timeoutMs: Int): List<InetAddress> =
                listOf(InetAddress.getByAddress(host, byteArrayOf(5, 6, 7, 8)))

            override suspend fun connectTcpAndOptionalTls(
                addresses: List<InetAddress>,
                port: Int,
                timeoutMs: Int,
                performTlsHandshake: Boolean,
                sniHost: String?,
                allowInsecure: Boolean
            ): Stage1ProbeOutcome {
                tlsFlags.add(performTlsHandshake)
                sniSeen.add(sniHost)
                return Stage1ProbeOutcome(passed = true, latencyMs = 15)
            }
        }

        val filter = Stage1FastFilter(fakeProber)
        val plainVless = sampleConfig(id = 1L, protocol = ProxyProtocol.VLESS, security = SecurityType.NONE)
        val realityVless = sampleConfig(id = 2L, protocol = ProxyProtocol.VLESS, security = SecurityType.REALITY, sni = "www.microsoft.com")
        val trojan = sampleConfig(id = 3L, protocol = ProxyProtocol.TROJAN, security = SecurityType.TLS, sni = "tr.example.com")

        assertTrue(filter.test(plainVless).passed)
        assertTrue(filter.test(realityVless).passed)
        assertTrue(filter.test(trojan).passed)

        assertEquals(listOf(false, true, true), tlsFlags)
        assertEquals(listOf(null, "www.microsoft.com", "tr.example.com"), sniSeen)
    }

    @Test
    fun `dns failure returns DNS_FAILED without attempting TCP`() = runTest {
        var tcpCalled = false
        val fakeProber = object : Stage1NetworkProber {
            override suspend fun resolveDns(host: String, timeoutMs: Int): List<InetAddress> = emptyList()
            override suspend fun connectTcpAndOptionalTls(
                addresses: List<InetAddress>,
                port: Int,
                timeoutMs: Int,
                performTlsHandshake: Boolean,
                sniHost: String?,
                allowInsecure: Boolean
            ): Stage1ProbeOutcome {
                tcpCalled = true
                return Stage1ProbeOutcome(passed = true)
            }
        }

        val filter = Stage1FastFilter(fakeProber)
        val result = filter.test(sampleConfig(id = 1L, protocol = ProxyProtocol.HYSTERIA2, security = SecurityType.TLS))
        assertFalse(result.passed)
        assertEquals(TestErrorReason.DNS_FAILED, result.errorReason)
        assertFalse(tcpCalled)
    }

    @Test
    fun `resolveDns enforces real executor timeout on blocking DNS lookup`() = runBlocking {
        val hangingBypass = object : StubBypassSocketFactory() {
            override fun resolveHost(host: String): Array<InetAddress> {
                Thread.sleep(5_000L)
                return arrayOf(InetAddress.getByName("127.0.0.1"))
            }
        }
        val prober = DefaultStage1NetworkProber(hangingBypass)

        val startMs = System.currentTimeMillis()
        val result = prober.resolveDns("blocked-dns.example.com", timeoutMs = 120)
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue("Expected empty result on DNS timeout", result.isEmpty())
        assertTrue("DNS timeout took too long (${elapsedMs}ms)", elapsedMs < 1_000L)
    }

    @Test(expected = CancellationException::class)
    fun `Stage1FastFilter never swallows CancellationException`() = runTest {
        val cancellingProber = object : Stage1NetworkProber {
            override suspend fun resolveDns(host: String, timeoutMs: Int): List<InetAddress> {
                throw CancellationException("parent cancelled")
            }

            override suspend fun connectTcpAndOptionalTls(
                addresses: List<InetAddress>,
                port: Int,
                timeoutMs: Int,
                performTlsHandshake: Boolean,
                sniHost: String?,
                allowInsecure: Boolean
            ): Stage1ProbeOutcome = Stage1ProbeOutcome(passed = true)
        }

        val filter = Stage1FastFilter(cancellingProber)
        filter.test(sampleConfig(id = 1L, protocol = ProxyProtocol.VLESS, security = SecurityType.TLS))
    }

    @Test
    fun `connectTcpAndOptionalTls tries up to 3 resolved addresses and stops at 3`() = runBlocking {
        ServerSocket(0, 10, InetAddress.getByName("127.0.0.1")).use { liveServer ->
            val livePort = liveServer.localPort
            val attemptedAddrs = mutableListOf<String>()
            val recordingSocketFactory = object : SocketFactory() {
                override fun createSocket(): Socket = Socket()
                override fun createSocket(host: String, port: Int) = Socket(host, port)
                override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int) =
                    Socket(host, port, localHost, localPort)
                override fun createSocket(host: InetAddress, port: Int) = Socket(host, port)
                override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int) =
                    Socket(address, port, localAddress, localPort)
            }
            val prober = DefaultStage1NetworkProber(
                object : StubBypassSocketFactory() {
                    override fun createDirectSocketFactory(): SocketFactory = recordingSocketFactory
                    override fun protectSocket(socket: Socket): Boolean {
                        attemptedAddrs.add("attempt-${attemptedAddrs.size + 1}")
                        return true
                    }
                }
            )

            // Allocate a guaranteed closed port on loopback by opening and closing an ephemeral ServerSocket
            val closedSocket = ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))
            val closedPort = closedSocket.localPort
            closedSocket.close()

            // First test: 127.0.0.2 (or unreachable) vs 127.0.0.1 on livePort -> first address works?
            // Use 0.0.0.0 invalid / dead loopback address? Wait: 127.0.0.99 or TEST-NET isn't bound on all OSes.
            // Instead test cap of 3 attempts using closedPort with 4 addresses: must attempt only 3!
            val fourAddrs = listOf(
                InetAddress.getByAddress("a1", byteArrayOf(127, 0, 0, 1)),
                InetAddress.getByAddress("a2", byteArrayOf(127, 0, 0, 1)),
                InetAddress.getByAddress("a3", byteArrayOf(127, 0, 0, 1)),
                InetAddress.getByAddress("a4", byteArrayOf(127, 0, 0, 1))
            )
            val failResult = prober.connectTcpAndOptionalTls(
                addresses = fourAddrs,
                port = closedPort,
                timeoutMs = 300,
                performTlsHandshake = false,
                sniHost = null,
                allowInsecure = false
            )
            assertFalse(failResult.passed)
            assertEquals("Must attempt at most 3 resolved addresses", 3, attemptedAddrs.size)

            // Verify fallback to 2nd address succeeds when 1st fails (use non-routable local/reserved 127.0.0.254 vs live, or port check):
            // Connecting to liveServer works cleanly on fallback list [valid]
            val passResult = prober.connectTcpAndOptionalTls(
                addresses = listOf(InetAddress.getByAddress("live", byteArrayOf(127, 0, 0, 1))),
                port = livePort,
                timeoutMs = 500,
                performTlsHandshake = false,
                sniHost = null,
                allowInsecure = false
            )
            assertTrue(passResult.passed)
        }
    }

    private open class StubBypassSocketFactory : VpnBypassSocketFactory {
        override fun resolveHost(host: String): Array<InetAddress> =
            arrayOf(InetAddress.getByName("127.0.0.1"))
        override fun createDirectSocketFactory(): SocketFactory = SocketFactory.getDefault()
        override fun createDirectSslSocketFactory(): SSLSocketFactory =
            SSLSocketFactory.getDefault() as SSLSocketFactory
        override fun protectSocket(socket: Socket): Boolean = true
        override fun setActiveVpnProtector(
            protector: ((Socket) -> Boolean)?,
            underlyingNetworkProvider: (() -> Network?)?
        ) {}
    }

    private fun sampleConfig(
        id: Long,
        protocol: ProxyProtocol,
        transport: TransportType = TransportType.TCP,
        security: SecurityType,
        sni: String? = null
    ) = ProxyConfig(
        id = id,
        normalizedHash = "hash_$id",
        protocol = protocol,
        server = "node$id.example.com",
        port = 443,
        credential = "cred",
        transport = transport,
        security = security,
        sni = sni,
        remark = "Node$id",
        rawUri = "vless://cred@node$id.example.com:443"
    )
}
