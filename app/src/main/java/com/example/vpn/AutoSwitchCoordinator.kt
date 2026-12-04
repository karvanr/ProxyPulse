package com.example.vpn

import com.example.data.local.dao.ConfigSourceDao
import com.example.data.local.dao.ProxyConfigDao
import com.example.data.local.mapper.toDomain
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.preferences.UserSettings
import com.example.data.repository.BuiltInRepositoryRegistry
import com.example.data.testing.Stage2And3ProbeRunner
import com.example.domain.model.ProxyConfig
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

sealed interface AutoSwitchDecision {
    data object Ignored : AutoSwitchDecision
    data class WaitingForHysteresis(val failureCount: Int, val required: Int) : AutoSwitchDecision
    data class CooldownActive(val remainingMs: Long) : AutoSwitchDecision
    data object NoBetterCandidate : AutoSwitchDecision
    data class Switched(val from: ProxyConfig, val to: ProxyConfig) : AutoSwitchDecision
}

/**
 * Coordinates automatic server switching with **hysteresis** (consecutive failures required before
 * abandoning the active tunnel), **cooldown** (rate-limiting switches and temporarily excluding
 * recently failed nodes so borderline servers never ping-pong), and strict **score/re-verification**
 * guards:
 * 1. Prefer candidates exceeding the active node's score by at least [MIN_HEALTH_SCORE_MARGIN].
 * 2. Fallback only: if no candidate clears the margin guard, select a healthy non-excluded
 *    candidate (`healthScore >= MIN_REPLACEMENT_HEALTH_SCORE`) **only after** passing a fresh
 *    live [candidateVerifier] probe before switching.
 */
