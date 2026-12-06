package com.example.vpn

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import com.example.core.i18n.AppLanguage
import com.example.core.proxy.DefaultInterfaceListener
import com.example.core.proxy.LibboxPlatformCallbacks
import com.example.core.proxy.ProxyCore
import com.example.core.proxy.ProxyCoreErrorKind
import com.example.core.proxy.ProxyCoreException
import com.example.core.proxy.SingBoxConfigBuilder
import com.example.core.proxy.TunInterfaceOptions
import com.example.core.proxy.UnderlyingInterfaceInfo
import com.example.core.proxy.VpnBypassSocketFactory
import com.example.core.proxy.VpnTunnelConfig
import com.example.data.local.dao.ConfigSourceDao
import com.example.data.local.dao.ProxyConfigDao
import com.example.data.local.mapper.toDomain
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.preferences.UserSettings
import com.example.data.repository.BuiltInRepositoryRegistry
import com.example.domain.model.ProxyConfig
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject

/**
 * Android [VpnService] hosting the TUN interface, deterministic physical network tracking
 * (`UnderlyingNetworkTracker` + `setUnderlyingNetworks`), Kill Switch TUN persistence during
 * server switching or unexpected core exit, active through-tunnel health monitoring feeding
 * [AutoSwitchCoordinator], Always-On / sticky recovery, and throttled locale-aware notifications.
 *
 * ### Android 14+ Foreground Service Type (`specialUse` vs `systemExempted`)
 * Android's *Foreground service types* guide lists `"VPN apps (configured using Settings > Network & Internet > VPN)"`
 * among the criteria for `systemExempted`, noting: *"Otherwise, declaring this type causes the system
 * to throw a `ForegroundServiceTypeNotAllowedException`."* Because `ProxyVpnService` calls
 * `startForeground()` in `onCreate()` before `Builder.establish()` / Settings VPN configuration may be
 * satisfied, we declare `specialUse` (`FOREGROUND_SERVICE_TYPE_SPECIAL_USE`, which has no runtime
 * prerequisites) with `PROPERTY_SPECIAL_USE_FGS_SUBTYPE`. Actual `systemExempted` behavior across
 * OEMs and Play Console review of `specialUse` for a VPN app cannot be verified in this container.
 */
@AndroidEntryPoint
class ProxyVpnService : VpnService() {

    @Inject lateinit var proxyCore: ProxyCore
    @Inject lateinit var configDao: ProxyConfigDao
    @Inject lateinit var sourceDao: ConfigSourceDao
    @Inject lateinit var userPreferencesRepository: UserPreferencesRepository
    @Inject lateinit var vpnBypassSocketFactory: VpnBypassSocketFactory
    @Inject lateinit var vpnConnectionManager: VpnConnectionManager
    @Inject lateinit var notificationHelper: VpnNotificationHelper
    @Inject lateinit var tunnelHealthMonitor: TunnelHealthMonitor

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val networkTracker = UnderlyingNetworkTracker()
    private val knownNetworks = ConcurrentHashMap<Long, Network>()
    private val underlyingNetworkRef = AtomicReference<Network?>(null)
    private val interfaceListenerRef = AtomicReference<DefaultInterfaceListener?>(null)
    private val activeTunPfdRef = AtomicReference<ParcelFileDescriptor?>(null)
    private val activeSessionTokenRef = AtomicLong(0L)
    private val activeConfigRef = AtomicReference<ProxyConfig?>(null)

    private val notificationThrottler = NotificationUpdateThrottler()

    private var networkCallbacksRegistered = false
    private var notificationObserverJob: Job? = null
    private var connectionJob: Job? = null
    private var healthMonitorJob: Job? = null
    private var unexpectedExitJob: Job? = null

    @Volatile
    private var lastNotificationLanguage: AppLanguage = AppLanguage.SYSTEM

