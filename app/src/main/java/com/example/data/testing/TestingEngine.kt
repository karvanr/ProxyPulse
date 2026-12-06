package com.example.data.testing

import android.content.Context
import androidx.room.withTransaction
import com.example.core.proxy.ProxyCoreErrorKind
import com.example.core.proxy.SingBoxConfigBuilder
import com.example.data.local.ProxyPulseDatabase
import com.example.data.local.dao.ConfigSourceDao
import com.example.data.local.dao.ProxyConfigDao
import com.example.data.local.dao.RemovedConfigTombstoneDao
import com.example.data.local.dao.TestResultDao
import com.example.data.local.entity.RemovedConfigTombstoneEntity
import com.example.data.local.mapper.toDomain
import com.example.data.local.mapper.toEntity
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.preferences.UserSettings
import com.example.diagnostics.DiagnosticEventType
import com.example.diagnostics.DiagnosticLogger
import com.example.diagnostics.DiagnosticSanitizer
import com.example.domain.model.ProxyConfig
import com.example.domain.model.TestOutcomeStatus
import com.example.domain.model.TestResult
import com.example.domain.model.TestStage
import com.example.domain.model.VerificationStatus
import com.example.domain.testing.ConcurrencyPolicy
import com.example.domain.testing.ConfigTestOutcome
import com.example.domain.testing.HealthScoreCalculator
import com.example.domain.testing.TestErrorReason
import com.example.domain.testing.TestProgress
import com.example.domain.testing.TestRunAbortReason
import com.example.domain.testing.TestRunOptions
import com.example.domain.testing.TestRunSummary
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Collections
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Multi-stage, single-flight, cancellable proxy testing engine emitting buffered live [TestProgress] updates:
 * 1. Pre-run baseline check (`generate_204` or validated non-VPN network + core availability).
 * 2. Stage 1 fast pre-filter via bounded worker pool (no unbounded coroutine fan-out).
 * 3. Stage 2 real probe via isolated `ProxyCore.startLocalProbe` loopback SOCKS5 (HTTP 204 only).
 * 4. Post-run baseline re-check + outage guard (>= 20 tested & < 5% passed) before counting ANY failure.
 * 5. Transactional persistence of Stage 2/3 outcomes and cooldown-bounded failures.
 * 6. Stage 3 optional speed test for top N Stage 2 winners (skipped on metered networks when configured).
 * 7. Scoped auto-removal inside transaction ONLY for configs tested in this run after successful persistence.
 */
