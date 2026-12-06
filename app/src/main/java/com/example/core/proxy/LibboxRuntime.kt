package com.example.core.proxy

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Process
import android.util.Log
import com.example.diagnostics.DiagnosticEventType
import com.example.diagnostics.DiagnosticLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import go.Seq
import io.nekohasekai.libbox.BridgeOptions
import io.nekohasekai.libbox.BridgeSession
import io.nekohasekai.libbox.CommandClient
import io.nekohasekai.libbox.CommandClientHandler
import io.nekohasekai.libbox.CommandClientOptions
import io.nekohasekai.libbox.CommandServer
import io.nekohasekai.libbox.CommandServerHandler
import io.nekohasekai.libbox.ConnectionOwner
import io.nekohasekai.libbox.Connections
import io.nekohasekai.libbox.InterfaceUpdateListener
import io.nekohasekai.libbox.Libbox
import io.nekohasekai.libbox.LocalDNSTransport
import io.nekohasekai.libbox.NeighborUpdateListener
import io.nekohasekai.libbox.NetworkInterface
import io.nekohasekai.libbox.NetworkInterfaceIterator
import io.nekohasekai.libbox.Notification
import io.nekohasekai.libbox.OutboundGroupIterator
import io.nekohasekai.libbox.OverrideOptions
import io.nekohasekai.libbox.PlatformInterface
import io.nekohasekai.libbox.PlatformUser
import io.nekohasekai.libbox.RoutePrefixIterator
import io.nekohasekai.libbox.SetupOptions
import io.nekohasekai.libbox.ShellSession
import io.nekohasekai.libbox.StatusMessage
import io.nekohasekai.libbox.StringIterator
import io.nekohasekai.libbox.SystemProxyStatus
import io.nekohasekai.libbox.TunOptions
import io.nekohasekai.libbox.WIFIState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Initialization paths and platform flags forwarded to `Libbox.setup(...)`.
 */
data class LibboxSetupOptions(
    val basePath: String,
    val workingPath: String,
    val tempPath: String,
    val fixAndroidStack: Boolean = true,
    val useMemoryLimit: Boolean = true,
    val stderrLogPath: String? = null,
    val oomKillerDisabled: Boolean = true,
    val oomKillerEnabled: Boolean = false,
    val powerReportEnabled: Boolean = false
)

/**
 * TUN interface parameters passed by the core runtime when opening the VPN TUN device.
 */
data class TunInterfaceOptions(
    val mtu: Int = 1500,
    val inet4Address: String = "172.19.0.1",
    val inet4PrefixLength: Int = 30,
    val inet6Address: String? = null,
    val inet6PrefixLength: Int = 126,
    val inet4Routes: List<String> = listOf("0.0.0.0/0"),
    val inet6Routes: List<String> = emptyList(),
    val dnsAddresses: List<String> = listOf("172.19.0.2"),
    val includePackages: Set<String> = emptySet(),
    val excludePackages: Set<String> = emptySet()
) {
    companion object {
        const val DEFAULT_TUN_IPV4 = "172.19.0.1"
        const val DEFAULT_TUN_IPV4_PREFIX = 30
        const val DEFAULT_TUN_IPV4_DNS = "172.19.0.2"
        const val DEFAULT_TUN_IPV6 = "fdfe:dcba:9876::1"
        const val DEFAULT_TUN_IPV6_PREFIX = 126
        const val DEFAULT_TUN_IPV6_DNS = "fdfe:dcba:9876::2"

        /**
         * Always binds an IPv6 TUN address and `::/0` route regardless of [VpnTunnelConfig.enableIpv6].
         * When IPv6 is disabled, routing `::/0` into the TUN prevents IPv6 traffic from leaking
         * around the VPN/Kill Switch onto the physical interface while `sing-box` rejects `::/0`.
         */
        fun fromVpnConfig(vpnConfig: VpnTunnelConfig): TunInterfaceOptions {
            val include = if (vpnConfig.splitTunnelMode == SplitTunnelMode.INCLUDE_ONLY) {
                vpnConfig.splitTunnelPackages
            } else {
                emptySet()
            }
            val exclude = if (vpnConfig.splitTunnelMode == SplitTunnelMode.EXCLUDE_SELECTED) {
                vpnConfig.splitTunnelPackages
            } else {
                emptySet()
            }
            return TunInterfaceOptions(
                mtu = vpnConfig.mtu,
                inet4Address = DEFAULT_TUN_IPV4,
                inet4PrefixLength = DEFAULT_TUN_IPV4_PREFIX,
                inet6Address = DEFAULT_TUN_IPV6,
                inet6PrefixLength = DEFAULT_TUN_IPV6_PREFIX,
                inet4Routes = listOf("0.0.0.0/0"),
                inet6Routes = listOf("::/0"),
                dnsAddresses = buildList {
                    add(DEFAULT_TUN_IPV4_DNS)
                    if (vpnConfig.enableIpv6) add(DEFAULT_TUN_IPV6_DNS)
                },
                includePackages = include,
                excludePackages = exclude
            )
        }
    }
}