    private val commandProcessor by lazy {
        VpnServiceCommandProcessor(
            host = object : VpnServiceCommandHost {
                override fun cancelInFlightConnection() {
                    connectionJob?.cancel()
                    healthMonitorJob?.cancel()
                }

                override suspend fun stopProxyCore() {
                    proxyCore.stopVpn()
                }

                override fun closeTun() {
                    closeTunPfd()
                }

                override suspend fun getSettings(): UserSettings =
                    userPreferencesRepository.getCurrentSettings()

                override fun ensureKillSwitchHoldTun(vpnConfig: VpnTunnelConfig) {
                    this@ProxyVpnService.ensureKillSwitchHoldTun(vpnConfig)
                }

                override fun startTunnel(
                    requestedConfigId: Long?,
                    keepTunOnFailure: Boolean,
                    sessionToken: Long?
                ) {
                    startOrSwitchTunnel(
                        requestedConfigId = requestedConfigId,
                        keepTunOnFailure = keepTunOnFailure,
                        incomingSessionToken = sessionToken
                    )
                }

                override suspend fun onServiceStopped(
                    keepKillSwitch: Boolean,
                    errorKind: ProxyCoreErrorKind?,
                    detail: String?,
                    lastConfig: ProxyConfig?,
                    sessionToken: Long?
                ) {
                    vpnConnectionManager.onServiceStopped(
                        keepKillSwitch = keepKillSwitch,
                        errorKind = errorKind,
                        detail = detail,
                        lastConfig = lastConfig,
                        sessionToken = sessionToken
                    )
                }

                override suspend fun selectReplacementConfig(excludeId: Long?): ProxyConfig? {
                    val effectiveExclude = (vpnConnectionManager.vpnState.value as? VpnState.Connected)?.config?.id
                        ?: activeConfigRef.get()?.id
                        ?: excludeId
                    val settings = userPreferencesRepository.getCurrentSettings()
                    val sources = sourceDao.getAllSources().map { it.toDomain() }
                    val rawCandidates = configDao.getEnabledOrderedByBest().map { it.toDomain() }
                    val eligibleCandidates = BuiltInRepositoryRegistry
                        .filterEligibleConfigs(rawCandidates, sources, settings)
                        .filter { SingBoxConfigBuilder.isConfigEngineCompatible(it) }
                    val pool = eligibleCandidates.ifEmpty { rawCandidates }
                    return pool.firstOrNull { it.id != effectiveExclude } ?: pool.firstOrNull()
                }

                override suspend fun requestSwitchTo(config: ProxyConfig, reason: SwitchReason) {
                    vpnConnectionManager.switchTo(config, reason)
                }

                override fun stopForegroundAndCancelNotification() {
                    this@ProxyVpnService.stopForegroundAndCancelNotification()
                }

                override fun stopServiceSelf() {
                    stopSelf()
                }
            }
        )
    }

