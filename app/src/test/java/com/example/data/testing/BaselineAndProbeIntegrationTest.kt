package com.example.data.testing

import android.net.Network
import com.example.core.proxy.CoreTrafficStats
import com.example.core.proxy.LocalProxyHandle
import com.example.core.proxy.ProxyCore
import com.example.core.proxy.VpnBypassSocketFactory
import com.example.core.proxy.VpnTunnelConfig
import com.example.data.collector.RedirectLimitInterceptor
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType
import com.example.domain.testing.TestErrorReason
import com.example.testing.LoopbackHttpServer
import com.example.testing.LoopbackSocks5Relay
import com.example.testing.ScriptedResponse
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.Socket
import java.util.Collections
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import javax.net.ssl.SSLSocketFactory

class BaselineAndProbeIntegrationTest {

    private fun baseClientWithRedirectInterceptor(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .addInterceptor(RedirectLimitInterceptor(5))
        .build()

    private fun bypassFactory(): VpnBypassSocketFactory = object : VpnBypassSocketFactory {
        override fun resolveHost(host: String): Array<InetAddress> = InetAddress.getAllByName(host)
        override fun createDirectSocketFactory(): SocketFactory = SocketFactory.getDefault()
        override fun createDirectSslSocketFactory(): SSLSocketFactory =
            SSLSocketFactory.getDefault() as SSLSocketFactory
        override fun protectSocket(socket: Socket): Boolean = true
        override fun setActiveVpnProtector(
            protector: ((Socket) -> Boolean)?,
            underlyingNetworkProvider: (() -> Network?)?
        ) {}
    }

    @Test
    fun `BaselineChecker and Stage 2 probe pass ONLY on strict HTTP 204 and reject 200 or 302 redirects`() = runBlocking {
        LoopbackHttpServer { req ->
            when (req.path) {
                "/captive-200" -> ScriptedResponse.Fixed(statusCode = 200, body = "login".toByteArray())
                "/redirect-302" -> ScriptedResponse.Fixed(
                    statusCode = 302,
                    reason = "Found",
                    headers = mapOf("Location" to "/real-204")
                )
                "/real-204" -> ScriptedResponse.Fixed(statusCode = 204, reason = "No Content")
                else -> ScriptedResponse.Fixed(statusCode = 500)
            }
        }.use { server ->
            LoopbackSocks5Relay().use { socks ->
                val client = baseClientWithRedirectInterceptor()
                val alwaysOkCore = object : ProxyCore {
                    override val coreName = "AlwaysOk"
                    override fun isCoreBinaryAvailable() = true
                    override suspend fun startLocalProbe(config: ProxyConfig, socksPort: Int) =
                        Result.success(LocalProxyHandle("h1", "127.0.0.1", socksPort))
                    override suspend fun stopLocalProbe(handle: LocalProxyHandle) {}
                    override suspend fun startVpn(config: ProxyConfig, vpnConfig: VpnTunnelConfig, tunFdProvider: () -> Int) =
                        Result.success(Unit)
                    override suspend fun stopVpn() {}
                    override fun observeTrafficStats(): Flow<CoreTrafficStats> = emptyFlow()
                }

                // 1) BaselineChecker must reject 200 and 302 -> 204, and pass ONLY on 204
                suspend fun baselineFor(path: String): Boolean {
                    val checker = OkHttpBaselineChecker(
                        baseOkHttpClient = client,
                        proxyCore = alwaysOkCore,
                        vpnBypassSocketFactory = bypassFactory(),
                        baselineUrlsProvider = { listOf(server.url(path)) },
                        validatedNetworkChecker = ValidatedNetworkChecker { false }
                    )
                    return checker.check(requireCore = false).networkPassed
                }

                assertFalse("200 OK captive portal must FAIL baseline", baselineFor("/captive-200"))
                assertFalse("302 redirect to 204 must FAIL baseline", baselineFor("/redirect-302"))
                assertTrue("Strict 204 must PASS baseline", baselineFor("/real-204"))

                // 2) DefaultOkHttpProxiedProbeTransport through real SOCKS5 relay must do the exact same
                val transport = DefaultOkHttpProxiedProbeTransport(client)
                val socksHandle = LocalProxyHandle("s1", "127.0.0.1", socks.port)

                val probe200 = transport.probeGenerate204(socksHandle, server.url("/captive-200"), 3_000)
                assertEquals(HttpProbeAttemptResult.Failure(TestErrorReason.HTTP_STATUS_UNEXPECTED), probe200)

                val probe302 = transport.probeGenerate204(socksHandle, server.url("/redirect-302"), 3_000)
                assertEquals(HttpProbeAttemptResult.Failure(TestErrorReason.HTTP_STATUS_UNEXPECTED), probe302)

                val probe204 = transport.probeGenerate204(socksHandle, server.url("/real-204"), 3_000)
                assertTrue("Strict 204 through SOCKS5 must PASS, got $probe204", probe204 is HttpProbeAttemptResult.Success)
            }
        }
    }

    @Test
    fun `BaselineChecker falls back to ValidatedNetworkChecker when probe URLs fail`() = runBlocking {
        LoopbackHttpServer {
            ScriptedResponse.Fixed(statusCode = 500)
        }.use { server ->
            val client = baseClientWithRedirectInterceptor()
            val fakeCore = object : ProxyCore {
                override val coreName = "Core"
                override fun isCoreBinaryAvailable() = true
                override suspend fun startLocalProbe(config: ProxyConfig, socksPort: Int) =
                    Result.failure<LocalProxyHandle>(IllegalStateException())
                override suspend fun stopLocalProbe(handle: LocalProxyHandle) {}
                override suspend fun startVpn(config: ProxyConfig, vpnConfig: VpnTunnelConfig, tunFdProvider: () -> Int) =
                    Result.success(Unit)
                override suspend fun stopVpn() {}
                override fun observeTrafficStats(): Flow<CoreTrafficStats> = emptyFlow()
            }

            val withValidatedFalse = OkHttpBaselineChecker(
                baseOkHttpClient = client,
                proxyCore = fakeCore,
                vpnBypassSocketFactory = bypassFactory(),
                baselineUrlsProvider = { listOf(server.url("/blocked")) },
                validatedNetworkChecker = ValidatedNetworkChecker { false }
            )
            assertFalse(withValidatedFalse.check().networkPassed)

            val withValidatedTrue = OkHttpBaselineChecker(
                baseOkHttpClient = client,
                proxyCore = fakeCore,
                vpnBypassSocketFactory = bypassFactory(),
                baselineUrlsProvider = { listOf(server.url("/blocked")) },
                validatedNetworkChecker = ValidatedNetworkChecker { true }
            )
            assertTrue(
                "Blocked 204 endpoint should still pass baseline when OS reports a validated non-VPN network",
                withValidatedTrue.check().networkPassed
            )
        }
    }

    @Test
    fun `cancelling Stage 2 probe against stalled loopback server cancels OkHttp call promptly and cleans up all core instances`() = runBlocking {
        LoopbackHttpServer {
            ScriptedResponse.Stall(stallMs = 20_000L)
        }.use { stalledServer ->
            LoopbackSocks5Relay().use { socks ->
                val startedIds = Collections.synchronizedList(mutableListOf<String>())
                val stoppedIds = Collections.synchronizedList(mutableListOf<String>())

                val trackingCore = object : ProxyCore {
                    override val coreName = "TrackingCore"
                    override fun isCoreBinaryAvailable() = true
                    override suspend fun startLocalProbe(config: ProxyConfig, socksPort: Int): Result<LocalProxyHandle> {
                        // Point handle directly at active LoopbackSocks5Relay port
                        val handle = LocalProxyHandle("inst-${startedIds.size + 1}", "127.0.0.1", socks.port)
                        startedIds.add(handle.instanceId)
                        return Result.success(handle)
                    }
                    override suspend fun stopLocalProbe(handle: LocalProxyHandle) {
                        stoppedIds.add(handle.instanceId)
                    }
                    override suspend fun startVpn(config: ProxyConfig, vpnConfig: VpnTunnelConfig, tunFdProvider: () -> Int) =
                        Result.success(Unit)
                    override suspend fun stopVpn() {}
                    override fun observeTrafficStats(): Flow<CoreTrafficStats> = emptyFlow()
                }

                val runner = Stage2And3ProbeRunner(
                    proxyCore = trackingCore,
                    portAllocator = LocalPortAllocator(),
                    transport = DefaultOkHttpProxiedProbeTransport(baseClientWithRedirectInterceptor()),
                    probeUrlsProvider = { listOf(stalledServer.url("/stalled-204")) }
                )

                val cfg = ProxyConfig(
                    normalizedHash = "h1",
                    protocol = ProxyProtocol.VLESS,
                    server = "127.0.0.1",
                    port = 443,
                    credential = "uuid",
                    transport = TransportType.TCP,
                    security = SecurityType.NONE,
                    remark = "StalledNode",
                    rawUri = "vless://uuid@127.0.0.1:443#StalledNode"
                )

                val startWallMs = System.currentTimeMillis()
                val job = launch {
                    runner.runStage2(cfg, timeoutMs = 15_000)
                }

                // Wait until SOCKS5 relay actually received the in-flight probe connection
                while (socks.acceptedConnections.get() == 0 && System.currentTimeMillis() - startWallMs < 3_000L) {
                    delay(20L)
                }
                assertTrue("Probe should have opened connection before cancellation", socks.acceptedConnections.get() >= 1)

                job.cancel()
                job.join()
                val elapsedMs = System.currentTimeMillis() - startWallMs

                assertTrue("Cancellation against stalled server took too long (${elapsedMs}ms)", elapsedMs < 2_500L)
                assertEquals("Every started core instance must be cleaned up", startedIds, stoppedIds)
            }
        }
    }
}
