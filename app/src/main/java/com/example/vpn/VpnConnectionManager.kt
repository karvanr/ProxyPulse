package com.example.vpn

import com.example.core.proxy.CoreTrafficStats
import com.example.core.proxy.ProxyCore
import com.example.core.proxy.ProxyCoreErrorKind
import com.example.core.proxy.SingBoxConfigBuilder
import com.example.data.local.dao.ConfigSourceDao
import com.example.data.local.dao.ProxyConfigDao
import com.example.data.local.mapper.toDomain
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.preferences.UserSettings
import com.example.data.repository.BuiltInRepositoryRegistry
import com.example.domain.model.ProxyConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns the singleton [StateFlow] of [VpnState], coordinates VPN permission preparation,
 * server switching, traffic counter projection, revocation handling, Quick Settings Tile refresh
 * triggers, and session-token isolation against stale asynchronous callbacks.
 *
 * Disconnect commands are explicitly split between:
 * - [requestDisconnect]: invoked by UI / Quick Settings Tile / callers; transitions state and
 *   issues exactly one [VpnServiceController.stopService] command.
 * - [onServiceStopped]: invoked solely by [ProxyVpnService] after stopping the core/TUN; updates
 *   state and session persistence without ever calling [VpnServiceController.stopService] again.
 */