    private val physicalNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            knownNetworks[network.networkHandle] = network
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val caps = cm.getNetworkCapabilities(network)
            val bestId = networkTracker.onAvailableOrUpdated(toSnapshot(network, caps))
            applyBestUnderlyingNetwork(bestId)
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            knownNetworks[network.networkHandle] = network
            val bestId = networkTracker.onAvailableOrUpdated(toSnapshot(network, networkCapabilities))
            applyBestUnderlyingNetwork(bestId)
        }

        override fun onLost(network: Network) {
            val handle = network.networkHandle
            knownNetworks.remove(handle)
            val bestId = networkTracker.onLost(handle)
            applyBestUnderlyingNetwork(bestId)
        }
    }

    private val defaultNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val caps = cm.getNetworkCapabilities(network)
            if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true) {
                knownNetworks[network.networkHandle] = network
            }
            val bestId = networkTracker.onDefaultNetworkChanged(toSnapshot(network, caps))
            applyBestUnderlyingNetwork(bestId)
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) {
                knownNetworks[network.networkHandle] = network
            }
            val bestId = networkTracker.onDefaultNetworkChanged(toSnapshot(network, networkCapabilities))
            applyBestUnderlyingNetwork(bestId)
        }

        override fun onLost(network: Network) {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val caps = cm.getNetworkCapabilities(network)
            if (caps == null || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)) {
                val bestId = networkTracker.onDefaultNetworkChanged(null)
                applyBestUnderlyingNetwork(bestId)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        isServiceAlive.set(true)
        registerUnderlyingNetworkMonitor()
        vpnBypassSocketFactory.setActiveVpnProtector(
            protector = { socket -> protect(socket) },
            underlyingNetworkProvider = { underlyingNetworkRef.get() }
        )
        vpnBypassSocketFactory.setActiveVpnFdProtector { fd -> protect(fd) }
        startForegroundCompat(vpnConnectionManager.vpnState.value, lastNotificationLanguage)
        observeNotificationUpdates()
        observeUnexpectedCoreExits()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        val configId = intent?.getLongExtra(EXTRA_CONFIG_ID, -1L) ?: -1L
        val isExplicitUserStart = intent?.getBooleanExtra(EXTRA_EXPLICIT_USER_START, false) == true
        val sessionToken = intent?.getLongExtra(EXTRA_SESSION_TOKEN, 0L)?.takeIf { it > 0L }
        val systemAlwaysOn = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isAlwaysOn

        val input = VpnCommandInput(
            action = action,
            configId = configId,
            isExplicitUserStart = isExplicitUserStart,
            sessionToken = sessionToken,
            isSystemAlwaysOn = systemAlwaysOn
        )

        serviceScope.launch {
            commandProcessor.handleCommand(input)
        }

        return if (action == ACTION_DISCONNECT) START_NOT_STICKY else START_STICKY
    }

    override fun onRevoke() {
        connectionJob?.cancel()
        healthMonitorJob?.cancel()
        stopForegroundAndCancelNotification()
        processCleanupScope.launch {
            withContext(NonCancellable) {
                try {
                    withTimeoutOrNull(VpnServiceDestroyCleanup.DEFAULT_STOP_TIMEOUT_MS) {
                        proxyCore.stopVpn()
                    }
                } finally {
                    closeTunPfd()
                    vpnConnectionManager.onServiceRevoked()
                }
            }
            stopSelf()
        }
        super.onRevoke()
    }

    override fun onDestroy() {
        isServiceAlive.set(false)
        connectionJob?.cancel()
        healthMonitorJob?.cancel()
        unexpectedExitJob?.cancel()
        stopForegroundAndCancelNotification()
        unregisterUnderlyingNetworkMonitor()
        vpnBypassSocketFactory.setActiveVpnProtector(null, null)
        vpnBypassSocketFactory.setActiveVpnFdProtector(null)
        VpnServiceDestroyCleanup.scheduleDestroyCleanup(
            processScope = processCleanupScope,
            stopTimeoutMs = VpnServiceDestroyCleanup.DEFAULT_STOP_TIMEOUT_MS,
            stopProxyCore = { proxyCore.stopVpn() },
            closeTun = { closeTunPfd() }
        )
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startOrSwitchTunnel(
        requestedConfigId: Long?,
        keepTunOnFailure: Boolean,
        incomingSessionToken: Long?
    ) {
        connectionJob?.cancel()
        healthMonitorJob?.cancel()
        connectionJob = serviceScope.launch {
            val settings = userPreferencesRepository.getCurrentSettings()
            lastNotificationLanguage = settings.language
            val targetConfig = resolveTargetConfig(requestedConfigId, settings)
            if (targetConfig == null) {
                vpnConnectionManager.onServiceStartFailed(
                    errorKind = ProxyCoreErrorKind.CONFIG_INVALID,
                    detail = "No enabled config available",
                    lastConfig = null,
                    killSwitchHoldingTun = false,
                    sessionToken = incomingSessionToken
                )
                stopForegroundAndCancelNotification()
                stopSelf()
                return@launch
            }

            val effectiveToken = incomingSessionToken
                ?: vpnConnectionManager.beginServiceInitiatedSession(targetConfig)
            activeSessionTokenRef.set(effectiveToken)
            activeConfigRef.set(targetConfig)

            val acceptedConnecting = vpnConnectionManager.onServiceConnecting(
                config = targetConfig,
                sessionToken = effectiveToken
            )
            if (!acceptedConnecting) {
                return@launch
            }

            val tunnelConfig = settings.toVpnTunnelConfig()
            val platformCallbacks = createPlatformCallbacks(targetConfig, tunnelConfig)

            val startResult = proxyCore.startVpnWithPlatform(
                config = targetConfig,
                vpnConfig = tunnelConfig,
                platformCallbacks = platformCallbacks
            )

            if (startResult.isSuccess) {
                val acceptedEstablished = vpnConnectionManager.onTunnelEstablished(
                    config = targetConfig,
                    killSwitchActive = settings.killSwitchEnabled,
                    sessionToken = effectiveToken
                )
                if (acceptedEstablished) {
                    userPreferencesRepository.setActiveVpnSession(targetConfig.id, true)
                    healthMonitorJob = tunnelHealthMonitor.startMonitoring(serviceScope)
                } else {
                    withContext(NonCancellable) {
                        proxyCore.stopVpn()
                        closeTunPfd()
                    }
                }
            } else {
                val err = startResult.exceptionOrNull()
                val kind = (err as? ProxyCoreException)?.kind
                val holdKillSwitch = keepTunOnFailure && settings.killSwitchEnabled
                if (holdKillSwitch) {
                    ensureKillSwitchHoldTun(tunnelConfig)
                } else {
                    closeTunPfd()
                }
                val acceptedFailure = vpnConnectionManager.onServiceStartFailed(
                    errorKind = kind,
                    detail = err?.message,
                    lastConfig = targetConfig,
                    killSwitchHoldingTun = holdKillSwitch,
                    sessionToken = effectiveToken
                )
                if (acceptedFailure && !holdKillSwitch) {
                    userPreferencesRepository.setActiveVpnSession(targetConfig.id, false)
                    stopForegroundAndCancelNotification()
                    stopSelf()
                }
            }
        }
    }

    private fun observeUnexpectedCoreExits() {
        unexpectedExitJob?.cancel()
        unexpectedExitJob = serviceScope.launch {
            proxyCore.observeUnexpectedVpnExit().collect { error ->
                healthMonitorJob?.cancel()
                commandProcessor.handleUnexpectedCoreExit(
                    error = error,
                    activeConfig = activeConfigRef.get(),
                    sessionToken = activeSessionTokenRef.get().takeIf { it > 0L }
                )
            }
        }
    }

    private suspend fun resolveTargetConfig(
        requestedId: Long?,
        settings: UserSettings
    ): ProxyConfig? {
        val explicit = requestedId?.let { configDao.getById(it)?.toDomain() }
        if (explicit != null) return explicit
        val sources = sourceDao.getAllSources().map { it.toDomain() }
        val sourcesById = sources.associateBy { it.id }
        val saved = settings.activeConfigId
            ?.let { configDao.getById(it)?.toDomain() }
            ?.takeIf {
                it.isEnabled &&
                    SingBoxConfigBuilder.isConfigEngineCompatible(it) &&
                    BuiltInRepositoryRegistry.isConfigEligible(it, sourcesById, settings)
            }
        if (saved != null) return saved
        val rawCandidates = configDao.getEnabledOrderedByBest().map { it.toDomain() }
        return BuiltInRepositoryRegistry
            .filterEligibleConfigs(rawCandidates, sources, settings)
            .firstOrNull { SingBoxConfigBuilder.isConfigEngineCompatible(it) }
            ?: rawCandidates.firstOrNull { SingBoxConfigBuilder.isConfigEngineCompatible(it) }
            ?: rawCandidates.firstOrNull()
    }

    private fun createPlatformCallbacks(
        config: ProxyConfig,
        vpnConfig: VpnTunnelConfig
    ): LibboxPlatformCallbacks = object : LibboxPlatformCallbacks {
        override fun openTun(options: TunInterfaceOptions): Result<Int> {
            return openOrReuseTun(config, vpnConfig, options)
        }

        override fun protectSocketFd(fd: Int): Boolean = protect(fd)

        override fun startInterfaceMonitor(listener: DefaultInterfaceListener) {
            interfaceListenerRef.set(listener)
            listener.onDefaultInterfaceChanged(buildInterfaceInfo(underlyingNetworkRef.get()))
        }

        override fun stopInterfaceMonitor() {
            interfaceListenerRef.set(null)
        }

        override fun getCurrentDefaultInterface(): UnderlyingInterfaceInfo? =
            buildInterfaceInfo(underlyingNetworkRef.get())
    }

    /**
     * Opens a new TUN interface or reuses/dups the existing held TUN interface during switching so
     * no unencrypted packets leak to the physical network between proxy restarts.
     *
     * Always applies [TunConfigPlan] (which binds IPv4 + IPv6 `::/0` routes even when `enableIpv6=false`
     * and never calls `allowBypass()`).
     */
    private fun openOrReuseTun(
        config: ProxyConfig,
        vpnConfig: VpnTunnelConfig,
        options: TunInterfaceOptions
    ): Result<Int> {
        return runCatching {
            val existing = activeTunPfdRef.get()
            if (existing != null) {
                // Go's platformInterfaceWrapper.OpenTun calls dup(tunFd) internally without
                // closing the Java FD; return the active PFD's raw fd directly so no detached FD leaks.
                return@runCatching existing.fd
            }

            val plan = TunConfigPlan.forTunnel(config, vpnConfig, options)
            val builder = buildVpnInterface(plan)
            val established = builder.establish()
                ?: error("VpnService.Builder.establish() returned null (permission missing or revoked)")
            activeTunPfdRef.set(established)
            established.fd
        }
    }

    private fun ensureKillSwitchHoldTun(vpnConfig: VpnTunnelConfig) {
        if (activeTunPfdRef.get() != null) return
        runCatching {
            val plan = TunConfigPlan.forKillSwitchHold(vpnConfig)
            val pfd = buildVpnInterface(plan).establish()
            if (pfd != null) {
                activeTunPfdRef.set(pfd)
            }
        }
    }

    private fun buildVpnInterface(plan: TunConfigPlan): Builder {
        val builder = Builder()
            .setSession(plan.sessionName)
            .setMtu(plan.mtu)
            .setBlocking(plan.blocking)

        plan.addresses.forEach { addr ->
            builder.addAddress(addr.address, addr.prefixLength)
        }
        plan.routes.forEach { route ->
            builder.addRoute(route.address, route.prefixLength)
        }
        plan.dnsServers.forEach { dns ->
            builder.addDnsServer(dns)
        }
        if (plan.allowedPackages.isNotEmpty()) {
            plan.allowedPackages.forEach { pkg ->
                try {
                    packageManager.getPackageInfo(pkg, 0)
                    builder.addAllowedApplication(pkg)
                } catch (_: PackageManager.NameNotFoundException) {
                    // Ignore uninstalled package
                }
            }
        } else if (plan.disallowedPackages.isNotEmpty()) {
            plan.disallowedPackages.forEach { pkg ->
                try {
                    packageManager.getPackageInfo(pkg, 0)
                    builder.addDisallowedApplication(pkg)
                } catch (_: PackageManager.NameNotFoundException) {
                    // Ignore uninstalled package
                }
            }
        }
        return builder
    }

    private fun closeTunPfd() {
        val pfd = activeTunPfdRef.getAndSet(null) ?: return
        runCatching { pfd.close() }
    }

    private fun observeNotificationUpdates() {
        notificationObserverJob?.cancel()
        notificationThrottler.reset()
        notificationObserverJob = serviceScope.launch {
            combine(
                vpnConnectionManager.vpnState,
                userPreferencesRepository.settingsFlow
            ) { state, settings ->
                state to settings.language
            }
                .filter { (state, language) -> notificationThrottler.shouldEmit(state, language) }
                .collect { (state, language) ->
                    lastNotificationLanguage = language
                    val notification = notificationHelper.buildNotification(this@ProxyVpnService, language, state)
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                    nm?.notify(VpnNotificationHelper.NOTIFICATION_ID, notification)
                }
        }
    }

    private fun startForegroundCompat(state: VpnState, language: AppLanguage) {
        val notification = notificationHelper.buildNotification(this, language, state)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                VpnNotificationHelper.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(VpnNotificationHelper.NOTIFICATION_ID, notification)
        }
    }

    private fun stopForegroundAndCancelNotification() {
        notificationObserverJob?.cancel()
        notificationObserverJob = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        nm?.cancel(VpnNotificationHelper.NOTIFICATION_ID)
    }

    private fun registerUnderlyingNetworkMonitor() {
        if (networkCallbacksRegistered) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val physicalRequest = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching {
            cm.registerNetworkCallback(physicalRequest, physicalNetworkCallback)
            cm.registerDefaultNetworkCallback(defaultNetworkCallback)
            networkCallbacksRegistered = true
        }
        cm.activeNetwork?.let { active ->
            val caps = cm.getNetworkCapabilities(active)
            if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true) {
                knownNetworks[active.networkHandle] = active
                val bestId = networkTracker.onDefaultNetworkChanged(toSnapshot(active, caps))
                applyBestUnderlyingNetwork(bestId)
            }
        }
    }

    private fun unregisterUnderlyingNetworkMonitor() {
        if (!networkCallbacksRegistered) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(physicalNetworkCallback) }
        runCatching { cm.unregisterNetworkCallback(defaultNetworkCallback) }
        networkTracker.clear()
        knownNetworks.clear()
        networkCallbacksRegistered = false
    }

    private fun applyBestUnderlyingNetwork(bestNetworkId: Long?) {
        val bestNetwork = bestNetworkId?.let { knownNetworks[it] }
        val previous = underlyingNetworkRef.getAndSet(bestNetwork)
        if (previous?.networkHandle != bestNetwork?.networkHandle) {
            runCatching {
                setUnderlyingNetworks(bestNetwork?.let { arrayOf(it) })
            }
            interfaceListenerRef.get()?.onDefaultInterfaceChanged(buildInterfaceInfo(bestNetwork))
        }
    }

    private fun toSnapshot(network: Network, caps: NetworkCapabilities?): NetworkSnapshot {
        val transportRank = when {
            caps == null -> NetworkSnapshot.TRANSPORT_OTHER
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkSnapshot.TRANSPORT_ETHERNET
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkSnapshot.TRANSPORT_WIFI
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkSnapshot.TRANSPORT_CELLULAR
            else -> NetworkSnapshot.TRANSPORT_OTHER
        }
        return NetworkSnapshot(
            networkId = network.networkHandle,
            isNotVpn = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) == true,
            hasInternet = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true,
            isValidated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
            isCaptivePortal = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true,
            isNotMetered = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == true,
            transportRank = transportRank
        )
    }

    private fun buildInterfaceInfo(network: Network?): UnderlyingInterfaceInfo? {
        if (network == null) return null
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        val linkProps = cm.getLinkProperties(network)
        val caps = cm.getNetworkCapabilities(network)
        val ifName = linkProps?.interfaceName ?: return null
        val ifIndex = runCatching {
            java.net.NetworkInterface.getByName(ifName)?.index ?: -1
        }.getOrDefault(-1)
        if (ifIndex <= 0) return null
        val dns = linkProps.dnsServers.mapNotNull { it.hostAddress?.substringBefore('%') }
        val isMetered = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) == false
        return UnderlyingInterfaceInfo(
            interfaceName = ifName,
            interfaceIndex = ifIndex,
            dnsServers = dns,
            isMetered = isMetered
        )
    }

    companion object {
        const val ACTION_CONNECT = "com.example.vpn.ACTION_CONNECT"
        const val ACTION_SWITCH = "com.example.vpn.ACTION_SWITCH"
        const val ACTION_SWITCH_BEST = "com.example.vpn.ACTION_SWITCH_BEST"
        const val ACTION_DISCONNECT = "com.example.vpn.ACTION_DISCONNECT"
        const val ACTION_HOLD_KILL_SWITCH = "com.example.vpn.ACTION_HOLD_KILL_SWITCH"

        const val EXTRA_CONFIG_ID = "extra_config_id"
        const val EXTRA_EXPLICIT_USER_START = "extra_explicit_user_start"
        const val EXTRA_SESSION_TOKEN = "extra_session_token"

        val isServiceAlive = AtomicBoolean(false)
        private val processCleanupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
