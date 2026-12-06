package com.example.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class DiagnosticLoggerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `DiagnosticSanitizer redacts proxy URIs, credentials, UUIDs, secrets, Bearer tokens, and key blobs`() {
        val raw = buildString {
            append("Failed config vless://11111111-2222-3333-4444-555555555555@198.51.100.10:443?type=ws&pbk=abcdef123456#SecretNode ")
            append("sub=https://alice:supersecret@mirror.example.org/sub.txt ")
            append("trojan://mypass@1.2.3.4:443 ")
            append("password=topsecret123 token=\"tok_9876\" api_key=key-xyz ")
            append("Authorization: Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.payload.sig ")
            append("blob=ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/==")
        }

        val sanitized = DiagnosticSanitizer.sanitize(raw, maxLength = 2000)

        assertFalse("Must redact vless URI", sanitized.contains("vless://"))
        assertFalse("Must redact trojan URI", sanitized.contains("trojan://"))
        assertFalse("Must redact UUID", sanitized.contains("11111111-2222-3333-4444-555555555555"))
        assertFalse("Must redact basic auth credentials", sanitized.contains("alice:supersecret"))
        assertFalse("Must redact password", sanitized.contains("topsecret123"))
        assertFalse("Must redact token", sanitized.contains("tok_9876"))
        assertFalse("Must redact api_key", sanitized.contains("key-xyz"))
        assertFalse("Must redact bearer token", sanitized.contains("eyJhbGci"))
        assertFalse("Must redact base64 key blob", sanitized.contains("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"))
        assertTrue(sanitized.contains("[REDACTED_URI]"))
        assertTrue(sanitized.contains("[REDACTED]"))
        assertTrue(sanitized.contains("Bearer [REDACTED]"))
        assertTrue(sanitized.contains("[REDACTED_KEY]"))
    }

    @Test
    fun `logThrowableWithStackTrace persists sanitized stack trace and never leaks URI or password`() {
        val diagDir = tempFolder.newFolder("diag_trace")
        val logger = DiagnosticLogger(diagDir, clockMs = { 1_750_000_000_000L })

        val ex = IllegalStateException(
            "SQLite write failed while testing vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@198.51.100.5:443 password=mysecret"
        )
        val event = logger.logThrowableWithStackTrace(
            type = DiagnosticEventType.BATCH_TEST_FAILED,
            throwable = ex,
            sessionId = "run-42",
            stage = "TestingEngine.runTestsFlow",
            flushImmediately = true
        )

        assertEquals(DiagnosticEventType.BATCH_TEST_FAILED, event.type)
        assertFalse(event.sanitizedMessage.orEmpty().contains("vless://"))
        assertFalse(event.sanitizedMessage.orEmpty().contains("aaaaaaaa-bbbb"))
        assertFalse(event.sanitizedMessage.orEmpty().contains("mysecret"))
        assertTrue(event.detail.orEmpty().contains("DiagnosticLoggerTest"))

        val lines = logger.readPersistedLogLines()
        assertEquals(1, lines.size)
        assertTrue(lines.single().contains("[BATCH_TEST_FAILED]"))
        assertFalse(lines.single().contains("aaaaaaaa-bbbb"))
    }

    @Test
    fun `installGlobalExceptionHandler records uncaught exception cleanly and chains once to prior handler`() {
        val diagDir = tempFolder.newFolder("diag_uncaught")
        val logger = DiagnosticLogger(diagDir, clockMs = { 1_750_000_000_123L })

        val priorCalls = AtomicInteger(0)
        var capturedThread: Thread? = null
        var capturedThrowable: Throwable? = null
        val originalDefault = Thread.getDefaultUncaughtExceptionHandler()
        val priorHandler = Thread.UncaughtExceptionHandler { t, e ->
            priorCalls.incrementAndGet()
            capturedThread = t
            capturedThrowable = e
        }

        try {
            Thread.setDefaultUncaughtExceptionHandler(priorHandler)
            logger.installGlobalExceptionHandler()
            // Calling a second time is idempotent and must NOT wrap itself
            logger.installGlobalExceptionHandler()

            val installed = Thread.getDefaultUncaughtExceptionHandler()
            assertNotNull(installed)

            val boom = RuntimeException("Crash with trojan://secret@1.1.1.1:443#Node")
            installed!!.uncaughtException(Thread.currentThread(), boom)

            assertEquals(1, priorCalls.get())
            assertSame(Thread.currentThread(), capturedThread)
            assertSame(boom, capturedThrowable)

            val persistedLines = logger.readPersistedLogLines()
            assertTrue(persistedLines.any { it.contains("[UNCAUGHT_EXCEPTION]") })
            assertTrue(persistedLines.none { it.contains("trojan://") || it.contains("secret@") })

            val crashFile = File(diagDir, "last_uncaught_crash.txt")
            assertTrue(crashFile.exists())
            val crashText = crashFile.readText()
            assertTrue(crashText.contains("RuntimeException"))
            assertFalse(crashText.contains("trojan://"))
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(originalDefault)
        }
    }

    @Test
    fun `exportDiagnosticsFile creates report file and clearDiagnostics wipes events and log files`() {
        val diagDir = tempFolder.newFolder("diag_export")
        val cacheDir = tempFolder.newFolder("diag_cache")
        val logger = DiagnosticLogger(diagDir, clockMs = { 1_750_000_000_500L })

        logger.logEvent(
            type = DiagnosticEventType.BATCH_TEST_STARTED,
            sessionId = "run-9",
            detail = "candidates=10",
            flushImmediately = true
        )
        val exported = logger.exportDiagnosticsFile(cacheDir)
        assertTrue(exported.exists())
        val content = exported.readText()
        assertTrue(content.contains("=== ProxyPulse Diagnostic Report ==="))
        assertTrue(content.contains("BATCH_TEST_STARTED"))

        logger.clearDiagnostics()
        assertTrue(logger.recentEvents.value.isEmpty())
        assertTrue(logger.readPersistedLogLines().isEmpty())
    }
}
