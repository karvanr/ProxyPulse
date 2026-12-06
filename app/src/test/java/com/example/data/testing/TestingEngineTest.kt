package com.example.data.testing

import com.example.core.proxy.CoreTrafficStats
import com.example.core.proxy.LocalProxyHandle
import com.example.core.proxy.ProxyCore
import com.example.core.proxy.ProxyCoreErrorKind
import com.example.core.proxy.ProxyCoreException
import com.example.core.proxy.VpnTunnelConfig
import com.example.data.local.dao.ProxyConfigDao
import com.example.data.local.dao.TestResultDao
import com.example.data.local.entity.ProxyConfigEntity
import com.example.data.local.entity.TestResultEntity
import com.example.data.local.mapper.toEntity
import com.example.data.preferences.UserSettings
import com.example.data.repository.ProxyRepository
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TestOutcomeStatus
import com.example.domain.model.TestStage
import com.example.domain.model.TransportType
import com.example.domain.model.VerificationStatus
import com.example.domain.testing.TestErrorReason
import com.example.domain.testing.TestProgress
import com.example.domain.testing.TestRunAbortReason
import com.example.domain.testing.TestRunOptions
import com.example.testing.FakeConfigSourceDaoBase
import com.example.testing.InMemoryTombstoneDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class TestingEngineTest {

    @Test
    fun `baseline NO_NETWORK aborts run records ZERO failures and leaves consecutiveFailures unchanged`() = runTest {
        val configDao = InMemoryProxyConfigDao(
            listOf(sampleConfig(id = 1L, consecutiveFailures = 4, isFavorite = false).toEntity())
        )
        val resultDao = RecordingTestResultDao()
        val fakeCore = FakeProxyCore(coreAvailable = true)
        val engine = buildEngine(
            configDao = configDao,
            resultDao = resultDao,
            fakeCore = fakeCore,
            baselineChecker = staticBaselineChecker(BaselineStatus(networkPassed = false, coreAvailable = true))
        )

        val emissions = engine.runTestsFlow().toList()
        val aborted = emissions.last() as TestProgress.Aborted
        assertEquals(TestRunAbortReason.NO_NETWORK, aborted.reason)
        assertFalse(aborted.summary.baselineNetworkPassed)
        assertTrue(resultDao.all().isEmpty())
        assertEquals(4, configDao.getById(1L)?.consecutiveFailures)
        assertTrue(fakeCore.startedHandles.isEmpty())
    }

    @Test
    fun `baseline CORE_UNAVAILABLE aborts cleanly distinguishing from CONFIG_DEAD and records zero failures`() = runTest {
        val configDao = InMemoryProxyConfigDao(
            listOf(sampleConfig(id = 1L, consecutiveFailures = 2, isFavorite = false).toEntity())
        )
        val resultDao = RecordingTestResultDao()
        val fakeCore = FakeProxyCore(coreAvailable = false)
        val engine = buildEngine(
            configDao = configDao,
            resultDao = resultDao,
            fakeCore = fakeCore,
            baselineChecker = staticBaselineChecker(BaselineStatus(networkPassed = true, coreAvailable = false))
        )

        val summary = engine.runTestsOnce()
        assertEquals(TestRunAbortReason.CORE_UNAVAILABLE, summary.abortedReason)
        assertTrue(summary.baselineNetworkPassed)
        assertFalse(summary.coreAvailable)
        assertTrue(resultDao.all().isEmpty())
        assertEquals(2, configDao.getById(1L)?.consecutiveFailures)
    }

    @Test
    fun `stage 2 retries once with fallback URL, updates healthScore, runs stage 3 only on top N, and tombstones removed configs`() = runTest {
        val configs = listOf(
            sampleConfig(id = 1L, remark = "Fast", consecutiveFailures = 2).toEntity(),
            sampleConfig(id = 2L, remark = "FallbackWinner").toEntity(),
            sampleConfig(id = 3L, remark = "DeadStage2").toEntity(),
            sampleConfig(id = 4L, remark = "StaleUnfav", consecutiveFailures = 4, isFavorite = false).toEntity(),
            sampleConfig(id = 5L, remark = "StaleFav", consecutiveFailures = 4, isFavorite = true).toEntity()
        )
        val configDao = InMemoryProxyConfigDao(configs)
        val resultDao = RecordingTestResultDao()
        val tombstoneDao = InMemoryTombstoneDao()
        val fakeCore = FakeProxyCore(coreAvailable = true)

        val stage2CallsByRemark = mutableMapOf<String, MutableList<String>>()
        val speedTestedServers = mutableListOf<String>()
        val transport = object : ProxiedHttpProbeTransport {
            override suspend fun probeGenerate204(
                handle: LocalProxyHandle,
                url: String,
                timeoutMs: Int
            ): HttpProbeAttemptResult {
                val remark = fakeCore.remarkForHandle(handle)
                stage2CallsByRemark.getOrPut(remark) { mutableListOf() }.add(url)
                return when (remark) {
                    "Fast" -> HttpProbeAttemptResult.Success(latencyMs = 70)
                    "FallbackWinner" -> {
                        if (url == OkHttpBaselineChecker.PRIMARY_GENERATE_204_URL) {
                            HttpProbeAttemptResult.Failure(TestErrorReason.TCP_TIMEOUT)
                        } else {
                            HttpProbeAttemptResult.Success(latencyMs = 180)
                        }
                    }
                    else -> HttpProbeAttemptResult.Failure(TestErrorReason.HTTP_PROBE_FAILED)
                }
            }

            override suspend fun downloadSpeedTest(
                handle: LocalProxyHandle,
                url: String,
                timeoutMs: Int,
                maxBytes: Long
            ): SpeedProbeAttemptResult {
                speedTestedServers.add(fakeCore.remarkForHandle(handle))
                return SpeedProbeAttemptResult.Success(42.5)
            }
        }

        val fixedClock = 1_750_000_000_000L
        val engine = buildEngine(
            configDao = configDao,
            resultDao = resultDao,
            tombstoneDao = tombstoneDao,
            fakeCore = fakeCore,
            transport = transport,
            settings = UserSettings(speedTestTopN = 1, autoRemoveFailureThreshold = 5, testConcurrency = 4),
            clockMs = { fixedClock }
        )

        val summary = engine.runTestsOnce(TestRunOptions(autoRemoveFailureThreshold = 5))
        assertNull(summary.abortedReason)
        assertTrue(summary.baselineNetworkPassed)
        assertEquals(5, summary.totalCandidates)
        assertEquals(2, summary.stage2PassedCount)
        assertEquals(1, summary.stage3TestedCount)
        assertEquals(listOf("Fast"), speedTestedServers)

        assertEquals(
            listOf(
                OkHttpBaselineChecker.PRIMARY_GENERATE_204_URL,
                OkHttpBaselineChecker.FALLBACK_GENERATE_204_URL
            ),
            stage2CallsByRemark["FallbackWinner"]
        )

        val fastEntity = configDao.getById(1L)!!
        assertEquals(0, fastEntity.consecutiveFailures)
        assertEquals(70, fastEntity.lastLatencyMs)
        assertEquals(42.5, fastEntity.lastDownloadSpeedMbps ?: 0.0, 0.01)
        assertTrue(fastEntity.healthScore >= 85)

        val deadResult = resultDao.getRecentHistoryForConfig(3L, 10).first()
        assertEquals(TestOutcomeStatus.CONFIG_DEAD, deadResult.outcome)
        assertTrue(deadResult.baselinePassed)

        // Auto-remove removed StaleUnfav (4 + 1 = 5 >= threshold) and stored tombstone, preserving StaleFav
        assertEquals(1, summary.autoRemovedCount)
        assertNull(configDao.getById(4L))
        assertNotNull(configDao.getById(5L))
        assertEquals(1, tombstoneDao.count())

        // Re-collecting the removed StaleUnfav config must NOT re-add it
        val repo = ProxyRepository(
            configDao = configDao,
            sourceDao = FakeConfigSourceDaoBase(),
            testResultDao = resultDao,
            tombstoneDao = tombstoneDao,
            clockMs = { fixedClock + 60_000L }
        )
        val reInserted = repo.insertConfigsDeduplicated(listOf(sampleConfig(id = 0L, remark = "StaleUnfav").copy(normalizedHash = "hash_4")))
        assertEquals(0, reInserted)
        assertNull(configDao.getById(4L))

        assertEquals(fakeCore.startedHandles.size, fakeCore.stoppedHandles.size)
        assertTrue(fakeCore.activeHandleIds.isEmpty())
    }

    @Test
    fun `cancelling stage 2 mid-flight cleans up every started FakeProxyCore instance`() = runTest {
        val configs = (1L..8L).map { id -> sampleConfig(id = id, remark = "Node$id").toEntity() }
        val configDao = InMemoryProxyConfigDao(configs)
        val resultDao = RecordingTestResultDao()
        val fakeCore = FakeProxyCore(coreAvailable = true)

        val slowTransport = object : ProxiedHttpProbeTransport {
            override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int): HttpProbeAttemptResult {
                delay(5_000L)
                return HttpProbeAttemptResult.Success(100)
            }

            override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                SpeedProbeAttemptResult.Success(10.0)
        }

        val engine = buildEngine(
            configDao = configDao,
            resultDao = resultDao,
            fakeCore = fakeCore,
            transport = slowTransport,
            settings = UserSettings(testConcurrency = 4)
        )

        val job = launch {
            engine.runTestsFlow().collect { }
        }

        while (fakeCore.activeHandleIds.size < 3) {
            delay(20L)
        }
        job.cancel(CancellationException("user cancelled"))
        job.join()

        assertTrue("Expected started handles > 0", fakeCore.startedHandles.isNotEmpty())
        assertEquals(
            "Every started LocalProxyHandle must be stopped on cancellation",
            fakeCore.startedHandles.map { it.instanceId }.toSet(),
            fakeCore.stoppedHandles.map { it.instanceId }.toSet()
        )
        assertTrue("No leaked active handles allowed", fakeCore.activeHandleIds.isEmpty())
    }

    @Test
    fun `post-run baseline failure discards failures and never increments consecutiveFailures`() = runTest {
        val configDao = InMemoryProxyConfigDao(
            listOf(sampleConfig(id = 1L, consecutiveFailures = 2).toEntity())
        )
        val resultDao = RecordingTestResultDao()
        val fakeCore = FakeProxyCore(coreAvailable = true)
        val baselineCalls = AtomicInteger(0)
        val droppingBaselineChecker = object : BaselineChecker {
            override suspend fun check(requireCore: Boolean): BaselineStatus {
                val call = baselineCalls.incrementAndGet()
                return if (call == 1) {
                    BaselineStatus(networkPassed = true, coreAvailable = true)
                } else {
                    BaselineStatus(networkPassed = false, coreAvailable = true)
                }
            }
        }
        val failingTransport = object : ProxiedHttpProbeTransport {
            override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int) =
                HttpProbeAttemptResult.Failure(TestErrorReason.TCP_TIMEOUT)
            override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                SpeedProbeAttemptResult.Failure(TestErrorReason.SPEED_TEST_FAILED)
        }

        val engine = buildEngine(
            configDao = configDao,
            resultDao = resultDao,
            fakeCore = fakeCore,
            baselineChecker = droppingBaselineChecker,
            transport = failingTransport
        )

        val summary = engine.runTestsOnce(TestRunOptions(autoRemoveFailureThreshold = 3))
        assertEquals(TestRunAbortReason.NO_NETWORK, summary.abortedReason)
        assertFalse(summary.baselineNetworkPassed)
        assertEquals(0, summary.failedCount)
        assertEquals(0, summary.autoRemovedCount)
        assertTrue("Zero failure rows may be persisted after mid-run drop", resultDao.all().isEmpty())
        assertEquals(2, configDao.getById(1L)?.consecutiveFailures)
    }

    @Test
    fun `outage guard prevents failure counting when 20+ configs tested and under 5 percent pass`() = runTest {
        val configs = (1L..20L).map { id ->
            sampleConfig(id = id, consecutiveFailures = 4, isFavorite = false).toEntity()
        }
        val configDao = InMemoryProxyConfigDao(configs)
        val resultDao = RecordingTestResultDao()
        val fakeCore = FakeProxyCore(coreAvailable = true)
        val failingTransport = object : ProxiedHttpProbeTransport {
            override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int) =
                HttpProbeAttemptResult.Failure(TestErrorReason.TCP_TIMEOUT)
            override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                SpeedProbeAttemptResult.Failure(TestErrorReason.SPEED_TEST_FAILED)
        }

        val engine = buildEngine(
            configDao = configDao,
            resultDao = resultDao,
            fakeCore = fakeCore,
            transport = failingTransport,
            settings = UserSettings(testConcurrency = 8, autoRemoveFailureThreshold = 5)
        )

        val summary = engine.runTestsOnce()
        assertEquals(TestRunAbortReason.OUTAGE_GUARD, summary.abortedReason)
        assertTrue(summary.outageGuardTriggered)
        assertEquals(0, summary.autoRemovedCount)
        assertTrue("Outage guard must persist zero failure rows", resultDao.all().isEmpty())
        assertTrue("All 20 configs must remain untouched", (1L..20L).all { configDao.getById(it)?.consecutiveFailures == 4 })
    }

    @Test
    fun `failure cooldown counts at most once per 30 minutes and auto-remove scopes strictly to tested IDs`() = runTest {
        var nowMs = 1_750_000_000_000L
        val testedConfig = sampleConfig(id = 1L, consecutiveFailures = 0).toEntity()
        val untestedStale = sampleConfig(id = 2L, consecutiveFailures = 5, isFavorite = false).toEntity()
        val configDao = InMemoryProxyConfigDao(listOf(testedConfig, untestedStale))
        val resultDao = RecordingTestResultDao()
        val fakeCore = FakeProxyCore(coreAvailable = true)
        val failingTransport = object : ProxiedHttpProbeTransport {
            override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int) =
                HttpProbeAttemptResult.Failure(TestErrorReason.HTTP_PROBE_FAILED)
            override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                SpeedProbeAttemptResult.Failure(TestErrorReason.SPEED_TEST_FAILED)
        }

        val engine = buildEngine(
            configDao = configDao,
            resultDao = resultDao,
            fakeCore = fakeCore,
            transport = failingTransport,
            clockMs = { nowMs }
        )

        // Repeat 4 manual runs on ID 1 within 10 minutes
        repeat(4) {
            engine.runTestsOnce(TestRunOptions(configIds = listOf(1L), autoRemoveFailureThreshold = 2))
            nowMs += 2 * 60_000L
        }

        assertEquals(1, configDao.getById(1L)?.consecutiveFailures)
        assertNotNull("Untested config #2 must NOT be auto-removed during subset run", configDao.getById(2L))

        // After 30-min cooldown passes, next failure counts as 2nd and auto-removes ID 1 while still leaving ID 2 alone
        nowMs += TestingEngine.FAILURE_COOLDOWN_MS
        val finalSummary = engine.runTestsOnce(TestRunOptions(configIds = listOf(1L), autoRemoveFailureThreshold = 2))
        assertEquals(1, finalSummary.autoRemovedCount)
        assertNull(configDao.getById(1L))
        assertNotNull(configDao.getById(2L))
    }

    @Test
    fun `typed ProxyCore errors distinguish PORT_BIND or OOM from CONFIG_INVALID`() = runTest {
        val configs = listOf(
            sampleConfig(id = 1L, remark = "PortBindError").toEntity(),
            sampleConfig(id = 2L, remark = "OomError").toEntity(),
            sampleConfig(id = 3L, remark = "InvalidConfig").toEntity()
        )
        val configDao = InMemoryProxyConfigDao(configs)
        val resultDao = RecordingTestResultDao()
        val typedErrorCore = object : ProxyCore {
            override val coreName = "TypedErrorFakeCore"
            override fun isCoreBinaryAvailable() = true
            override suspend fun startLocalProbe(config: ProxyConfig, socksPort: Int): Result<LocalProxyHandle> =
                when (config.remark) {
                    "PortBindError" -> Result.failure(ProxyCoreException(ProxyCoreErrorKind.PORT_BIND, "port busy"))
                    "OomError" -> Result.failure(ProxyCoreException(ProxyCoreErrorKind.OOM, "out of memory"))
                    else -> Result.failure(ProxyCoreException(ProxyCoreErrorKind.CONFIG_INVALID, "bad uuid"))
                }
            override suspend fun stopLocalProbe(handle: LocalProxyHandle) {}
            override suspend fun startVpn(config: ProxyConfig, vpnConfig: VpnTunnelConfig, tunFdProvider: () -> Int) =
                Result.success(Unit)
            override suspend fun stopVpn() {}
            override fun observeTrafficStats(): Flow<CoreTrafficStats> = emptyFlow()
        }

        val stage2And3 = Stage2And3ProbeRunner(
            proxyCore = typedErrorCore,
            portAllocator = LocalPortAllocator(),
            transport = object : ProxiedHttpProbeTransport {
                override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int) =
                    HttpProbeAttemptResult.Success(10)
                override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                    SpeedProbeAttemptResult.Success(10.0)
            }
        )
        val engine = TestingEngine(
            configDao = configDao,
            testResultDao = resultDao,
            tombstoneDao = InMemoryTombstoneDao(),
            baselineChecker = staticBaselineChecker(BaselineStatus(networkPassed = true, coreAvailable = true)),
            stage1FastFilter = Stage1FastFilter(alwaysPassStage1Prober()),
            stage2And3ProbeRunner = stage2And3,
            settingsProvider = { UserSettings(testConcurrency = 3, autoRemoveFailureThreshold = 1) },
            isLowRamProvider = { false }
        )

        val summary = engine.runTestsOnce(TestRunOptions(autoRemoveFailureThreshold = 1))
        assertEquals(1, summary.failedCount)
        assertEquals(1, summary.autoRemovedCount)

        // PORT_BIND and OOM never increment consecutiveFailures and are NOT auto-removed
        assertNotNull(configDao.getById(1L))
        assertEquals(0, configDao.getById(1L)?.consecutiveFailures)
        assertNotNull(configDao.getById(2L))
        assertEquals(0, configDao.getById(2L)?.consecutiveFailures)
        // CONFIG_INVALID IS treated as CONFIG_DEAD and removed when threshold = 1
        assertNull(configDao.getById(3L))
        val portBindOutcome = summary.outcomes.first { it.configId == 1L }
        assertEquals(TestOutcomeStatus.CORE_UNAVAILABLE, portBindOutcome.status)
    }

    @Test
    fun `TestingEngine mutex serializes concurrent runs and buffered flow never stalls on slow collectors`() = runBlocking {
        val activeRuns = AtomicInteger(0)
        val maxObservedConcurrentRuns = AtomicInteger(0)
        val configDao = InMemoryProxyConfigDao(
            (1L..6L).map { id -> sampleConfig(id = id).toEntity() }
        )
        val resultDao = RecordingTestResultDao()
        val fakeCore = FakeProxyCore(coreAvailable = true)
        val engine = TestingEngine(
            configDao = configDao,
            testResultDao = resultDao,
            tombstoneDao = InMemoryTombstoneDao(),
            baselineChecker = object : BaselineChecker {
                override suspend fun check(requireCore: Boolean): BaselineStatus {
                    val active = activeRuns.incrementAndGet()
                    maxObservedConcurrentRuns.updateAndGet { prev -> maxOf(prev, active) }
                    delay(40L)
                    activeRuns.decrementAndGet()
                    return BaselineStatus(networkPassed = true, coreAvailable = true)
                }
            },
            stage1FastFilter = Stage1FastFilter(alwaysPassStage1Prober()),
            stage2And3ProbeRunner = Stage2And3ProbeRunner(
                proxyCore = fakeCore,
                portAllocator = LocalPortAllocator(),
                transport = object : ProxiedHttpProbeTransport {
                    override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int): HttpProbeAttemptResult {
                        delay(15L)
                        return HttpProbeAttemptResult.Success(15)
                    }
                    override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                        SpeedProbeAttemptResult.Success(10.0)
                }
            ),
            settingsProvider = { UserSettings(testConcurrency = 4, speedTestTopN = 0) },
            isLowRamProvider = { false }
        )

        val concurrentRuns = listOf(
            async(Dispatchers.Default) { engine.runTestsOnce() },
            async(Dispatchers.Default) { engine.runTestsOnce() }
        ).awaitAll()

        assertEquals(1, maxObservedConcurrentRuns.get())
        assertEquals(2, concurrentRuns.size)

        // Slow collector delaying 250ms per emission must not hold up parallel Stage 2 probes.
        val probeFinishTimestamps = Collections.synchronizedList(mutableListOf<Long>())
        val fastParallelEngine = TestingEngine(
            configDao = configDao,
            testResultDao = resultDao,
            tombstoneDao = InMemoryTombstoneDao(),
            baselineChecker = staticBaselineChecker(BaselineStatus(networkPassed = true, coreAvailable = true)),
            stage1FastFilter = Stage1FastFilter(alwaysPassStage1Prober()),
            stage2And3ProbeRunner = Stage2And3ProbeRunner(
                proxyCore = fakeCore,
                portAllocator = LocalPortAllocator(),
                transport = object : ProxiedHttpProbeTransport {
                    override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int): HttpProbeAttemptResult {
                        delay(20L)
                        probeFinishTimestamps.add(System.currentTimeMillis())
                        return HttpProbeAttemptResult.Success(20)
                    }
                    override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                        SpeedProbeAttemptResult.Success(10.0)
                }
            ),
            settingsProvider = { UserSettings(testConcurrency = 6, speedTestTopN = 0) },
            isLowRamProvider = { false }
        )

        fastParallelEngine.runTestsFlow().collect {
            delay(200L)
        }
        val probeWindowMs = (probeFinishTimestamps.maxOrNull() ?: 0L) - (probeFinishTimestamps.minOrNull() ?: 0L)
        assertTrue("Parallel probes blocked by slow Flow collector (span=${probeWindowMs}ms)", probeWindowMs < 180L)
    }

    @Test
    fun `background priority ordering, 8-min time budget, and metered network Stage 3 skip work cleanly`() = runTest {
        var nowMs = 1_750_000_000_000L
        val testedRemarks = Collections.synchronizedList(mutableListOf<String>())
        val recentConfig = sampleConfig(id = 1L, remark = "Recent", isFavorite = false).copy(lastTestedAtMs = nowMs - 10_000L).toEntity()
        val oldConfig = sampleConfig(id = 2L, remark = "Oldest", isFavorite = false).copy(lastTestedAtMs = nowMs - 900_000L).toEntity()
        val neverTested = sampleConfig(id = 3L, remark = "NeverTested", isFavorite = false).copy(lastTestedAtMs = null).toEntity()
        val favConfig = sampleConfig(id = 4L, remark = "Favorite", isFavorite = true).copy(lastTestedAtMs = nowMs - 1_000L).toEntity()

        val configDao = InMemoryProxyConfigDao(listOf(recentConfig, oldConfig, neverTested, favConfig))
        val resultDao = RecordingTestResultDao()
        val fakeCore = FakeProxyCore(coreAvailable = true)

        val engine = TestingEngine(
            configDao = configDao,
            testResultDao = resultDao,
            tombstoneDao = InMemoryTombstoneDao(),
            baselineChecker = staticBaselineChecker(BaselineStatus(networkPassed = true, coreAvailable = true)),
            stage1FastFilter = Stage1FastFilter(object : Stage1NetworkProber {
                override suspend fun resolveDns(host: String, timeoutMs: Int) =
                    listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))
                override suspend fun connectTcpAndOptionalTls(
                    addresses: List<InetAddress>,
                    port: Int,
                    timeoutMs: Int,
                    performTlsHandshake: Boolean,
                    sniHost: String?,
                    allowInsecure: Boolean
                ): Stage1ProbeOutcome {
                    val hostName = addresses.first().hostName
                    val idx = hostName.removePrefix("node").substringBefore('.').toLong()
                    val remark = configDao.getById(idx)?.remark ?: hostName
                    testedRemarks.add(remark)
                    nowMs += 100L // advance virtual clock per item
                    return Stage1ProbeOutcome(passed = true, latencyMs = 20)
                }
            }),
            stage2And3ProbeRunner = Stage2And3ProbeRunner(
                proxyCore = fakeCore,
                portAllocator = LocalPortAllocator(),
                transport = object : ProxiedHttpProbeTransport {
                    override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int) =
                        HttpProbeAttemptResult.Success(50)
                    override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                        SpeedProbeAttemptResult.Success(30.0)
                }
            ),
            settingsProvider = { UserSettings(testConcurrency = 1, speedTestTopN = 5, skipSpeedTestOnMetered = true) },
            isLowRamProvider = { false },
            networkMeteredChecker = NetworkMeteredChecker { true },
            clockMs = { nowMs }
        )

        val summary = engine.runTestsOnce(
            TestRunOptions(
                concurrencyOverride = 1,
                maxDurationMs = 250L, // fits 2 items (2 * 100ms), skips remaining after budget exceeded
                prioritizeForBackground = true
            )
        )

        assertEquals(listOf("Favorite", "NeverTested"), testedRemarks.take(2))
        assertTrue("Time budget must cap tested configs (< 4)", summary.totalCandidates < 4)
        assertEquals("Metered network must skip Stage 3 speed test", 0, summary.stage3TestedCount)
    }

    private fun staticBaselineChecker(status: BaselineStatus) = object : BaselineChecker {
        override suspend fun check(requireCore: Boolean): BaselineStatus = status
    }

    private fun alwaysPassStage1Prober() = object : Stage1NetworkProber {
        override suspend fun resolveDns(host: String, timeoutMs: Int): List<InetAddress> =
            listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))
        override suspend fun connectTcpAndOptionalTls(
            addresses: List<InetAddress>,
            port: Int,
            timeoutMs: Int,
            performTlsHandshake: Boolean,
            sniHost: String?,
            allowInsecure: Boolean
        ) = Stage1ProbeOutcome(passed = true, latencyMs = 20)
    }

    private fun buildEngine(
        configDao: ProxyConfigDao,
        resultDao: TestResultDao,
        tombstoneDao: InMemoryTombstoneDao = InMemoryTombstoneDao(),
        fakeCore: FakeProxyCore,
        baselineChecker: BaselineChecker = staticBaselineChecker(
            BaselineStatus(networkPassed = true, coreAvailable = fakeCore.isCoreBinaryAvailable())
        ),
        transport: ProxiedHttpProbeTransport = object : ProxiedHttpProbeTransport {
            override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int) =
                HttpProbeAttemptResult.Success(100)
            override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                SpeedProbeAttemptResult.Success(20.0)
        },
        settings: UserSettings = UserSettings(),
        networkMeteredChecker: NetworkMeteredChecker = NetworkMeteredChecker { false },
        clockMs: () -> Long = { 1_750_000_000_000L }
    ): TestingEngine {
        val stage1Filter = Stage1FastFilter(alwaysPassStage1Prober())
        val stage2And3 = Stage2And3ProbeRunner(
            proxyCore = fakeCore,
            portAllocator = LocalPortAllocator(),
            transport = transport
        )
        return TestingEngine(
            configDao = configDao,
            testResultDao = resultDao,
            tombstoneDao = tombstoneDao,
            baselineChecker = baselineChecker,
            stage1FastFilter = stage1Filter,
            stage2And3ProbeRunner = stage2And3,
            settingsProvider = { settings },
            isLowRamProvider = { false },
            networkMeteredChecker = networkMeteredChecker,
            clockMs = clockMs
        )
    }

    private fun sampleConfig(
        id: Long,
        remark: String = "Node$id",
        consecutiveFailures: Int = 0,
        isFavorite: Boolean = false
    ) = ProxyConfig(
        id = id,
        normalizedHash = "hash_$id",
        protocol = ProxyProtocol.VLESS,
        server = "node$id.example.com",
        port = 443,
        credential = "uuid-$id",
        transport = TransportType.TCP,
        security = SecurityType.TLS,
        remark = remark,
        rawUri = "vless://uuid-$id@node$id.example.com:443#$remark",
        consecutiveFailures = consecutiveFailures,
        isFavorite = isFavorite
    )

    private class FakeProxyCore(
        private val coreAvailable: Boolean
    ) : ProxyCore {
        override val coreName: String = "FakeProxyCore"

        private val counter = AtomicInteger(0)
        val startedHandles = Collections.synchronizedList(mutableListOf<LocalProxyHandle>())
        val stoppedHandles = Collections.synchronizedList(mutableListOf<LocalProxyHandle>())
        val activeHandleIds = Collections.synchronizedSet(mutableSetOf<String>())
        private val handleRemarks = Collections.synchronizedMap(mutableMapOf<String, String>())

        fun remarkForHandle(handle: LocalProxyHandle): String =
            handleRemarks[handle.instanceId] ?: "unknown"

        override fun isCoreBinaryAvailable(): Boolean = coreAvailable

        override suspend fun startLocalProbe(config: ProxyConfig, socksPort: Int): Result<LocalProxyHandle> {
            val handle = LocalProxyHandle(
                instanceId = "fake-${counter.incrementAndGet()}",
                listenHost = "127.0.0.1",
                socksPort = socksPort
            )
            handleRemarks[handle.instanceId] = config.remark
            startedHandles.add(handle)
            activeHandleIds.add(handle.instanceId)
            return Result.success(handle)
        }

        override suspend fun stopLocalProbe(handle: LocalProxyHandle) {
            if (activeHandleIds.remove(handle.instanceId)) {
                stoppedHandles.add(handle)
            }
        }

        override suspend fun startVpn(config: ProxyConfig, vpnConfig: VpnTunnelConfig, tunFdProvider: () -> Int) =
            Result.success(Unit)

        override suspend fun stopVpn() = Unit

        override fun observeTrafficStats(): Flow<CoreTrafficStats> = emptyFlow()
    }

    private class InMemoryProxyConfigDao(initial: List<ProxyConfigEntity>) : ProxyConfigDao {
        private var nextId = (initial.maxOfOrNull { it.id } ?: 0L) + 1L
        private val items = Collections.synchronizedList(initial.toMutableList())

        override fun observeAllConfigs(): Flow<List<ProxyConfigEntity>> = emptyFlow()
        override fun observeFavorites(): Flow<List<ProxyConfigEntity>> = emptyFlow()
        override fun observeById(id: Long): Flow<ProxyConfigEntity?> = emptyFlow()
        override suspend fun getById(id: Long): ProxyConfigEntity? =
            synchronized(items) { items.firstOrNull { it.id == id } }

        override suspend fun getEnabledOrderedByBest(): List<ProxyConfigEntity> =
            synchronized(items) { items.filter { it.isEnabled }.sortedByDescending { it.healthScore } }

        override suspend fun getByIds(ids: List<Long>): List<ProxyConfigEntity> =
            synchronized(items) { items.filter { it.id in ids } }

        override suspend fun getAllNormalizedHashes(): List<String> =
            synchronized(items) { items.map { it.normalizedHash } }

        override suspend fun getUntestedEnabled(): List<ProxyConfigEntity> =
            synchronized(items) { items.filter { it.isEnabled && it.lastTestedAtMs == null } }

        override suspend fun insertIgnore(configs: List<ProxyConfigEntity>): List<Long> =
            synchronized(items) {
                configs.map { entity ->
                    if (items.any { it.normalizedHash == entity.normalizedHash }) -1L
                    else {
                        val saved = entity.copy(id = nextId++)
                        items.add(saved)
                        saved.id
                    }
                }
            }

        override suspend fun insertIgnoreSingle(config: ProxyConfigEntity): Long = -1L

        override suspend fun update(config: ProxyConfigEntity) {
            synchronized(items) {
                val idx = items.indexOfFirst { it.id == config.id }
                if (idx >= 0) items[idx] = config
            }
        }

        override suspend fun updateTestMetrics(
            id: Long,
            lastTestedAtMs: Long,
            lastLatencyMs: Int?,
            lastDownloadSpeedMbps: Double?,
            consecutiveFailures: Int,
            lastCountedFailureAtMs: Long?,
            healthScore: Int
        ) {
            synchronized(items) {
                val idx = items.indexOfFirst { it.id == id }
                if (idx >= 0) {
                    val cur = items[idx]
                    items[idx] = cur.copy(
                        lastTestedAtMs = lastTestedAtMs,
                        lastLatencyMs = lastLatencyMs,
                        lastDownloadSpeedMbps = lastDownloadSpeedMbps ?: cur.lastDownloadSpeedMbps,
                        consecutiveFailures = consecutiveFailures,
                        lastCountedFailureAtMs = lastCountedFailureAtMs,
                        healthScore = healthScore
                    )
                }
            }
        }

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
            synchronized(items) {
                val idx = items.indexOfFirst { it.id == id }
                if (idx >= 0) {
                    val cur = items[idx]
                    items[idx] = cur.copy(
                        lastTestedAtMs = lastTestedAtMs,
                        lastLatencyMs = lastLatencyMs,
                        lastDownloadSpeedMbps = lastDownloadSpeedMbps ?: cur.lastDownloadSpeedMbps,
                        lastUploadSpeedMbps = lastUploadSpeedMbps ?: cur.lastUploadSpeedMbps,
                        packetLossPercent = packetLossPercent,
                        verificationStatus = verificationStatus,
                        consecutiveFailures = consecutiveFailures,
                        lastCountedFailureAtMs = lastCountedFailureAtMs,
                        healthScore = healthScore
                    )
                }
            }
        }

        override suspend fun updateHostCountry(id: Long, hostCountryCode: String?, hostCountryFlag: String?) {}
        override suspend fun updateRemark(id: Long, newRemark: String) {}
        override suspend fun setFavorite(id: Long, favorite: Boolean) {}
        override suspend fun setEnabled(id: Long, enabled: Boolean) {}
        override suspend fun deleteByIds(ids: List<Long>) {
            synchronized(items) { items.removeAll { it.id in ids } }
        }

        override suspend fun getStaleUnfavoritedForIds(testedIds: List<Long>, threshold: Int): List<ProxyConfigEntity> =
            synchronized(items) {
                items.filter { it.id in testedIds && it.consecutiveFailures >= threshold && !it.isFavorite }
            }

        override suspend fun deleteStaleUnfavorited(threshold: Int): Int =
            synchronized(items) {
                val before = items.size
                items.removeAll { it.consecutiveFailures >= threshold && !it.isFavorite }
                before - items.size
            }
    }

    private class RecordingTestResultDao : TestResultDao {
        private var nextId = 1L
        private val results = Collections.synchronizedList(mutableListOf<TestResultEntity>())

        fun all(): List<TestResultEntity> = results.toList()

        override fun observeHistoryForConfig(configId: Long, limit: Int): Flow<List<TestResultEntity>> = emptyFlow()

        override suspend fun getRecentHistoryForConfig(configId: Long, limit: Int): List<TestResultEntity> =
            synchronized(results) {
                results.filter { it.configId == configId }
                    .sortedByDescending { it.testedAtMs }
                    .take(limit)
            }

        override suspend fun insert(result: TestResultEntity): Long {
            val id = nextId++
            results.add(result.copy(id = id))
            return id
        }

        override fun observeRecentResults(limit: Int): Flow<List<TestResultEntity>> = emptyFlow()

        override suspend fun deleteAll(): Int = synchronized(results) {
            val count = results.size
            results.clear()
            count
        }

        override suspend fun trimHistoryForConfig(configId: Long, keepCount: Int) {
            synchronized(results) {
                val forConfig = results.filter { it.configId == configId }.sortedByDescending { it.testedAtMs }
                if (forConfig.size > keepCount) {
                    val keepIds = forConfig.take(keepCount).map { it.id }.toSet()
                    results.removeAll { it.configId == configId && it.id !in keepIds }
                }
            }
        }
    }
}
