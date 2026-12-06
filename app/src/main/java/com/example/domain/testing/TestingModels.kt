package com.example.domain.testing

import com.example.domain.model.TestOutcomeStatus
import com.example.domain.model.TestStage
import com.example.domain.model.VerificationStatus

enum class TestErrorReason(val code: String) {
    NONE("none"),
    NO_NETWORK("no_network"),
    CORE_UNAVAILABLE("core_unavailable"),
    DNS_FAILED("dns_failed"),
    TCP_TIMEOUT("tcp_timeout"),
    TCP_REFUSED("tcp_refused"),
    TLS_HANDSHAKE_FAILED("tls_handshake_failed"),
    CONFIG_INVALID("config_invalid"),
    CORE_START_FAILED("core_start_failed"),
    HTTP_PROBE_FAILED("http_probe_failed"),
    HTTP_STATUS_UNEXPECTED("http_status_unexpected"),
    SPEED_TEST_FAILED("speed_test_failed"),
    CANCELLED("cancelled")
}

enum class TestRunAbortReason {
    NO_NETWORK,
    CORE_UNAVAILABLE,
    NO_CONFIGS_TO_TEST,
    OUTAGE_GUARD
}

data class ConfigTestOutcome(
    val configId: Long,
    val configRemark: String,
    val stage: TestStage,
    val status: TestOutcomeStatus,
    val errorReason: TestErrorReason = TestErrorReason.NONE,
    val latencyMs: Int? = null,
    val downloadSpeedMbps: Double? = null,
    val uploadSpeedMbps: Double? = null,
    val packetLossPercent: Double? = null,
    val verificationStatus: VerificationStatus? = null,
    val healthScore: Int = 0,
    val baselinePassed: Boolean = true,
    val testedAtMs: Long = System.currentTimeMillis()
) {
    val isSuccess: Boolean get() = status == TestOutcomeStatus.SUCCESS
}

data class TestRunOptions(
    val configIds: List<Long>? = null,
    val runStage3SpeedTest: Boolean = true,
    val runUploadSpeedTest: Boolean = true,
    val speedTestTopN: Int? = null,
    val concurrencyOverride: Int? = null,
    val stage1TimeoutMs: Int = 2_500,
    val stage2TimeoutMs: Int = 5_500,
    val speedTestTimeoutMs: Int = 8_000,
    val autoRemoveFailureThreshold: Int? = null,
    val maxDurationMs: Long? = null,
    val prioritizeForBackground: Boolean = false
)

data class TestRunSummary(
    val abortedReason: TestRunAbortReason? = null,
    val baselineNetworkPassed: Boolean,
    val coreAvailable: Boolean,
    val totalCandidates: Int,
    val stage1PassedCount: Int = 0,
    val stage2PassedCount: Int = 0,
    val stage3TestedCount: Int = 0,
    val failedCount: Int = 0,
    val autoRemovedCount: Int = 0,
    val outageGuardTriggered: Boolean = false,
    val bestConfigId: Long? = null,
    val bestConfigRemark: String? = null,
    val bestLatencyMs: Int? = null,
    val durationMs: Long = 0L,
    val outcomes: List<ConfigTestOutcome> = emptyList()
)

sealed interface TestProgress {
    data object Idle : TestProgress
    data object CheckingBaseline : TestProgress
    data class Aborted(
        val reason: TestRunAbortReason,
        val summary: TestRunSummary
    ) : TestProgress

    data class Running(
        val stage: TestStage,
        val completedInStage: Int,
        val totalInStage: Int,
        val passedCount: Int,
        val failedCount: Int,
        val currentRemark: String,
        val latestOutcome: ConfigTestOutcome? = null,
        val isPaused: Boolean = false
    ) : TestProgress

    data class Completed(val summary: TestRunSummary) : TestProgress

    data class Failed(
        val errorMessage: String,
        val partialOutcomes: List<ConfigTestOutcome> = emptyList(),
        val summary: TestRunSummary? = null
    ) : TestProgress
}