@Singleton
class TestingEngine(
    private val configDao: ProxyConfigDao,
    private val testResultDao: TestResultDao,
    private val tombstoneDao: RemovedConfigTombstoneDao,
    private val baselineChecker: BaselineChecker,
    private val stage1FastFilter: Stage1FastFilter,
    private val stage2And3ProbeRunner: Stage2And3ProbeRunner,
    private val settingsProvider: suspend () -> UserSettings,
    private val isLowRamProvider: () -> Boolean,
    private val networkMeteredChecker: NetworkMeteredChecker = NetworkMeteredChecker { false },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val sourceDao: ConfigSourceDao? = null,
    private val diagnosticLogger: DiagnosticLogger? = null,
    private val transactionRunner: suspend (suspend () -> Unit) -> Unit = { block -> block() }
) {

    private val runMutex = Mutex()
    private val runSequence = AtomicLong(0L)
    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    @Inject
    constructor(
        @ApplicationContext context: Context,
        database: ProxyPulseDatabase,
        configDao: ProxyConfigDao,
        testResultDao: TestResultDao,
        tombstoneDao: RemovedConfigTombstoneDao,
        baselineChecker: BaselineChecker,
        stage1FastFilter: Stage1FastFilter,
        stage2And3ProbeRunner: Stage2And3ProbeRunner,
        userPreferencesRepository: UserPreferencesRepository,
        networkMeteredChecker: NetworkMeteredChecker,
        sourceDao: ConfigSourceDao?,
        diagnosticLogger: DiagnosticLogger
    ) : this(
        configDao = configDao,
        testResultDao = testResultDao,
        tombstoneDao = tombstoneDao,
        baselineChecker = baselineChecker,
        stage1FastFilter = stage1FastFilter,
        stage2And3ProbeRunner = stage2And3ProbeRunner,
        settingsProvider = { userPreferencesRepository.getCurrentSettings() },
        isLowRamProvider = { ConcurrencyPolicy.isLowRamDevice(context) },
        networkMeteredChecker = networkMeteredChecker,
        sourceDao = sourceDao,
        diagnosticLogger = diagnosticLogger,
        transactionRunner = { block -> database.withTransaction { block() } }
    )

    val isRunActive: Boolean get() = runMutex.isLocked

    fun pause() {
        _isPaused.value = true
    }

    fun resume() {
        _isPaused.value = false
    }

    private suspend fun awaitIfPaused() {
        if (_isPaused.value) {
            _isPaused.first { !it }
        }
    }

    suspend fun runTestsOnce(options: TestRunOptions = TestRunOptions()): TestRunSummary {
        var lastSummary: TestRunSummary? = null
        var failureMessage: String? = null
        runTestsFlow(options).collect { progress ->
            when (progress) {
                is TestProgress.Aborted -> lastSummary = progress.summary
                is TestProgress.Completed -> lastSummary = progress.summary
                is TestProgress.Failed -> failureMessage = progress.errorMessage
                TestProgress.CheckingBaseline, TestProgress.Idle, is TestProgress.Running -> Unit
            }
        }
        failureMessage?.let { msg ->
            throw IllegalStateException("TestingEngine run failed: $msg")
        }
        return lastSummary ?: TestRunSummary(
            abortedReason = TestRunAbortReason.NO_CONFIGS_TO_TEST,
            baselineNetworkPassed = false,
            coreAvailable = false,
            totalCandidates = 0
        )
    }

    fun runTestsFlow(options: TestRunOptions = TestRunOptions()): Flow<TestProgress> = channelFlow {
        runMutex.withLock {
            val startedMs = clockMs()
            val runId = "run-${runSequence.incrementAndGet()}-$startedMs"
            val terminalEmitted = AtomicBoolean(false)
            val emittedOutcomes = Collections.synchronizedList(ArrayList<ConfigTestOutcome>())
            var completedNormally = false

            _isPaused.value = false
            try {
                send(TestProgress.CheckingBaseline)

                val baseline = baselineChecker.check(requireCore = true)
                if (!baseline.networkPassed) {
                    val summary = TestRunSummary(
                        abortedReason = TestRunAbortReason.NO_NETWORK,
                        baselineNetworkPassed = false,
                        coreAvailable = baseline.coreAvailable,
                        totalCandidates = 0,
                        durationMs = (clockMs() - startedMs).coerceAtLeast(0L)
                    )
                    diagnosticLogger?.logEvent(
                        type = DiagnosticEventType.FINAL_SUMMARY_CREATED,
                        sessionId = runId,
                        detail = "aborted=NO_NETWORK"
                    )
                    if (terminalEmitted.compareAndSet(false, true)) {
                        send(TestProgress.Aborted(TestRunAbortReason.NO_NETWORK, summary))
                    }
                    completedNormally = true
                    return@withLock
                }

                if (!baseline.coreAvailable) {
                    val summary = TestRunSummary(
                        abortedReason = TestRunAbortReason.CORE_UNAVAILABLE,
                        baselineNetworkPassed = true,
                        coreAvailable = false,
                        totalCandidates = 0,
                        durationMs = (clockMs() - startedMs).coerceAtLeast(0L)
                    )
                    diagnosticLogger?.logEvent(
                        type = DiagnosticEventType.FINAL_SUMMARY_CREATED,
                        sessionId = runId,
                        detail = "aborted=CORE_UNAVAILABLE"
                    )
                    if (terminalEmitted.compareAndSet(false, true)) {
                        send(TestProgress.Aborted(TestRunAbortReason.CORE_UNAVAILABLE, summary))
                    }
                    completedNormally = true
                    return@withLock
                }

                val candidates = loadCandidates(options)
                if (candidates.isEmpty()) {
                    val summary = TestRunSummary(
                        abortedReason = TestRunAbortReason.NO_CONFIGS_TO_TEST,
                        baselineNetworkPassed = true,
                        coreAvailable = true,
                        totalCandidates = 0,
                        durationMs = (clockMs() - startedMs).coerceAtLeast(0L)
                    )
                    diagnosticLogger?.logEvent(
                        type = DiagnosticEventType.FINAL_SUMMARY_CREATED,
                        sessionId = runId,
                        detail = "aborted=NO_CONFIGS_TO_TEST"
                    )
                    if (terminalEmitted.compareAndSet(false, true)) {
                        send(TestProgress.Aborted(TestRunAbortReason.NO_CONFIGS_TO_TEST, summary))
                    }
                    completedNormally = true
                    return@withLock
                }

                val settings = settingsProvider()
                val effectiveConcurrency = ConcurrencyPolicy.resolveEffectiveConcurrency(
                    userConfigured = options.concurrencyOverride ?: settings.testConcurrency,
                    isLowRam = isLowRamProvider()
                )
                diagnosticLogger?.setEffectiveConcurrency(effectiveConcurrency)
                diagnosticLogger?.logEvent(
                    type = DiagnosticEventType.BATCH_TEST_STARTED,
                    sessionId = runId,
                    detail = "candidates=${candidates.size},conc=$effectiveConcurrency,stage3=${options.runStage3SpeedTest}"
                )

                val testedIdsSet = Collections.synchronizedSet(LinkedHashSet<Long>(candidates.size))
                val pendingSuccesses = Collections.synchronizedList(ArrayList<PendingStage2Success>(candidates.size))
                val pendingFailures = Collections.synchronizedList(ArrayList<PendingFailure>(candidates.size))

                // --- STAGE 1: Fast Filter (bounded worker pool) ---
                val stage1PassedConfigs = Collections.synchronizedList(ArrayList<ProxyConfig>(candidates.size))
                val stage1Completed = AtomicInteger(0)
                val stage1PassedCount = AtomicInteger(0)
                val stage1FailedCount = AtomicInteger(0)

                runBoundedWorkers(
                    items = candidates,
                    workerCount = effectiveConcurrency
                ) { config ->
                    awaitIfPaused()
                    currentCoroutineContext().ensureActive()
                    if (isBudgetExceeded(startedMs, options.maxDurationMs)) {
                        return@runBoundedWorkers
                    }
                    testedIdsSet.add(config.id)
                    val outcome = try {
                        stage1FastFilter.test(config, options.stage1TimeoutMs)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        Stage1ProbeOutcome(passed = false, errorReason = TestErrorReason.TCP_REFUSED)
                    }
                    val done = stage1Completed.incrementAndGet()
                    val now = clockMs()

                    if (outcome.passed) {
                        stage1PassedCount.incrementAndGet()
                        stage1PassedConfigs.add(config)
                        val itemOutcome = ConfigTestOutcome(
                            configId = config.id,
                            configRemark = config.remark,
                            stage = TestStage.STAGE1_TCP_TLS,
                            status = TestOutcomeStatus.SUCCESS,
                            latencyMs = outcome.latencyMs,
                            verificationStatus = VerificationStatus.REACHABLE,
                            healthScore = config.healthScore,
                            baselinePassed = true,
                            testedAtMs = now
                        )
                        trySend(
                            TestProgress.Running(
                                stage = TestStage.STAGE1_TCP_TLS,
                                completedInStage = done,
                                totalInStage = candidates.size,
                                passedCount = stage1PassedCount.get(),
                                failedCount = stage1FailedCount.get(),
                                currentRemark = config.remark,
                                latestOutcome = itemOutcome,
                                isPaused = _isPaused.value
                            )
                        )
                    } else {
                        stage1FailedCount.incrementAndGet()
                        val pending = PendingFailure(
                            config = config,
                            stage = TestStage.STAGE1_TCP_TLS,
                            status = TestOutcomeStatus.CONFIG_DEAD,
                            errorReason = outcome.errorReason,
                            countsTowardThreshold = true,
                            testedAtMs = now
                        )
                        pendingFailures.add(pending)
                        val preview = pending.toOutcome()
                        recordBoundedOutcome(emittedOutcomes, preview)
                        trySend(
                            TestProgress.Running(
                                stage = TestStage.STAGE1_TCP_TLS,
                                completedInStage = done,
                                totalInStage = candidates.size,
                                passedCount = stage1PassedCount.get(),
                                failedCount = stage1FailedCount.get(),
                                currentRemark = config.remark,
                                latestOutcome = preview,
                                isPaused = _isPaused.value
                            )
                        )
                    }
                }

                diagnosticLogger?.logEvent(
                    type = DiagnosticEventType.STAGE_1_COMPLETED,
                    sessionId = runId,
                    stage = TestStage.STAGE1_TCP_TLS.name,
                    detail = "tested=${testedIdsSet.size},passed=${stage1PassedCount.get()},failed=${stage1FailedCount.get()}"
                )

                // --- STAGE 2: Real Local Core Probe (bounded worker pool) ---
                val stage2List = stage1PassedConfigs.toList()
                val stage2Winners = Collections.synchronizedList(ArrayList<Pair<ProxyConfig, Int>>(stage2List.size))
                val stage2Completed = AtomicInteger(0)
                val stage2PassedCount = AtomicInteger(0)
                val stage2FailedCount = AtomicInteger(0)

                if (stage2List.isNotEmpty() && !isBudgetExceeded(startedMs, options.maxDurationMs)) {
                    runBoundedWorkers(
                        items = stage2List,
                        workerCount = effectiveConcurrency
                    ) { config ->
                        awaitIfPaused()
                        currentCoroutineContext().ensureActive()
                        if (isBudgetExceeded(startedMs, options.maxDurationMs)) {
                            return@runBoundedWorkers
                        }
                        val stage2Result = try {
                            stage2And3ProbeRunner.runStage2(config, options.stage2TimeoutMs)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            Stage2And3ProbeRunner.Stage2Outcome(
                                passed = false,
                                errorReason = TestErrorReason.CORE_START_FAILED,
                                coreErrorKind = ProxyCoreErrorKind.CORE_RUNTIME
                            )
                        }
                        val done = stage2Completed.incrementAndGet()
                        val now = clockMs()

                        val preview = if (stage2Result.passed) {
                            stage2PassedCount.incrementAndGet()
                            val latency = stage2Result.latencyMs ?: 1
                            val successRecord = PendingStage2Success(
                                config = config,
                                latencyMs = latency,
                                testedAtMs = now
                            )
                            pendingSuccesses.add(successRecord)
                            stage2Winners.add(config.copy(lastLatencyMs = latency) to latency)
                            ConfigTestOutcome(
                                configId = config.id,
                                configRemark = config.remark,
                                stage = TestStage.STAGE2_REAL_HTTP,
                                status = TestOutcomeStatus.SUCCESS,
                                latencyMs = latency,
                                verificationStatus = VerificationStatus.PROTOCOL_VALID,
                                healthScore = config.healthScore,
                                baselinePassed = true,
                                testedAtMs = now
                            )
                        } else {
                            stage2FailedCount.incrementAndGet()
                            val isInfraCoreError = stage2Result.coreErrorKind != null &&
                                stage2Result.coreErrorKind != ProxyCoreErrorKind.CONFIG_INVALID
                            val status = if (isInfraCoreError) {
                                TestOutcomeStatus.CORE_UNAVAILABLE
                            } else {
                                TestOutcomeStatus.CONFIG_DEAD
                            }
                            val pending = PendingFailure(
                                config = config,
                                stage = TestStage.STAGE2_REAL_HTTP,
                                status = status,
                                errorReason = stage2Result.errorReason,
                                countsTowardThreshold = !isInfraCoreError,
                                testedAtMs = now
                            )
                            pendingFailures.add(pending)
                            pending.toOutcome()
                        }

                        recordBoundedOutcome(emittedOutcomes, preview)
                        trySend(
                            TestProgress.Running(
                                stage = TestStage.STAGE2_REAL_HTTP,
                                completedInStage = done,
                                totalInStage = stage2List.size,
                                passedCount = stage2PassedCount.get(),
                                failedCount = stage2FailedCount.get(),
                                currentRemark = config.remark,
                                latestOutcome = preview,
                                isPaused = _isPaused.value
                            )
                        )
                    }
                }

                diagnosticLogger?.logEvent(
                    type = DiagnosticEventType.STAGE_2_COMPLETED,
                    sessionId = runId,
                    stage = TestStage.STAGE2_REAL_HTTP.name,
                    detail = "attempted=${stage2List.size},passed=${stage2PassedCount.get()},failed=${stage2FailedCount.get()}"
                )

                currentCoroutineContext().ensureActive()

                // --- Post-Run Baseline Re-Check & Outage Guard ---
                val postBaseline = baselineChecker.check(requireCore = false)
                if (!postBaseline.networkPassed) {
                    diagnosticLogger?.logEvent(
                        type = DiagnosticEventType.RESULT_PERSISTENCE_STARTED,
                        sessionId = runId,
                        detail = "mode=NO_NETWORK_PASSES_ONLY,successes=${pendingSuccesses.size}"
                    )
                    var persistedPasses: List<Pair<ProxyConfig, Int>> = emptyList()
                    transactionRunner {
                        persistedPasses = persistStage2Successes(pendingSuccesses)
                    }
                    diagnosticLogger?.logEvent(
                        type = DiagnosticEventType.TEST_RESULTS_PERSISTED,
                        sessionId = runId,
                        detail = "persistedPasses=${persistedPasses.size}"
                    )
                    val bestWinner = persistedPasses.maxWithOrNull(
                        compareBy<Pair<ProxyConfig, Int>> { it.first.healthScore }.thenByDescending { -it.second }
                    )
                    val summary = TestRunSummary(
                        abortedReason = TestRunAbortReason.NO_NETWORK,
                        baselineNetworkPassed = false,
                        coreAvailable = baseline.coreAvailable,
                        totalCandidates = testedIdsSet.size,
                        stage1PassedCount = stage2List.size,
                        stage2PassedCount = persistedPasses.size,
                        failedCount = 0,
                        autoRemovedCount = 0,
                        bestConfigId = bestWinner?.first?.id,
                        bestConfigRemark = bestWinner?.first?.remark,
                        bestLatencyMs = bestWinner?.second,
                        durationMs = (clockMs() - startedMs).coerceAtLeast(0L),
                        outcomes = emptyList()
                    )
                    diagnosticLogger?.logEvent(
                        type = DiagnosticEventType.FINAL_SUMMARY_CREATED,
                        sessionId = runId,
                        detail = "aborted=NO_NETWORK,passes=${persistedPasses.size}"
                    )
                    if (terminalEmitted.compareAndSet(false, true)) {
                        send(TestProgress.Aborted(TestRunAbortReason.NO_NETWORK, summary))
                    }
                    diagnosticLogger?.logEvent(
                        type = DiagnosticEventType.BATCH_TEST_COMPLETED,
                        sessionId = runId,
                        detail = "status=aborted_no_network",
                        flushImmediately = true
                    )
                    completedNormally = true
                    return@withLock
                }

                val totalAttempted = testedIdsSet.size
                val outageGuardTriggered = totalAttempted >= OUTAGE_GUARD_MIN_TESTED &&
                    (stage2Winners.size.toDouble() / totalAttempted.toDouble()) < OUTAGE_GUARD_PASS_RATIO

                if (outageGuardTriggered) {
                    diagnosticLogger?.logEvent(
                        type = DiagnosticEventType.RESULT_PERSISTENCE_STARTED,
                        sessionId = runId,
                        detail = "mode=OUTAGE_GUARD_PASSES_ONLY,successes=${pendingSuccesses.size}"
                    )
                    var persistedPasses: List<Pair<ProxyConfig, Int>> = emptyList()
                    transactionRunner {
                        persistedPasses = persistStage2Successes(pendingSuccesses)
                    }
                    diagnosticLogger?.logEvent(
                        type = DiagnosticEventType.TEST_RESULTS_PERSISTED,
                        sessionId = runId,
                        detail = "persistedPasses=${persistedPasses.size}"
                    )
                    val bestWinner = persistedPasses.maxWithOrNull(
                        compareBy<Pair<ProxyConfig, Int>> { it.first.healthScore }.thenByDescending { -it.second }
                    )
                    val summary = TestRunSummary(
                        abortedReason = TestRunAbortReason.OUTAGE_GUARD,
                        baselineNetworkPassed = true,
                        coreAvailable = true,
                        totalCandidates = totalAttempted,
                        stage1PassedCount = stage2List.size,
                        stage2PassedCount = persistedPasses.size,
                        failedCount = 0,
                        autoRemovedCount = 0,
                        outageGuardTriggered = true,
                        bestConfigId = bestWinner?.first?.id,
                        bestConfigRemark = bestWinner?.first?.remark,
                        bestLatencyMs = bestWinner?.second,
                        durationMs = (clockMs() - startedMs).coerceAtLeast(0L),
                        outcomes = persistedPasses.map { (cfg, lat) ->
                            ConfigTestOutcome(
                                configId = cfg.id,
                                configRemark = cfg.remark,
                                stage = TestStage.STAGE2_REAL_HTTP,
                                status = TestOutcomeStatus.SUCCESS,
                                latencyMs = lat,
                                healthScore = cfg.healthScore,
                                baselinePassed = true,
                                testedAtMs = cfg.lastTestedAtMs ?: clockMs()
                            )
                        }
                    )
                    diagnosticLogger?.logEvent(
                        type = DiagnosticEventType.FINAL_SUMMARY_CREATED,
                        sessionId = runId,
                        detail = "aborted=OUTAGE_GUARD,passes=${persistedPasses.size}"
                    )
                    if (terminalEmitted.compareAndSet(false, true)) {
                        send(TestProgress.Aborted(TestRunAbortReason.OUTAGE_GUARD, summary))
                    }
                    diagnosticLogger?.logEvent(
                        type = DiagnosticEventType.BATCH_TEST_COMPLETED,
                        sessionId = runId,
                        detail = "status=aborted_outage_guard",
                        flushImmediately = true
                    )
                    completedNormally = true
                    return@withLock
                }

                // Integrity checks passed: atomically persist Stage 2 successes & qualifying failures.
                val persistedOutcomes = Collections.synchronizedList(ArrayList<ConfigTestOutcome>(emittedOutcomes.size))
                diagnosticLogger?.logEvent(
                    type = DiagnosticEventType.RESULT_PERSISTENCE_STARTED,
                    sessionId = runId,
                    detail = "successes=${pendingSuccesses.size},failures=${pendingFailures.size}"
                )
                var updatedStage2Winners: List<Pair<ProxyConfig, Int>> = emptyList()
                transactionRunner {
                    persistedOutcomes.clear()
                    updatedStage2Winners = persistStage2Successes(pendingSuccesses, persistedOutcomes)
                    persistEligibleFailures(pendingFailures, persistedOutcomes)
                }
                diagnosticLogger?.logEvent(
                    type = DiagnosticEventType.TEST_RESULTS_PERSISTED,
                    sessionId = runId,
                    detail = "persistedOutcomes=${persistedOutcomes.size}"
                )

                // --- STAGE 3: Optional Download Speed Test for Top N (bounded worker pool + batched persistence) ---
                val topN = (options.speedTestTopN ?: settings.speedTestTopN).coerceAtLeast(0)
                val skipMetered = settings.skipSpeedTestOnMetered && networkMeteredChecker.isActiveNetworkMetered()
                var stage3TestedCount = 0
                if (options.runStage3SpeedTest &&
                    !skipMetered &&
                    topN > 0 &&
                    updatedStage2Winners.isNotEmpty() &&
                    !isBudgetExceeded(startedMs, options.maxDurationMs)
                ) {
                    val topWinners = updatedStage2Winners.sortedBy { it.second }.take(topN)
                    val stage3Workers = effectiveConcurrency.coerceAtMost(MAX_STAGE3_CONCURRENCY)
                    val stage3Completed = AtomicInteger(0)
                    val stage3Passed = AtomicInteger(0)
                    val pendingStage3Successes = Collections.synchronizedList(ArrayList<PendingStage3Success>(topWinners.size))

                    runBoundedWorkers(
                        items = topWinners,
                        workerCount = stage3Workers
                    ) { (config, stage2LatencyMs) ->
                        awaitIfPaused()
                        currentCoroutineContext().ensureActive()
                        if (isBudgetExceeded(startedMs, options.maxDurationMs)) {
                            return@runBoundedWorkers
                        }
                        val speedBundle = try {
                            stage2And3ProbeRunner.runStage3SpeedBundle(
                                config = config,
                                timeoutMs = options.speedTestTimeoutMs,
                                measureUpload = options.runUploadSpeedTest
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            Stage3SpeedBundleResult(null, null, TestErrorReason.SPEED_TEST_FAILED)
                        }
                        val done = stage3Completed.incrementAndGet()
                        val now = clockMs()

                        val itemOutcome = if (speedBundle.downloadMbps != null) {
                            stage3Passed.incrementAndGet()
                            pendingStage3Successes.add(
                                PendingStage3Success(
                                    config = config,
                                    stage2LatencyMs = stage2LatencyMs,
                                    downloadMbps = speedBundle.downloadMbps,
                                    uploadMbps = speedBundle.uploadMbps,
                                    testedAtMs = now
                                )
                            )
                            ConfigTestOutcome(
                                configId = config.id,
                                configRemark = config.remark,
                                stage = TestStage.STAGE3_SPEED,
                                status = TestOutcomeStatus.SUCCESS,
                                latencyMs = stage2LatencyMs,
                                downloadSpeedMbps = speedBundle.downloadMbps,
                                uploadSpeedMbps = speedBundle.uploadMbps,
                                verificationStatus = VerificationStatus.FULLY_TESTED,
                                healthScore = config.healthScore,
                                baselinePassed = true,
                                testedAtMs = now
                            )
                        } else {
                            ConfigTestOutcome(
                                configId = config.id,
                                configRemark = config.remark,
                                stage = TestStage.STAGE3_SPEED,
                                status = TestOutcomeStatus.SUCCESS,
                                errorReason = speedBundle.errorReason,
                                latencyMs = stage2LatencyMs,
                                downloadSpeedMbps = null,
                                uploadSpeedMbps = null,
                                verificationStatus = VerificationStatus.PROTOCOL_VALID,
                                healthScore = config.healthScore,
                                baselinePassed = true,
                                testedAtMs = now
                            )
                        }

                        trySend(
                            TestProgress.Running(
                                stage = TestStage.STAGE3_SPEED,
                                completedInStage = done,
                                totalInStage = topWinners.size,
                                passedCount = stage3Passed.get(),
                                failedCount = (done - stage3Passed.get()).coerceAtLeast(0),
                                currentRemark = config.remark,
                                latestOutcome = itemOutcome,
                                isPaused = _isPaused.value
                            )
                        )
                    }

                    if (pendingStage3Successes.isNotEmpty()) {
                        transactionRunner {
                            persistStage3Successes(pendingStage3Successes, persistedOutcomes)
                        }
                    }
                    stage3TestedCount = stage3Completed.get()
                }

                diagnosticLogger?.logEvent(
                    type = DiagnosticEventType.STAGE_3_COMPLETED,
                    sessionId = runId,
                    stage = TestStage.STAGE3_SPEED.name,
                    detail = "tested=$stage3TestedCount"
                )

                currentCoroutineContext().ensureActive()

                // Scoped auto-remove ONLY for configs tested in this run, storing 7-day tombstones atomically.
                val autoRemoveThreshold = (options.autoRemoveFailureThreshold ?: settings.autoRemoveFailureThreshold)
                    .coerceAtLeast(1)
                diagnosticLogger?.logEvent(
                    type = DiagnosticEventType.AUTO_REMOVE_STARTED,
                    sessionId = runId,
                    detail = "testedIds=${testedIdsSet.size},threshold=$autoRemoveThreshold"
                )
                var autoRemoved = 0
                transactionRunner {
                    autoRemoved = autoRemoveStaleTestedConfigs(
                        testedIds = testedIdsSet.toList(),
                        threshold = autoRemoveThreshold,
                        nowMs = clockMs()
                    )
                }
                diagnosticLogger?.logEvent(
                    type = DiagnosticEventType.AUTO_REMOVE_COMPLETED,
                    sessionId = runId,
                    detail = "removed=$autoRemoved"
                )

                val bestWinner = updatedStage2Winners.maxWithOrNull(
                    compareBy<Pair<ProxyConfig, Int>> { it.first.healthScore }.thenByDescending { -it.second }
                )

                val totalDeadFailed = pendingFailures.count { it.countsTowardThreshold }
                val summary = TestRunSummary(
                    abortedReason = null,
                    baselineNetworkPassed = true,
                    coreAvailable = true,
                    totalCandidates = testedIdsSet.size,
                    stage1PassedCount = stage2List.size,
                    stage2PassedCount = updatedStage2Winners.size,
                    stage3TestedCount = stage3TestedCount,
                    failedCount = totalDeadFailed,
                    autoRemovedCount = autoRemoved,
                    outageGuardTriggered = false,
                    bestConfigId = bestWinner?.first?.id,
                    bestConfigRemark = bestWinner?.first?.remark,
                    bestLatencyMs = bestWinner?.second,
                    durationMs = (clockMs() - startedMs).coerceAtLeast(0L),
                    outcomes = persistedOutcomes.toList()
                )
                diagnosticLogger?.logEvent(
                    type = DiagnosticEventType.FINAL_SUMMARY_CREATED,
                    sessionId = runId,
                    detail = "total=${summary.totalCandidates},passed=${summary.stage2PassedCount},failed=${summary.failedCount},removed=$autoRemoved,durMs=${summary.durationMs}"
                )
                if (terminalEmitted.compareAndSet(false, true)) {
                    send(TestProgress.Completed(summary))
                }
                diagnosticLogger?.logEvent(
                    type = DiagnosticEventType.BATCH_TEST_COMPLETED,
                    sessionId = runId,
                    detail = "status=completed",
                    flushImmediately = true
                )
                completedNormally = true
            } catch (e: CancellationException) {
                diagnosticLogger?.logEvent(
                    type = DiagnosticEventType.TEST_SESSION_CANCELLED,
                    sessionId = runId,
                    detail = DiagnosticSanitizer.sanitize(e.message, 160),
                    flushImmediately = true
                )
                throw e
            } catch (t: Throwable) {
                diagnosticLogger?.logThrowableWithStackTrace(
                    type = DiagnosticEventType.BATCH_TEST_FAILED,
                    throwable = t,
                    sessionId = runId,
                    stage = "TestingEngine.runTestsFlow",
                    flushImmediately = true
                )
                val safeError = DiagnosticSanitizer.sanitize(t.message, 160)
                    .ifBlank { t::class.java.simpleName }
                if (terminalEmitted.compareAndSet(false, true)) {
                    send(
                        TestProgress.Failed(
                            errorMessage = safeError,
                            partialOutcomes = emittedOutcomes.toList()
                        )
                    )
                }
            } finally {
                withContext(NonCancellable) {
                    diagnosticLogger?.logEvent(
                        type = DiagnosticEventType.TEST_CLEANUP_STARTED,
                        sessionId = runId,
                        detail = "completedNormally=$completedNormally"
                    )
                    _isPaused.value = false
                    diagnosticLogger?.setEffectiveConcurrency(0)
                    diagnosticLogger?.logEvent(
                        type = DiagnosticEventType.TEST_CLEANUP_COMPLETED,
                        sessionId = runId,
                        flushImmediately = !completedNormally
                    )
                }
            }
        }
    }.buffer(capacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private suspend fun <T> runBoundedWorkers(
        items: List<T>,
        workerCount: Int,
        block: suspend (T) -> Unit
    ) {
        if (items.isEmpty()) return
        val workers = workerCount.coerceIn(1, items.size)
        val nextIndex = AtomicInteger(0)
        coroutineScope {
            repeat(workers) {
                launch {
                    while (isActive) {
                        currentCoroutineContext().ensureActive()
                        val idx = nextIndex.getAndIncrement()
                        if (idx >= items.size) break
                        block(items[idx])
                    }
                }
            }
        }
    }

    private fun recordBoundedOutcome(
        outcomes: MutableList<ConfigTestOutcome>,
        outcome: ConfigTestOutcome
    ) {
        synchronized(outcomes) {
            if (outcomes.size >= MAX_IN_MEMORY_SUMMARY_OUTCOMES) {
                outcomes.removeAt(0)
            }
            outcomes.add(outcome)
        }
    }

    private fun isBudgetExceeded(startedMs: Long, maxDurationMs: Long?): Boolean {
        if (maxDurationMs == null) return false
        return (clockMs() - startedMs) >= maxDurationMs
    }

    private suspend fun loadCandidates(options: TestRunOptions): List<ProxyConfig> {
        val settings = settingsProvider()
        val loaded = if (options.configIds.isNullOrEmpty()) {
            val rawConfigs = configDao.getEnabledOrderedByBest()
                .map { it.toDomain() }
                .filter { SingBoxConfigBuilder.isConfigEngineCompatible(it) }
            if (sourceDao != null) {
                val sources = sourceDao.getAllSources().map { it.toDomain() }
                com.example.data.repository.BuiltInRepositoryRegistry.filterEligibleConfigs(rawConfigs, sources, settings)
            } else {
                rawConfigs
            }
        } else {
            options.configIds.chunked(500).flatMap { chunk ->
                configDao.getByIds(chunk).map { it.toDomain() }
            }
        }
        return if (options.prioritizeForBackground) {
            loaded.sortedWith(
                compareByDescending<ProxyConfig> { it.isFavorite }
                    .thenByDescending { it.lastTestedAtMs == null }
                    .thenBy { it.lastTestedAtMs ?: 0L }
                    .thenByDescending { it.healthScore }
            )
        } else {
            loaded
        }
    }

    private suspend fun persistStage2Successes(
        successes: List<PendingStage2Success>,
        sink: MutableList<ConfigTestOutcome>? = null
    ): List<Pair<ProxyConfig, Int>> {
        val winners = ArrayList<Pair<ProxyConfig, Int>>(successes.size)
        for (entry in successes) {
            val outcome = persistSuccess(
                config = entry.config,
                stage = TestStage.STAGE2_REAL_HTTP,
                latencyMs = entry.latencyMs,
                downloadSpeedMbps = null,
                testedAtMs = entry.testedAtMs
            )
            sink?.let { recordBoundedOutcome(it, outcome) }
            winners.add(
                entry.config.copy(
                    healthScore = outcome.healthScore,
                    lastLatencyMs = entry.latencyMs,
                    lastTestedAtMs = entry.testedAtMs
                ) to entry.latencyMs
            )
        }
        return winners
    }

    private suspend fun persistStage3Successes(
        successes: List<PendingStage3Success>,
        sink: MutableList<ConfigTestOutcome>
    ) {
        for (entry in successes) {
            val updatedConfig = configDao.getById(entry.config.id)?.toDomain() ?: entry.config
            val newScore = updatedConfig.healthScore
            val history = testResultDao.getRecentHistoryForConfig(entry.config.id, HISTORY_SCORE_WINDOW)
                .map { it.toDomain() }
            val packetLoss = computePacketLossPercent(history, extraSuccess = 1)

            testResultDao.insert(
                TestResult(
                    configId = entry.config.id,
                    testedAtMs = entry.testedAtMs,
                    stage = TestStage.STAGE3_SPEED,
                    success = true,
                    latencyMs = entry.stage2LatencyMs,
                    downloadSpeedMbps = entry.downloadMbps,
                    uploadSpeedMbps = entry.uploadMbps,
                    packetLossPercent = packetLoss,
                    errorCode = null,
                    outcome = TestOutcomeStatus.SUCCESS,
                    baselinePassed = true
                ).toEntity()
            )
            testResultDao.trimHistoryForConfig(entry.config.id, HISTORY_KEEP_COUNT)
            configDao.updateTestMetricsExtended(
                id = entry.config.id,
                lastTestedAtMs = entry.testedAtMs,
                lastLatencyMs = entry.stage2LatencyMs,
                lastDownloadSpeedMbps = entry.downloadMbps,
                lastUploadSpeedMbps = entry.uploadMbps,
                packetLossPercent = packetLoss,
                verificationStatus = VerificationStatus.FULLY_TESTED,
                consecutiveFailures = 0,
                lastCountedFailureAtMs = null,
                healthScore = newScore
            )
            recordBoundedOutcome(
                sink,
                ConfigTestOutcome(
                    configId = entry.config.id,
                    configRemark = entry.config.remark,
                    stage = TestStage.STAGE3_SPEED,
                    status = TestOutcomeStatus.SUCCESS,
                    latencyMs = entry.stage2LatencyMs,
                    downloadSpeedMbps = entry.downloadMbps,
                    uploadSpeedMbps = entry.uploadMbps,
                    packetLossPercent = packetLoss,
                    verificationStatus = VerificationStatus.FULLY_TESTED,
                    healthScore = newScore,
                    baselinePassed = true,
                    testedAtMs = entry.testedAtMs
                )
            )
        }
    }

    private suspend fun persistEligibleFailures(
        failures: List<PendingFailure>,
        sink: MutableList<ConfigTestOutcome>
    ) {
        for (entry in failures) {
            if (!entry.countsTowardThreshold) {
                // Infrastructure/core error (PORT_BIND, OOM, CORE_RUNTIME): do NOT increment consecutiveFailures.
                recordBoundedOutcome(sink, entry.toOutcome(healthScore = entry.config.healthScore))
                continue
            }
            val outcome = persistCountedFailureWithCooldown(
                config = entry.config,
                stage = entry.stage,
                errorReason = entry.errorReason,
                testedAtMs = entry.testedAtMs
            )
            recordBoundedOutcome(sink, outcome)
        }
    }

    private suspend fun autoRemoveStaleTestedConfigs(
        testedIds: List<Long>,
        threshold: Int,
        nowMs: Long
    ): Int {
        if (testedIds.isEmpty()) return 0
        val staleEntities = testedIds.chunked(500).flatMap { chunk ->
            configDao.getStaleUnfavoritedForIds(chunk, threshold)
        }
        if (staleEntities.isEmpty()) return 0

        val tombstones = staleEntities.map {
            RemovedConfigTombstoneEntity(
                normalizedHash = it.normalizedHash,
                removedAtMs = nowMs
            )
        }
        tombstoneDao.upsertAll(tombstones)
        staleEntities.map { it.id }.chunked(500).forEach { idChunk ->
            configDao.deleteByIds(idChunk)
        }
        return staleEntities.size
    }

    private suspend fun persistSuccess(
        config: ProxyConfig,
        stage: TestStage,
        latencyMs: Int,
        downloadSpeedMbps: Double?,
        testedAtMs: Long
    ): ConfigTestOutcome {
        val result = TestResult(
            configId = config.id,
            testedAtMs = testedAtMs,
            stage = stage,
            success = true,
            latencyMs = latencyMs,
            downloadSpeedMbps = downloadSpeedMbps,
            errorCode = null,
            outcome = TestOutcomeStatus.SUCCESS,
            baselinePassed = true
        )
        testResultDao.insert(result.toEntity())
        testResultDao.trimHistoryForConfig(config.id, HISTORY_KEEP_COUNT)

        val history = testResultDao.getRecentHistoryForConfig(config.id, HISTORY_SCORE_WINDOW)
            .map { it.toDomain() }
        val newScore = HealthScoreCalculator.calculate(
            history = history,
            consecutiveFailures = 0,
            nowMs = testedAtMs
        )
        val packetLoss = computePacketLossPercent(history)
        configDao.updateTestMetricsExtended(
            id = config.id,
            lastTestedAtMs = testedAtMs,
            lastLatencyMs = latencyMs,
            lastDownloadSpeedMbps = downloadSpeedMbps,
            lastUploadSpeedMbps = null,
            packetLossPercent = packetLoss,
            verificationStatus = VerificationStatus.PROTOCOL_VALID,
            consecutiveFailures = 0,
            lastCountedFailureAtMs = null,
            healthScore = newScore
        )
        return ConfigTestOutcome(
            configId = config.id,
            configRemark = config.remark,
            stage = stage,
            status = TestOutcomeStatus.SUCCESS,
            errorReason = TestErrorReason.NONE,
            latencyMs = latencyMs,
            downloadSpeedMbps = downloadSpeedMbps,
            packetLossPercent = packetLoss,
            verificationStatus = VerificationStatus.PROTOCOL_VALID,
            healthScore = newScore,
            baselinePassed = true,
            testedAtMs = testedAtMs
        )
    }

    private suspend fun persistCountedFailureWithCooldown(
        config: ProxyConfig,
        stage: TestStage,
        errorReason: TestErrorReason,
        testedAtMs: Long
    ): ConfigTestOutcome {
        val currentEntity = configDao.getById(config.id)
        val prevFailures = currentEntity?.consecutiveFailures ?: config.consecutiveFailures
        val lastCountedAt = currentEntity?.lastCountedFailureAtMs ?: config.lastCountedFailureAtMs
        val cooldownElapsed = lastCountedAt == null || (testedAtMs - lastCountedAt) >= FAILURE_COOLDOWN_MS

        if (cooldownElapsed) {
            val result = TestResult(
                configId = config.id,
                testedAtMs = testedAtMs,
                stage = stage,
                success = false,
                latencyMs = null,
                downloadSpeedMbps = null,
                errorCode = errorReason.code,
                outcome = TestOutcomeStatus.CONFIG_DEAD,
                baselinePassed = true
            )
            testResultDao.insert(result.toEntity())
            testResultDao.trimHistoryForConfig(config.id, HISTORY_KEEP_COUNT)
        }

        val nextFailures = if (cooldownElapsed) prevFailures + 1 else prevFailures
        val nextCountedAt = if (cooldownElapsed) testedAtMs else lastCountedAt

        val history = testResultDao.getRecentHistoryForConfig(config.id, HISTORY_SCORE_WINDOW)
            .map { it.toDomain() }
        val newScore = HealthScoreCalculator.calculate(
            history = history,
            consecutiveFailures = nextFailures,
            nowMs = testedAtMs
        )
        val packetLoss = computePacketLossPercent(history)
        configDao.updateTestMetricsExtended(
            id = config.id,
            lastTestedAtMs = testedAtMs,
            lastLatencyMs = currentEntity?.lastLatencyMs ?: config.lastLatencyMs,
            lastDownloadSpeedMbps = null,
            lastUploadSpeedMbps = null,
            packetLossPercent = packetLoss,
            verificationStatus = VerificationStatus.FAILED,
            consecutiveFailures = nextFailures,
            lastCountedFailureAtMs = nextCountedAt,
            healthScore = newScore
        )
        return ConfigTestOutcome(
            configId = config.id,
            configRemark = config.remark,
            stage = stage,
            status = TestOutcomeStatus.CONFIG_DEAD,
            errorReason = errorReason,
            latencyMs = null,
            downloadSpeedMbps = null,
            packetLossPercent = packetLoss,
            verificationStatus = VerificationStatus.FAILED,
            healthScore = newScore,
            baselinePassed = true,
            testedAtMs = testedAtMs
        )
    }

    private fun computePacketLossPercent(history: List<TestResult>, extraSuccess: Int = 0): Double? {
        val total = history.size + extraSuccess
        if (total <= 0) return null
        val failed = history.count { !it.success }
        return ((failed.toDouble() / total.toDouble()) * 100.0).coerceIn(0.0, 100.0)
    }

    private data class PendingStage2Success(
        val config: ProxyConfig,
        val latencyMs: Int,
        val testedAtMs: Long
    )

    private data class PendingStage3Success(
        val config: ProxyConfig,
        val stage2LatencyMs: Int,
        val downloadMbps: Double,
        val uploadMbps: Double?,
        val testedAtMs: Long
    )

    private data class PendingFailure(
        val config: ProxyConfig,
        val stage: TestStage,
        val status: TestOutcomeStatus,
        val errorReason: TestErrorReason,
        val countsTowardThreshold: Boolean,
        val testedAtMs: Long
    ) {
        fun toOutcome(healthScore: Int = config.healthScore): ConfigTestOutcome = ConfigTestOutcome(
            configId = config.id,
            configRemark = config.remark,
            stage = stage,
            status = status,
            errorReason = errorReason,
            latencyMs = null,
            downloadSpeedMbps = null,
            healthScore = healthScore,
            baselinePassed = true,
            testedAtMs = testedAtMs
        )
    }

    companion object {
        const val HISTORY_KEEP_COUNT = 30
        const val HISTORY_SCORE_WINDOW = 20
        const val MAX_STAGE3_CONCURRENCY = 3
        const val MAX_IN_MEMORY_SUMMARY_OUTCOMES = 500
        const val FAILURE_COOLDOWN_MS = 30L * 60L * 1000L
        const val OUTAGE_GUARD_MIN_TESTED = 20
        const val OUTAGE_GUARD_PASS_RATIO = 0.05
    }
}
