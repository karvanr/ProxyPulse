package com.example.data.testing

import com.example.core.proxy.LocalProxyHandle
import com.example.core.proxy.ProxyCore
import com.example.core.proxy.ProxyCoreErrorKind
import com.example.core.proxy.ProxyCoreException
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.preferences.UserSettings
import com.example.diagnostics.DiagnosticEventType
import com.example.diagnostics.DiagnosticLogger
import com.example.domain.model.ProxyConfig
import com.example.domain.testing.TestErrorReason
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * Allocates unique loopback TCP ports for concurrent local sing-box test probes so parallel
 * coroutines never bind the same port simultaneously.
 */
@Singleton
class LocalPortAllocator @Inject constructor() {
    private val inUse = HashSet<Int>()

    @Synchronized
    fun acquire(): Int {
        repeat(20) {
            val port = runCatching {
                ServerSocket(0).use { it.localPort }
            }.getOrNull()
            if (port != null && inUse.add(port)) {
                return port
            }
        }
        error("Unable to allocate unique local loopback port for proxy probe")
    }

    @Synchronized
    fun release(port: Int) {
        inUse.remove(port)
    }
}

sealed interface HttpProbeAttemptResult {
    data class Success(val latencyMs: Int) : HttpProbeAttemptResult
    data class Failure(val reason: TestErrorReason) : HttpProbeAttemptResult
}

sealed interface SpeedProbeAttemptResult {
    data class Success(val mbps: Double) : SpeedProbeAttemptResult
    data class Failure(val reason: TestErrorReason) : SpeedProbeAttemptResult
}

data class Stage3SpeedBundleResult(
    val downloadMbps: Double?,
    val uploadMbps: Double?,
    val errorReason: TestErrorReason = TestErrorReason.NONE
)

interface ProxiedHttpProbeTransport {
    suspend fun probeGenerate204(
        handle: LocalProxyHandle,
        url: String,
        timeoutMs: Int
    ): HttpProbeAttemptResult

    suspend fun downloadSpeedTest(
        handle: LocalProxyHandle,
        url: String,
        timeoutMs: Int,
        maxBytes: Long
    ): SpeedProbeAttemptResult

    suspend fun uploadSpeedTest(
        handle: LocalProxyHandle,
        url: String,
        timeoutMs: Int,
        uploadBytes: Int
    ): SpeedProbeAttemptResult = SpeedProbeAttemptResult.Failure(TestErrorReason.SPEED_TEST_FAILED)
}

