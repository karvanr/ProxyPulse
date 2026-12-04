package com.example.data.testing

import android.content.Context
import com.example.core.proxy.ProxyCoreErrorKind
import com.example.core.proxy.SingBoxConfigBuilder
import com.example.data.local.dao.ConfigSourceDao
import com.example.data.local.dao.ProxyConfigDao
import com.example.data.local.dao.RemovedConfigTombstoneDao
import com.example.data.local.dao.TestResultDao
import com.example.data.local.entity.RemovedConfigTombstoneEntity
import com.example.data.local.mapper.toDomain
import com.example.data.local.mapper.toEntity
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.preferences.UserSettings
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Multi-stage, single-flight, cancellable proxy testing engine emitting buffered live [TestProgress] updates:
 * 1. Pre-run baseline check (`generate_204` or validated non-VPN network + core availability).
 * 2. Stage 1 fast pre-filter (DNS-only for QUIC/UDP; DNS + <=3 IP TCP/TLS for TCP configs).
 * 3. Stage 2 real probe via isolated `ProxyCore.startLocalProbe` loopback SOCKS5 (HTTP 204 only).
 * 4. Post-run baseline re-check + outage guard (>= 20 tested & < 5% passed) before counting ANY failure.
 * 5. Cooldown-bounded failure persistence (max 1 counted failure / config / 30 min) and typed core errors.
 * 6. Stage 3 optional speed test for top N Stage 2 winners (skipped on metered networks when configured).
 * 7. Scoped auto-removal with 7-day tombstone records for tested configs exceeding failure threshold.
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
    private val sourceDao: ConfigSourceDao? = null
) {

    private val runMutex = Mutex()
    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    @Inject
    constructor(
        @ApplicationContext context: Context,
        configDao: ProxyConfigDao,
        testResultDao: TestResultDao,
        tombstoneDao: RemovedConfigTombstoneDao,
        baselineChecker: BaselineChecker,
        stage1FastFilter: Stage1FastFilter,
        stage2And3ProbeRunner: Stage2And3ProbeRunner,
        userPreferencesRepository: UserPreferencesRepository,
        networkMeteredChecker: NetworkMeteredChecker,
        sourceDao: ConfigSourceDao?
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
        sourceDao = sourceDao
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
        runTestsFlow(options).collect { progress ->
            when (progress) {
                is TestProgress.Aborted -> lastSummary = progress.summary
                is TestProgress.Completed -> lastSummary = progress.summary
                TestProgress.CheckingBaseline, TestProgress.Idle, is TestProgress.Running -> Unit
            }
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
                send(TestProgress.Aborted(TestRunAbortReason.NO_NETWORK, summary))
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
                send(TestProgress.Aborted(TestRunAbortReason.CORE_UNAVAILABLE, summary))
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
                send(TestProgress.Aborted(TestRunAbortReason.NO_CONFIGS_TO_TEST, summary))
                return@withLock
            }

            val settings = settingsProvider()
            val effectiveConcurrency = ConcurrencyPolicy.resolveEffectiveConcurrency(
                userConfigured = options.concurrencyOverride ?: settings.testConcurrency,
                isLowRam = isLowRamProvider()
            )
            val semaphore = Semaphore(effectiveConcurrency)

            val testedIdsSet = Collections.synchronizedSet(LinkedHashSet<Long>(candidates.size))
            val pendingSuccesses = Collections.synchronizedList(ArrayList<PendingStage2Success>(candidates.size))
            val pendingFailures = Collections.synchronizedList(ArrayList<PendingFailure>(candidates.size))
            val emittedOutcomes = Collections.synchronizedList(ArrayList<ConfigTestOutcome>(candidates.size))

            // --- STAGE 1: Fast Filter ---
            val stage1PassedConfigs = Collections.synchronizedList(ArrayList<ProxyConfig>(candidates.size))
            val stage1Completed = AtomicInteger(0)
            val stage1PassedCount = AtomicInteger(0)
            val stage1FailedCount = AtomicInteger(0)

            _isPaused.value = false
            try {
                coroutineScope {
                    candidates.map { config ->
                        async {
                            semaphore.withPermit {
                                awaitIfPaused()
                                currentCoroutineContext().ensureActive()
                                if (isBudgetExceeded(startedMs, options.maxDurationMs)) {
                                    return@withPermit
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
                                    emittedOutcomes.add(preview)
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
                        }
                    }.awaitAll()
                }

            // --- STAGE 2: Real Local Core Probe ---
            val stage2List = stage1PassedConfigs.toList()
            val stage2Winners = Collections.synchronizedList(ArrayList<Pair<ProxyConfig, Int>>(stage2List.size))
            val stage2Completed = AtomicInteger(0)
            val stage2PassedCount = AtomicInteger(0)
            val stage2FailedCount = AtomicInteger(0)

            if (stage2List.isNotEmpty() && !isBudgetExceeded(startedMs, options.maxDurationMs)) {
                coroutineScope {
                    stage2List.map { config ->
                        async {
                            semaphore.withPermit {
                                awaitIfPaused()
                                currentCoroutineContext().ensureActive()
                                if (isBudgetExceeded(startedMs, options.maxDurationMs)) {
                                    return@withPermit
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

                                emittedOutcomes.add(preview)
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
                    }.awaitAll()
                }
            }

            // --- Post-Run Baseline Re-Check & Outage Guard ---
            val postBaseline = baselineChecker.check(requireCore = false)
            if (!postBaseline.networkPassed) {
                // Persist ONLY genuine Stage 2 passes (if any), and persist ZERO failures / removals.
                val persistedPasses = persistStage2Successes(pendingSuccesses)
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
                send(TestProgress.Aborted(TestRunAbortReason.NO_NETWORK, summary))
                return@withLock
            }

            val totalAttempted = testedIdsSet.size
            val outageGuardTriggered = totalAttempted >= OUTAGE_GUARD_MIN_TESTED &&
                (stage2Winners.size.toDouble() / totalAttempted.toDouble()) < OUTAGE_GUARD_PASS_RATIO

            if (outageGuardTriggered) {
                val persistedPasses = persistStage2Successes(pendingSuccesses)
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
                send(TestProgress.Aborted(TestRunAbortReason.OUTAGE_GUARD, summary))
                return@withLock
            }

            // Integrity checks passed: commit Stage 2 successes & qualifying failures.
            val persistedOutcomes = Collections.synchronizedList(ArrayList<ConfigTestOutcome>(emittedOutcomes.size))
            val updatedStage2Winners = persistStage2Successes(pendingSuccesses, persistedOutcomes)
            persistEligibleFailures(pendingFailures, persistedOutcomes)

            // --- STAGE 3: Optional Download Speed Test for Top N ---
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
                val speedSemaphore = Semaphore(effectiveConcurrency.coerceAtMost(MAX_STAGE3_CONCURRENCY))
                val stage3Completed = AtomicInteger(0)
                val stage3Passed = AtomicInteger(0)

                coroutineScope {
                    topWinners.map { (config, stage2LatencyMs) ->
                        async {
                            speedSemaphore.withPermit {
                                awaitIfPaused()
                                currentCoroutineContext().ensureActive()
                                if (isBudgetExceeded(startedMs, options.maxDurationMs)) {
                                    return@withPermit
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
                                    val updatedConfig = configDao.getById(config.id)?.toDomain() ?: config
                                    val newScore = updatedConfig.healthScore
                                    val history = testResultDao.getRecentHistoryForConfig(config.id, HISTORY_SCORE_WINDOW)
                                        .map { it.toDomain() }
                                    val packetLoss = computePacketLossPercent(history, extraSuccess = 1)

                                    testResultDao.insert(
                                        TestResult(
                                            configId = config.id,
                                            testedAtMs = now,
                                            stage = TestStage.STAGE3_SPEED,
                                            success = true,
                                            latencyMs = stage2LatencyMs,
                                            downloadSpeedMbps = speedBundle.downloadMbps,
                                            uploadSpeedMbps = speedBundle.uploadMbps,
                                            packetLossPercent = packetLoss,
                                            errorCode = null,
                                            outcome = TestOutcomeStatus.SUCCESS,
                                            baselinePassed = true
                                        ).toEntity()
                                    )
                                    testResultDao.trimHistoryForConfig(config.id, HISTORY_KEEP_COUNT)
                                    configDao.updateTestMetricsExtended(
                                        id = config.id,
                                        lastTestedAtMs = now,
                                        lastLatencyMs = stage2LatencyMs,
                                        lastDownloadSpeedMbps = speedBundle.downloadMbps,
                                        lastUploadSpeedMbps = speedBundle.uploadMbps,
                                        packetLossPercent = packetLoss,
                                        verificationStatus = VerificationStatus.FULLY_TESTED,
                                        consecutiveFailures = 0,
                                        lastCountedFailureAtMs = null,
                                        healthScore = newScore
                                    )
                                    ConfigTestOutcome(
                                        configId = config.id,
                                        configRemark = config.remark,
                                        stage = TestStage.STAGE3_SPEED,
                                        status = TestOutcomeStatus.SUCCESS,
                                        latencyMs = stage2LatencyMs,
                                        downloadSpeedMbps = speedBundle.downloadMbps,
                                        uploadSpeedMbps = speedBundle.uploadMbps,
                                        packetLossPercent = packetLoss,
                                        verificationStatus = VerificationStatus.FULLY_TESTED,
                                        healthScore = newScore,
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
                        }
                    }.awaitAll()
                }
                stage3TestedCount = stage3Completed.get()
            }

            // Scoped auto-remove ONLY for configs tested in this run, storing 7-day tombstones.
            val autoRemoveThreshold = (options.autoRemoveFailureThreshold ?: settings.autoRemoveFailureThreshold)
                .coerceAtLeast(1)
            val autoRemoved = autoRemoveStaleTestedConfigs(
                testedIds = testedIdsSet.toList(),
                threshold = autoRemoveThreshold,
                nowMs = clockMs()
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
            send(TestProgress.Completed(summary))
            } finally {
                _isPaused.value = false
            }
        }
    }.buffer(capacity = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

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
            sink?.add(outcome)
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

    private suspend fun persistEligibleFailures(
        failures: List<PendingFailure>,
        sink: MutableList<ConfigTestOutcome>
    ) {
        for (entry in failures) {
            if (!entry.countsTowardThreshold) {
                // Infrastructure/core error (PORT_BIND, OOM, CORE_RUNTIME): do NOT increment consecutiveFailures.
                sink.add(entry.toOutcome(healthScore = entry.config.healthScore))
                continue
            }
            val outcome = persistCountedFailureWithCooldown(
                config = entry.config,
                stage = entry.stage,
                errorReason = entry.errorReason,
                testedAtMs = entry.testedAtMs
            )
            sink.add(outcome)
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
        const val FAILURE_COOLDOWN_MS = 30L * 60L * 1000L
        const val OUTAGE_GUARD_MIN_TESTED = 20
        const val OUTAGE_GUARD_PASS_RATIO = 0.05
    }
}
