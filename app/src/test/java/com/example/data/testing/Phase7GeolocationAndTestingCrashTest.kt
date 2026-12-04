package com.example.data.testing

import com.example.core.proxy.CoreTrafficStats
import com.example.core.proxy.LocalProxyHandle
import com.example.core.proxy.ProxyCore
import com.example.core.proxy.VpnTunnelConfig
import com.example.data.collector.CachedIpCountryResolver
import com.example.data.local.dao.IpGeolocationCacheDao
import com.example.data.local.entity.IpGeolocationCacheEntity
import com.example.data.local.mapper.toEntity
import com.example.data.preferences.UserSettings
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType
import com.example.domain.model.TestOutcomeStatus
import com.example.domain.model.VerificationStatus
import com.example.domain.testing.TestRunOptions
import com.example.testing.FakeProxyConfigDaoBase
import com.example.testing.FakeTestResultDaoBase
import com.example.testing.InMemoryTombstoneDao
import com.example.testing.LoopbackHttpServer
import com.example.testing.LoopbackSocks5Relay
import com.example.testing.ScriptedResponse
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class Phase7GeolocationAndTestingCrashTest {

    @Test
    fun `cancelling OkHttp probe mid-flight never leaks CancellationException to thread UncaughtExceptionHandler`() = runBlocking {
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, t -> uncaught.add(t) }

        try {
            LoopbackHttpServer {
                ScriptedResponse.Chunked(
                    statusCode = 200,
                    chunks = listOf(ByteArray(32_768) { 1 }, ByteArray(32_768) { 2 }),
                    chunkDelayMs = 250L
                )
            }.use { server ->
                LoopbackSocks5Relay().use { socks ->
                    val transport = DefaultOkHttpProxiedProbeTransport(
                        OkHttpClient.Builder()
                            .connectTimeout(3, TimeUnit.SECONDS)
                            .readTimeout(5, TimeUnit.SECONDS)
                            .build()
                    )
                    val handle = LocalProxyHandle("cxl", "127.0.0.1", socks.port)
                    val job = launch {
                        transport.downloadSpeedTest(
                            handle = handle,
                            url = server.url("/slow-stream"),
                            timeoutMs = 5_000,
                            maxBytes = 1_000_000L
                        )
                    }
                    delay(120L)
                    job.cancel()
                    job.join()
                    delay(150L)
                    assertTrue(
                        "Expected zero uncaught thread exceptions, got: $uncaught",
                        uncaught.isEmpty()
                    )
                }
            }
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previousHandler)
        }
    }

    @Test
    fun `uploadSpeedTest measures real Mbps over loopback SOCKS5 relay`() = runBlocking {
        LoopbackHttpServer { req ->
            if (req.method == "POST") {
                ScriptedResponse.Fixed(statusCode = 200, body = "ok".toByteArray())
            } else {
                ScriptedResponse.Fixed(statusCode = 404)
            }
        }.use { server ->
            LoopbackSocks5Relay().use { socks ->
                val transport = DefaultOkHttpProxiedProbeTransport(
                    OkHttpClient.Builder()
                        .connectTimeout(3, TimeUnit.SECONDS)
                        .readTimeout(3, TimeUnit.SECONDS)
                        .build()
                )
                val result = transport.uploadSpeedTest(
                    handle = LocalProxyHandle("up", "127.0.0.1", socks.port),
                    url = server.url("/upload"),
                    timeoutMs = 4_000,
                    uploadBytes = 131_072
                )
                assertTrue(result is SpeedProbeAttemptResult.Success)
                val mbps = (result as SpeedProbeAttemptResult.Success).mbps
                assertTrue("Expected positive upload Mbps, got $mbps", mbps > 0.0)
                assertTrue(socks.acceptedConnections.get() >= 1)
            }
        }
    }

    @Test
    fun `TestingEngine isolates unexpected per-config exceptions and supports pause and resume cleanly`() = runBlocking {
        val configs = listOf(
            testConfig(1L, "Config-Throw"),
            testConfig(2L, "Config-OK-1"),
            testConfig(3L, "Config-OK-2")
        )
        val updatedStatuses = ConcurrentHashMap<Long, VerificationStatus>()
        val configDao = object : FakeProxyConfigDaoBase() {
            override suspend fun getByIds(ids: List<Long>) = configs.filter { it.id in ids }.map { it.toEntity() }
            override suspend fun getEnabledOrderedByBest() = configs.map { it.toEntity() }
            override suspend fun updateTestMetricsExtended(
                id: Long,
                lastTestedAtMs: Long,
                lastLatencyMs: Int?,
                lastDownloadSpeedMbps: Double?,
                lastUploadSpeedMbps: Double?,
                packetLossPercent: Double?,
                verificationStatus: VerificationStatus,
                consecutiveFailures: Int,
                lastCountedFailureAtMs: Long?,
                healthScore: Int
            ) {
                updatedStatuses[id] = verificationStatus
            }
        }
        val fakeCore = object : ProxyCore {
            override val coreName = "sing-box 1.11.4"
            override fun isCoreBinaryAvailable() = true
            override suspend fun startLocalProbe(config: ProxyConfig, socksPort: Int) =
                Result.success(LocalProxyHandle("h-${config.id}", "127.0.0.1", socksPort))
            override suspend fun stopLocalProbe(handle: LocalProxyHandle) {}
            override suspend fun startVpn(config: ProxyConfig, vpnConfig: VpnTunnelConfig, tunFdProvider: () -> Int) =
                Result.success(Unit)
            override suspend fun stopVpn() {}
            override fun observeTrafficStats(): Flow<CoreTrafficStats> = emptyFlow()
        }
        val stage1 = Stage1FastFilter(
            prober = object : Stage1NetworkProber {
                override suspend fun resolveDns(host: String, timeoutMs: Int): List<InetAddress> =
                    listOf(InetAddress.getByName("127.0.0.1"))

                override suspend fun connectTcpAndOptionalTls(
                    addresses: List<InetAddress>,
                    port: Int,
                    timeoutMs: Int,
                    performTlsHandshake: Boolean,
                    sniHost: String?,
                    allowInsecure: Boolean
                ) = Stage1ProbeOutcome(passed = true, latencyMs = 10)
            }
        )
        val probeCalls = AtomicInteger(0)
        val transport = object : ProxiedHttpProbeTransport {
            override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int): HttpProbeAttemptResult {
                val n = probeCalls.incrementAndGet()
                if (handle.instanceId == "h-1") {
                    throw IllegalStateException("Simulated unexpected crash for config 1")
                }
                delay(40L)
                return HttpProbeAttemptResult.Success(latencyMs = 50 + n)
            }

            override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                SpeedProbeAttemptResult.Success(18.0)

            override suspend fun uploadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, uploadBytes: Int) =
                SpeedProbeAttemptResult.Success(9.5)
        }
        val runner = Stage2And3ProbeRunner(fakeCore, LocalPortAllocator(), transport)
        val engine = TestingEngine(
            configDao = configDao,
            testResultDao = FakeTestResultDaoBase(),
            tombstoneDao = InMemoryTombstoneDao(),
            baselineChecker = object : BaselineChecker {
                override suspend fun check(requireCore: Boolean) = BaselineStatus(true, true)
            },
            stage1FastFilter = stage1,
            stage2And3ProbeRunner = runner,
            settingsProvider = { UserSettings(testConcurrency = 1) },
            isLowRamProvider = { false }
        )

        engine.pause()
        assertTrue(engine.isPaused.value)
        val deferred = async {
            engine.runTestsFlow(TestRunOptions(runStage3SpeedTest = true, concurrencyOverride = 1)).toList()
        }
        delay(80L)
        assertTrue(engine.isRunActive)
        engine.resume()
        assertFalse(engine.isPaused.value)

        val emissions = deferred.await()
        val completed = emissions.last() as com.example.domain.testing.TestProgress.Completed
        assertEquals(2, completed.summary.stage2PassedCount)
        val outcome1 = completed.summary.outcomes.first { it.configId == 1L }
        assertEquals(TestOutcomeStatus.CORE_UNAVAILABLE, outcome1.status)
        assertNull(updatedStatuses[1L])
        assertEquals(VerificationStatus.FULLY_TESTED, updatedStatuses[2L])
        assertEquals(VerificationStatus.FULLY_TESTED, updatedStatuses[3L])
    }

    @Test
    fun `CachedIpCountryResolver caches GeoIP hits in Room and gracefully falls back offline`() = runBlocking {
        val dbStore = ConcurrentHashMap<String, IpGeolocationCacheEntity>()
        val cacheDao = object : IpGeolocationCacheDao {
            override suspend fun getByIp(ip: String) = dbStore[ip]
            override suspend fun upsert(entry: IpGeolocationCacheEntity) { dbStore[entry.ip] = entry }
            override suspend fun deleteExpired(minResolvedAtMs: Long) = 0
        }
        val remoteCalls = AtomicInteger(0)
        val mockClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                remoteCalls.incrementAndGet()
                if (url.endsWith("/8.8.8.8")) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"ip":"8.8.8.8","country":"DE"}""".toResponseBody("application/json".toMediaType()))
                        .build()
                } else {
                    throw IOException("Simulated offline")
                }
            }
            .build()

        val resolver = CachedIpCountryResolver(
            cacheDao = cacheDao,
            httpClient = mockClient,
            dnsLookup = { host -> arrayOf(InetAddress.getByName(host)) },
            minRequestIntervalMs = 0L
        )

        assertEquals("DE", resolver.resolveCountryCode("8.8.8.8"))
        assertEquals("DE", resolver.resolveCountryCode("8.8.8.8")) // memory cache hit
        assertEquals(1, remoteCalls.get())
        assertNotNull(dbStore["8.8.8.8"])

        // New instance must hit Room cache without making a remote HTTP call
        val secondInstance = CachedIpCountryResolver(
            cacheDao = cacheDao,
            httpClient = mockClient,
            dnsLookup = { host -> arrayOf(InetAddress.getByName(host)) },
            minRequestIntervalMs = 0L
        )
        assertEquals("DE", secondInstance.resolveCountryCode("8.8.8.8"))
        assertEquals(1, remoteCalls.get())

        // Offline failure returns null cleanly without exception
        assertNull(resolver.resolveCountryCode("1.1.1.1"))
    }

    private fun testConfig(id: Long, remark: String) = ProxyConfig(
        id = id,
        normalizedHash = "hash_$id",
        protocol = ProxyProtocol.VLESS,
        server = "198.51.100.$id",
        port = 443,
        credential = "uuid-$id",
        transport = TransportType.TCP,
        security = SecurityType.TLS,
        remark = remark,
        rawUri = "vless://uuid-$id@198.51.100.$id:443#$remark"
    )
}
