package com.example.diagnostics

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class DiagnosticEventType {
    BATCH_TEST_STARTED,
    STAGE_1_COMPLETED,
    STAGE_2_COMPLETED,
    STAGE_3_COMPLETED,
    RESULT_PERSISTENCE_STARTED,
    AUTO_REMOVE_STARTED,
    AUTO_REMOVE_COMPLETED,
    FINAL_SUMMARY_CREATED,
    BATCH_TEST_COMPLETED,
    BATCH_TEST_FAILED,
    NATIVE_CLEANUP_STARTED,
    NATIVE_CLEANUP_COMPLETED,
    NATIVE_CLEANUP_FAILED,
    TEST_SESSION_STARTED,
    TEST_CONFIGURATION_STARTED,
    TEST_CONFIGURATION_COMPLETED,
    TEST_CONFIGURATION_FAILED,
    TEST_RESULTS_PERSISTED,
    NATIVE_TEST_INSTANCE_CREATED,
    NATIVE_TEST_INSTANCE_CLOSED,
    TEST_CLEANUP_STARTED,
    TEST_CLEANUP_COMPLETED,
    TEST_SESSION_COMPLETED,
    TEST_SESSION_CANCELLED,
    APPLICATION_LIFECYCLE_CHANGED,
    UNCAUGHT_EXCEPTION,
    PREVIOUS_PROCESS_EXIT,
    NATIVE_STDERR_CAPTURED
}

data class MemoryTelemetry(
    val jvmUsedMb: Long = 0L,
    val jvmMaxMb: Long = 0L,
    val nativeHeapAllocatedMb: Long = 0L,
    val activeProbeInstances: Int = 0,
    val effectiveConcurrency: Int = 0
)

data class DiagnosticEvent(
    val timestampMs: Long,
    val timestampIso: String,
    val type: DiagnosticEventType,
    val sessionId: String? = null,
    val configId: Long? = null,
    val stage: String? = null,
    val detail: String? = null,
    val exceptionType: String? = null,
    val sanitizedMessage: String? = null,
    val memory: MemoryTelemetry = MemoryTelemetry()
) {
    fun toLogLine(): String = buildString {
        append(timestampIso)
        append(" [")
        append(type.name)
        append("]")
        sessionId?.let { append(" session=").append(it) }
        configId?.let { append(" configId=").append(it) }
        stage?.let { append(" stage=").append(it) }
        exceptionType?.let { append(" ex=").append(it) }
        sanitizedMessage?.takeIf { it.isNotBlank() }?.let { append(" msg=").append(it) }
        detail?.takeIf { it.isNotBlank() }?.let { append(" detail=").append(it) }
        append(" mem={jvm=").append(memory.jvmUsedMb).append('/').append(memory.jvmMaxMb)
        append("MB,native=").append(memory.nativeHeapAllocatedMb)
        append("MB,probes=").append(memory.activeProbeInstances)
        append(",conc=").append(memory.effectiveConcurrency).append('}')
    }
}

data class ProcessExitSummary(
    val timestampMs: Long,
    val reason: Int,
    val reasonName: String,
    val status: Int,
    val importance: Int,
    val pssKb: Long,
    val rssKb: Long,
    val description: String
)

object DiagnosticSanitizer {
    private val proxyUriRegex = Regex(
        """(?i)\b(vless|vmess|trojan|ss|ssr|hy2|hysteria2|hysteria|tuic|wireguard|wg|ssh|socks5?|http)://[^\s"'<>]+"""
    )
    private val userInfoUrlRegex = Regex(
        """(?i)://[^/\s:@]+:[^/\s@]+@"""
    )
    private val uuidRegex = Regex(
        """\b[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}\b"""
    )
    private val keyValueSecretRegex = Regex(
        """(?i)\b(password|passwd|pass|token|secret|api_?key|private_?key|public_?key|pbk|sid|short_?id|psk|auth|credential)\s*([:=])\s*("[^"]*"|'[^']*'|[^\s,}&;]+)"""
    )
    private val bearerRegex = Regex(
        """(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+"""
    )
    private val longTokenBlobRegex = Regex(
        """\b[A-Za-z0-9+/]{40,}={0,2}\b"""
    )

    fun sanitize(raw: String?, maxLength: Int = 512): String {
        if (raw.isNullOrBlank()) return ""
        var cleaned = raw.replace('\r', ' ').replace('\n', ' ').trim()
        cleaned = proxyUriRegex.replace(cleaned, "[REDACTED_URI]")
        cleaned = userInfoUrlRegex.replace(cleaned, "://[REDACTED_CREDS]@")
        cleaned = uuidRegex.replace(cleaned, "[REDACTED_UUID]")
        cleaned = keyValueSecretRegex.replace(cleaned) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}[REDACTED]"
        }
        cleaned = bearerRegex.replace(cleaned, "Bearer [REDACTED]")
        cleaned = longTokenBlobRegex.replace(cleaned, "[REDACTED_KEY]")
        return if (cleaned.length > maxLength) {
            cleaned.take(maxLength) + "…"
        } else {
            cleaned
        }
    }

    fun formatIsoUtc(timestampMs: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return fmt.format(Date(timestampMs))
    }
}