@Singleton
class DefaultOkHttpProxiedProbeTransport @Inject constructor(
    private val baseOkHttpClient: OkHttpClient
) : ProxiedHttpProbeTransport {

    override suspend fun probeGenerate204(
        handle: LocalProxyHandle,
        url: String,
        timeoutMs: Int
    ): HttpProbeAttemptResult = withContext(Dispatchers.IO) {
        val socksProxy = Proxy(
            Proxy.Type.SOCKS,
            InetSocketAddress(handle.listenHost, handle.socksPort)
        )
        val ephemeralPool = ConnectionPool(0, 1, TimeUnit.MILLISECONDS)
        // Strict HTTP 204 probe with NO redirects (3xx = captive portal / failure) and isolated pool.
        val proxiedClient = baseOkHttpClient.newBuilder()
            .apply { interceptors().clear() }
            .connectionPool(ephemeralPool)
            .followRedirects(false)
            .followSslRedirects(false)
            .proxy(socksProxy)
            .connectTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .build()

        val request = Request.Builder()
            .url(url)
            .header("Cache-Control", "no-cache")
            .build()

        val startNs = System.nanoTime()
        try {
            executeCancellableCall(
                call = proxiedClient.newCall(request),
                onResponse = { response ->
                    val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)
                    if (response.code == 204) {
                        HttpProbeAttemptResult.Success(elapsedMs)
                    } else {
                        HttpProbeAttemptResult.Failure(TestErrorReason.HTTP_STATUS_UNEXPECTED)
                    }
                },
                onError = { error ->
                    when (error) {
                        is SocketTimeoutException -> HttpProbeAttemptResult.Failure(TestErrorReason.TCP_TIMEOUT)
                        else -> HttpProbeAttemptResult.Failure(TestErrorReason.HTTP_PROBE_FAILED)
                    }
                }
            )
        } finally {
            runCatching { ephemeralPool.evictAll() }
        }
    }

    override suspend fun downloadSpeedTest(
        handle: LocalProxyHandle,
        url: String,
        timeoutMs: Int,
        maxBytes: Long
    ): SpeedProbeAttemptResult = withContext(Dispatchers.IO) {
        val socksProxy = Proxy(
            Proxy.Type.SOCKS,
            InetSocketAddress(handle.listenHost, handle.socksPort)
        )
        val ephemeralPool = ConnectionPool(0, 1, TimeUnit.MILLISECONDS)
        val proxiedClient = baseOkHttpClient.newBuilder()
            .apply { interceptors().clear() }
            .connectionPool(ephemeralPool)
            .proxy(socksProxy)
            .connectTimeout(timeoutMs.toLong().coerceAtMost(4_000L), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .build()

        val request = Request.Builder()
            .url(url)
            .header("Cache-Control", "no-cache")
            .build()

        val startNs = System.nanoTime()
        try {
            executeCancellableCall(
                call = proxiedClient.newCall(request),
                onResponse = { response ->
                    if (!response.isSuccessful) {
                        SpeedProbeAttemptResult.Failure(TestErrorReason.SPEED_TEST_FAILED)
                    } else {
                        val body = response.body
                        if (body == null) {
                            SpeedProbeAttemptResult.Failure(TestErrorReason.SPEED_TEST_FAILED)
                        } else {
                            var bytesRead = 0L
                            val buffer = ByteArray(16_384)
                            body.byteStream().use { stream ->
                                while (bytesRead < maxBytes) {
                                    val read = stream.read(buffer)
                                    if (read == -1) break
                                    bytesRead += read
                                }
                            }
                            val elapsedSec = ((System.nanoTime() - startNs) / 1_000_000_000.0).coerceAtLeast(0.01)
                            if (bytesRead <= 0L) {
                                SpeedProbeAttemptResult.Failure(TestErrorReason.SPEED_TEST_FAILED)
                            } else {
                                val mbps = (bytesRead * 8.0) / elapsedSec / 1_000_000.0
                                SpeedProbeAttemptResult.Success(mbps)
                            }
                        }
                    }
                },
                onError = {
                    SpeedProbeAttemptResult.Failure(TestErrorReason.SPEED_TEST_FAILED)
                }
            )
        } finally {
            runCatching { ephemeralPool.evictAll() }
        }
    }

    override suspend fun uploadSpeedTest(
        handle: LocalProxyHandle,
        url: String,
        timeoutMs: Int,
        uploadBytes: Int
    ): SpeedProbeAttemptResult = withContext(Dispatchers.IO) {
        val socksProxy = Proxy(
            Proxy.Type.SOCKS,
            InetSocketAddress(handle.listenHost, handle.socksPort)
        )
        val ephemeralPool = ConnectionPool(0, 1, TimeUnit.MILLISECONDS)
        val proxiedClient = baseOkHttpClient.newBuilder()
            .apply { interceptors().clear() }
            .connectionPool(ephemeralPool)
            .proxy(socksProxy)
            .connectTimeout(timeoutMs.toLong().coerceAtMost(4_000L), TimeUnit.MILLISECONDS)
            .writeTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .callTimeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            .build()

        val payloadSize = uploadBytes.coerceIn(65_536, 524_288)
        val payload = ByteArray(payloadSize)
        val body = payload.toRequestBody("application/octet-stream".toMediaType())
        val request = Request.Builder()
            .url(url)
            .header("Cache-Control", "no-cache")
            .post(body)
            .build()

        val startNs = System.nanoTime()
        try {
            executeCancellableCall(
                call = proxiedClient.newCall(request),
                onResponse = { response ->
                    val elapsedSec = ((System.nanoTime() - startNs) / 1_000_000_000.0).coerceAtLeast(0.01)
                    if (!response.isSuccessful) {
                        SpeedProbeAttemptResult.Failure(TestErrorReason.SPEED_TEST_FAILED)
                    } else {
                        val mbps = (payloadSize * 8.0) / elapsedSec / 1_000_000.0
                        SpeedProbeAttemptResult.Success(mbps)
                    }
                },
                onError = {
                    SpeedProbeAttemptResult.Failure(TestErrorReason.SPEED_TEST_FAILED)
                }
            )
        } finally {
            runCatching { ephemeralPool.evictAll() }
        }
    }

    private suspend fun <T> executeCancellableCall(
        call: Call,
        onResponse: (Response) -> T,
        onError: (IOException) -> T
    ): T = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation {
            runCatching { call.cancel() }
        }

        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) {
                    runCatching { cont.resume(onError(e)) }
                }
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val outcome = response.use { onResponse(it) }
                    if (cont.isActive) {
                        cont.resume(outcome)
                    }
                } catch (_: CancellationException) {
                    // Never rethrow CancellationException on OkHttp's background Dispatcher thread,
                    // which would bypass coroutine machinery and crash the Android process via
                    // Thread.UncaughtExceptionHandler.
                    runCatching { call.cancel() }
                } catch (e: IOException) {
                    if (cont.isActive) {
                        runCatching { cont.resume(onError(e)) }
                    }
                } catch (_: Throwable) {
                    if (cont.isActive) {
                        runCatching { cont.resume(onError(IOException("Unexpected probe error"))) }
                    }
                }
            }
        })
    }
}

