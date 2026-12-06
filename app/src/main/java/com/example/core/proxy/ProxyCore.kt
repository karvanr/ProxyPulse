package com.example.core.proxy

import com.example.domain.model.ProxyConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import com.example.diagnostics.DiagnosticEventType
import com.example.diagnostics.DiagnosticLogger
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Handle to an isolated local proxy instance started on loopback for Stage 2/3 testing.
 */
data class LocalProxyHandle(
    val instanceId: String,
    val listenHost: String = "127.0.0.1",
    val socksPort: Int
)

enum class ProxyCoreErrorKind {
    CONFIG_INVALID,
    CORE_RUNTIME,
    PORT_BIND,
    OOM
}

class ProxyCoreException(
    val kind: ProxyCoreErrorKind,
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)

/**
 * Tunnel and anti-DPI configuration applied when starting the system VPN via VpnService.
 */
data class VpnTunnelConfig(
    val primaryDns: String = "1.1.1.1",
    val fallbackDns: String = "8.8.8.8",
    val enableIpv6: Boolean = false,
    val dnsLeakPrevention: Boolean = true,
    val enableTlsFragment: Boolean = false,
    val overrideFingerprint: String? = null,
    val splitTunnelMode: SplitTunnelMode = SplitTunnelMode.DISABLED,
    val splitTunnelPackages: Set<String> = emptySet(),
    val mtu: Int = 1500
)

enum class SplitTunnelMode {
    DISABLED,
    INCLUDE_ONLY,
    EXCLUDE_SELECTED
}

data class CoreTrafficStats(
    val uploadBytesPerSec: Long = 0L,
    val downloadBytesPerSec: Long = 0L,
    val totalUploadBytes: Long = 0L,
    val totalDownloadBytes: Long = 0L,
    val activeConnections: Int = 0
)

/**
 * Abstraction over the underlying proxy core engine (sing-box / libbox).
 * Keeps collection, testing, and VPN orchestration decoupled from native bindings.
 */
interface ProxyCore {
    val coreName: String

    /** Returns true if the native sing-box (libbox) runtime is packaged and loadable. */
    fun isCoreBinaryAvailable(): Boolean

    /**
     * Starts an isolated core instance bound to [socksPort] on 127.0.0.1 (never touches system VPN)
     * so the testing engine can route HTTP 204 / speed probes through [config].
     */
    suspend fun startLocalProbe(config: ProxyConfig, socksPort: Int): Result<LocalProxyHandle>

    /** Stops and frees all resources associated with [handle]. Always safe to call multiple times. */
    suspend fun stopLocalProbe(handle: LocalProxyHandle)

    /**
     * Batch-probes [configs] against HTTP 204 [url] within [timeoutMs], emitting `(configId, latencyMsOrNull)`
     * pairs incrementally as results complete. Uses native batch URL-test when available or bounded
     * concurrent local probes otherwise.
     */
    fun probeLatencyBatch(
        configs: List<ProxyConfig>,
        url: String,
        timeoutMs: Int
    ): Flow<Pair<Long, Int?>> = emptyFlow()

    /** Starts the full TUN-backed VPN tunnel using [config] and [vpnConfig]. */
    suspend fun startVpn(
        config: ProxyConfig,
        vpnConfig: VpnTunnelConfig,
        tunFdProvider: () -> Int
    ): Result<Unit>

    /**
     * Richer VPN start entry point accepting full [LibboxPlatformCallbacks] (TUN opener,
     * socket protect callback, and physical interface monitor). Defaults to [startVpn] for simple fakes.
     */
    suspend fun startVpnWithPlatform(
        config: ProxyConfig,
        vpnConfig: VpnTunnelConfig,
        platformCallbacks: LibboxPlatformCallbacks
    ): Result<Unit> = startVpn(config, vpnConfig) {
        platformCallbacks.openTun(TunInterfaceOptions.fromVpnConfig(vpnConfig)).getOrThrow()
    }

    /** Stops the active TUN-backed VPN tunnel cleanly. */
    suspend fun stopVpn()