@Singleton
class VpnConnectionManager(
    private val proxyCore: ProxyCore,
    private val configDao: ProxyConfigDao,
    private val serviceController: VpnServiceController,
    private val settingsProvider: suspend () -> UserSettings,
    private val persistActiveSession: suspend (Long?, Boolean) -> Unit,
    private val tileStateUpdater: TileStateUpdater = TileStateUpdater { },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val widgetStateUpdater: WidgetStateUpdater = WidgetStateUpdater { },
    private val sourceDao: ConfigSourceDao? = null
) {

    @Inject
    constructor(
        proxyCore: ProxyCore,
        configDao: ProxyConfigDao,
        sourceDao: ConfigSourceDao,
        serviceController: VpnServiceController,
        userPreferencesRepository: UserPreferencesRepository,
        tileStateUpdater: TileStateUpdater,
        widgetStateUpdater: WidgetStateUpdater
    ) : this(
        proxyCore = proxyCore,
        configDao = configDao,
        serviceController = serviceController,
        settingsProvider = { userPreferencesRepository.getCurrentSettings() },
        persistActiveSession = { configId, running ->
            userPreferencesRepository.setActiveVpnSession(configId, running)
        },
        tileStateUpdater = tileStateUpdater,
        widgetStateUpdater = widgetStateUpdater,
        sourceDao = sourceDao
    )

    private val managerScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val stateMutex = Mutex()
    private val _vpnState = MutableStateFlow<VpnState>(VpnState.Disconnected)
    val vpnState: StateFlow<VpnState> = _vpnState.asStateFlow()

    private val _userDisconnectedInSession = MutableStateFlow(false)
    val userDisconnectedInSession: StateFlow<Boolean> = _userDisconnectedInSession.asStateFlow()

    private val _userManuallyIntervenedInSession = MutableStateFlow(false)
    val userManuallyIntervenedInSession: StateFlow<Boolean> = _userManuallyIntervenedInSession.asStateFlow()

    private val tokenGenerator = AtomicLong(0L)
    private val lastWidgetTrafficUpdateMs = AtomicLong(0L)

    @Volatile
    private var activeSessionToken: Long = 0L

    @Volatile
    private var pendingConfigForPermission: ProxyConfig? = null

    fun isTunnelActiveOrConnecting(): Boolean {
        val s = _vpnState.value
        return s is VpnState.Connected || s is VpnState.Connecting || s is VpnState.Switching
    }

    init {
        managerScope.launch {
            proxyCore.observeTrafficStats().collect { stats ->
                onTrafficStatsUpdated(stats)
            }
        }
    }

    fun currentSessionToken(): Long = activeSessionToken

    suspend fun connect(config: ProxyConfig, isAutoConnect: Boolean = false): VpnConnectActionResult = stateMutex.withLock {
        if (!isAutoConnect) {
            _userDisconnectedInSession.value = false
            _userManuallyIntervenedInSession.value = true
        }
        if (!serviceController.isVpnPermissionGranted()) {
            pendingConfigForPermission = config
            _vpnState.update {
                VpnState.Error(
                    reason = VpnErrorReason.PERMISSION_REQUIRED,
                    lastConfig = config
                )
            }
            notifyExternalSurfaces()
            return@withLock VpnConnectActionResult.PermissionRequired(config)
        }

        if (!proxyCore.isCoreBinaryAvailable()) {
            pendingConfigForPermission = null
            activeSessionToken = tokenGenerator.incrementAndGet()
            persistActiveSession(config.id, false)
            _vpnState.update {
                VpnState.Error(
                    reason = VpnErrorReason.CORE_UNAVAILABLE,
                    detail = "sing-box native runtime is unavailable",
                    lastConfig = config
                )
            }
            tileStateUpdater.requestTileUpdate()
            return@withLock VpnConnectActionResult.Rejected(VpnErrorReason.CORE_UNAVAILABLE)
        }

        pendingConfigForPermission = null
        val newToken = tokenGenerator.incrementAndGet()
        activeSessionToken = newToken

        val current = _vpnState.value
        val activeConfig = when (current) {
            is VpnState.Connected -> current.config
            is VpnState.Connecting -> current.config
            is VpnState.Switching -> current.toConfig
            else -> null
        }

        persistActiveSession(config.id, true)
        if (activeConfig != null) {
            _vpnState.update {
                VpnState.Switching(
                    fromConfig = activeConfig,
                    toConfig = config,
                    reason = SwitchReason.MANUAL,
                    killSwitchHoldingTun = true
                )
            }
            serviceController.startConnectService(config.id, isSwitch = true, sessionToken = newToken)
        } else {
            _vpnState.update {
                VpnState.Connecting(
                    config = config,
                    startedAtMs = clockMs()
                )
            }
            serviceController.startConnectService(config.id, isSwitch = false, sessionToken = newToken)
        }
        tileStateUpdater.requestTileUpdate()
        VpnConnectActionResult.Started
    }

    suspend fun connectBest(): VpnConnectActionResult {
        val settings = settingsProvider()
        val sources = sourceDao?.getAllSources()?.map { it.toDomain() } ?: emptyList()
        val sourcesById = sources.associateBy { it.id }
        val preferred = settings.activeConfigId?.let { configDao.getById(it)?.toDomain() }
            ?.takeIf { cfg ->
                cfg.isEnabled &&
                    SingBoxConfigBuilder.isConfigEngineCompatible(cfg) &&
                    (sourceDao == null || BuiltInRepositoryRegistry.isConfigEligible(cfg, sourcesById, settings))
            }
        val best = preferred ?: run {
            val allEnabled = configDao.getEnabledOrderedByBest().map { it.toDomain() }
            val eligible = if (sourceDao == null) {
                allEnabled
            } else {
                BuiltInRepositoryRegistry.filterEligibleConfigs(allEnabled, sources, settings)
            }
            eligible.firstOrNull { SingBoxConfigBuilder.isConfigEngineCompatible(it) }
                ?: eligible.firstOrNull()
        }

        if (best == null) {
            stateMutex.withLock {
                _vpnState.update { VpnState.Error(VpnErrorReason.NO_VALID_CONFIG) }
            }
            tileStateUpdater.requestTileUpdate()
            return VpnConnectActionResult.Rejected(VpnErrorReason.NO_VALID_CONFIG)
        }
        return connect(best)
    }

    suspend fun onVpnPermissionResult(granted: Boolean): VpnConnectActionResult {
        if (!granted) {
            val failedConfig = pendingConfigForPermission
            pendingConfigForPermission = null
            stateMutex.withLock {
                _vpnState.update {
                    VpnState.Error(
                        reason = VpnErrorReason.PERMISSION_REQUIRED,
                        lastConfig = failedConfig
                    )
                }
            }
            tileStateUpdater.requestTileUpdate()
            return VpnConnectActionResult.Rejected(VpnErrorReason.PERMISSION_REQUIRED)
        }

        val pending = pendingConfigForPermission
        pendingConfigForPermission = null
        return if (pending != null) {
            connect(pending)
        } else {
            connectBest()
        }
    }

    suspend fun switchTo(config: ProxyConfig, reason: SwitchReason): VpnConnectActionResult =
        stateMutex.withLock {
            if (!serviceController.isVpnPermissionGranted()) {
                pendingConfigForPermission = config
                _vpnState.update {
                    VpnState.Error(
                        reason = VpnErrorReason.PERMISSION_REQUIRED,
                        lastConfig = config
                    )
                }
                tileStateUpdater.requestTileUpdate()
                return@withLock VpnConnectActionResult.PermissionRequired(config)
            }
            if (!proxyCore.isCoreBinaryAvailable()) {
                _vpnState.update {
                    VpnState.Error(
                        reason = VpnErrorReason.CORE_UNAVAILABLE,
                        lastConfig = config
                    )
                }
                tileStateUpdater.requestTileUpdate()
                return@withLock VpnConnectActionResult.Rejected(VpnErrorReason.CORE_UNAVAILABLE)
            }

            val newToken = tokenGenerator.incrementAndGet()
            activeSessionToken = newToken

            val fromConfig = currentConfigFrom(_vpnState.value)
            val settings = settingsProvider()
            _vpnState.update {
                VpnState.Switching(
                    fromConfig = fromConfig,
                    toConfig = config,
                    reason = reason,
                    killSwitchHoldingTun = settings.killSwitchEnabled || fromConfig != null
                )
            }
            persistActiveSession(config.id, true)
            serviceController.startConnectService(config.id, isSwitch = true, sessionToken = newToken)
            tileStateUpdater.requestTileUpdate()
            VpnConnectActionResult.Started
        }

    /**
     * UI / Quick Settings Tile / external caller disconnect request.
     * Invalidates any in-flight connect attempt via a fresh session token and dispatches
     * [VpnServiceController.stopService] exactly once.
     */
    suspend fun requestDisconnect(userInitiated: Boolean = true) = stateMutex.withLock {
        if (userInitiated) {
            _userDisconnectedInSession.value = true
            _userManuallyIntervenedInSession.value = true
        }
        pendingConfigForPermission = null
        val disconnectToken = tokenGenerator.incrementAndGet()
        activeSessionToken = disconnectToken

        val settings = settingsProvider()
        val keepKillSwitch = !userInitiated && settings.killSwitchEnabled
        val lastConfig = currentConfigFrom(_vpnState.value)

        persistActiveSession(lastConfig?.id, false)
        _vpnState.update {
            if (keepKillSwitch) {
                VpnState.Error(
                    reason = VpnErrorReason.START_FAILED,
                    lastConfig = lastConfig,
                    killSwitchHoldingTun = true
                )
            } else {
                VpnState.Disconnected
            }
        }
        serviceController.stopService(keepKillSwitchTun = keepKillSwitch, sessionToken = disconnectToken)
        tileStateUpdater.requestTileUpdate()
    }

    /**
     * Service-originated notification that [ProxyVpnService] has stopped the core (from
     * `ACTION_DISCONNECT`, `ACTION_HOLD_KILL_SWITCH`, or unexpected core exit).
     * Never dispatches [VpnServiceController.stopService] back to the service, breaking any loop.
     */
    suspend fun onServiceStopped(
        keepKillSwitch: Boolean,
        errorKind: ProxyCoreErrorKind? = null,
        detail: String? = null,
        lastConfig: ProxyConfig? = null,
        sessionToken: Long? = null
    ): Boolean = stateMutex.withLock {
        if (sessionToken != null && sessionToken != activeSessionToken) {
            return@withLock false
        }
        pendingConfigForPermission = null
        activeSessionToken = tokenGenerator.incrementAndGet()

        val resolvedLast = lastConfig ?: currentConfigFrom(_vpnState.value)
        persistActiveSession(resolvedLast?.id, false)
        _vpnState.update {
            if (keepKillSwitch) {
                VpnState.Error(
                    reason = mapErrorKind(errorKind),
                    detail = detail,
                    lastConfig = resolvedLast,
                    killSwitchHoldingTun = true
                )
            } else if (errorKind != null) {
                VpnState.Error(
                    reason = mapErrorKind(errorKind),
                    detail = detail,
                    lastConfig = resolvedLast,
                    killSwitchHoldingTun = false
                )
            } else {
                VpnState.Disconnected
            }
        }
        tileStateUpdater.requestTileUpdate()
        true
    }

    /**
     * Allocates and activates a session token when [ProxyVpnService] starts autonomously
     * (system Always-On VPN or `START_STICKY` recovery without a UI-originated token).
     */
    suspend fun beginServiceInitiatedSession(config: ProxyConfig): Long = stateMutex.withLock {
        val token = tokenGenerator.incrementAndGet()
        activeSessionToken = token
        _vpnState.update {
            VpnState.Connecting(
                config = config,
                startedAtMs = clockMs()
            )
        }
        tileStateUpdater.requestTileUpdate()
        token
    }

    fun onServiceConnecting(config: ProxyConfig, sessionToken: Long? = null): Boolean {
        if (sessionToken != null && sessionToken != activeSessionToken) return false
        var accepted = false
        _vpnState.update { current ->
            if (sessionToken != null && sessionToken != activeSessionToken) {
                current
            } else if (current is VpnState.Switching && current.toConfig.id == config.id) {
                accepted = true
                current
            } else {
                accepted = true
                VpnState.Connecting(
                    config = config,
                    startedAtMs = clockMs()
                )
            }
        }
        if (accepted) {
            tileStateUpdater.requestTileUpdate()
        }
        return accepted
    }

    fun onTunnelEstablished(
        config: ProxyConfig,
        killSwitchActive: Boolean,
        sessionToken: Long? = null
    ): Boolean {
        if (sessionToken != null && sessionToken != activeSessionToken) return false
        var accepted = false
        _vpnState.update { current ->
            if (sessionToken != null && sessionToken != activeSessionToken) {
                current
            } else {
                accepted = true
                VpnState.Connected(
                    config = config,
                    connectedAtMs = clockMs(),
                    killSwitchActive = killSwitchActive
                )
            }
        }
        if (accepted) {
            tileStateUpdater.requestTileUpdate()
        }
        return accepted
    }

    fun onServiceStartFailed(
        errorKind: ProxyCoreErrorKind?,
        detail: String?,
        lastConfig: ProxyConfig?,
        killSwitchHoldingTun: Boolean,
        sessionToken: Long? = null
    ): Boolean {
        if (sessionToken != null && sessionToken != activeSessionToken) return false
        var accepted = false
        _vpnState.update { current ->
            if (sessionToken != null && sessionToken != activeSessionToken) {
                current
            } else {
                accepted = true
                VpnState.Error(
                    reason = mapErrorKind(errorKind),
                    detail = detail,
                    lastConfig = lastConfig,
                    killSwitchHoldingTun = killSwitchHoldingTun
                )
            }
        }
        if (accepted) {
            tileStateUpdater.requestTileUpdate()
        }
        return accepted
    }

    fun onTunOpenFailed(lastConfig: ProxyConfig?, sessionToken: Long? = null): Boolean {
        if (sessionToken != null && sessionToken != activeSessionToken) return false
        var accepted = false
        _vpnState.update { current ->
            if (sessionToken != null && sessionToken != activeSessionToken) {
                current
            } else {
                accepted = true
                VpnState.Error(
                    reason = VpnErrorReason.TUN_OPEN_FAILED,
                    lastConfig = lastConfig,
                    killSwitchHoldingTun = false
                )
            }
        }
        if (accepted) {
            tileStateUpdater.requestTileUpdate()
        }
        return accepted
    }

    suspend fun onServiceRevoked() = stateMutex.withLock {
        pendingConfigForPermission = null
        activeSessionToken = tokenGenerator.incrementAndGet()
        persistActiveSession(null, false)
        _vpnState.update { VpnState.Disconnected }
        tileStateUpdater.requestTileUpdate()
    }

    /**
     * Reconciles in-memory [vpnState] after process death without wiping `lastRequestedVpnRunning`
     * while the OS may still be about to deliver a `START_STICKY` or Always-On service restart.
     */
    suspend fun reconcileAfterProcessDeath(
        serviceRunning: Boolean,
        autoReconnectIfExpected: Boolean = false
    ) {
        val settings = settingsProvider()
        if (serviceRunning) return

        if (autoReconnectIfExpected && settings.lastRequestedVpnRunning && serviceController.isVpnPermissionGranted()) {
            connectBest()
            return
        }

        stateMutex.withLock {
            if (!serviceRunning && _vpnState.value !is VpnState.Disconnected) {
                activeSessionToken = tokenGenerator.incrementAndGet()
                _vpnState.update { VpnState.Disconnected }
                tileStateUpdater.requestTileUpdate()
            }
        }
    }

    private fun notifyExternalSurfaces() {
        tileStateUpdater.requestTileUpdate()
        widgetStateUpdater.requestWidgetUpdate()
    }

    private fun onTrafficStatsUpdated(stats: CoreTrafficStats) {
        var isConnected = false
        _vpnState.update { cur ->
            if (cur is VpnState.Connected) {
                isConnected = true
                cur.copy(
                    bytesUp = stats.totalUploadBytes,
                    bytesDown = stats.totalDownloadBytes,
                    speedUpBps = stats.uploadBytesPerSec,
                    speedDownBps = stats.downloadBytesPerSec
                )
            } else {
                cur
            }
        }
        if (isConnected) {
            val now = clockMs()
            val last = lastWidgetTrafficUpdateMs.get()
            if (now - last >= 2_000L && lastWidgetTrafficUpdateMs.compareAndSet(last, now)) {
                widgetStateUpdater.requestWidgetUpdate()
            }
        }
    }

    private fun currentConfigFrom(state: VpnState): ProxyConfig? = when (state) {
        is VpnState.Connected -> state.config
        is VpnState.Connecting -> state.config
        is VpnState.Switching -> state.toConfig
        is VpnState.Error -> state.lastConfig
        VpnState.Disconnected -> null
    }

    private fun mapErrorKind(errorKind: ProxyCoreErrorKind?): VpnErrorReason = when (errorKind) {
        ProxyCoreErrorKind.CONFIG_INVALID -> VpnErrorReason.CONFIG_INVALID
        ProxyCoreErrorKind.CORE_RUNTIME,
        ProxyCoreErrorKind.PORT_BIND,
        ProxyCoreErrorKind.OOM -> VpnErrorReason.CORE_UNAVAILABLE
        null -> VpnErrorReason.START_FAILED
    }
}
