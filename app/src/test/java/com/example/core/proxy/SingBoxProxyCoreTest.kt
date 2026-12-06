package com.example.core.proxy

import android.net.Network
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import com.example.domain.model.SecurityType
import com.example.domain.model.TransportType
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import javax.net.ssl.SSLSocketFactory
import kotlin.math.max

class FakeLibboxRuntime(
    override var isAvailable: Boolean = true,
    var failStartWith: ProxyCoreException? = null,
    var batchLatencyOverride: Map<Long, Int?>? = null,
    var onStartEntered: ((CompletableDeferred<Unit>) -> Unit)? = null
) : LibboxRuntime {

    data class StartedInvocation(
        val handle: LibboxServiceHandle,
        val configJson: String,
        val callbacks: LibboxPlatformCallbacks
    )

    private val handleSeq = AtomicInteger(0)
    private val activeCount = AtomicInteger(0)
    val peakActiveCount = AtomicInteger(0)
    val setupCalls = CopyOnWriteArrayList<LibboxSetupOptions>()
    val startedServices = CopyOnWriteArrayList<StartedInvocation>()
    val stoppedHandleIds = CopyOnWriteArrayList<String>()
    var nextTrafficStats: CoreTrafficStats = CoreTrafficStats(
        uploadBytesPerSec = 1024,
        downloadBytesPerSec = 4096,
        totalUploadBytes = 50_000,
        totalDownloadBytes = 250_000,
        activeConnections = 3
    )

    override suspend fun setup(options: LibboxSetupOptions): Result<Unit> {
        if (!isAvailable) {
            return Result.failure(ProxyCoreException(ProxyCoreErrorKind.CORE_RUNTIME, "Core unavailable"))
        }
        setupCalls.add(options)
        return Result.success(Unit)
    }

    override suspend fun startService(
        configJson: String,
        platformCallbacks: LibboxPlatformCallbacks
    ): Result<LibboxServiceHandle> {
        onStartEntered?.let { hook ->
            val gate = CompletableDeferred<Unit>()
            hook(gate)
            gate.await()
        }
        failStartWith?.let { return Result.failure(it) }
        if (!isAvailable) {
            return Result.failure(ProxyCoreException(ProxyCoreErrorKind.CORE_RUNTIME, "Core unavailable"))
        }
        val isVpn = configJson.contains("\"tun-in\"")
        val id = "libbox-${handleSeq.incrementAndGet()}"
        if (isVpn) {
            val tunRes = platformCallbacks.openTun(TunInterfaceOptions())
            if (tunRes.isFailure) {
                return Result.failure(
                    ProxyCoreException(
                        ProxyCoreErrorKind.CORE_RUNTIME,
                        tunRes.exceptionOrNull()?.message ?: "TUN open failed"
                    )
                )
            }
        }
        val nowActive = activeCount.incrementAndGet()
        peakActiveCount.updateAndGet { prev -> max(prev, nowActive) }
        val handle = LibboxServiceHandle(handleId = id, isVpnMode = isVpn)
        startedServices.add(StartedInvocation(handle, configJson, platformCallbacks))
        return Result.success(handle)
    }

    override suspend fun stopService(handle: LibboxServiceHandle) {
        if (!stoppedHandleIds.contains(handle.handleId)) {
            stoppedHandleIds.add(handle.handleId)
            activeCount.decrementAndGet()
        }
    }

    override fun readTrafficStats(handle: LibboxServiceHandle): CoreTrafficStats = nextTrafficStats

    override suspend fun probeLatencyBatch(
        configsJson: List<Pair<Long, String>>,
        url: String,
        timeoutMs: Int
    ): Map<Long, Int?>? = batchLatencyOverride
}

class SingBoxProxyCoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun testConfig(id: Long = 1L) = ProxyConfig(
        id = id,
        normalizedHash = "h$id",
        protocol = ProxyProtocol.VLESS,
        server = "edge$id.example.com",
        port = 443,
        credential = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
        transport = TransportType.WS,
        security = SecurityType.TLS,
        sni = "edge$id.example.com",
        path = "/ws",
        remark = "EdgeNode$id",
        rawUri = "vless://..."
    )

    @Test
    fun `SingBoxProxyCore delegates probe lifecycle and fd protection through LibboxRuntime`() = runTest {
        val fakeRuntime = FakeLibboxRuntime(isAvailable = true)
        val protectedFds = mutableListOf<Int>()
        val bypassFactory = DefaultVpnBypassSocketFactory().apply {
            setActiveVpnProtector(
                protector = { true },
                underlyingNetworkProvider = { null }
            )
            setActiveVpnFdProtector { fd -> protectedFds.add(fd); true }
        }
        val core = SingBoxProxyCore(
            libboxRuntime = fakeRuntime,
            configBuilder = SingBoxConfigBuilder(),
            vpnBypassSocketFactory = bypassFactory,
            setupOptionsProvider = { LibboxSetupOptions("/b", "/w", "/t") }
        )

        assertTrue(core.isCoreBinaryAvailable())
        val handleRes = core.startLocalProbe(testConfig(), socksPort = 18080)
        assertTrue(handleRes.isSuccess)
        val handle = handleRes.getOrThrow()
        assertEquals(18080, handle.socksPort)
        assertEquals(1, fakeRuntime.setupCalls.size)

        assertTrue(fakeRuntime.startedServices.single().callbacks.protectSocketFd(77))
        assertEquals(listOf(77), protectedFds)

        core.stopLocalProbe(handle)
        core.stopLocalProbe(handle) // idempotent
        assertEquals(listOf(handle.instanceId), fakeRuntime.stoppedHandleIds)
    }

    @Test
    fun `SingBoxProxyCore startVpnWithPlatform opens TUN, binds callbacks, streams stats, and emits unexpected exit`() = runTest {
        val fakeRuntime = FakeLibboxRuntime(isAvailable = true)
        val core = SingBoxProxyCore(
            libboxRuntime = fakeRuntime,
            configBuilder = SingBoxConfigBuilder(),
            vpnBypassSocketFactory = DefaultVpnBypassSocketFactory(),
            setupOptionsProvider = { LibboxSetupOptions("/b", "/w", "/t") }
        )

        val callbacks = object : LibboxPlatformCallbacks {
            override fun openTun(options: TunInterfaceOptions): Result<Int> = Result.success(99)
            override fun protectSocketFd(fd: Int): Boolean = true
            override fun startInterfaceMonitor(listener: DefaultInterfaceListener) {}
            override fun stopInterfaceMonitor() {}
            override fun getCurrentDefaultInterface(): UnderlyingInterfaceInfo? = null
        }

        val exits = mutableListOf<ProxyCoreException>()
        val collectorJob = launch(start = CoroutineStart.UNDISPATCHED) {
            core.observeUnexpectedVpnExit().collect { exits.add(it) }
        }

        val startRes = core.startVpnWithPlatform(
            config = testConfig(),
            vpnConfig = VpnTunnelConfig(mtu = 1420),
            platformCallbacks = callbacks
        )
        assertTrue(startRes.isSuccess)
        val stats = core.observeTrafficStats().first { it.totalDownloadBytes > 0 }
        assertEquals(250_000L, stats.totalDownloadBytes)

        // Simulate unexpected native core exit while VPN is active
        val terminationError = ProxyCoreException(ProxyCoreErrorKind.CORE_RUNTIME, "native crash")
        fakeRuntime.startedServices.single().callbacks.onServiceTerminated(terminationError)
        testScheduler.runCurrent()
        assertEquals(1, exits.size)
        assertEquals("native crash", exits.single().message)
        assertEquals(0L, core.observeTrafficStats().first().totalDownloadBytes)

        // Intentional stop after restart must NOT emit unexpected exit
        core.startVpnWithPlatform(testConfig(), VpnTunnelConfig(), callbacks)
        core.stopVpn()
        testScheduler.runCurrent()
        assertEquals(1, exits.size)
        collectorJob.cancel()
    }

    @Test
    fun `hard global cap bounds concurrent core instances regardless of caller concurrency`() = runTest {
        val fakeRuntime = FakeLibboxRuntime(isAvailable = true)
        val core = SingBoxProxyCore(
            libboxRuntime = fakeRuntime,
            configBuilder = SingBoxConfigBuilder(),
            vpnBypassSocketFactory = DefaultVpnBypassSocketFactory(),
            setupOptionsProvider = { LibboxSetupOptions("/b", "/w", "/t") },
            maxConcurrentCoreInstances = 3
        )

        val jobs = (1L..9L).map { idx ->
            async {
                val handle = core.startLocalProbe(testConfig(idx), socksPort = 20_000 + idx.toInt()).getOrThrow()
                delay(20L)
                core.stopLocalProbe(handle)
            }
        }
        jobs.awaitAll()

        assertEquals(9, fakeRuntime.startedServices.size)
        assertEquals(9, fakeRuntime.stoppedHandleIds.size)
        assertTrue(
            "Expected peak active core instances <= 3, was ${fakeRuntime.peakActiveCount.get()}",
            fakeRuntime.peakActiveCount.get() <= 3
        )
    }

    @Test
    fun `cancelling startLocalProbe while startService is in flight stops the created handle cleanly`() = runTest {
        val entered = CompletableDeferred<Unit>()
        lateinit var releaseStart: CompletableDeferred<Unit>
        val fakeRuntime = FakeLibboxRuntime(
            isAvailable = true,
            onStartEntered = { gate ->
                releaseStart = gate
                entered.complete(Unit)
            }
        )
        val core = SingBoxProxyCore(
            libboxRuntime = fakeRuntime,
            configBuilder = SingBoxConfigBuilder(),
            vpnBypassSocketFactory = DefaultVpnBypassSocketFactory(),
            setupOptionsProvider = { LibboxSetupOptions("/b", "/w", "/t") },
            maxConcurrentCoreInstances = 1
        )

        val job = launch {
            core.startLocalProbe(testConfig(1L), socksPort = 21001)
        }
        entered.await()
        job.cancel()
        releaseStart.complete(Unit)
        job.join()

        assertEquals(1, fakeRuntime.startedServices.size)
        assertEquals(
            listOf(fakeRuntime.startedServices.single().handle.handleId),
            fakeRuntime.stoppedHandleIds
        )

        // Ensure semaphore permit was released so subsequent probes can still acquire it
        fakeRuntime.onStartEntered = null
        val second = core.startLocalProbe(testConfig(2L), socksPort = 21002)
        assertTrue(second.isSuccess)
        core.stopLocalProbe(second.getOrThrow())
    }

    @Test
    fun `probeLatencyBatch uses native batch when available and falls back to bounded local probes otherwise`() = runTest {
        val configs = listOf(testConfig(10L), testConfig(20L))

        // Native batch path
        val nativeRuntime = FakeLibboxRuntime(
            isAvailable = true,
            batchLatencyOverride = mapOf(10L to 85, 20L to null)
        )
        val nativeCore = SingBoxProxyCore(
            libboxRuntime = nativeRuntime,
            configBuilder = SingBoxConfigBuilder(),
            vpnBypassSocketFactory = DefaultVpnBypassSocketFactory(),
            setupOptionsProvider = { LibboxSetupOptions("/b", "/w", "/t") },
            localPortAllocator = { 22000 }
        )
        val nativeResults = nativeCore.probeLatencyBatch(configs, "https://www.gstatic.com/generate_204", 3000)
            .toList()
            .toMap()
        assertEquals(mapOf(10L to 85, 20L to null), nativeResults)
        assertTrue(nativeRuntime.startedServices.isEmpty())

        // Fallback bounded local probe path
        val fallbackRuntime = FakeLibboxRuntime(isAvailable = true, batchLatencyOverride = null)
        val portSeq = AtomicInteger(23000)
        val fallbackCore = SingBoxProxyCore(
            libboxRuntime = fallbackRuntime,
            configBuilder = SingBoxConfigBuilder(),
            vpnBypassSocketFactory = DefaultVpnBypassSocketFactory(),
            setupOptionsProvider = { LibboxSetupOptions("/b", "/w", "/t") },
            maxConcurrentCoreInstances = 2,
            localPortAllocator = { portSeq.incrementAndGet() },
            localSocksProber = { handle, _, _ -> if (handle.socksPort == 23001) 42 else 99 }
        )
        val fallbackResults = fallbackCore.probeLatencyBatch(configs, "https://www.gstatic.com/generate_204", 3000)
            .toList()
            .toMap()
        assertEquals(mapOf(10L to 42, 20L to 99), fallbackResults)
        assertEquals(2, fallbackRuntime.stoppedHandleIds.size)
    }

    @Test
    fun `unavailable LibboxRuntime reports isCoreBinaryAvailable false and fails start with CORE_RUNTIME`() = runTest {
        val unavailableRuntime = FakeLibboxRuntime(isAvailable = false)
        val core = SingBoxProxyCore(
            libboxRuntime = unavailableRuntime,
            configBuilder = SingBoxConfigBuilder(),
            vpnBypassSocketFactory = object : VpnBypassSocketFactory {
                override fun resolveHost(host: String): Array<InetAddress> = emptyArray()
                override fun createDirectSocketFactory(): SocketFactory = SocketFactory.getDefault()
                override fun createDirectSslSocketFactory(): SSLSocketFactory =
                    SSLSocketFactory.getDefault() as SSLSocketFactory
                override fun protectSocket(socket: Socket): Boolean = true
                override fun setActiveVpnProtector(
                    protector: ((Socket) -> Boolean)?,
                    underlyingNetworkProvider: (() -> Network?)?
                ) {}
            }
        )

        assertFalse(core.isCoreBinaryAvailable())
        val err = core.startLocalProbe(testConfig(), 18081).exceptionOrNull() as ProxyCoreException
        assertEquals(ProxyCoreErrorKind.CORE_RUNTIME, err.kind)
    }

    @Test
    fun `concurrent local probes use unique ephemeral cache_file paths and delete cache files on stop`() = runTest {
        val baseDir = tempFolder.newFolder("sb_base")
        val workDir = tempFolder.newFolder("sb_work")
        val tmpDir = tempFolder.newFolder("sb_tmp")
        val fakeRuntime = FakeLibboxRuntime(isAvailable = true)
        val core = SingBoxProxyCore(
            libboxRuntime = fakeRuntime,
            configBuilder = SingBoxConfigBuilder(),
            vpnBypassSocketFactory = DefaultVpnBypassSocketFactory(),
            setupOptionsProvider = {
                LibboxSetupOptions(
                    basePath = baseDir.absolutePath,
                    workingPath = workDir.absolutePath,
                    tempPath = tmpDir.absolutePath
                )
            },
            maxConcurrentCoreInstances = 3
        )

        val h1 = core.startLocalProbe(testConfig(1L), socksPort = 26001).getOrThrow()
        val h2 = core.startLocalProbe(testConfig(2L), socksPort = 26002).getOrThrow()
        val h3 = core.startLocalProbe(testConfig(3L), socksPort = 26003).getOrThrow()

        val pathRegex = Regex("\"path\":\\s*\"([^\"]+)\"")
        val emittedPaths = fakeRuntime.startedServices.mapNotNull { inv ->
            assertTrue(inv.configJson.contains("\"enabled\": false"))
            assertTrue(inv.configJson.contains("\"store_rdrc\": false"))
            pathRegex.find(inv.configJson)?.groupValues?.get(1)
        }
        assertEquals(3, emittedPaths.size)
        assertEquals("Every concurrent probe must have an isolated cache DB path", 3, emittedPaths.toSet().size)

        // Simulate bbolt creating files on disk at those paths and verify stopLocalProbe deletes them
        emittedPaths.forEach { p ->
            File(p).writeText("simulated-bbolt-pages")
            File("$p.lock").writeText("")
        }
        core.stopLocalProbe(h1)
        core.stopLocalProbe(h2)
        core.stopLocalProbe(h3)

        emittedPaths.forEach { p ->
            assertFalse("Expected probe cache file $p to be deleted on stop", File(p).exists())
            assertFalse("Expected probe lock file $p.lock to be deleted on stop", File("$p.lock").exists())
        }
    }
}