    /** Emits live upload/download byte counters while the VPN tunnel is active. */
    fun observeTrafficStats(): Flow<CoreTrafficStats>

    /** Emits an error whenever an active VPN core instance exits unexpectedly without [stopVpn]. */
    fun observeUnexpectedVpnExit(): Flow<ProxyCoreException> = emptyFlow()
}

/**
 * Production [ProxyCore] implementation backed exclusively by [LibboxRuntime] and [SingBoxConfigBuilder].
 * Contains zero reflection calls; when [LibboxRuntime.isAvailable] is false (Phase 4a stub),
 * cleanly reports `CORE_UNAVAILABLE` / [ProxyCoreErrorKind.CORE_RUNTIME] without fake fallbacks.
 *
 * Enforces:
 * - [setupMutex] around one-time runtime setup.
 * - [vpnLifecycleMutex] around VPN `start`/`stop`.
 * - [coreInstanceSemaphore] as a hard global cap across concurrent active core instances.
 * - `NonCancellable` cleanup if a caller job is cancelled while `startService` is in flight.
 */
@Singleton
class SingBoxProxyCore(
    private val libboxRuntime: LibboxRuntime,
    private val configBuilder: SingBoxConfigBuilder,
    private val vpnBypassSocketFactory: VpnBypassSocketFactory,
    private val setupOptionsProvider: () -> LibboxSetupOptions? = { null },
    val maxConcurrentCoreInstances: Int = DEFAULT_MAX_CONCURRENT_CORE_INSTANCES,
    private val localPortAllocator: () -> Int = ::allocateLoopbackPort,
    private val localSocksProber: suspend (LocalProxyHandle, String, Int) -> Int? = ::defaultHttp204SocksProbe,
    private val diagnosticLogger: DiagnosticLogger? = null
) : ProxyCore {

    @Inject
    constructor(
        realRuntime: RealLibboxRuntime,
        configBuilder: SingBoxConfigBuilder,
        vpnBypassSocketFactory: VpnBypassSocketFactory,
        diagnosticLogger: DiagnosticLogger
    ) : this(
        libboxRuntime = realRuntime,
        configBuilder = configBuilder,
        vpnBypassSocketFactory = vpnBypassSocketFactory,
        setupOptionsProvider = { realRuntime.defaultSetupOptions() },
        diagnosticLogger = diagnosticLogger
    )

    constructor(
        realRuntime: RealLibboxRuntime,
        configBuilder: SingBoxConfigBuilder,
        vpnBypassSocketFactory: VpnBypassSocketFactory
    ) : this(
        libboxRuntime = realRuntime,
        configBuilder = configBuilder,
        vpnBypassSocketFactory = vpnBypassSocketFactory,
        setupOptionsProvider = { realRuntime.defaultSetupOptions() },
        diagnosticLogger = null
    )

    override val coreName: String = "sing-box (${configBuilder.targetVersion})"

    private val setupMutex = Mutex()
    private val vpnLifecycleMutex = Mutex()
    private val probeInstanceSemaphore = Semaphore(maxConcurrentCoreInstances.coerceAtLeast(1))

    private val trafficStats = MutableStateFlow(CoreTrafficStats())
    private val unexpectedVpnExits = MutableSharedFlow<ProxyCoreException>(
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private val probeHandles = ConcurrentHashMap<String, LibboxServiceHandle>()
    private val probeCacheFiles = ConcurrentHashMap<String, String>()
    private val probeCacheSeq = AtomicLong(0L)
    private val activeVpnHandle = AtomicReference<LibboxServiceHandle?>(null)
    private val activeVpnCacheFile = AtomicReference<String?>(null)
    private val resolvedSetupOptions = AtomicReference<LibboxSetupOptions?>(null)
    private val setupCompleted = AtomicBoolean(false)
    private val statsScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var statsPollingJob: Job? = null

    override fun isCoreBinaryAvailable(): Boolean = libboxRuntime.isAvailable

    override suspend fun startLocalProbe(
        config: ProxyConfig,
        socksPort: Int
    ): Result<LocalProxyHandle> {
        if (!libboxRuntime.isAvailable) {
            return Result.failure(
                ProxyCoreException(
                    kind = ProxyCoreErrorKind.CORE_RUNTIME,
                    message = "sing-box native library is unavailable"
                )
            )
        }

        val ensureSetup = ensureRuntimeSetup()
        if (ensureSetup.isFailure) {
            return Result.failure(
                ensureSetup.exceptionOrNull() ?: ProxyCoreException(
                    ProxyCoreErrorKind.CORE_RUNTIME,
                    "sing-box setup failed"
                )
            )
        }

        val probeCachePath = allocateProbeCacheFilePath()
        val configJson = try {
            configBuilder.buildProbeConfig(
                config = config,
                socksPort = socksPort,
                cacheFilePath = probeCachePath
            )
        } catch (e: ProxyCoreException) {
            deleteCacheFileSafely(probeCachePath)
            return Result.failure(e)
        } catch (t: Throwable) {
            deleteCacheFileSafely(probeCachePath)
            return Result.failure(
                ProxyCoreException(
                    ProxyCoreErrorKind.CONFIG_INVALID,
                    t.message ?: "Failed to build probe sing-box JSON",
                    t
                )
            )
        }

        val probeCallbacks = object : LibboxPlatformCallbacks {
            override fun openTun(options: TunInterfaceOptions): Result<Int> =
                Result.failure(IllegalStateException("Local probe instance cannot open TUN"))

            override fun protectSocketFd(fd: Int): Boolean = vpnBypassSocketFactory.protectFd(fd)
            override fun startInterfaceMonitor(listener: DefaultInterfaceListener) = Unit
            override fun stopInterfaceMonitor() = Unit
            override fun getCurrentDefaultInterface(): UnderlyingInterfaceInfo? = null
        }

        probeInstanceSemaphore.acquire()
        var permitTransferred = false
        var startedHandle: LibboxServiceHandle? = null
        return try {
            val callerContext = currentCoroutineContext()
            callerContext.ensureActive()
            val startResult = withContext(NonCancellable) {
                libboxRuntime.startService(configJson, probeCallbacks)
            }
            if (startResult.isSuccess) {
                startedHandle = startResult.getOrThrow()
                if (!callerContext.isActive) {
                    withContext(NonCancellable) {
                        libboxRuntime.stopService(startedHandle)
                        deleteCacheFileSafely(probeCachePath)
                    }
                    throw CancellationException("Coroutine cancelled while probe startService was in flight")
                }
                probeHandles[startedHandle.handleId] = startedHandle
                if (probeCachePath != null) {
                    probeCacheFiles[startedHandle.handleId] = probeCachePath
                }
                permitTransferred = true
                Result.success(
                    LocalProxyHandle(
                        instanceId = startedHandle.handleId,
                        listenHost = "127.0.0.1",
                        socksPort = socksPort
                    )
                )
            } else {
                deleteCacheFileSafely(probeCachePath)
                Result.failure(
                    startResult.exceptionOrNull() ?: ProxyCoreException(
                        ProxyCoreErrorKind.CORE_RUNTIME,
                        "Failed to start local probe"
                    )
                )
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                startedHandle?.let {
                    probeHandles.remove(it.handleId)
                    probeCacheFiles.remove(it.handleId)
                    libboxRuntime.stopService(it)
                }
                deleteCacheFileSafely(probeCachePath)
            }
            throw e
        } finally {
            if (!permitTransferred) {
                deleteCacheFileSafely(probeCachePath)
                probeInstanceSemaphore.release()
            }
        }
    }

    override suspend fun stopLocalProbe(handle: LocalProxyHandle) {
        val serviceHandle = probeHandles.remove(handle.instanceId)
        val probeCachePath = probeCacheFiles.remove(handle.instanceId)
        if (serviceHandle == null) {
            deleteCacheFileSafely(probeCachePath)
            return
        }
        try {
            withContext(NonCancellable) {
                try {
                    libboxRuntime.stopService(serviceHandle)
                } finally {
                    deleteCacheFileSafely(probeCachePath)
                }
            }
        } finally {
            probeInstanceSemaphore.release()
        }
    }

    override fun probeLatencyBatch(
        configs: List<ProxyConfig>,
        url: String,
        timeoutMs: Int
    ): Flow<Pair<Long, Int?>> = channelFlow {
        if (configs.isEmpty()) return@channelFlow
        if (!libboxRuntime.isAvailable) {
            configs.forEach { send(it.id to null) }
            return@channelFlow
        }
        val ensureSetup = ensureRuntimeSetup()
        if (ensureSetup.isFailure) {
            configs.forEach { send(it.id to null) }
            return@channelFlow
        }

        val validJsonConfigs = ArrayList<Pair<Long, String>>(configs.size)
        val validConfigs = ArrayList<ProxyConfig>(configs.size)

        for (config in configs) {
            if (!SingBoxConfigBuilder.isConfigEngineCompatible(config)) {
                send(config.id to null)
                continue
            }
            val built = runCatching {
                configBuilder.buildProbeConfig(config = config, socksPort = 0)
            }.getOrNull()
            if (built == null) {
                send(config.id to null)
            } else {
                validConfigs.add(config)
                validJsonConfigs.add(config.id to built)
            }
        }

        if (validJsonConfigs.isEmpty()) return@channelFlow

        val nativeBatch = libboxRuntime.probeLatencyBatch(validJsonConfigs, url, timeoutMs)
        if (nativeBatch != null) {
            validConfigs.forEach { cfg ->
                send(cfg.id to nativeBatch[cfg.id])
            }
            return@channelFlow
        }

        val workers = maxConcurrentCoreInstances.coerceIn(1, validConfigs.size)
        val nextIndex = AtomicInteger(0)
        coroutineScope {
            repeat(workers) {
                launch {
                    while (isActive) {
                        currentCoroutineContext().ensureActive()
                        val idx = nextIndex.getAndIncrement()
                        if (idx >= validConfigs.size) break
                        val cfg = validConfigs[idx]
                        val port = localPortAllocator()
                        var handle: LocalProxyHandle? = null
                        val latency = try {
                            val started = startLocalProbe(cfg, port)
                            if (started.isSuccess) {
                                handle = started.getOrThrow()
                                localSocksProber(handle, url, timeoutMs)
                            } else {
                                null
                            }
                        } finally {
                            withContext(NonCancellable) {
                                handle?.let { active ->
                                    try {
                                        stopLocalProbe(active)
                                    } catch (cleanupErr: Throwable) {
                                        diagnosticLogger?.logFailure(
                                            type = DiagnosticEventType.NATIVE_CLEANUP_FAILED,
                                            throwable = cleanupErr,
                                            configId = cfg.id,
                                            stage = "probeLatencyBatch",
                                            detail = "handle=${active.instanceId}",
                                            flushImmediately = true
                                        )
                                    }
                                }
                            }
                        }
                        send(cfg.id to latency)
                    }
                }
            }
        }
    }

    override suspend fun startVpn(
        config: ProxyConfig,
        vpnConfig: VpnTunnelConfig,
        tunFdProvider: () -> Int
    ): Result<Unit> {
        val callbacks = object : LibboxPlatformCallbacks {
            override fun openTun(options: TunInterfaceOptions): Result<Int> =
                runCatching { tunFdProvider() }

            override fun protectSocketFd(fd: Int): Boolean = vpnBypassSocketFactory.protectFd(fd)
            override fun startInterfaceMonitor(listener: DefaultInterfaceListener) = Unit
            override fun stopInterfaceMonitor() = Unit
            override fun getCurrentDefaultInterface(): UnderlyingInterfaceInfo? = null
        }
        return startVpnWithPlatform(config, vpnConfig, callbacks)
    }

    override suspend fun startVpnWithPlatform(
        config: ProxyConfig,
        vpnConfig: VpnTunnelConfig,
        platformCallbacks: LibboxPlatformCallbacks
    ): Result<Unit> = vpnLifecycleMutex.withLock {
        if (!libboxRuntime.isAvailable) {
            return@withLock Result.failure(
                ProxyCoreException(
                    kind = ProxyCoreErrorKind.CORE_RUNTIME,
                    message = "sing-box native library is unavailable"
                )
            )
        }

        val ensureSetup = ensureRuntimeSetup()
        if (ensureSetup.isFailure) {
            return@withLock Result.failure(
                ensureSetup.exceptionOrNull() ?: ProxyCoreException(
                    ProxyCoreErrorKind.CORE_RUNTIME,
                    "sing-box setup failed"
                )
            )
        }

        val vpnCachePath = resolveVpnCacheFilePath()
        val configJson = try {
            configBuilder.buildVpnConfig(
                config = config,
                vpnConfig = vpnConfig,
                cacheFilePath = vpnCachePath
            )
        } catch (e: ProxyCoreException) {
            return@withLock Result.failure(e)
        } catch (t: Throwable) {
            return@withLock Result.failure(
                ProxyCoreException(
                    ProxyCoreErrorKind.CONFIG_INVALID,
                    t.message ?: "Failed to build VPN sing-box JSON",
                    t
                )
            )
        }

        stopVpnLocked()
        cleanupVpnCacheFiles(vpnCachePath)

        var startedHandle: LibboxServiceHandle? = null
        val wrappedCallbacks = object : LibboxPlatformCallbacks by platformCallbacks {
            override fun onServiceTerminated(error: ProxyCoreException?) {
                platformCallbacks.onServiceTerminated(error)
                handleUnexpectedRuntimeTermination(startedHandle, error)
            }
        }

        try {
            val callerContext = currentCoroutineContext()
            callerContext.ensureActive()
            val result = withContext(NonCancellable) {
                libboxRuntime.startService(configJson, wrappedCallbacks)
            }
            if (result.isSuccess) {
                startedHandle = result.getOrThrow()
                if (!callerContext.isActive) {
                    withContext(NonCancellable) {
                        libboxRuntime.stopService(startedHandle)
                        deleteCacheFileSafely(vpnCachePath)
                    }
                    throw CancellationException("Coroutine cancelled while VPN startService was in flight")
                }
                activeVpnCacheFile.set(vpnCachePath)
                activeVpnHandle.set(startedHandle)
                startStatsPolling(startedHandle)
                Result.success(Unit)
            } else {
                deleteCacheFileSafely(vpnCachePath)
                Result.failure(
                    result.exceptionOrNull() ?: ProxyCoreException(
                        ProxyCoreErrorKind.CORE_RUNTIME,
                        "Failed to start VPN core"
                    )
                )
            }
        } catch (e: CancellationException) {
            withContext(NonCancellable) {
                startedHandle?.let { libboxRuntime.stopService(it) }
                deleteCacheFileSafely(vpnCachePath)
            }
            throw e
        }
    }

    override suspend fun stopVpn() = vpnLifecycleMutex.withLock {
        stopVpnLocked()
    }

    override fun observeTrafficStats(): Flow<CoreTrafficStats> = trafficStats.asStateFlow()

    override fun observeUnexpectedVpnExit(): Flow<ProxyCoreException> = unexpectedVpnExits.asSharedFlow()

    private suspend fun stopVpnLocked() {
        statsPollingJob?.cancel()
        statsPollingJob = null
        val active = activeVpnHandle.getAndSet(null)
        val cachePath = activeVpnCacheFile.getAndSet(null)
        if (active != null) {
            withContext(NonCancellable) {
                try {
                    libboxRuntime.stopService(active)
                } finally {
                    deleteCacheFileSafely(cachePath)
                }
            }
        } else {
            deleteCacheFileSafely(cachePath)
        }
        trafficStats.value = CoreTrafficStats()
    }

    private fun handleUnexpectedRuntimeTermination(
        expectedHandle: LibboxServiceHandle?,
        error: ProxyCoreException?
    ) {
        val current = activeVpnHandle.get() ?: return
        if (expectedHandle != null && current.handleId != expectedHandle.handleId) return
        if (activeVpnHandle.compareAndSet(current, null)) {
            statsPollingJob?.cancel()
            statsPollingJob = null
            trafficStats.value = CoreTrafficStats()
            unexpectedVpnExits.tryEmit(
                error ?: ProxyCoreException(
                    kind = ProxyCoreErrorKind.CORE_RUNTIME,
                    message = "sing-box VPN core terminated unexpectedly"
                )
            )
        }
    }

    private suspend fun ensureRuntimeSetup(): Result<Unit> = setupMutex.withLock {
        if (setupCompleted.get()) return@withLock Result.success(Unit)
        val options = setupOptionsProvider()
            ?: LibboxSetupOptions(basePath = ".", workingPath = ".", tempPath = ".")
        val result = libboxRuntime.setup(options)
        if (result.isSuccess) {
            resolvedSetupOptions.set(options)
            setupCompleted.set(true)
        }
        result
    }

    private fun allocateProbeCacheFilePath(): String? {
        val tempPath = resolvedSetupOptions.get()?.tempPath?.takeIf { it.isNotBlank() && it != "." }
            ?: return null
        val cacheDir = File(tempPath, "probe_caches")
        val ready = runCatching { (cacheDir.mkdirs() || cacheDir.isDirectory) && cacheDir.canWrite() }
            .getOrDefault(false)
        if (!ready) return null
        val file = File(cacheDir, "probe_${probeCacheSeq.incrementAndGet()}.db")
        deleteCacheFileSafely(file.absolutePath)
        return file.absolutePath
    }

    private fun resolveVpnCacheFilePath(): String? {
        val workingPath = resolvedSetupOptions.get()?.workingPath?.takeIf { it.isNotBlank() && it != "." }
            ?: return null
        val dir = File(workingPath)
        val ready = runCatching { (dir.mkdirs() || dir.isDirectory) && dir.canWrite() }
            .getOrDefault(false)
        if (!ready) return null
        return File(dir, "vpn_cache.db").absolutePath
    }

    private fun cleanupVpnCacheFiles(vpnCachePath: String?) {
        deleteCacheFileSafely(vpnCachePath)
        val workingPath = resolvedSetupOptions.get()?.workingPath?.takeIf { it.isNotBlank() && it != "." }
            ?: return
        deleteCacheFileSafely(File(workingPath, "cache.db").absolutePath)
    }

    private fun deleteCacheFileSafely(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching { File(path).delete() }
        runCatching { File("$path.lock").delete() }
    }

    private fun startStatsPolling(handle: LibboxServiceHandle) {
        statsPollingJob?.cancel()
        statsPollingJob = statsScope.launch {
            while (isActive && activeVpnHandle.get()?.handleId == handle.handleId) {
                libboxRuntime.readTrafficStats(handle)?.let { stats ->
                    trafficStats.value = stats
                }
                delay(1_000L)
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_CONCURRENT_CORE_INSTANCES = 3

        private fun allocateLoopbackPort(): Int =
            ServerSocket(0).use { it.localPort }

        private suspend fun defaultHttp204SocksProbe(
            handle: LocalProxyHandle,
            url: String,
            timeoutMs: Int
        ): Int? = withContext(Dispatchers.IO) {
            val pool = ConnectionPool(0, 1, TimeUnit.MILLISECONDS)
            val client = OkHttpClient.Builder()
                .connectionPool(pool)
                .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress(handle.listenHost, handle.socksPort)))
                .followRedirects(false)
                .followSslRedirects(false)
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
                try {
                    client.newCall(request).execute().use { resp ->
                        if (resp.code == 204) {
                            ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)
                        } else {
                            null
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
            } finally {
                runCatching { pool.evictAll() }
                runCatching { client.dispatcher.executorService.shutdown() }
            }
        }
    }
}
