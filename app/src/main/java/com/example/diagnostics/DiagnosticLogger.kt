package com.example.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.util.Log
import com.example.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.io.PrintWriter
import java.io.StringWriter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persistent, bounded, strictly-sanitized diagnostic logger for diagnosing testing-engine,
 * native `libbox`, coroutine, and process lifecycle failures without exposing user credentials.
 */
@Singleton
class DiagnosticLogger(
    private val diagnosticsDir: File,
    private val context: Context? = null,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {

    @Inject
    constructor(
        @ApplicationContext context: Context
    ) : this(
        diagnosticsDir = File(context.filesDir, DIAGNOSTICS_DIR_NAME),
        context = context
    )

    private val lock = Any()
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "ProxyPulse-DiagIO").apply { isDaemon = true }
    }
    private val inMemoryEvents = ArrayDeque<DiagnosticEvent>(MAX_IN_MEMORY_EVENTS)
    private val exitSummaries = ArrayList<ProcessExitSummary>(8)
    private val exceptionHandlerInstalled = AtomicBoolean(false)

    private val activeProbeInstances = AtomicInteger(0)
    private val effectiveConcurrency = AtomicInteger(0)

    private val _recentEvents = MutableStateFlow<List<DiagnosticEvent>>(emptyList())
    val recentEvents: StateFlow<List<DiagnosticEvent>> = _recentEvents.asStateFlow()

    private val _previousProcessExits = MutableStateFlow<List<ProcessExitSummary>>(emptyList())
    val previousProcessExits: StateFlow<List<ProcessExitSummary>> = _previousProcessExits.asStateFlow()

    private val logFile: File
        get() = File(diagnosticsDir, LOG_FILE_NAME)

    private val rotatedLogFile: File
        get() = File(diagnosticsDir, ROTATED_LOG_FILE_NAME)

    private val stderrFile: File
        get() = File(diagnosticsDir, STDERR_FILE_NAME)

    private val lastExitTimestampFile: File
        get() = File(diagnosticsDir, LAST_EXIT_TS_FILE_NAME)

    private val lastUncaughtCrashFile: File
        get() = File(diagnosticsDir, LAST_CRASH_FILE_NAME)

    init {
        runCatching { diagnosticsDir.mkdirs() }
        trimStderrFileIfOversized()
    }

    fun libboxStderrFilePath(): String {
        runCatching { diagnosticsDir.mkdirs() }
        trimStderrFileIfOversized()
        return stderrFile.absolutePath
    }

    fun setEffectiveConcurrency(concurrency: Int) {
        effectiveConcurrency.set(concurrency.coerceAtLeast(0))
    }

    fun onNativeProbeCreated(): Int = activeProbeInstances.incrementAndGet()

    fun onNativeProbeClosed(): Int {
        while (true) {
            val cur = activeProbeInstances.get()
            if (cur <= 0) return 0
            if (activeProbeInstances.compareAndSet(cur, cur - 1)) {
                return cur - 1
            }
        }
    }

    fun captureMemoryTelemetry(): MemoryTelemetry {
        val rt = Runtime.getRuntime()
        val maxMb = (rt.maxMemory() / BYTES_PER_MB).coerceAtLeast(1L)
        val usedMb = ((rt.totalMemory() - rt.freeMemory()).coerceAtLeast(0L) / BYTES_PER_MB)
        val nativeMb = runCatching {
            (Debug.getNativeHeapAllocatedSize().coerceAtLeast(0L) / BYTES_PER_MB)
        }.getOrDefault(0L)
        return MemoryTelemetry(
            jvmUsedMb = usedMb,
            jvmMaxMb = maxMb,
            nativeHeapAllocatedMb = nativeMb,
            activeProbeInstances = activeProbeInstances.get(),
            effectiveConcurrency = effectiveConcurrency.get()
        )
    }

    fun logEvent(
        type: DiagnosticEventType,
        sessionId: String? = null,
        configId: Long? = null,
        stage: String? = null,
        detail: String? = null,
        exceptionType: String? = null,
        message: String? = null,
        flushImmediately: Boolean = false
    ): DiagnosticEvent {
        val now = clockMs()
        val event = DiagnosticEvent(
            timestampMs = now,
            timestampIso = DiagnosticSanitizer.formatIsoUtc(now),
            type = type,
            sessionId = sessionId?.let { DiagnosticSanitizer.sanitize(it, 64) },
            configId = configId,
            stage = stage?.let { DiagnosticSanitizer.sanitize(it, 48) },
            detail = detail?.let { DiagnosticSanitizer.sanitize(it, 320) },
            exceptionType = exceptionType?.let { DiagnosticSanitizer.sanitize(it, 120) },
            sanitizedMessage = message?.let { DiagnosticSanitizer.sanitize(it, 320) },
            memory = captureMemoryTelemetry()
        )

        synchronized(lock) {
            if (inMemoryEvents.size >= MAX_IN_MEMORY_EVENTS) {
                inMemoryEvents.removeFirst()
            }
            inMemoryEvents.addLast(event)
            _recentEvents.value = inMemoryEvents.toList()
        }

        val line = event.toLogLine()
        if (flushImmediately) {
            appendLineBlocking(line)
        } else {
            runCatching {
                ioExecutor.execute { appendLineBlocking(line) }
            }.onFailure {
                appendLineBlocking(line)
            }
        }
        return event
    }

    fun logFailure(
        type: DiagnosticEventType,
        throwable: Throwable?,
        sessionId: String? = null,
        configId: Long? = null,
        stage: String? = null,
        detail: String? = null,
        flushImmediately: Boolean = false
    ): DiagnosticEvent {
        return logEvent(
            type = type,
            sessionId = sessionId,
            configId = configId,
            stage = stage,
            detail = detail,
            exceptionType = throwable?.javaClass?.name,
            message = throwable?.message,
            flushImmediately = flushImmediately
        )
    }

    fun logThrowableWithStackTrace(
        type: DiagnosticEventType,
        throwable: Throwable,
        sessionId: String? = null,
        configId: Long? = null,
        stage: String? = null,
        flushImmediately: Boolean = true
    ): DiagnosticEvent {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val sanitizedTrace = sw.toString()
            .lineSequence()
            .take(18)
            .map { DiagnosticSanitizer.sanitize(it, 240) }
            .joinToString(" | ")
        safeLogE(stage ?: TAG, DiagnosticSanitizer.sanitize("${throwable::class.java.name}: ${throwable.message}\n$sanitizedTrace", 1024))
        return logEvent(
            type = type,
            sessionId = sessionId,
            configId = configId,
            stage = stage,
            detail = sanitizedTrace,
            exceptionType = throwable.javaClass.name,
            message = throwable.message,
            flushImmediately = flushImmediately
        )
    }

    /**
     * Installs an uncaught exception handler that persists a strictly-sanitized crash trace before
     * chaining to the previously registered handler. Never swallows crashes or exits the process.
     */
    fun installGlobalExceptionHandler() {
        if (!exceptionHandlerInstalled.compareAndSet(false, true)) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        lateinit var handler: Thread.UncaughtExceptionHandler
        handler = Thread.UncaughtExceptionHandler { thread, throwable ->
            runCatching {
                recordUncaughtExceptionSync(thread.name, throwable)
            }
            if (previous != null && previous !== handler) {
                previous.uncaughtException(thread, throwable)
            }
        }
        Thread.setDefaultUncaughtExceptionHandler(handler)
    }

    internal fun recordUncaughtExceptionSync(threadName: String, throwable: Throwable) {
        val sw = StringWriter()
        throwable.printStackTrace(PrintWriter(sw))
        val sanitizedTrace = sw.toString()
            .lineSequence()
            .take(18)
            .map { DiagnosticSanitizer.sanitize(it, 260) }
            .joinToString("\n")
        val event = logEvent(
            type = DiagnosticEventType.UNCAUGHT_EXCEPTION,
            stage = threadName,
            detail = sanitizedTrace,
            exceptionType = throwable.javaClass.name,
            message = throwable.message,
            flushImmediately = true
        )
        runCatching {
            diagnosticsDir.mkdirs()
            lastUncaughtCrashFile.writeText(
                buildString {
                    appendLine(event.toLogLine())
                    appendLine(sanitizedTrace)
                }
            )
        }
    }

    /**
     * Inspects Android 11+ (`ApplicationExitInfo`) historical exit reasons to capture native
     * crashes (`REASON_CRASH_NATIVE`), low-memory kills (`REASON_LOW_MEMORY`), ANRs, or uncaught crashes
     * from previous runs.
     */
    fun recordPreviousProcessExitReasons(): List<ProcessExitSummary> {
        val ctx = context ?: return emptyList()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        val summaries = runCatching {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return emptyList()
            val reasons = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 5)
            val mapped = reasons.map { info ->
                ProcessExitSummary(
                    timestampMs = info.timestamp,
                    reason = info.reason,
                    reasonName = exitReasonName(info.reason),
                    status = info.status,
                    importance = info.importance,
                    pssKb = info.pss,
                    rssKb = info.rss,
                    description = DiagnosticSanitizer.sanitize(info.description, 240)
                )
            }
            val lastSeenTs = runCatching {
                if (lastExitTimestampFile.exists()) lastExitTimestampFile.readText().trim().toLong() else 0L
            }.getOrDefault(0L)
            val maxSeen = mapped.maxOfOrNull { it.timestampMs } ?: lastSeenTs
            mapped.filter { it.timestampMs > lastSeenTs }.sortedBy { it.timestampMs }.forEach { exit ->
                logEvent(
                    type = DiagnosticEventType.PREVIOUS_PROCESS_EXIT,
                    stage = exit.reasonName,
                    detail = "status=${exit.status} imp=${exit.importance} pssKb=${exit.pssKb} rssKb=${exit.rssKb} ${exit.description}".trim(),
                    flushImmediately = true
                )
            }
            if (maxSeen > lastSeenTs) {
                diagnosticsDir.mkdirs()
                lastExitTimestampFile.writeText(maxSeen.toString())
            }
            synchronized(lock) {
                exitSummaries.clear()
                exitSummaries.addAll(mapped)
                _previousProcessExits.value = mapped
            }
            mapped
        }.getOrElse { err ->
            safeLogW("Failed to inspect ApplicationExitInfo: ${err.message}")
            emptyList()
        }
        return summaries
    }

    fun readPersistedLogLines(maxLines: Int = 250): List<String> {
        flushAsyncWrites()
        val combined = mutableListOf<String>()
        synchronized(lock) {
            if (rotatedLogFile.exists()) {
                runCatching { combined.addAll(rotatedLogFile.readLines()) }
            }
            if (logFile.exists()) {
                runCatching { combined.addAll(logFile.readLines()) }
            }
        }
        return if (combined.size <= maxLines) combined else combined.takeLast(maxLines)
    }

    fun readSanitizedStderrTail(maxLines: Int = 80): List<String> {
        synchronized(lock) {
            if (!stderrFile.exists()) return emptyList()
            val lines = runCatching { stderrFile.readLines() }.getOrDefault(emptyList())
            val tail = if (lines.size <= maxLines) lines else lines.takeLast(maxLines)
            return tail
                .map { DiagnosticSanitizer.sanitize(it, 300) }
                .filter { it.isNotBlank() }
        }
    }

    fun buildSanitizedDiagnosticReport(): String {
        val mem = captureMemoryTelemetry()
        val exits = _previousProcessExits.value
        val logLines = readPersistedLogLines(maxLines = 250)
        val stderrLines = readSanitizedStderrTail(maxLines = 80)
        val lastCrash = synchronized(lock) {
            if (lastUncaughtCrashFile.exists()) {
                runCatching { lastUncaughtCrashFile.readText() }.getOrDefault("")
            } else ""
        }

        return buildString {
            appendLine("=== ProxyPulse Diagnostic Report ===")
            appendLine("GeneratedUTC: ${DiagnosticSanitizer.formatIsoUtc(clockMs())}")
            appendLine("AppVersion: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} | Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine(
                "Memory: JVM=${mem.jvmUsedMb}/${mem.jvmMaxMb}MB | Native=${mem.nativeHeapAllocatedMb}MB | ActiveProbes=${mem.activeProbeInstances} | EffectiveConcurrency=${mem.effectiveConcurrency}"
            )
            appendLine()
            appendLine("=== Historical Process Exit Info (API 30+) ===")
            if (exits.isEmpty()) {
                appendLine("(none recorded)")
            } else {
                exits.forEach { exit ->
                    appendLine(
                        "${DiagnosticSanitizer.formatIsoUtc(exit.timestampMs)} reason=${exit.reasonName}(${exit.reason}) status=${exit.status} pss=${exit.pssKb}KB rss=${exit.rssKb}KB desc=${exit.description}"
                    )
                }
            }
            appendLine()
            if (lastCrash.isNotBlank()) {
                appendLine("=== Last Uncaught Exception ===")
                appendLine(DiagnosticSanitizer.sanitize(lastCrash, 4096))
                appendLine()
            }
            appendLine("=== Native libbox stderr (Sanitized Tail) ===")
            if (stderrLines.isEmpty()) {
                appendLine("(empty)")
            } else {
                stderrLines.forEach { appendLine(it) }
            }
            appendLine()
            appendLine("=== Diagnostic Events (${logLines.size}) ===")
            if (logLines.isEmpty()) {
                appendLine("(no events recorded)")
            } else {
                logLines.forEach { appendLine(it) }
            }
        }
    }

    fun exportDiagnosticsFile(cacheDir: File): File {
        val exportDir = File(cacheDir, EXPORT_SUBDIR_NAME).apply { mkdirs() }
        // Retain at most 2 previous exports so cache stays clean
        exportDir.listFiles()
            ?.sortedByDescending { it.lastModified() }
            ?.drop(2)
            ?.forEach { runCatching { it.delete() } }

        val target = File(exportDir, "proxypulse-diagnostics-${clockMs()}.txt")
        target.writeText(buildSanitizedDiagnosticReport())
        return target
    }

    fun clearDiagnostics() {
        flushAsyncWrites()
        synchronized(lock) {
            inMemoryEvents.clear()
            _recentEvents.value = emptyList()
            runCatching { logFile.delete() }
            runCatching { rotatedLogFile.delete() }
            runCatching { lastUncaughtCrashFile.delete() }
            runCatching {
                if (stderrFile.exists()) {
                    stderrFile.writeText("")
                }
            }
        }
    }

    internal fun flushAsyncWrites() {
        runCatching {
            ioExecutor.submit {}.get(2, TimeUnit.SECONDS)
        }
    }

    private fun appendLineBlocking(line: String) {
        synchronized(lock) {
            runCatching {
                diagnosticsDir.mkdirs()
                if (logFile.exists() && logFile.length() >= MAX_LOG_FILE_BYTES) {
                    if (rotatedLogFile.exists()) rotatedLogFile.delete()
                    logFile.renameTo(rotatedLogFile)
                }
                FileOutputStream(logFile, true).bufferedWriter().use { writer ->
                    writer.write(line)
                    writer.newLine()
                }
            }
        }
    }

    private fun trimStderrFileIfOversized() {
        synchronized(lock) {
            runCatching {
                if (stderrFile.exists() && stderrFile.length() > MAX_STDERR_FILE_BYTES) {
                    val tail = stderrFile.readLines().takeLast(120).joinToString("\n")
                    stderrFile.writeText(if (tail.isEmpty()) "" else "$tail\n")
                }
            }
        }
    }

    private fun safeLogW(msg: String) {
        try {
            Log.w(TAG, msg)
        } catch (_: RuntimeException) {
            // Ignored in plain JVM unit tests
        }
    }

    private fun safeLogE(tag: String, msg: String) {
        try {
            Log.e(tag, msg)
        } catch (_: RuntimeException) {
            // Ignored in plain JVM unit tests
        }
    }

    companion object {
        private const val TAG = "ProxyPulseDiag"
        private const val DIAGNOSTICS_DIR_NAME = "diagnostics"
        private const val EXPORT_SUBDIR_NAME = "diagnostic_exports"
        private const val LOG_FILE_NAME = "proxypulse_diagnostics.log"
        private const val ROTATED_LOG_FILE_NAME = "proxypulse_diagnostics.prev.log"
        private const val STDERR_FILE_NAME = "libbox_stderr.log"
        private const val LAST_EXIT_TS_FILE_NAME = "last_exit_ts.txt"
        private const val LAST_CRASH_FILE_NAME = "last_uncaught_crash.txt"
        private const val MAX_IN_MEMORY_EVENTS = 250
        private const val MAX_LOG_FILE_BYTES = 512L * 1024L
        private const val MAX_STDERR_FILE_BYTES = 256L * 1024L
        private const val BYTES_PER_MB = 1024L * 1024L

        fun exitReasonName(reason: Int): String = when (reason) {
            1 -> "EXIT_SELF"
            2 -> "SIGNALED"
            3 -> "LOW_MEMORY"
            4 -> "CRASH"
            5 -> "CRASH_NATIVE"
            6 -> "ANR"
            7 -> "INITIALIZATION_FAILURE"
            8 -> "PERMISSION_CHANGE"
            9 -> "EXCESSIVE_RESOURCE_USAGE"
            10 -> "USER_REQUESTED"
            11 -> "USER_STOPPED"
            12 -> "DEPENDENCY_DIED"
            13 -> "OTHER"
            else -> "UNKNOWN($reason)"
        }
    }
}