/**
 * Metadata describing the currently active physical (non-VPN) default interface.
 */
data class UnderlyingInterfaceInfo(
    val interfaceName: String,
    val interfaceIndex: Int,
    val dnsServers: List<String> = emptyList(),
    val isMetered: Boolean = false
)

fun interface DefaultInterfaceListener {
    fun onDefaultInterfaceChanged(info: UnderlyingInterfaceInfo?)
}

/**
 * Android platform callbacks invoked by the sing-box runtime during TUN setup, outbound
 * socket protection (`VpnService.protect(fd)`), physical interface monitoring, and unexpected
 * core exit reporting.
 */
interface LibboxPlatformCallbacks {
    fun openTun(options: TunInterfaceOptions): Result<Int>
    fun protectSocketFd(fd: Int): Boolean
    fun startInterfaceMonitor(listener: DefaultInterfaceListener)
    fun stopInterfaceMonitor()
    fun getCurrentDefaultInterface(): UnderlyingInterfaceInfo?
    fun onServiceTerminated(error: ProxyCoreException?) {}
}

/**
 * Opaque handle referencing a running sing-box service instance managed by [LibboxRuntime].
 */
data class LibboxServiceHandle(
    val handleId: String,
    val isVpnMode: Boolean,
    val socksPort: Int? = null
)

/**
 * Clean abstraction over native `libbox` (`sing-box`).
 *
 * All types here are ProxyPulse's own domain types so tests can supply [FakeLibboxRuntime]
 * while production code binds [RealLibboxRuntime] backed directly by `io.nekohasekai.libbox.*`
 * (zero reflection).
 */
interface LibboxRuntime {
    val isAvailable: Boolean

    suspend fun setup(options: LibboxSetupOptions): Result<Unit>

    suspend fun startService(
        configJson: String,
        platformCallbacks: LibboxPlatformCallbacks
    ): Result<LibboxServiceHandle>

    suspend fun stopService(handle: LibboxServiceHandle)

    fun readTrafficStats(handle: LibboxServiceHandle): CoreTrafficStats?

    /**
     * Optional batch URL-test hook if the native `libbox` build exposes a single-call batch tester.
     * Returns `null` when unavailable so [SingBoxProxyCore] uses bounded concurrent [startService] probes.
     */
    suspend fun probeLatencyBatch(
        configsJson: List<Pair<Long, String>>,
        url: String,
        timeoutMs: Int
    ): Map<Long, Int?>? = null
}

/**
 * Production [LibboxRuntime] backed directly by `SagerNet/sing-box` `v1.14.7` (`app/libs/libbox.aar`).
 *
 * - Zero reflection (`Class.forName` is never used).
 * - Host-JVM / Robolectric safe: [isAvailable] guards `LinkageError` (`UnsatisfiedLinkError`,
 *   `ExceptionInInitializerError`, `NoClassDefFoundError`) when Android native `libbox.so` cannot
 *   load on a non-Android host JVM.
 * - Single-socket safety: `CommandServer` + `CommandClient` (`Libbox.CommandStatus`, 1s interval)
 *   are attached only to the active VPN service instance (`isVpnMode == true`), never to concurrent
 *   local Stage 2/3 probe instances.
 */