@Singleton
class AutoSwitchCoordinator(
    private val vpnConnectionManager: VpnConnectionManager,
    private val configDao: ProxyConfigDao,
    private val settingsProvider: suspend () -> UserSettings,
    private val candidateVerifier: suspend (ProxyConfig) -> Boolean = { false },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val sourceDao: ConfigSourceDao? = null
) {

    @Inject
    constructor(
        vpnConnectionManager: VpnConnectionManager,
        configDao: ProxyConfigDao,
        sourceDao: ConfigSourceDao,
        userPreferencesRepository: UserPreferencesRepository,
        stage2And3ProbeRunner: Stage2And3ProbeRunner
    ) : this(
        vpnConnectionManager = vpnConnectionManager,
        configDao = configDao,
        settingsProvider = { userPreferencesRepository.getCurrentSettings() },
        candidateVerifier = { candidate ->
            stage2And3ProbeRunner.runStage2(candidate).passed
        },
        sourceDao = sourceDao
    )

    private val mutex = Mutex()
    private val excludedUntilMsByConfigId = ConcurrentHashMap<Long, Long>()
    private var observedConfigId: Long? = null
    private var consecutiveFailureCount: Int = 0
    private var lastSwitchAtMs: Long = Long.MIN_VALUE

    suspend fun onActiveNodeObservation(
        success: Boolean,
        latencyMs: Int? = null
    ): AutoSwitchDecision = mutex.withLock {
        val state = vpnConnectionManager.vpnState.value
        if (state !is VpnState.Connected) {
            consecutiveFailureCount = 0
            return@withLock AutoSwitchDecision.Ignored
        }

        val settings = settingsProvider()
        if (!settings.autoSwitchEnabled) {
            consecutiveFailureCount = 0
            return@withLock AutoSwitchDecision.Ignored
        }

        val activeConfig = state.config
        if (observedConfigId != activeConfig.id) {
            observedConfigId = activeConfig.id
            consecutiveFailureCount = 0
        }

        if (success) {
            consecutiveFailureCount = 0
            return@withLock AutoSwitchDecision.Ignored
        }

        consecutiveFailureCount++
        if (consecutiveFailureCount < CONSECUTIVE_FAILURE_THRESHOLD) {
            return@withLock AutoSwitchDecision.WaitingForHysteresis(
                failureCount = consecutiveFailureCount,
                required = CONSECUTIVE_FAILURE_THRESHOLD
            )
        }

        val now = clockMs()
        if (lastSwitchAtMs != Long.MIN_VALUE) {
            val elapsed = now - lastSwitchAtMs
            if (elapsed < SWITCH_COOLDOWN_MS) {
                return@withLock AutoSwitchDecision.CooldownActive(SWITCH_COOLDOWN_MS - elapsed)
            }
        }

        pruneExpiredExclusions(now)
        val allEnabled = configDao.getEnabledOrderedByBest().map { it.toDomain() }
        val repoFiltered = if (sourceDao == null) {
            allEnabled
        } else {
            val sources = sourceDao.getAllSources().map { it.toDomain() }
            BuiltInRepositoryRegistry.filterEligibleConfigs(allEnabled, sources, settings)
        }
        val rankedCandidates = repoFiltered
            .filter { candidate ->
                candidate.id != activeConfig.id &&
                    candidate.healthScore > 0 &&
                    (excludedUntilMsByConfigId[candidate.id] ?: 0L) <= now
            }
            .sortedWith(
                compareByDescending<ProxyConfig> { it.healthScore }
                    .thenBy { it.lastLatencyMs ?: Int.MAX_VALUE }
            )

        // Primary rule: strictly enforce MIN_HEALTH_SCORE_MARGIN over the active config's score.
        val marginWinner = rankedCandidates.firstOrNull { candidate ->
            candidate.healthScore >= activeConfig.healthScore + MIN_HEALTH_SCORE_MARGIN
        }

        // Documented fallback: when no candidate satisfies active + MIN_HEALTH_SCORE_MARGIN,
        // try the top candidate >= MIN_REPLACEMENT_HEALTH_SCORE only if fresh live probing succeeds.
        val bestCandidate = marginWinner ?: run {
            val fallbackCandidates = rankedCandidates
                .filter { it.healthScore >= MIN_REPLACEMENT_HEALTH_SCORE }
                .take(MAX_FALLBACK_REVERIFY_ATTEMPTS)
            var verified: ProxyConfig? = null
            for (candidate in fallbackCandidates) {
                if (candidateVerifier(candidate)) {
                    verified = candidate
                    break
                } else {
                    excludedUntilMsByConfigId[candidate.id] = now + FAILED_NODE_EXCLUSION_MS
                }
            }
            verified
        } ?: return@withLock AutoSwitchDecision.NoBetterCandidate

        excludedUntilMsByConfigId[activeConfig.id] = now + FAILED_NODE_EXCLUSION_MS
        lastSwitchAtMs = now
        consecutiveFailureCount = 0
        observedConfigId = bestCandidate.id

        vpnConnectionManager.switchTo(
            config = bestCandidate,
            reason = SwitchReason.AUTO_HEALTH_DEGRADED
        )
        AutoSwitchDecision.Switched(from = activeConfig, to = bestCandidate)
    }

    fun reset() {
        observedConfigId = null
        consecutiveFailureCount = 0
        lastSwitchAtMs = Long.MIN_VALUE
        excludedUntilMsByConfigId.clear()
    }

    private fun pruneExpiredExclusions(now: Long) {
        excludedUntilMsByConfigId.entries.removeIf { it.value <= now }
    }

    companion object {
        const val CONSECUTIVE_FAILURE_THRESHOLD = 3
        const val SWITCH_COOLDOWN_MS = 120_000L // 2 minutes
        const val MIN_HEALTH_SCORE_MARGIN = 15
        const val MIN_REPLACEMENT_HEALTH_SCORE = 40
        const val MAX_FALLBACK_REVERIFY_ATTEMPTS = 2
        const val FAILED_NODE_EXCLUSION_MS = 300_000L // 5 minutes
    }
}
