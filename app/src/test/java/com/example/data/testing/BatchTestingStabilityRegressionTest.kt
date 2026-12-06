package com.example.data.testing

import android.app.Application
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteException
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.example.core.proxy.CoreTrafficStats
import com.example.core.proxy.DefaultVpnBypassSocketFactory
import com.example.core.proxy.FakeLibboxRuntime
import com.example.core.proxy.LibboxSetupOptions
import com.example.core.proxy.LocalProxyHandle
import com.example.core.proxy.ProxyCore
import com.example.core.proxy.SingBoxConfigBuilder
import com.example.core.proxy.SingBoxProxyCore
import com.example.core.proxy.VpnTunnelConfig
import com.example.data.collector.CollectionOrchestrator
import com.example.data.collector.FileUriReader
import com.example.data.collector.HttpFetchResponse
import com.example.data.collector.HttpFetchResult
import com.example.data.collector.HttpFetcher
import com.example.data.collector.ManualImportHandler
import com.example.data.collector.SubscriptionCollector
import com.example.data.collector.TelegramChannelCollector
import com.example.data.local.dao.ConfigSourceDao
import com.example.data.local.dao.ProxyConfigDao
import com.example.data.local.dao.TelegramProxyDao
import com.example.data.local.dao.TestResultDao
import com.example.data.local.entity.ConfigSourceEntity
import com.example.data.local.entity.ProxyConfigEntity
import com.example.data.local.entity.TelegramProxyEntity
import com.example.data.local.entity.TestResultEntity
import com.example.data.local.mapper.toEntity
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.preferences.UserSettings
import com.example.data.repository.ProxyRepository
import com.example.data.repository.SourceRepository
import com.example.data.repository.TelegramProxyRepository
import com.example.diagnostics.DiagnosticEventType
import com.example.diagnostics.DiagnosticLogger
import com.example.domain.collector.CollectionError
import com.example.domain.collector.NoOpIpCountryResolver
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType
import com.example.domain.model.VerificationStatus
import com.example.domain.testing.ConcurrencyPolicy
import com.example.domain.testing.TestErrorReason
import com.example.domain.testing.TestProgress
import com.example.domain.testing.TestRunOptions
import com.example.testing.FakeConfigSourceDaoBase
import com.example.testing.InMemoryTombstoneDao
import com.example.ui.servers.ServersUiEvent
import com.example.ui.servers.ServersViewModel
import com.example.vpn.VpnConnectionManager
import com.example.vpn.VpnServiceController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class BatchTestingStabilityRegressionTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val mainExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "test-main").apply { isDaemon = true }
    }
    private val mainDispatcher = mainExecutor.asCoroutineDispatcher()

    @Before
    fun setUpMainDispatcher() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDownMainDispatcher() {
        Dispatchers.resetMain()
        mainExecutor.shutdownNow()
    }

    @Test
    fun `concurrency policy never exceeds native sing-box probe capacity`() {
        assertEquals(2, ConcurrencyPolicy.defaultConcurrency(isLowRam = true))
        assertEquals(3, ConcurrencyPolicy.defaultConcurrency(isLowRam = false))
        assertEquals(2, ConcurrencyPolicy.resolveEffectiveConcurrency(userConfigured = null, isLowRam = true))
        assertEquals(3, ConcurrencyPolicy.resolveEffectiveConcurrency(userConfigured = null, isLowRam = false))
        assertEquals(3, ConcurrencyPolicy.resolveEffectiveConcurrency(userConfigured = 50, isLowRam = false))
        assertEquals(3, ConcurrencyPolicy.resolveEffectiveConcurrency(userConfigured = 50, isLowRam = true))
    }

    @Test
    fun `normal batch run emits full diagnostic event sequence with zero failures`() = runBlocking {
        val configs = listOf(
            sampleConfig(1L, "Pass-1").toEntity(),
            sampleConfig(2L, "Pass-2").toEntity(),
            sampleConfig(3L, "FailStage1").toEntity(),
            sampleConfig(4L, "FailStage2").toEntity()
        )
        val configDao = InMemoryProxyConfigDao(configs)
        val resultDao = InMemoryTestResultDao()
        val logger = DiagnosticLogger(tempFolder.newFolder("diag_normal"))
        val core = TrackingProxyCore()

        val engine = TestingEngine(
            configDao = configDao,
            testResultDao = resultDao,
            tombstoneDao = InMemoryTombstoneDao(),
            baselineChecker = alwaysPassingBaseline(),
            stage1FastFilter = Stage1FastFilter(object : Stage1NetworkProber {
                override suspend fun resolveDns(host: String, timeoutMs: Int): List<InetAddress> {
                    val id = host.removePrefix("node").substringBefore('.').toLongOrNull() ?: 0L
                    if (id == 3L) return emptyList()
                    return listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))
                }

                override suspend fun connectTcpAndOptionalTls(
                    addresses: List<InetAddress>,
                    port: Int,
                    timeoutMs: Int,
                    performTlsHandshake: Boolean,
                    sniHost: String?,
                    allowInsecure: Boolean
                ) = Stage1ProbeOutcome(passed = true, latencyMs = 12)
            }),
            stage2And3ProbeRunner = Stage2And3ProbeRunner(
                proxyCore = core,
                portAllocator = LocalPortAllocator(),
                transport = object : ProxiedHttpProbeTransport {
                    override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int) =
                        if (core.remarkForHandle(handle) == "FailStage2") {
                            HttpProbeAttemptResult.Failure(TestErrorReason.HTTP_PROBE_FAILED)
                        } else {
                            HttpProbeAttemptResult.Success(45)
                        }

                    override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                        SpeedProbeAttemptResult.Success(25.0)

                    override suspend fun uploadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, uploadBytes: Int) =
                        SpeedProbeAttemptResult.Success(10.0)
                },
                diagnosticLogger = logger
            ),
            settingsProvider = { UserSettings(testConcurrency = 2, speedTestTopN = 1, autoRemoveFailureThreshold = 5) },
            isLowRamProvider = { false },
            diagnosticLogger = logger
        )

        val emissions = engine.runTestsFlow(TestRunOptions(runStage3SpeedTest = true)).toList()
        val completed = emissions.last() as TestProgress.Completed
        assertEquals(4, completed.summary.totalCandidates)
        assertEquals(2, completed.summary.stage2PassedCount)
        assertEquals(1, completed.summary.stage3TestedCount)

        val types = logger.recentEvents.value.map { it.type }
        val expectedSequence = listOf(
            DiagnosticEventType.BATCH_TEST_STARTED,
            DiagnosticEventType.STAGE_1_COMPLETED,
            DiagnosticEventType.STAGE_2_COMPLETED,
            DiagnosticEventType.RESULT_PERSISTENCE_STARTED,
            DiagnosticEventType.STAGE_3_COMPLETED,
            DiagnosticEventType.AUTO_REMOVE_STARTED,
            DiagnosticEventType.AUTO_REMOVE_COMPLETED,
            DiagnosticEventType.FINAL_SUMMARY_CREATED,
            DiagnosticEventType.BATCH_TEST_COMPLETED
        )
        var cursor = -1
        for (expected in expectedSequence) {
            val foundAt = types.drop(cursor + 1).indexOf(expected)
            assertTrue("Missing or out-of-order diagnostic event $expected in $types", foundAt >= 0)
            cursor += foundAt + 1
        }
        assertFalse(types.contains(DiagnosticEventType.BATCH_TEST_FAILED))
    }

    @Test
    fun `large batch of 240 configs caps concurrent workers at native sing-box capacity and cleans up every core instance`() = runBlocking {
        val configs = (1L..240L).map { id -> sampleConfig(id, "Node-$id").toEntity() }
        val configDao = InMemoryProxyConfigDao(configs)
        val resultDao = InMemoryTestResultDao()
        val core = TrackingProxyCore()

        val activeStage1Workers = AtomicInteger(0)
        val peakStage1Workers = AtomicInteger(0)
        val activeStage2Workers = AtomicInteger(0)
        val peakStage2Workers = AtomicInteger(0)

        val engine = TestingEngine(
            configDao = configDao,
            testResultDao = resultDao,
            tombstoneDao = InMemoryTombstoneDao(),
            baselineChecker = alwaysPassingBaseline(),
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
                    val cur = activeStage1Workers.incrementAndGet()
                    peakStage1Workers.updateAndGet { prev -> max(prev, cur) }
                    delay(2L)
                    activeStage1Workers.decrementAndGet()
                    return Stage1ProbeOutcome(passed = true, latencyMs = 15)
                }
            }),
            stage2And3ProbeRunner = Stage2And3ProbeRunner(
                proxyCore = core,
                portAllocator = LocalPortAllocator(),
                transport = object : ProxiedHttpProbeTransport {
                    override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int): HttpProbeAttemptResult {
                        val cur = activeStage2Workers.incrementAndGet()
                        peakStage2Workers.updateAndGet { prev -> max(prev, cur) }
                        delay(2L)
                        activeStage2Workers.decrementAndGet()
                        return HttpProbeAttemptResult.Success(40)
                    }

                    override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                        SpeedProbeAttemptResult.Success(20.0)
                }
            ),
            settingsProvider = { UserSettings(testConcurrency = 50, speedTestTopN = 0) },
            isLowRamProvider = { false }
        )

        val summary = engine.runTestsOnce(TestRunOptions(runStage3SpeedTest = false, concurrencyOverride = 50))
        assertEquals(240, summary.totalCandidates)
        assertEquals(240, summary.stage2PassedCount)
        assertTrue("Stage 1 peak concurrency ${peakStage1Workers.get()} exceeded native limit ${ConcurrencyPolicy.MAX_CONCURRENCY}", peakStage1Workers.get() <= ConcurrencyPolicy.MAX_CONCURRENCY)
        assertTrue("Stage 2 peak concurrency ${peakStage2Workers.get()} exceeded native limit ${ConcurrencyPolicy.MAX_CONCURRENCY}", peakStage2Workers.get() <= ConcurrencyPolicy.MAX_CONCURRENCY)
        assertEquals(240, core.startedHandles.size)
        assertEquals(core.startedHandles.size, core.stoppedHandles.size)
        assertTrue("No active handles may remain", core.activeHandleIds.isEmpty())
    }

    @Test
    fun `database exception during persistence emits TestProgress Failed, skips auto-remove, and preserves outcomes`() = runBlocking {
        val configs = listOf(
            sampleConfig(1L, "Winner-1").toEntity(),
            sampleConfig(2L, "Winner-2").toEntity(),
            sampleConfig(3L, "Dead-3").toEntity()
        )
        val autoRemoveQueryCalled = AtomicBoolean(false)
        val configDao = object : InMemoryProxyConfigDao(configs) {
            override suspend fun getStaleUnfavoritedForIds(testedIds: List<Long>, threshold: Int): List<ProxyConfigEntity> {
                autoRemoveQueryCalled.set(true)
                return super.getStaleUnfavoritedForIds(testedIds, threshold)
            }
        }
        val failingResultDao = object : InMemoryTestResultDao() {
            override suspend fun insert(result: TestResultEntity): Long {
                throw SQLiteException("Simulated SQLITE_FULL during result persistence")
            }
        }
        val logger = DiagnosticLogger(tempFolder.newFolder("diag_db_persist_fail"))
        val core = TrackingProxyCore()

        val engine = TestingEngine(
            configDao = configDao,
            testResultDao = failingResultDao,
            tombstoneDao = InMemoryTombstoneDao(),
            baselineChecker = alwaysPassingBaseline(),
            stage1FastFilter = Stage1FastFilter(alwaysPassStage1Prober()),
            stage2And3ProbeRunner = Stage2And3ProbeRunner(
                proxyCore = core,
                portAllocator = LocalPortAllocator(),
                transport = object : ProxiedHttpProbeTransport {
                    override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int) =
                        if (core.remarkForHandle(handle) == "Dead-3") {
                            HttpProbeAttemptResult.Failure(TestErrorReason.HTTP_PROBE_FAILED)
                        } else {
                            HttpProbeAttemptResult.Success(33)
                        }

                    override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                        SpeedProbeAttemptResult.Success(15.0)
                },
                diagnosticLogger = logger
            ),
            settingsProvider = { UserSettings(testConcurrency = 2, autoRemoveFailureThreshold = 1) },
            isLowRamProvider = { false },
            diagnosticLogger = logger
        )

        val emissions = engine.runTestsFlow().toList()
        assertFalse("Must never emit Completed on persistence error", emissions.any { it is TestProgress.Completed })
        val failed = emissions.last() as TestProgress.Failed
        assertTrue(failed.errorMessage.contains("SQLITE_FULL"))
        assertEquals(3, failed.partialOutcomes.size)
        assertFalse("autoRemoveStaleTestedConfigs must not execute after persistence failure", autoRemoveQueryCalled.get())
        assertTrue(logger.recentEvents.value.any { it.type == DiagnosticEventType.BATCH_TEST_FAILED })
        assertFalse(engine.isRunActive)
    }

    @Test
    fun `database exception during auto-remove emits TestProgress Failed and allows subsequent run to recover`() = runBlocking {
        val configs = listOf(sampleConfig(1L, "Node-1").toEntity())
        val throwOnAutoRemove = AtomicBoolean(true)
        val configDao = object : InMemoryProxyConfigDao(configs) {
            override suspend fun getStaleUnfavoritedForIds(testedIds: List<Long>, threshold: Int): List<ProxyConfigEntity> {
                if (throwOnAutoRemove.get()) {
                    throw SQLiteException("Simulated lock failure in autoRemove")
                }
                return super.getStaleUnfavoritedForIds(testedIds, threshold)
            }
        }
        val engine = TestingEngine(
            configDao = configDao,
            testResultDao = InMemoryTestResultDao(),
            tombstoneDao = InMemoryTombstoneDao(),
            baselineChecker = alwaysPassingBaseline(),
            stage1FastFilter = Stage1FastFilter(alwaysPassStage1Prober()),
            stage2And3ProbeRunner = Stage2And3ProbeRunner(
                proxyCore = TrackingProxyCore(),
                portAllocator = LocalPortAllocator(),
                transport = alwaysPassingTransport()
            ),
            settingsProvider = { UserSettings(testConcurrency = 1, speedTestTopN = 0) },
            isLowRamProvider = { false },
            diagnosticLogger = DiagnosticLogger(tempFolder.newFolder("diag_autoremove_fail"))
        )

        val firstRun = engine.runTestsFlow(TestRunOptions(runStage3SpeedTest = false)).toList()
        assertTrue(firstRun.last() is TestProgress.Failed)
        assertFalse(engine.isRunActive)

        throwOnAutoRemove.set(false)
        val recoverySummary = engine.runTestsOnce(TestRunOptions(runStage3SpeedTest = false))
        assertEquals(1, recoverySummary.stage2PassedCount)
    }

    @Test
    fun `ServersViewModel catches unexpected failure, sanitizes URI, emits TestRunFailed, preserves outcomes, and recovers`() = runBlocking {
        val cfg1 = sampleConfig(1L, "HealthyNode")
        val cfg2 = sampleConfig(2L, "CrashTrigger")
        val configDao = InMemoryProxyConfigDao(listOf(cfg1.toEntity(), cfg2.toEntity()))
        val shouldCrashInsert = AtomicBoolean(true)
        val resultDao = object : InMemoryTestResultDao() {
            override suspend fun insert(result: TestResultEntity): Long {
                if (shouldCrashInsert.get()) {
                    throw IllegalStateException("DB insert failed for vless://11111111-2222-3333-4444-555555555555@198.51.100.2:443")
                }
                return super.insert(result)
            }
        }
        val logger = DiagnosticLogger(tempFolder.newFolder("diag_vm_recover"))
        val viewModel = buildServersViewModel(
            configDao = configDao,
            resultDao = resultDao,
            logger = logger
        )

        val collectedStates = CopyOnWriteArrayList<TestProgress>()
        val events = CopyOnWriteArrayList<ServersUiEvent>()
        val uiCollector = launch { viewModel.uiState.collect { collectedStates.add(it.testProgress) } }
        val eventCollector = launch { viewModel.events.collect { events.add(it) } }

        try {
            // Wait for initial configs to flow through uiState
            awaitUntil { viewModel.uiState.value.allConfigs.size == 2 }

            viewModel.startTestAll()

            awaitUntil { viewModel.uiState.value.testProgress is TestProgress.Failed }
            val failedProgress = viewModel.uiState.value.testProgress as TestProgress.Failed
            assertFalse("Sensitive URI must be redacted from UI error", failedProgress.errorMessage.contains("vless://"))
            assertFalse("UUID must be redacted from UI error", failedProgress.errorMessage.contains("11111111-2222"))
            assertTrue("Pre-failure live outcomes must be preserved", viewModel.uiState.value.liveOutcomes.isNotEmpty())
            assertTrue("Event TestRunFailed must be emitted", events.any { it is ServersUiEvent.TestRunFailed })
            assertEquals(null, viewModel.uiState.value.testStartedAtMs)
            assertTrue(logger.recentEvents.value.any { it.type == DiagnosticEventType.BATCH_TEST_FAILED })

            // Screen remains usable: fix error and run again
            shouldCrashInsert.set(false)
            viewModel.startTestAll()
            awaitUntil { viewModel.uiState.value.testProgress is TestProgress.Completed }
            val completed = viewModel.uiState.value.testProgress as TestProgress.Completed
            assertEquals(2, completed.summary.stage2PassedCount)
        } finally {
            uiCollector.cancel()
            eventCollector.cancel()
        }
    }

    @Test
    fun `ServersViewModel rapid stop and restart isolates activeTestRunId so old cancelled run cannot overwrite new run`() = runBlocking {
        val cfg1 = sampleConfig(1L, "SlowNode-Run1")
        val configDao = InMemoryProxyConfigDao(listOf(cfg1.toEntity()))
        val resultDao = InMemoryTestResultDao()
        val firstRunEntered = CompletableDeferred<Unit>()
        val releaseFirstRun = CompletableDeferred<Unit>()
        val probeAttempt = AtomicInteger(0)

        val transport = object : ProxiedHttpProbeTransport {
            override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int): HttpProbeAttemptResult {
                val n = probeAttempt.incrementAndGet()
                return if (n == 1) {
                    firstRunEntered.complete(Unit)
                    try {
                        releaseFirstRun.await()
                        HttpProbeAttemptResult.Success(999)
                    } catch (e: CancellationException) {
                        throw e
                    }
                } else {
                    delay(15L)
                    HttpProbeAttemptResult.Success(42)
                }
            }

            override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                SpeedProbeAttemptResult.Success(50.0)
        }

        val viewModel = buildServersViewModel(
            configDao = configDao,
            resultDao = resultDao,
            transport = transport,
            logger = DiagnosticLogger(tempFolder.newFolder("diag_vm_race"))
        )

        val uiCollector = launch { viewModel.uiState.collect { } }
        try {
            awaitUntil { viewModel.uiState.value.allConfigs.size == 1 }

            // Launch Run 1 and wait until it is inside Stage 2
            viewModel.startTestAll()
            firstRunEntered.await()

            // Immediately restart (Run 2) while Run 1 is still active
            viewModel.startTestAll()
            releaseFirstRun.complete(Unit)

            awaitUntil { viewModel.uiState.value.testProgress is TestProgress.Completed }
            val completed = viewModel.uiState.value.testProgress as TestProgress.Completed
            assertEquals("Run 2 latency (42ms) must win, never stale Run 1 (999ms)", 42, completed.summary.bestLatencyMs)
            assertEquals(42, viewModel.uiState.value.liveOutcomes[1L]?.latencyMs)

            // Verify stopTests cancels cleanly and returns to Idle
            viewModel.stopTests()
            awaitUntil { viewModel.uiState.value.testProgress is TestProgress.Idle }
        } finally {
            uiCollector.cancel()
        }
    }

    @Test
    fun `cancelling batch test mid-flight propagates CancellationException, logs TEST_SESSION_CANCELLED, and skips auto-remove`() = runBlocking {
        val configs = (1L..6L).map { id -> sampleConfig(id, "CancelNode-$id", consecutiveFailures = 5).toEntity() }
        val autoRemoveQueryCalled = AtomicBoolean(false)
        val configDao = object : InMemoryProxyConfigDao(configs) {
            override suspend fun getStaleUnfavoritedForIds(testedIds: List<Long>, threshold: Int): List<ProxyConfigEntity> {
                autoRemoveQueryCalled.set(true)
                return emptyList()
            }
        }
        val core = TrackingProxyCore()
        val logger = DiagnosticLogger(tempFolder.newFolder("diag_cancel"))
        val inStage2 = CompletableDeferred<Unit>()

        val engine = TestingEngine(
            configDao = configDao,
            testResultDao = InMemoryTestResultDao(),
            tombstoneDao = InMemoryTombstoneDao(),
            baselineChecker = alwaysPassingBaseline(),
            stage1FastFilter = Stage1FastFilter(alwaysPassStage1Prober()),
            stage2And3ProbeRunner = Stage2And3ProbeRunner(
                proxyCore = core,
                portAllocator = LocalPortAllocator(),
                transport = object : ProxiedHttpProbeTransport {
                    override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int): HttpProbeAttemptResult {
                        inStage2.complete(Unit)
                        delay(10_000L)
                        return HttpProbeAttemptResult.Success(20)
                    }

                    override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                        SpeedProbeAttemptResult.Success(10.0)
                },
                diagnosticLogger = logger
            ),
            settingsProvider = { UserSettings(testConcurrency = 2, autoRemoveFailureThreshold = 1) },
            isLowRamProvider = { false },
            diagnosticLogger = logger
        )

        val emissions = CopyOnWriteArrayList<TestProgress>()
        val job = launch {
            engine.runTestsFlow().collect { emissions.add(it) }
        }
        inStage2.await()
        job.cancel(CancellationException("user cancelled"))
        job.join()

        assertFalse("Cancellation must NOT be emitted as TestProgress.Failed", emissions.any { it is TestProgress.Failed })
        assertFalse("Auto-remove must NOT run when cancelled", autoRemoveQueryCalled.get())
        assertEquals(core.startedHandles.size, core.stoppedHandles.size)
        assertTrue(core.activeHandleIds.isEmpty())
        assertFalse(engine.isRunActive)

        val types = logger.recentEvents.value.map { it.type }
        assertTrue(types.contains(DiagnosticEventType.TEST_SESSION_CANCELLED))
        assertTrue(types.contains(DiagnosticEventType.TEST_CLEANUP_COMPLETED))
        assertFalse(types.contains(DiagnosticEventType.BATCH_TEST_FAILED))
    }

    @Test
    fun `SingBoxProxyCore bounds probeLatencyBatch concurrency, stops handles idempotently, and preserves semaphore permits`() = runBlocking {
        val fakeRuntime = FakeLibboxRuntime(isAvailable = true, batchLatencyOverride = null)
        val portSeq = AtomicInteger(24_000)
        val core = SingBoxProxyCore(
            libboxRuntime = fakeRuntime,
            configBuilder = SingBoxConfigBuilder(),
            vpnBypassSocketFactory = DefaultVpnBypassSocketFactory(),
            setupOptionsProvider = { LibboxSetupOptions("/b", "/w", "/t") },
            maxConcurrentCoreInstances = 2,
            localPortAllocator = { portSeq.incrementAndGet() },
            localSocksProber = { handle, _, _ ->
                delay(10L)
                if (handle.socksPort % 2 == 0) 55 else null
            }
        )

        val configs = (1L..12L).map { id -> sampleConfig(id, "Batch-$id") }
        val results = core.probeLatencyBatch(configs, "https://www.gstatic.com/generate_204", 2_000).toList()
        assertEquals(12, results.size)
        assertEquals(12, fakeRuntime.startedServices.size)
        assertEquals(12, fakeRuntime.stoppedHandleIds.size)
        assertTrue("Peak active instances ${fakeRuntime.peakActiveCount.get()} exceeded 2", fakeRuntime.peakActiveCount.get() <= 2)

        // Verify double stopLocalProbe on an already-stopped handle does not over-release semaphore permits
        val h1 = core.startLocalProbe(configs[0], 25_001).getOrThrow()
        core.stopLocalProbe(h1)
        core.stopLocalProbe(h1) // no-op second stop

        val permit1 = core.startLocalProbe(configs[1], 25_002).getOrThrow()
        val permit2 = core.startLocalProbe(configs[2], 25_003).getOrThrow()
        val thirdBlocked = async {
            core.startLocalProbe(configs[3], 25_004)
        }
        val earlyResult = withTimeoutOrNull(80L) { thirdBlocked.await() }
        assertEquals("Semaphore must still cap concurrent instances at 2", null, earlyResult)

        core.stopLocalProbe(permit1)
        core.stopLocalProbe(permit2)
        val permit3 = thirdBlocked.await().getOrThrow()
        core.stopLocalProbe(permit3)
    }

    @Test
    fun `Stage2And3ProbeRunner propagates upload CancellationException, cleans up handles, and releases ports symmetrically`() = runBlocking {
        val core = TrackingProxyCore()
        val allocator = LocalPortAllocator()
        val logger = DiagnosticLogger(tempFolder.newFolder("diag_stage3_cancel"))
        val uploadStarted = CompletableDeferred<Unit>()

        val transport = object : ProxiedHttpProbeTransport {
            override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int) =
                HttpProbeAttemptResult.Success(30)

            override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                SpeedProbeAttemptResult.Success(40.0)

            override suspend fun uploadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, uploadBytes: Int): SpeedProbeAttemptResult {
                uploadStarted.complete(Unit)
                delay(10_000L)
                return SpeedProbeAttemptResult.Success(10.0)
            }
        }

        val runner = Stage2And3ProbeRunner(
            proxyCore = core,
            portAllocator = allocator,
            transport = transport,
            diagnosticLogger = logger
        )
        val cfg = sampleConfig(7L, "UploadCancelNode")

        val job = launch {
            runner.runStage3SpeedBundle(cfg, measureUpload = true)
        }
        uploadStarted.await()
        job.cancel(CancellationException("cancelled during upload"))
        job.join()

        assertEquals(1, core.startedHandles.size)
        assertEquals(1, core.stoppedHandles.size)
        assertTrue(core.activeHandleIds.isEmpty())
        val types = logger.recentEvents.value.map { it.type }
        assertTrue(types.contains(DiagnosticEventType.NATIVE_CLEANUP_STARTED))
        assertTrue(types.contains(DiagnosticEventType.NATIVE_CLEANUP_COMPLETED))

        // Verify port can be re-acquired and released cleanly
        val reacquired = allocator.acquire()
        assertTrue(reacquired > 0)
        allocator.release(reacquired)
    }

    @Test
    fun `embedded libbox aar contains all four Android ABIs and native libraries`() {
        val aarFile = java.io.File("libs/libbox.aar").takeIf { it.exists() }
            ?: java.io.File("app/libs/libbox.aar").takeIf { it.exists() }
            ?: error("libbox.aar not found")

        val expectedEntries = setOf(
            "jni/armeabi-v7a/libbox.so",
            "jni/arm64-v8a/libbox.so",
            "jni/x86/libbox.so",
            "jni/x86_64/libbox.so",
            "classes.jar"
        )
        val entries = java.util.zip.ZipFile(aarFile).use { zip ->
            zip.entries().asSequence().map { it.name }.toSet()
        }
        for (expected in expectedEntries) {
            assertTrue("AAR must bundle $expected", entries.contains(expected))
        }
    }

    @Test
    fun `sing-box 1_14_7 setup options disable oom killer and power report to prevent crash`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val setupOptions = com.example.core.proxy.RealLibboxRuntime(context).defaultSetupOptions()
        assertTrue("oomKillerDisabled must be true", setupOptions.oomKillerDisabled)
        assertFalse("oomKillerEnabled must be false", setupOptions.oomKillerEnabled)
        assertFalse("powerReportEnabled must be false", setupOptions.powerReportEnabled)
        assertTrue("fixAndroidStack must be true", setupOptions.fixAndroidStack)
    }

    @Test
    fun `probe cache file paths are unique and isolated across concurrent probe runs`() = runBlocking {
        val tempRoot = tempFolder.newFolder("libbox_probe_isolation")
        val fakeRuntime = FakeLibboxRuntime()
        val core = SingBoxProxyCore(
            libboxRuntime = fakeRuntime,
            configBuilder = SingBoxConfigBuilder(),
            vpnBypassSocketFactory = DefaultVpnBypassSocketFactory(),
            setupOptionsProvider = {
                LibboxSetupOptions(
                    basePath = tempRoot.absolutePath,
                    workingPath = tempRoot.absolutePath,
                    tempPath = tempRoot.absolutePath
                )
            },
            maxConcurrentCoreInstances = 3
        )

        val jobs = (1..12).map { idx ->
            async {
                val handle = core.startLocalProbe(sampleConfig(idx.toLong()), 20000 + idx).getOrThrow()
                delay(15L)
                core.stopLocalProbe(handle)
            }
        }
        jobs.forEach { it.await() }

        assertEquals(12, fakeRuntime.startedServices.size)
        assertEquals(12, fakeRuntime.stoppedHandleIds.size)
        assertTrue(fakeRuntime.peakActiveCount.get() <= 3)

        val cachePathRegex = Regex("\"path\"\\s*:\\s*\"([^\"]+probe_\\d+\\.db)\"")
        val extractedPaths = fakeRuntime.startedServices.mapNotNull { invocation ->
            assertTrue(invocation.configJson.contains("\"cache_file\""))
            assertTrue(invocation.configJson.contains("\"enabled\": false"))
            assertTrue(invocation.configJson.contains("\"store_fakeip\": false"))
            assertTrue(invocation.configJson.contains("\"store_rdrc\": false"))
            cachePathRegex.find(invocation.configJson)?.groupValues?.get(1)
        }
        assertEquals(12, extractedPaths.size)
        assertEquals(12, extractedPaths.distinct().size)
    }

    @Test
    fun `ServersViewModel stopTests followed immediately by startTestAll awaits cancellation and completes cleanly`() = runBlocking {
        val cfg1 = sampleConfig(1L, "Node-One")
        val cfg2 = sampleConfig(2L, "Node-Two")
        val configDao = InMemoryProxyConfigDao(listOf(cfg1.toEntity(), cfg2.toEntity()))
        val resultDao = InMemoryTestResultDao()
        val firstProbeEntered = CompletableDeferred<Unit>()
        val allowFirstProbeFinish = CompletableDeferred<Unit>()
        val probeCalls = java.util.concurrent.atomic.AtomicInteger(0)

        val transport = object : ProxiedHttpProbeTransport {
            override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int): HttpProbeAttemptResult {
                if (probeCalls.incrementAndGet() == 1) {
                    firstProbeEntered.complete(Unit)
                    allowFirstProbeFinish.await()
                }
                return HttpProbeAttemptResult.Success(25)
            }

            override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
                SpeedProbeAttemptResult.Success(18.0)
        }

        val viewModel = buildServersViewModel(
            configDao = configDao,
            resultDao = resultDao,
            transport = transport,
            logger = DiagnosticLogger(tempFolder.newFolder("diag_stop_restart"))
        )
        val collector = launch { viewModel.uiState.collect { } }
        try {
            awaitUntil { viewModel.uiState.value.allConfigs.size == 2 }
            viewModel.startTestAll()
            firstProbeEntered.await()

            viewModel.stopTests()
            viewModel.startTestAll()
            allowFirstProbeFinish.complete(Unit)

            awaitUntil { viewModel.uiState.value.testProgress is TestProgress.Completed }
            val completed = viewModel.uiState.value.testProgress as TestProgress.Completed
            assertEquals(2, completed.summary.stage2PassedCount)
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun `ServersViewModel startTestDelayOnly skips stage 3 while startSpeedTestBatch runs stage 3`() = runBlocking {
        val cfg = sampleConfig(11L, "SpeedCheckNode")
        val configDao = InMemoryProxyConfigDao(listOf(cfg.toEntity()))
        val resultDao = InMemoryTestResultDao()
        val speedCalls = java.util.concurrent.atomic.AtomicInteger(0)

        val transport = object : ProxiedHttpProbeTransport {
            override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int) =
                HttpProbeAttemptResult.Success(32)

            override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long): SpeedProbeAttemptResult {
                speedCalls.incrementAndGet()
                return SpeedProbeAttemptResult.Success(42.5)
            }

            override suspend fun uploadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, uploadBytes: Int): SpeedProbeAttemptResult {
                speedCalls.incrementAndGet()
                return SpeedProbeAttemptResult.Success(14.2)
            }
        }

        val viewModel = buildServersViewModel(
            configDao = configDao,
            resultDao = resultDao,
            transport = transport,
            logger = DiagnosticLogger(tempFolder.newFolder("diag_delay_vs_speed"))
        )
        val collector = launch { viewModel.uiState.collect { } }
        try {
            awaitUntil { viewModel.uiState.value.allConfigs.size == 1 }

            viewModel.setRunStage3SpeedTest(true)
            viewModel.startTestDelayOnly()
            awaitUntil { viewModel.uiState.value.testProgress is TestProgress.Completed }
            assertEquals(0, speedCalls.get())

            viewModel.setRunStage3SpeedTest(false)
            viewModel.startSpeedTestBatch()
            awaitUntil {
                val p = viewModel.uiState.value.testProgress
                p is TestProgress.Completed && speedCalls.get() > 0
            }
            assertTrue("Expected speed test calls when running startSpeedTestBatch()", speedCalls.get() >= 1)
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun `ServersViewModel bestCandidate selects highest eligible compatible server and ignores disabled or incompatible configs`() = runBlocking {
        val disabledBest = sampleConfig(1L, "DisabledBest").copy(
            isEnabled = false,
            verificationStatus = VerificationStatus.FULLY_TESTED,
            healthScore = 99,
            lastLatencyMs = 10
        )
        val incompatibleBest = sampleConfig(2L, "IncompatibleWireGuard").copy(
            protocol = ProxyProtocol.HYSTERIA2,
            rawUri = "hysteria2://",
            verificationStatus = VerificationStatus.FULLY_TESTED,
            healthScore = 98,
            lastLatencyMs = 12
        ).let { base ->
            // Force an empty server host so SingBoxConfigBuilder rejects engine compatibility cleanly
            base.copy(server = "", verificationStatus = VerificationStatus.FULLY_TESTED, healthScore = 98)
        }
        val validBest = sampleConfig(3L, "EligibleWinner").copy(
            isEnabled = true,
            verificationStatus = VerificationStatus.FULLY_TESTED,
            healthScore = 88,
            lastLatencyMs = 35
        )
        val configDao = InMemoryProxyConfigDao(
            listOf(disabledBest.toEntity(), incompatibleBest.toEntity(), validBest.toEntity())
        )
        val viewModel = buildServersViewModel(
            configDao = configDao,
            resultDao = InMemoryTestResultDao(),
            logger = DiagnosticLogger(tempFolder.newFolder("diag_best_candidate"))
        )
        val collector = launch { viewModel.uiState.collect { } }
        try {
            awaitUntil { viewModel.uiState.value.allConfigs.size == 3 }
            assertEquals(validBest.id, viewModel.uiState.value.bestCandidate?.id)
        } finally {
            collector.cancel()
        }
    }

    // --- Helpers ---

    private suspend fun buildServersViewModel(
        configDao: InMemoryProxyConfigDao,
        resultDao: InMemoryTestResultDao,
        transport: ProxiedHttpProbeTransport = alwaysPassingTransport(),
        logger: DiagnosticLogger
    ): ServersViewModel {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val dataStore = PreferenceDataStoreFactory.create(
            produceFile = { tempFolder.newFile("vm_prefs_${System.nanoTime()}.preferences_pb") }
        )
        val prefs = UserPreferencesRepository(dataStore, 4)
        val sourceDao = object : FakeConfigSourceDaoBase() {
            override fun observeAllSources(): Flow<List<ConfigSourceEntity>> = flowOf(emptyList())
        }
        val tombstoneDao = InMemoryTombstoneDao()
        val proxyRepo = ProxyRepository(configDao, sourceDao, resultDao, tombstoneDao)
        val sourceRepo = SourceRepository(sourceDao, prefs)
        val tgDao = object : TelegramProxyDao {
            override fun observeAll(): Flow<List<TelegramProxyEntity>> = flowOf(emptyList())
            override suspend fun getById(id: Long): TelegramProxyEntity? = null
            override suspend fun insertIgnore(items: List<TelegramProxyEntity>): List<Long> = emptyList()
            override suspend fun updateCheckResult(id: Long, checkedAtMs: Long, latencyMs: Int?, reachable: Boolean) {}
            override suspend fun deleteById(id: Long) {}
            override suspend fun deleteAll(): Int = 0
        }
        val tgRepo = TelegramProxyRepository(tgDao, DefaultVpnBypassSocketFactory())
        val emptyFetcher = object : HttpFetcher {
            override suspend fun fetchText(url: String, headers: Map<String, String>, maxBytes: Long) =
                HttpFetchResult.Failure(CollectionError.EmptyPayload)
        }
        val orchestrator = CollectionOrchestrator(
            sourceRepository = sourceRepo,
            proxyRepository = proxyRepo,
            telegramCollector = TelegramChannelCollector(emptyFetcher) { "" },
            subscriptionCollector = SubscriptionCollector(emptyFetcher),
            ipCountryResolver = NoOpIpCountryResolver
        )
        val manualImport = ManualImportHandler(
            fileUriReader = object : FileUriReader {
                override suspend fun readText(uriString: String, maxBytes: Long): Result<String> = Result.success("")
            },
            proxyRepository = proxyRepo,
            ipCountryResolver = NoOpIpCountryResolver
        )
        val core = TrackingProxyCore()
        val engine = TestingEngine(
            configDao = configDao,
            testResultDao = resultDao,
            tombstoneDao = tombstoneDao,
            baselineChecker = alwaysPassingBaseline(),
            stage1FastFilter = Stage1FastFilter(alwaysPassStage1Prober()),
            stage2And3ProbeRunner = Stage2And3ProbeRunner(
                proxyCore = core,
                portAllocator = LocalPortAllocator(),
                transport = transport,
                diagnosticLogger = logger
            ),
            settingsProvider = { prefs.getCurrentSettings() },
            isLowRamProvider = { false },
            diagnosticLogger = logger
        )
        val vpnManager = VpnConnectionManager(
            proxyCore = core,
            configDao = configDao,
            serviceController = object : VpnServiceController {
                override fun isVpnPermissionGranted() = true
                override fun preparePermissionIntent(): Intent? = null
                override fun startConnectService(configId: Long, isSwitch: Boolean, sessionToken: Long) {}
                override fun stopService(keepKillSwitchTun: Boolean, sessionToken: Long) {}
            },
            settingsProvider = { prefs.getCurrentSettings() },
            persistActiveSession = { id, running -> prefs.setActiveVpnSession(id, running) }
        )

        return ServersViewModel(
            appContext = appContext,
            proxyRepository = proxyRepo,
            sourceRepository = sourceRepo,
            telegramProxyRepository = tgRepo,
            collectionOrchestrator = orchestrator,
            manualImportHandler = manualImport,
            testingEngine = engine,
            ipCountryResolver = NoOpIpCountryResolver,
            vpnConnectionManager = vpnManager,
            userPreferencesRepository = prefs,
            diagnosticLogger = logger
        )
    }

    private suspend fun awaitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            if (System.currentTimeMillis() > deadline) {
                throw AssertionError("Timed out after ${timeoutMs}ms waiting for condition")
            }
            delay(15L)
        }
    }

    private fun alwaysPassingBaseline() = object : BaselineChecker {
        override suspend fun check(requireCore: Boolean) = BaselineStatus(networkPassed = true, coreAvailable = true)
    }

    private fun alwaysPassStage1Prober() = object : Stage1NetworkProber {
        override suspend fun resolveDns(host: String, timeoutMs: Int) =
            listOf(InetAddress.getByAddress(host, byteArrayOf(127, 0, 0, 1)))

        override suspend fun connectTcpAndOptionalTls(
            addresses: List<InetAddress>,
            port: Int,
            timeoutMs: Int,
            performTlsHandshake: Boolean,
            sniHost: String?,
            allowInsecure: Boolean
        ) = Stage1ProbeOutcome(passed = true, latencyMs = 15)
    }

    private fun alwaysPassingTransport() = object : ProxiedHttpProbeTransport {
        override suspend fun probeGenerate204(handle: LocalProxyHandle, url: String, timeoutMs: Int) =
            HttpProbeAttemptResult.Success(45)

        override suspend fun downloadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, maxBytes: Long) =
            SpeedProbeAttemptResult.Success(25.0)

        override suspend fun uploadSpeedTest(handle: LocalProxyHandle, url: String, timeoutMs: Int, uploadBytes: Int) =
            SpeedProbeAttemptResult.Success(10.0)
    }

    private fun sampleConfig(
        id: Long,
        remark: String = "Node-$id",
        consecutiveFailures: Int = 0
    ) = ProxyConfig(
        id = id,
        normalizedHash = "hash_$id",
        protocol = ProxyProtocol.VLESS,
        server = "node$id.example.com",
        port = 443,
        credential = "11111111-1111-1111-1111-11111111111$id",
        transport = TransportType.TCP,
        security = SecurityType.TLS,
        remark = remark,
        rawUri = "vless://11111111-1111-1111-1111-11111111111$id@node$id.example.com:443#$remark",
        consecutiveFailures = consecutiveFailures,
        isEnabled = true
    )

    private class TrackingProxyCore : ProxyCore {
        override val coreName: String = "TrackingProxyCore"
        private val seq = AtomicInteger(0)
        val startedHandles = Collections.synchronizedList(mutableListOf<LocalProxyHandle>())
        val stoppedHandles = Collections.synchronizedList(mutableListOf<LocalProxyHandle>())
        val activeHandleIds = Collections.synchronizedSet(mutableSetOf<String>())
        private val handleRemarks = Collections.synchronizedMap(mutableMapOf<String, String>())

        fun remarkForHandle(handle: LocalProxyHandle): String = handleRemarks[handle.instanceId] ?: "unknown"
        override fun isCoreBinaryAvailable(): Boolean = true

        override suspend fun startLocalProbe(config: ProxyConfig, socksPort: Int): Result<LocalProxyHandle> {
            val handle = LocalProxyHandle("trk-${seq.incrementAndGet()}", "127.0.0.1", socksPort)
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

        override suspend fun stopVpn() {}
        override fun observeTrafficStats(): Flow<CoreTrafficStats> = emptyFlow()
    }

    private open class InMemoryProxyConfigDao(initial: List<ProxyConfigEntity>) : ProxyConfigDao {
        private val items = Collections.synchronizedList(initial.toMutableList())
        private val flow = MutableStateFlow(items.toList())
        private fun emit() { flow.value = synchronized(items) { items.toList() } }

        override fun observeAllConfigs(): Flow<List<ProxyConfigEntity>> = flow
        override fun observeFavorites(): Flow<List<ProxyConfigEntity>> = emptyFlow()
        override fun observeById(id: Long): Flow<ProxyConfigEntity?> = emptyFlow()
        override suspend fun getById(id: Long): ProxyConfigEntity? =
            synchronized(items) { items.firstOrNull { it.id == id } }

        override suspend fun getEnabledOrderedByBest(): List<ProxyConfigEntity> =
            synchronized(items) { items.filter { it.isEnabled } }

        override suspend fun getByIds(ids: List<Long>): List<ProxyConfigEntity> =
            synchronized(items) { items.filter { it.id in ids } }

        override suspend fun getAllNormalizedHashes(): List<String> =
            synchronized(items) { items.map { it.normalizedHash } }

        override suspend fun getUntestedEnabled(): List<ProxyConfigEntity> =
            synchronized(items) { items.filter { it.isEnabled && it.lastTestedAtMs == null } }

        override suspend fun insertIgnore(configs: List<ProxyConfigEntity>): List<Long> = emptyList()
        override suspend fun insertIgnoreSingle(config: ProxyConfigEntity): Long = -1L
        override suspend fun update(config: ProxyConfigEntity) {}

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
            emit()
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
                        packetLossPercent = packetLossPercent ?: cur.packetLossPercent,
                        verificationStatus = verificationStatus,
                        consecutiveFailures = consecutiveFailures,
                        lastCountedFailureAtMs = lastCountedFailureAtMs,
                        healthScore = healthScore
                    )
                }
            }
            emit()
        }

        override suspend fun updateHostCountry(id: Long, hostCountryCode: String?, hostCountryFlag: String?) {}
        override suspend fun updateRemark(id: Long, newRemark: String) {}
        override suspend fun setFavorite(id: Long, favorite: Boolean) {}
        override suspend fun setEnabled(id: Long, enabled: Boolean) {}
        override suspend fun deleteByIds(ids: List<Long>) {
            synchronized(items) { items.removeAll { it.id in ids } }
            emit()
        }

        override suspend fun getStaleUnfavoritedForIds(testedIds: List<Long>, threshold: Int): List<ProxyConfigEntity> =
            synchronized(items) {
                items.filter { it.id in testedIds && it.consecutiveFailures >= threshold && !it.isFavorite }
            }

        override suspend fun deleteStaleUnfavorited(threshold: Int): Int = 0
    }

    private open class InMemoryTestResultDao : TestResultDao {
        private var nextId = 1L
        private val results = Collections.synchronizedList(mutableListOf<TestResultEntity>())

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
        override suspend fun deleteAll(): Int = 0
        override suspend fun trimHistoryForConfig(configId: Long, keepCount: Int) {}
    }
}