@Singleton
class RealLibboxRuntime private constructor(
    private val context: Context,
    private val diagnosticLogger: DiagnosticLogger?,
    @Suppress("UNUSED_PARAMETER") marker: Unit
) : LibboxRuntime {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        diagnosticLogger: DiagnosticLogger
    ) : this(context = context, diagnosticLogger = diagnosticLogger, marker = Unit)

    constructor(
        context: Context
    ) : this(context = context, diagnosticLogger = null, marker = Unit)

    private data class ActiveServiceRecord(
        val commandServer: CommandServer,
        val isVpnMode: Boolean,
        val callbacks: LibboxPlatformCallbacks,
        val commandClient: CommandClient? = null,
        val latestStats: AtomicReference<CoreTrafficStats> = AtomicReference(CoreTrafficStats()),
        val stoppingIntentionally: AtomicBoolean = AtomicBoolean(false),
        val closed: AtomicBoolean = AtomicBoolean(false)
    )

    private val handleSeq = AtomicInteger(0)
    private val activeServices = ConcurrentHashMap<String, ActiveServiceRecord>()
    private val vpnCommandLock = Any()

    override val isAvailable: Boolean
        get() = try {
            Libbox.version().isNotBlank()
        } catch (_: LinkageError) {
            false
        } catch (_: Throwable) {
            false
        }

    fun defaultSetupOptions(): LibboxSetupOptions {
        val baseDir = File(context.filesDir, "singbox").apply { mkdirs() }
        val workingDir = File(baseDir, "working").apply { mkdirs() }
        val tempDir = File(context.cacheDir, "singbox_tmp").apply { mkdirs() }
        return LibboxSetupOptions(
            basePath = baseDir.absolutePath,
            workingPath = workingDir.absolutePath,
            tempPath = tempDir.absolutePath,
            fixAndroidStack = true,
            useMemoryLimit = true,
            stderrLogPath = diagnosticLogger?.libboxStderrFilePath()
        )
    }

    override suspend fun setup(options: LibboxSetupOptions): Result<Unit> = withContext(Dispatchers.IO) {
        cleanupStaleCacheFiles(options)
        if (!isAvailable) {
            return@withContext Result.failure(
                ProxyCoreException(
                    kind = ProxyCoreErrorKind.CORE_RUNTIME,
                    message = "Native sing-box library (libbox) is unavailable on this runtime."
                )
            )
        }
        try {
            File(options.basePath).mkdirs()
            File(options.workingPath).mkdirs()
            File(options.tempPath).mkdirs()
            Seq.setContext(context.applicationContext)
            options.stderrLogPath?.takeIf { it.isNotBlank() }?.let { stderrPath ->
                runCatching { File(stderrPath).parentFile?.mkdirs() }
            }
            Libbox.setup(buildLibboxSetupOptions(options))
            Libbox.setLocale(Locale.getDefault().toLanguageTag())
            Result.success(Unit)
        } catch (t: Throwable) {
            diagnosticLogger?.logFailure(
                type = DiagnosticEventType.TEST_CONFIGURATION_FAILED,
                throwable = t,
                stage = "libbox_setup",
                flushImmediately = true
            )
            Result.failure(classifyLibboxError(t, "Failed to initialize sing-box"))
        }
    }

    internal fun cleanupStaleCacheFiles(options: LibboxSetupOptions) {
        val dirsToClean = buildSet {
            add(File(options.basePath))
            add(File(options.workingPath))
            runCatching { context.getExternalFilesDir(null) }.getOrNull()?.let { ext ->
                add(File(ext, "working"))
            }
        }
        val cacheFileNames = listOf("cache.db", "cache.db.lock", "vpn_cache.db", "vpn_cache.db.lock")
        for (dir in dirsToClean) {
            for (name in cacheFileNames) {
                val target = File(dir, name)
                if (target.exists()) {
                    runCatching { target.delete() }
                }
            }
        }
        val probeCacheDir = File(options.tempPath, "probe_caches")
        if (probeCacheDir.exists()) {
            runCatching { probeCacheDir.deleteRecursively() }
        }
    }

    override suspend fun startService(
        configJson: String,
        platformCallbacks: LibboxPlatformCallbacks
    ): Result<LibboxServiceHandle> = withContext(Dispatchers.IO) {
        if (!isAvailable) {
            return@withContext Result.failure(
                ProxyCoreException(
                    kind = ProxyCoreErrorKind.CORE_RUNTIME,
                    message = "Native sing-box library (libbox) is unavailable on this runtime."
                )
            )
        }

        val isVpnMode = configJson.contains("\"${SingBoxConfigBuilder.TAG_TUN_IN}\"")
        val handleId = "libbox-${handleSeq.incrementAndGet()}"
        var commandServer: CommandServer? = null
        var commandClient: CommandClient? = null
        val stoppingIntentionally = AtomicBoolean(false)
        val latestStats = AtomicReference(CoreTrafficStats())

        try {
            val platformAdapter = AndroidPlatformInterfaceAdapter(
                context = context.applicationContext,
                callbacks = platformCallbacks,
                isVpnMode = isVpnMode,
                diagnosticLogger = diagnosticLogger
            )

            val serverHandler = object : CommandServerHandler {
                override fun connectSSHAgent(): Int = -1

                override fun getSystemProxyStatus(): SystemProxyStatus {
                    return SystemProxyStatus().apply {
                        available = false
                        enabled = false
                    }
                }

                override fun serviceReload() = Unit

                override fun serviceStop() {
                    if (!stoppingIntentionally.get()) {
                        platformCallbacks.onServiceTerminated(null)
                    }
                }

                override fun setSystemProxyEnabled(isEnabled: Boolean) = Unit

                override fun triggerNativeCrash() = Unit

                override fun writeDebugMessage(message: String?) = Unit
            }

            val server = CommandServer(serverHandler, platformAdapter)
            commandServer = server

            // Start the sing-box core service via startOrReloadService
            server.startOrReloadService(configJson, OverrideOptions())

            if (isVpnMode) {
                synchronized(vpnCommandLock) {
                    runCatching {
                        server.start()

                        val clientOptions = CommandClientOptions().apply {
                            addCommand(Libbox.CommandStatus)
                            statusInterval = STATUS_INTERVAL_NS
                        }
                        val client = CommandClient(
                            object : CommandClientHandler {
                                override fun clearLogs() = Unit
                                override fun connected() = Unit
                                override fun disconnected(message: String?) = Unit
                                override fun initializeClashMode(
                                    modeList: StringIterator?,
                                    currentMode: String?
                                ) = Unit

                                override fun setDefaultLogLevel(level: Int) = Unit
                                override fun updateClashMode(newMode: String?) = Unit
                                override fun writeConnectionEvents(message: io.nekohasekai.libbox.ConnectionEvents?) = Unit
                                override fun writeGroups(message: OutboundGroupIterator?) = Unit
                                override fun writeLogs(messageList: io.nekohasekai.libbox.LogIterator?) = Unit
                                override fun writeOutbounds(message: io.nekohasekai.libbox.OutboundGroupItemIterator?) = Unit

                                override fun writeStatus(message: StatusMessage?) {
                                    if (message == null || !message.trafficAvailable) return
                                    latestStats.set(
                                        CoreTrafficStats(
                                            uploadBytesPerSec = message.uplink.coerceAtLeast(0L),
                                            downloadBytesPerSec = message.downlink.coerceAtLeast(0L),
                                            totalUploadBytes = message.uplinkTotal.coerceAtLeast(0L),
                                            totalDownloadBytes = message.downlinkTotal.coerceAtLeast(0L),
                                            activeConnections = message.connectionsIn.coerceAtLeast(0)
                                        )
                                    )
                                }
                            },
                            clientOptions
                        )
                        client.connect()
                        commandClient = client
                    }.onFailure { cmdErr ->
                        safeLogW("CommandServer/CommandClient stats attach skipped: ${cmdErr.message}")
                        runCatching { commandClient?.disconnect() }
                        commandClient = null
                    }
                }
            }

            activeServices[handleId] = ActiveServiceRecord(
                commandServer = server,
                isVpnMode = isVpnMode,
                callbacks = platformCallbacks,
                commandClient = commandClient,
                latestStats = latestStats,
                stoppingIntentionally = stoppingIntentionally
            )
            if (!isVpnMode) {
                diagnosticLogger?.onNativeProbeCreated()
                diagnosticLogger?.logEvent(
                    type = DiagnosticEventType.NATIVE_TEST_INSTANCE_CREATED,
                    detail = "handle=$handleId"
                )
            }

            Result.success(
                LibboxServiceHandle(
                    handleId = handleId,
                    isVpnMode = isVpnMode
                )
            )
        } catch (t: Throwable) {
            stoppingIntentionally.set(true)
            runCatching { commandClient?.disconnect() }
            runCatching { commandServer?.closeService() }
            runCatching { commandServer?.close() }
            runCatching { platformCallbacks.stopInterfaceMonitor() }
            if (!isVpnMode) {
                diagnosticLogger?.logFailure(
                    type = DiagnosticEventType.TEST_CONFIGURATION_FAILED,
                    throwable = t,
                    stage = "native_start",
                    detail = "handle=$handleId"
                )
            }
            Result.failure(classifyLibboxError(t, "Failed to start sing-box service"))
        }
    }

    override suspend fun stopService(handle: LibboxServiceHandle) = withContext(Dispatchers.IO) {
        val record = activeServices.remove(handle.handleId) ?: return@withContext
        if (!record.closed.compareAndSet(false, true)) return@withContext
        record.stoppingIntentionally.set(true)
        if (!record.isVpnMode) {
            diagnosticLogger?.logEvent(
                type = DiagnosticEventType.NATIVE_CLEANUP_STARTED,
                detail = "handle=${handle.handleId}"
            )
        }
        if (record.isVpnMode) {
            synchronized(vpnCommandLock) {
                runCatching { record.commandClient?.disconnect() }
            }
        }
        val closeServiceResult = runCatching { record.commandServer.closeService() }
        val closeServerResult = runCatching { record.commandServer.close() }
        runCatching { record.callbacks.stopInterfaceMonitor() }
        if (!record.isVpnMode) {
            diagnosticLogger?.onNativeProbeClosed()
            if (closeServiceResult.isFailure || closeServerResult.isFailure) {
                val err = closeServiceResult.exceptionOrNull() ?: closeServerResult.exceptionOrNull()
                diagnosticLogger?.logFailure(
                    type = DiagnosticEventType.NATIVE_CLEANUP_FAILED,
                    throwable = err,
                    detail = "handle=${handle.handleId}",
                    flushImmediately = true
                )
                diagnosticLogger?.logFailure(
                    type = DiagnosticEventType.NATIVE_TEST_INSTANCE_CLOSED,
                    throwable = err,
                    detail = "handle=${handle.handleId} closeError"
                )
            } else {
                diagnosticLogger?.logEvent(
                    type = DiagnosticEventType.NATIVE_CLEANUP_COMPLETED,
                    detail = "handle=${handle.handleId}"
                )
                diagnosticLogger?.logEvent(
                    type = DiagnosticEventType.NATIVE_TEST_INSTANCE_CLOSED,
                    detail = "handle=${handle.handleId}"
                )
            }
        }
        Unit
    }

    override fun readTrafficStats(handle: LibboxServiceHandle): CoreTrafficStats? {
        return activeServices[handle.handleId]?.latestStats?.get()
    }

    /**
     * `libbox` v1.14.7 does not expose a standalone batch URL-test entrypoint over arbitrary config
     * JSONs (`CommandClient.urlTest` only tests groups inside an already-running service). Returns
     * `null` so [SingBoxProxyCore.probeLatencyBatch] runs bounded concurrent loopback probes.
     */
    override suspend fun probeLatencyBatch(
        configsJson: List<Pair<Long, String>>,
        url: String,
        timeoutMs: Int
    ): Map<Long, Int?>? = null

    private class AndroidPlatformInterfaceAdapter(
        private val context: Context,
        private val callbacks: LibboxPlatformCallbacks,
        private val isVpnMode: Boolean,
        private val diagnosticLogger: DiagnosticLogger?
    ) : PlatformInterface {

        override fun usePlatformAutoDetectInterfaceControl(): Boolean = true

        override fun autoDetectInterfaceControl(fd: Int) {
            val protected = runCatching { callbacks.protectSocketFd(fd) }.getOrDefault(false)
            if (!protected && isVpnMode) {
                throw IllegalStateException("VpnService.protect($fd) returned false")
            }
        }

        override fun openTun(options: TunOptions): Int {
            if (!isVpnMode) {
                throw IllegalStateException("Local probe instance cannot open TUN")
            }
            val tunInterfaceOptions = extractTunInterfaceOptions(options)
            return callbacks.openTun(tunInterfaceOptions).getOrThrow()
        }

        override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
            if (!isVpnMode) return
            callbacks.startInterfaceMonitor(
                DefaultInterfaceListener { info ->
                    forwardDefaultInterfaceUpdate(listener, info)
                }
            )
        }

        override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
            if (!isVpnMode) return
            runCatching { callbacks.stopInterfaceMonitor() }
        }

        override fun getInterfaces(): NetworkInterfaceIterator {
            val list = runCatching { enumerateNetworkInterfaces(context) }.getOrDefault(emptyList())
            return ListNetworkInterfaceIterator(list)
        }

        override fun underNetworkExtension(): Boolean = false

        override fun includeAllNetworks(): Boolean = false

        override fun findConnectionOwner(
            ipProtocol: Int,
            sourceAddress: String,
            sourcePort: Int,
            destinationAddress: String,
            destinationPort: Int
        ): ConnectionOwner {
            val owner = ConnectionOwner()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                if (cm != null) {
                    val uid = runCatching {
                        val src = InetSocketAddress(InetAddress.getByName(sourceAddress), sourcePort)
                        val dst = InetSocketAddress(InetAddress.getByName(destinationAddress), destinationPort)
                        cm.getConnectionOwnerUid(ipProtocol, src, dst)
                    }.getOrDefault(Process.INVALID_UID)
                    if (uid != Process.INVALID_UID) {
                        owner.userId = uid
                        val pkg = runCatching {
                            context.packageManager.getPackagesForUid(uid)?.firstOrNull().orEmpty()
                        }.getOrDefault("")
                        owner.userName = pkg
                        if (pkg.isNotEmpty()) {
                            owner.setAndroidPackageNames(ListStringIterator(listOf(pkg)))
                        }
                    }
                }
            }
            return owner
        }

        override fun readWIFIState(): WIFIState? = null

        override fun clearDNSCache() = Unit

        override fun sendNotification(notification: Notification?) = Unit

        override fun cancelNotification(tag: String?, id: Int) = Unit

        override fun checkPlatformShell() = Unit

        override fun closeNeighborMonitor(listener: NeighborUpdateListener?) = Unit

        override fun createBridge(options: BridgeOptions?): BridgeSession {
            throw UnsupportedOperationException("Bridge not supported")
        }

        override fun localDNSTransport(): LocalDNSTransport? = null

        override fun lookupSFTPServer(): String = ""

        override fun lookupUser(username: String?): PlatformUser? = null

        override fun openShellSession(
            user: PlatformUser?,
            command: String?,
            args: StringIterator?,
            dir: String?,
            cols: Int,
            rows: Int
        ): ShellSession {
            throw UnsupportedOperationException("Shell not supported")
        }

        override fun readSystemSSHHostKey(): String = ""

        override fun registerMyInterface(name: String?) = Unit

        override fun startNeighborMonitor(listener: NeighborUpdateListener?) = Unit

        override fun tailscaleHostname(): String = ""

        override fun usePlatformBridge(): Boolean = false

        override fun usePlatformShell(): Boolean = false
    }

    private class ListStringIterator(
        private val items: List<String>
    ) : StringIterator {
        private var index = 0
        override fun hasNext(): Boolean = index < items.size
        override fun len(): Int = items.size
        override fun next(): String = items[index++]
    }

    private class ListNetworkInterfaceIterator(
        private val items: List<NetworkInterface>
    ) : NetworkInterfaceIterator {
        private var index = 0
        override fun hasNext(): Boolean = index < items.size
        override fun next(): NetworkInterface = items[index++]
    }

    internal companion object {
        private const val TAG = "sing-box"
        private const val MAX_COMMAND_LOG_LINES = 300
        private val STATUS_INTERVAL_NS = TimeUnit.SECONDS.toNanos(1L)

        // Linux net/if.h link flags consumed by sing-tun/libbox NetworkInterface.Flags
        internal const val IFF_UP = 0x1
        internal const val IFF_BROADCAST = 0x2
        internal const val IFF_LOOPBACK = 0x8
        internal const val IFF_POINTOPOINT = 0x10
        internal const val IFF_RUNNING = 0x40
        internal const val IFF_MULTICAST = 0x1000

        internal fun buildLibboxSetupOptions(options: LibboxSetupOptions): SetupOptions {
            return SetupOptions().apply {
                basePath = options.basePath
                workingPath = options.workingPath
                tempPath = options.tempPath
                fixAndroidStack = options.fixAndroidStack
                logMaxLines = MAX_COMMAND_LOG_LINES.toLong()
                oomKillerDisabled = options.oomKillerDisabled
                oomKillerEnabled = options.oomKillerEnabled
                powerReportEnabled = options.powerReportEnabled
            }
        }

        internal fun forwardDefaultInterfaceUpdate(
            listener: InterfaceUpdateListener,
            info: UnderlyingInterfaceInfo?
        ) {
            if (info == null || info.interfaceIndex < 0 || info.interfaceName.isBlank()) {
                listener.updateDefaultInterface("", -1, false, false)
                runCatching { listener.updateNetworkPath("") }
            } else {
                listener.updateDefaultInterface(
                    info.interfaceName,
                    info.interfaceIndex,
                    info.isMetered,
                    false
                )
                runCatching { listener.updateNetworkPath(info.interfaceName) }
            }
        }

        internal fun extractTunInterfaceOptions(options: TunOptions): TunInterfaceOptions {
            val v4Prefixes = collectRoutePrefixes(options.inet4Address)
            val v6Prefixes = collectRoutePrefixes(options.inet6Address)
            val explicitV4Routes = collectRoutePrefixes(options.inet4RouteAddress).map { it.first }
            val explicitV6Routes = collectRoutePrefixes(options.inet6RouteAddress).map { it.first }
            val autoV4Routes = collectRoutePrefixes(options.inet4RouteRange).map { it.first }
            val autoV6Routes = collectRoutePrefixes(options.inet6RouteRange).map { it.first }

            val v4Primary = v4Prefixes.firstOrNull()
            val v6Primary = v6Prefixes.firstOrNull()
            val dnsServers = runCatching { collectStrings(options.dnsServerAddress) }
                .getOrDefault(emptyList())
                .filter { it.isNotBlank() }

            return TunInterfaceOptions(
                mtu = options.mtu.takeIf { it > 0 } ?: 1500,
                inet4Address = v4Primary?.second ?: TunInterfaceOptions.DEFAULT_TUN_IPV4,
                inet4PrefixLength = v4Primary?.third ?: TunInterfaceOptions.DEFAULT_TUN_IPV4_PREFIX,
                inet6Address = v6Primary?.second ?: TunInterfaceOptions.DEFAULT_TUN_IPV6,
                inet6PrefixLength = v6Primary?.third ?: TunInterfaceOptions.DEFAULT_TUN_IPV6_PREFIX,
                inet4Routes = explicitV4Routes.ifEmpty { autoV4Routes }.ifEmpty { listOf("0.0.0.0/0") },
                inet6Routes = explicitV6Routes.ifEmpty { autoV6Routes }.ifEmpty { listOf("::/0") },
                dnsAddresses = dnsServers.ifEmpty { listOf(TunInterfaceOptions.DEFAULT_TUN_IPV4_DNS) },
                includePackages = collectStrings(options.includePackage).toSet(),
                excludePackages = collectStrings(options.excludePackage).toSet()
            )
        }

        internal fun formatCidrAddress(hostAddress: String?, prefixLength: Int): String? {
            if (hostAddress.isNullOrBlank() || prefixLength !in 0..128) return null
            val cleanAddr = hostAddress.substringBefore('%').trim()
            if (cleanAddr.isEmpty()) return null
            val isIpv6 = cleanAddr.contains(':')
            if (!isIpv6 && prefixLength > 32) return null
            return "$cleanAddr/$prefixLength"
        }

        internal fun toLinuxLinkFlags(
            isUp: Boolean,
            isLoopback: Boolean,
            isPointToPoint: Boolean,
            supportsMulticast: Boolean
        ): Int {
            var flags = 0
            if (isUp) {
                flags = flags or IFF_UP or IFF_RUNNING
            }
            if (isLoopback) {
                flags = flags or IFF_LOOPBACK
            } else {
                flags = flags or IFF_BROADCAST
            }
            if (isPointToPoint) {
                flags = flags or IFF_POINTOPOINT
            }
            if (supportsMulticast) {
                flags = flags or IFF_MULTICAST
            }
            return flags
        }

        internal fun classifyLibboxError(error: Throwable, fallbackMessage: String): ProxyCoreException {
            if (error is ProxyCoreException) return error
            if (error is OutOfMemoryError || error.cause is OutOfMemoryError) {
                return ProxyCoreException(
                    kind = ProxyCoreErrorKind.OOM,
                    message = error.message ?: "Out of memory in sing-box core",
                    cause = error
                )
            }
            val msg = buildString {
                append(error.message.orEmpty())
                error.cause?.message?.let { causeMsg ->
                    if (causeMsg.isNotBlank()) {
                        if (isNotEmpty()) append(": ")
                        append(causeMsg)
                    }
                }
            }.ifBlank { fallbackMessage }
            val lower = msg.lowercase(Locale.ROOT)
            val kind = when {
                lower.contains("oom") || lower.contains("out of memory") -> ProxyCoreErrorKind.OOM
                lower.contains("address already in use") ||
                    lower.contains("bind:") ||
                    lower.contains("eaddrinuse") ||
                    lower.contains("permission denied") && lower.contains("listen") ->
                    ProxyCoreErrorKind.PORT_BIND
                lower.contains("decode config") ||
                    lower.contains("parse config") ||
                    lower.contains("check config") ||
                    lower.contains("unknown field") ||
                    lower.contains("invalid") ||
                    lower.contains("missing") && lower.contains("tag") ->
                    ProxyCoreErrorKind.CONFIG_INVALID
                else -> ProxyCoreErrorKind.CORE_RUNTIME
            }
            return ProxyCoreException(kind = kind, message = msg, cause = error)
        }

        private fun collectRoutePrefixes(iterator: RoutePrefixIterator?): List<Triple<String, String, Int>> {
            if (iterator == null) return emptyList()
            val out = mutableListOf<Triple<String, String, Int>>()
            while (iterator.hasNext()) {
                val item = iterator.next() ?: continue
                val addr = item.address()
                val prefix = item.prefix()
                val cidr = item.string().ifBlank { "$addr/$prefix" }
                out.add(Triple(cidr, addr, prefix))
            }
            return out
        }

        private fun collectStrings(iterator: StringIterator?): List<String> {
            if (iterator == null) return emptyList()
            val out = mutableListOf<String>()
            while (iterator.hasNext()) {
                val value = iterator.next()
                if (!value.isNullOrBlank()) out.add(value)
            }
            return out
        }

        @Suppress("DEPRECATION")
        private fun enumerateNetworkInterfaces(context: Context): List<NetworkInterface> {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val linkInfoByIfName = HashMap<String, Triple<Int, List<String>, Boolean>>()
            if (cm != null) {
                runCatching {
                    cm.allNetworks.forEach { network ->
                        val lp = cm.getLinkProperties(network) ?: return@forEach
                        val ifName = lp.interfaceName ?: return@forEach
                        val caps = cm.getNetworkCapabilities(network)
                        val type = when {
                            caps == null -> Libbox.InterfaceTypeOther
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> Libbox.InterfaceTypeWIFI
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> Libbox.InterfaceTypeCellular
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> Libbox.InterfaceTypeEthernet
                            else -> Libbox.InterfaceTypeOther
                        }
                        val dns = lp.dnsServers.mapNotNull { it.hostAddress?.substringBefore('%') }
                        val metered = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false
                        linkInfoByIfName[ifName] = Triple(type, dns, metered)
                    }
                }
            }

            val result = mutableListOf<NetworkInterface>()
            val sysInterfaces = runCatching {
                java.net.NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            }.getOrDefault(emptyList())

            for (nif in sysInterfaces) {
                val up = runCatching { nif.isUp }.getOrDefault(false)
                if (!up) continue
                val loopback = runCatching { nif.isLoopback }.getOrDefault(false)
                val p2p = runCatching { nif.isPointToPoint }.getOrDefault(false)
                val multicast = runCatching { nif.supportsMulticast() }.getOrDefault(false)
                val cidrs = nif.interfaceAddresses.mapNotNull { ia ->
                    formatCidrAddress(ia.address?.hostAddress, ia.networkPrefixLength.toInt())
                }
                if (cidrs.isEmpty()) continue

                val linkMeta = linkInfoByIfName[nif.name]
                val mtuValue = runCatching { nif.mtu }.getOrDefault(1500).takeIf { it > 0 } ?: 1500
                val libboxIf = NetworkInterface().apply {
                    index = nif.index
                    mtu = mtuValue
                    name = nif.name
                    addresses = ListStringIterator(cidrs)
                    flags = toLinuxLinkFlags(
                        isUp = up,
                        isLoopback = loopback,
                        isPointToPoint = p2p,
                        supportsMulticast = multicast
                    )
                    type = linkMeta?.first ?: Libbox.InterfaceTypeOther
                    dnsServer = ListStringIterator(linkMeta?.second.orEmpty())
                    metered = linkMeta?.third ?: false
                }
                result.add(libboxIf)
            }
            return result
        }

        private fun safeLogD(message: String) {
            try {
                Log.d(TAG, message)
            } catch (_: RuntimeException) {
                // Ignore android.util.Log stub in plain JVM unit tests.
            }
        }

        private fun safeLogW(message: String) {
            try {
                Log.w(TAG, message)
            } catch (_: RuntimeException) {
                // Ignore android.util.Log stub in plain JVM unit tests.
            }
        }
    }
}

