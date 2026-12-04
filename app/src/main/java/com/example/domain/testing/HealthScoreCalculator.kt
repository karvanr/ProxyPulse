package com.example.domain.testing

import com.example.domain.model.TestOutcomeStatus
import com.example.domain.model.TestResult
import com.example.domain.model.TestStage
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Computes a bounded [0, 100] health score for a proxy configuration from its historical test results.
 *
 * ### Health Score Formula (Total Weight = 100)
 * Only [TestStage.STAGE1_TCP_TLS] and [TestStage.STAGE2_REAL_HTTP] test records where
 * `baselinePassed == true` and `outcome` is either [TestOutcomeStatus.SUCCESS] or
 * [TestOutcomeStatus.CONFIG_DEAD] contribute to `successRate` and latency/jitter metrics.
 *
 * - [TestStage.STAGE3_SPEED] records are explicitly **excluded** from `successRate` so speed-tested
 *   top-N winners are not double-counted.
 * - **Download speed (Mbps) does NOT contribute to the [0, 100] health score.** Speed is stored
 *   and displayed separately as a tie-breaker/UI metric.
 * - External outages ([TestOutcomeStatus.NO_NETWORK], [TestOutcomeStatus.CORE_UNAVAILABLE],
 *   [TestOutcomeStatus.CANCELLED]) are ignored so they never penalize server quality.
 *
 * Let:
 * - `N` = count of qualifying Stage 1 / Stage 2 results (excluding [TestStage.STAGE3_SPEED]).
 * - `successRate` = `S / N`, where `S` is the number of successful tests (`0.0 .. 1.0`).
 *   If `S == 0`, the health score is `0`.
 * - `latencyScore` = log-scaled score over `[80 ms .. 2500 ms]` applied to the **median** latency
 *   `M` of successful tests:
 *   `clamp(1.0 - ln(max(M, 80) / 80.0) / ln(2500.0 / 80.0), 0.0, 1.0)`.
 * - `jitterScore` = stability score from population standard deviation `sigma` of successful
 *   latencies: `clamp(1.0 - (sigma / 600.0), 0.0, 1.0)` when `S >= 2`, or `0.85` for a single sample.
 * - `recencyScore` = exponential time-decay since the **most recent [TestOutcomeStatus.SUCCESS]**
 *   timestamp `t_latest_success` (failures do NOT refresh recency) with a 24-hour half-life:
 *   `0.5 ^ (ageHours / 24.0)`.
 * - `streakPenalty` = `0.75 ^ consecutiveFailures` (applied only when `consecutiveFailures > 0`).
 *
 * Then:
 * ```
 * raw = (40 * successRate)
 *     + (30 * latencyScore * successRate)
 *     + (15 * jitterScore  * successRate)
 *     + (15 * recencyScore * successRate)
 * healthScore = round(raw * streakPenalty).coerceIn(0, 100)
 * ```
 */
object HealthScoreCalculator {

    const val WEIGHT_SUCCESS_RATE = 40.0
    const val WEIGHT_MEDIAN_LATENCY = 30.0
    const val WEIGHT_JITTER = 15.0
    const val WEIGHT_RECENCY = 15.0

    const val BEST_LATENCY_MS = 80.0
    const val WORST_LATENCY_MS = 2500.0
    const val MAX_JITTER_MS = 600.0
    const val SINGLE_SAMPLE_JITTER_SCORE = 0.85
    const val RECENCY_HALF_LIFE_HOURS = 24.0
    const val STREAK_DECAY_BASE = 0.75

    fun calculate(
        history: List<TestResult>,
        consecutiveFailures: Int = 0,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        val qualifying = history.filter {
            it.stage != TestStage.STAGE3_SPEED &&
                it.baselinePassed &&
                (it.outcome == TestOutcomeStatus.SUCCESS || it.outcome == TestOutcomeStatus.CONFIG_DEAD)
        }
        if (qualifying.isEmpty()) return 0

        val successes = qualifying.filter { it.success && it.outcome == TestOutcomeStatus.SUCCESS }
        if (successes.isEmpty()) return 0

        val successRate = successes.size.toDouble() / qualifying.size.toDouble()
        val latencies = successes.mapNotNull { it.latencyMs?.takeIf { ms -> ms > 0 }?.toDouble() }

        val latencyScore = if (latencies.isEmpty()) {
            0.5
        } else {
            val median = computeMedian(latencies)
            scoreMedianLatency(median)
        }

        val jitterScore = when {
            latencies.isEmpty() -> 0.5
            latencies.size == 1 -> SINGLE_SAMPLE_JITTER_SCORE
            else -> scoreJitter(computeStdDev(latencies))
        }

        val latestSuccessTimestampMs = successes.maxOf { it.testedAtMs }
        val recencyScore = scoreRecency(latestSuccessTimestampMs, nowMs)

        val streakPenalty = if (consecutiveFailures > 0) {
            STREAK_DECAY_BASE.pow(consecutiveFailures.coerceAtMost(20))
        } else {
            1.0
        }

        val raw = (WEIGHT_SUCCESS_RATE * successRate) +
            (WEIGHT_MEDIAN_LATENCY * latencyScore * successRate) +
            (WEIGHT_JITTER * jitterScore * successRate) +
            (WEIGHT_RECENCY * recencyScore * successRate)

        return kotlin.math.round(raw * streakPenalty).toInt().coerceIn(0, 100)
    }

    internal fun scoreMedianLatency(medianMs: Double): Double {
        if (medianMs <= BEST_LATENCY_MS) return 1.0
        if (medianMs >= WORST_LATENCY_MS) return 0.0
        val logSpan = ln(WORST_LATENCY_MS / BEST_LATENCY_MS)
        val norm = ln(medianMs / BEST_LATENCY_MS) / logSpan
        return (1.0 - norm).coerceIn(0.0, 1.0)
    }

    internal fun scoreJitter(stdDevMs: Double): Double {
        return (1.0 - (stdDevMs / MAX_JITTER_MS)).coerceIn(0.0, 1.0)
    }

    internal fun scoreRecency(latestSuccessAtMs: Long, nowMs: Long): Double {
        val ageHours = ((nowMs - latestSuccessAtMs).coerceAtLeast(0L)) / 3_600_000.0
        return 0.5.pow(ageHours / RECENCY_HALF_LIFE_HOURS).coerceIn(0.0, 1.0)
    }

    internal fun computeMedian(values: List<Double>): Double {
        val sorted = values.sorted()
        val n = sorted.size
        return if (n % 2 == 1) {
            sorted[n / 2]
        } else {
            (sorted[n / 2 - 1] + sorted[n / 2]) / 2.0
        }
    }

    internal fun computeStdDev(values: List<Double>): Double {
        if (values.size <= 1) return 0.0
        val mean = values.average()
        val variance = values.sumOf { v ->
            val diff = v - mean
            diff * diff
        } / values.size.toDouble()
        return sqrt(variance)
    }
}
