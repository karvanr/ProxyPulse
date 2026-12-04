package com.example.domain.testing

import com.example.domain.model.TestOutcomeStatus
import com.example.domain.model.TestResult
import com.example.domain.model.TestStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthScoreCalculatorTest {

    private val now = 1_750_000_000_000L

    @Test
    fun `empty history or all-fail returns zero`() {
        assertEquals(0, HealthScoreCalculator.calculate(emptyList(), nowMs = now))

        val allFailed = (1..5).map { i ->
            TestResult(
                configId = 1L,
                testedAtMs = now - i * 60_000L,
                stage = TestStage.STAGE2_REAL_HTTP,
                success = false,
                errorCode = "tcp_timeout",
                outcome = TestOutcomeStatus.CONFIG_DEAD,
                baselinePassed = true
            )
        }
        assertEquals(0, HealthScoreCalculator.calculate(allFailed, consecutiveFailures = 5, nowMs = now))
    }

    @Test
    fun `all-success fast and low-jitter recent results score near 100`() {
        val fastStable = listOf(80, 84, 82, 85, 81).mapIndexed { idx, latency ->
            TestResult(
                configId = 1L,
                testedAtMs = now - idx * 30_000L,
                stage = TestStage.STAGE2_REAL_HTTP,
                success = true,
                latencyMs = latency,
                outcome = TestOutcomeStatus.SUCCESS,
                baselinePassed = true
            )
        }
        val score = HealthScoreCalculator.calculate(fastStable, consecutiveFailures = 0, nowMs = now)
        assertTrue("Expected fast stable score >= 95, got $score", score >= 95)
    }

    @Test
    fun `high jitter lowers score compared to stable latencies with same median`() {
        val stable = listOf(150, 152, 148, 151, 149).mapIndexed { idx, latency ->
            TestResult(
                configId = 1L,
                testedAtMs = now - idx * 60_000L,
                stage = TestStage.STAGE2_REAL_HTTP,
                success = true,
                latencyMs = latency,
                outcome = TestOutcomeStatus.SUCCESS,
                baselinePassed = true
            )
        }
        val jittery = listOf(150, 40, 1100, 1400, 50).mapIndexed { idx, latency ->
            TestResult(
                configId = 1L,
                testedAtMs = now - idx * 60_000L,
                stage = TestStage.STAGE2_REAL_HTTP,
                success = true,
                latencyMs = latency,
                outcome = TestOutcomeStatus.SUCCESS,
                baselinePassed = true
            )
        }
        val stableScore = HealthScoreCalculator.calculate(stable, nowMs = now)
        val jitteryScore = HealthScoreCalculator.calculate(jittery, nowMs = now)
        assertTrue(
            "Expected stable ($stableScore) > jittery ($jitteryScore)",
            stableScore > jitteryScore + 8
        )
    }

    @Test
    fun `stale results decay recency score over time`() {
        val fresh = listOf(
            TestResult(
                configId = 1L,
                testedAtMs = now - 5 * 60_000L,
                stage = TestStage.STAGE2_REAL_HTTP,
                success = true,
                latencyMs = 100,
                outcome = TestOutcomeStatus.SUCCESS,
                baselinePassed = true
            )
        )
        val weekOld = listOf(
            TestResult(
                configId = 1L,
                testedAtMs = now - 7L * 24L * 3_600_000L,
                stage = TestStage.STAGE2_REAL_HTTP,
                success = true,
                latencyMs = 100,
                outcome = TestOutcomeStatus.SUCCESS,
                baselinePassed = true
            )
        )

        val freshScore = HealthScoreCalculator.calculate(fresh, nowMs = now)
        val staleScore = HealthScoreCalculator.calculate(weekOld, nowMs = now)
        assertTrue("Expected fresh ($freshScore) > stale ($staleScore)", freshScore > staleScore + 10)
    }

    @Test
    fun `baseline-failed outage entries are excluded from score penalty`() {
        val mixed = listOf(
            TestResult(
                configId = 1L,
                testedAtMs = now - 10_000L,
                stage = TestStage.STAGE2_REAL_HTTP,
                success = false,
                outcome = TestOutcomeStatus.NO_NETWORK,
                baselinePassed = false
            ),
            TestResult(
                configId = 1L,
                testedAtMs = now - 20_000L,
                stage = TestStage.STAGE2_REAL_HTTP,
                success = false,
                outcome = TestOutcomeStatus.CORE_UNAVAILABLE,
                baselinePassed = false
            ),
            TestResult(
                configId = 1L,
                testedAtMs = now - 30_000L,
                stage = TestStage.STAGE2_REAL_HTTP,
                success = true,
                latencyMs = 95,
                outcome = TestOutcomeStatus.SUCCESS,
                baselinePassed = true
            )
        )

        val score = HealthScoreCalculator.calculate(mixed, consecutiveFailures = 0, nowMs = now)
        assertTrue("Outage results must not penalize health score (got $score)", score >= 90)
    }

    @Test
    fun `STAGE3_SPEED entries are excluded from successRate and score`() {
        val stage2Only = listOf(
            TestResult(
                configId = 1L,
                testedAtMs = now - 20_000L,
                stage = TestStage.STAGE2_REAL_HTTP,
                success = true,
                latencyMs = 120,
                outcome = TestOutcomeStatus.SUCCESS,
                baselinePassed = true
            ),
            TestResult(
                configId = 1L,
                testedAtMs = now - 10_000L,
                stage = TestStage.STAGE2_REAL_HTTP,
                success = false,
                errorCode = "tcp_timeout",
                outcome = TestOutcomeStatus.CONFIG_DEAD,
                baselinePassed = true
            )
        )
        val withStage3Rows = stage2Only + listOf(
            TestResult(
                configId = 1L,
                testedAtMs = now - 5_000L,
                stage = TestStage.STAGE3_SPEED,
                success = true,
                latencyMs = 120,
                downloadSpeedMbps = 80.0,
                outcome = TestOutcomeStatus.SUCCESS,
                baselinePassed = true
            ),
            TestResult(
                configId = 1L,
                testedAtMs = now - 4_000L,
                stage = TestStage.STAGE3_SPEED,
                success = true,
                latencyMs = 120,
                downloadSpeedMbps = 95.0,
                outcome = TestOutcomeStatus.SUCCESS,
                baselinePassed = true
            )
        )

        val baseScore = HealthScoreCalculator.calculate(stage2Only, consecutiveFailures = 1, nowMs = now)
        val withSpeedScore = HealthScoreCalculator.calculate(withStage3Rows, consecutiveFailures = 1, nowMs = now)
        assertEquals(
            "STAGE3_SPEED rows must not inflate successRate or alter health score",
            baseScore,
            withSpeedScore
        )
    }

    @Test
    fun `recency uses latest SUCCESS timestamp rather than latest failure timestamp`() {
        val sevenDaysAgo = now - 7L * 24L * 3_600_000L
        val weekOldSuccessOnly = listOf(
            TestResult(
                configId = 1L,
                testedAtMs = sevenDaysAgo,
                stage = TestStage.STAGE2_REAL_HTTP,
                success = true,
                latencyMs = 100,
                outcome = TestOutcomeStatus.SUCCESS,
                baselinePassed = true
            ),
            TestResult(
                configId = 1L,
                testedAtMs = sevenDaysAgo - 60_000L,
                stage = TestStage.STAGE2_REAL_HTTP,
                success = false,
                errorCode = "tcp_timeout",
                outcome = TestOutcomeStatus.CONFIG_DEAD,
                baselinePassed = true
            )
        )
        val withRecentFailure = listOf(
            TestResult(
                configId = 1L,
                testedAtMs = sevenDaysAgo,
                stage = TestStage.STAGE2_REAL_HTTP,
                success = true,
                latencyMs = 100,
                outcome = TestOutcomeStatus.SUCCESS,
                baselinePassed = true
            ),
            TestResult(
                configId = 1L,
                testedAtMs = now - 1_000L,
                stage = TestStage.STAGE2_REAL_HTTP,
                success = false,
                errorCode = "tcp_timeout",
                outcome = TestOutcomeStatus.CONFIG_DEAD,
                baselinePassed = true
            )
        )

        // Both histories have identical 50% successRate, same single latency 100ms, same 7-day-old SUCCESS.
        // A recent failure must NOT refresh recencyScore to 1.0.
        val scoreOldFailure = HealthScoreCalculator.calculate(weekOldSuccessOnly, consecutiveFailures = 0, nowMs = now)
        val scoreRecentFailure = HealthScoreCalculator.calculate(withRecentFailure, consecutiveFailures = 0, nowMs = now)
        assertEquals(
            "Recent CONFIG_DEAD failure must not refresh recency score",
            scoreOldFailure,
            scoreRecentFailure
        )
    }
}