/**
 * Executes Stage 2 (`generate_204` HTTP test with 1 fallback retry) and Stage 3 (optional download + upload speed tests)
 * using isolated [ProxyCore.startLocalProbe] instances. Guarantees every started handle is stopped
 * inside `NonCancellable` cleanup even on coroutine cancellation or exceptions.
 */
@Singleton
class Stage2And3ProbeRunner(
    private val proxyCore: ProxyCore,
    private val portAllocator: LocalPortAllocator,
    private val transport: ProxiedHttpProbeTransport,
    private val probeUrlsProvider: suspend () -> List<String> = { UserSettings.DEFAULT_BASELINE_PROBE_URLS },
    private val diagnosticLogger: DiagnosticLogger? = null
) {

    @Inject
    constructor(
        proxyCore: ProxyCore,
        portAllocator: LocalPortAllocator,
        transport: ProxiedHttpProbeTransport,
        userPreferencesRepository: UserPreferencesRepository,
        diagnosticLogger: DiagnosticLogger
    ) : this(
        proxyCore = proxyCore,
        portAllocator = portAllocator,
        transport = transport,
        probeUrlsProvider = { userPreferencesRepository.getCurrentSettings().baselineProbeUrls },
        diagnosticLogger = diagnosticLogger
    )

    suspend fun runStage2(
        config: ProxyConfig,
        timeoutMs: Int = 5_500
    ): Stage2Outcome {
        currentCoroutineContext().ensureActive()
        val socksPort = portAllocator.acquire()
        var handle: LocalProxyHandle? = null

        try {
            val startResult = proxyCore.startLocalProbe(config, socksPort)
            if (startResult.isFailure) {
                val err = startResult.exceptionOrNull()
                val kind = (err as? ProxyCoreException)?.kind ?: ProxyCoreErrorKind.CORE_RUNTIME
                val reason = if (kind == ProxyCoreErrorKind.CONFIG_INVALID) {
                    TestErrorReason.CONFIG_INVALID
                } else {
                    TestErrorReason.CORE_START_FAILED
                }
                return Stage2Outcome(
                    passed = false,
                    errorReason = reason,
                    coreErrorKind = kind
                )
            }
            val activeHandle = startResult.getOrThrow().also { handle = it }

            val configuredUrls = probeUrlsProvider()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .ifEmpty { UserSettings.DEFAULT_BASELINE_PROBE_URLS }
            val primaryUrl = configuredUrls.first()
            val fallbackUrl = configuredUrls.getOrNull(1)

            currentCoroutineContext().ensureActive()
            val firstAttempt = transport.probeGenerate204(
                handle = activeHandle,
                url = primaryUrl,
                timeoutMs = timeoutMs
            )
            if (firstAttempt is HttpProbeAttemptResult.Success) {
                return Stage2Outcome(passed = true, latencyMs = firstAttempt.latencyMs)
            }

            if (fallbackUrl != null) {
                currentCoroutineContext().ensureActive()
                val retryAttempt = transport.probeGenerate204(
                    handle = activeHandle,
                    url = fallbackUrl,
                    timeoutMs = timeoutMs
                )
                return when (retryAttempt) {
                    is HttpProbeAttemptResult.Success ->
                        Stage2Outcome(passed = true, latencyMs = retryAttempt.latencyMs)
                    is HttpProbeAttemptResult.Failure ->
                        Stage2Outcome(passed = false, errorReason = retryAttempt.reason)
                }
            }

            val failure = firstAttempt as HttpProbeAttemptResult.Failure
            return Stage2Outcome(passed = false, errorReason = failure.reason)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return Stage2Outcome(
                passed = false,
                errorReason = TestErrorReason.CORE_START_FAILED,
                coreErrorKind = ProxyCoreErrorKind.CORE_RUNTIME
            )
        } finally {
            withContext(NonCancellable) {
                try {
                    val activeHandle = handle
                    if (activeHandle != null) {
                        diagnosticLogger?.logEvent(
                            type = DiagnosticEventType.NATIVE_CLEANUP_STARTED,
                            configId = config.id,
                            stage = "STAGE2_REAL_HTTP",
                            detail = "handle=${activeHandle.instanceId}"
                        )
                        try {
                            proxyCore.stopLocalProbe(activeHandle)
                            diagnosticLogger?.logEvent(
                                type = DiagnosticEventType.NATIVE_CLEANUP_COMPLETED,
                                configId = config.id,
                                stage = "STAGE2_REAL_HTTP",
                                detail = "handle=${activeHandle.instanceId}"
                            )
                        } catch (cleanupErr: Throwable) {
                            diagnosticLogger?.logFailure(
                                type = DiagnosticEventType.NATIVE_CLEANUP_FAILED,
                                throwable = cleanupErr,
                                configId = config.id,
                                stage = "STAGE2_REAL_HTTP",
                                detail = "handle=${activeHandle.instanceId}",
                                flushImmediately = true
                            )
                        }
                    }
                } finally {
                    portAllocator.release(socksPort)
                }
            }
        }
    }

    suspend fun runStage3Speed(
        config: ProxyConfig,
        timeoutMs: Int = 8_000,
        maxBytes: Long = DEFAULT_SPEED_TEST_BYTES
    ): SpeedProbeAttemptResult {
        val bundle = runStage3SpeedBundle(
            config = config,
            timeoutMs = timeoutMs,
            maxBytes = maxBytes,
            measureUpload = false
        )
        return if (bundle.downloadMbps != null) {
            SpeedProbeAttemptResult.Success(bundle.downloadMbps)
        } else {
            SpeedProbeAttemptResult.Failure(bundle.errorReason)
        }
    }

    suspend fun runStage3SpeedBundle(
        config: ProxyConfig,
        timeoutMs: Int = 8_000,
        maxBytes: Long = DEFAULT_SPEED_TEST_BYTES,
        measureUpload: Boolean = true,
        uploadBytes: Int = DEFAULT_UPLOAD_TEST_BYTES
    ): Stage3SpeedBundleResult {
        currentCoroutineContext().ensureActive()
        val socksPort = portAllocator.acquire()
        var handle: LocalProxyHandle? = null

        try {
            val startResult = proxyCore.startLocalProbe(config, socksPort)
            if (startResult.isFailure) {
                val err = startResult.exceptionOrNull()
                val kind = (err as? ProxyCoreException)?.kind ?: ProxyCoreErrorKind.CORE_RUNTIME
                val reason = if (kind == ProxyCoreErrorKind.CONFIG_INVALID) {
                    TestErrorReason.CONFIG_INVALID
                } else {
                    TestErrorReason.CORE_START_FAILED
                }
                return Stage3SpeedBundleResult(null, null, reason)
            }
            val activeHandle = startResult.getOrThrow().also { handle = it }

            currentCoroutineContext().ensureActive()
            val downResult = transport.downloadSpeedTest(
                handle = activeHandle,
                url = SPEED_TEST_URL,
                timeoutMs = timeoutMs,
                maxBytes = maxBytes
            )
            val downMbps = (downResult as? SpeedProbeAttemptResult.Success)?.mbps
            val errReason = (downResult as? SpeedProbeAttemptResult.Failure)?.reason
                ?: TestErrorReason.NONE

            val upMbps = if (measureUpload && downMbps != null) {
                currentCoroutineContext().ensureActive()
                val upResult = try {
                    transport.uploadSpeedTest(
                        handle = activeHandle,
                        url = UPLOAD_SPEED_TEST_URL,
                        timeoutMs = timeoutMs,
                        uploadBytes = uploadBytes
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
                (upResult as? SpeedProbeAttemptResult.Success)?.mbps
            } else {
                null
            }

            return Stage3SpeedBundleResult(
                downloadMbps = downMbps,
                uploadMbps = upMbps,
                errorReason = if (downMbps != null) TestErrorReason.NONE else errReason
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            return Stage3SpeedBundleResult(null, null, TestErrorReason.SPEED_TEST_FAILED)
        } finally {
            withContext(NonCancellable) {
                try {
                    val activeHandle = handle
                    if (activeHandle != null) {
                        diagnosticLogger?.logEvent(
                            type = DiagnosticEventType.NATIVE_CLEANUP_STARTED,
                            configId = config.id,
                            stage = "STAGE3_SPEED",
                            detail = "handle=${activeHandle.instanceId}"
                        )
                        try {
                            proxyCore.stopLocalProbe(activeHandle)
                            diagnosticLogger?.logEvent(
                                type = DiagnosticEventType.NATIVE_CLEANUP_COMPLETED,
                                configId = config.id,
                                stage = "STAGE3_SPEED",
                                detail = "handle=${activeHandle.instanceId}"
                            )
                        } catch (cleanupErr: Throwable) {
                            diagnosticLogger?.logFailure(
                                type = DiagnosticEventType.NATIVE_CLEANUP_FAILED,
                                throwable = cleanupErr,
                                configId = config.id,
                                stage = "STAGE3_SPEED",
                                detail = "handle=${activeHandle.instanceId}",
                                flushImmediately = true
                            )
                        }
                    }
                } finally {
                    portAllocator.release(socksPort)
                }
            }
        }
    }

    data class Stage2Outcome(
        val passed: Boolean,
        val latencyMs: Int? = null,
        val errorReason: TestErrorReason = TestErrorReason.NONE,
        val coreErrorKind: ProxyCoreErrorKind? = null
    )

    companion object {
        const val SPEED_TEST_URL = "https://speed.cloudflare.com/__down?bytes=2000000"
        const val UPLOAD_SPEED_TEST_URL = "https://speed.cloudflare.com/__up"
        const val DEFAULT_SPEED_TEST_BYTES = 2_000_000L
        const val DEFAULT_UPLOAD_TEST_BYTES = 524_288
    }
}
