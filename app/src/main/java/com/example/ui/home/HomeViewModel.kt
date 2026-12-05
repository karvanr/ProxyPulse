package com.example.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.proxy.ProxyCore
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.preferences.UserSettings
import com.example.data.repository.BuiltInRepositoryRegistry
import com.example.data.repository.ProxyRepository
import com.example.data.repository.SourceRepository
import com.example.domain.model.ProxyConfig
import com.example.domain.testing.BestServerScorer
import com.example.domain.testing.ScoredServerCandidate
import com.example.vpn.SwitchReason
import com.example.vpn.TunnelHealthMonitor
import com.example.vpn.TunnelHealthStatus
import com.example.vpn.VpnConnectActionResult
import com.example.vpn.VpnConnectionManager
import com.example.vpn.VpnErrorReason
import com.example.vpn.VpnState
import com.example.worker.StartupAutomationCoordinator
import com.example.worker.StartupAutomationState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class HomeUiState(
    val vpnState: VpnState = VpnState.Disconnected,
    val healthStatus: TunnelHealthStatus = TunnelHealthStatus.Idle,
    val settings: UserSettings = UserSettings(),
    val selectedServer: ProxyConfig? = null,
    val bestAvailableServer: ProxyConfig? = null,
    val bestScoredCandidate: ScoredServerCandidate? = null,
    val startupState: StartupAutomationState = StartupAutomationState(),
    val isManualServerSelected: Boolean = false,
    val totalServersCount: Int = 0,
    val enabledServersCount: Int = 0,
    val healthyServersCount: Int = 0,
    val coreName: String = "",
    val isCoreAvailable: Boolean = false
)

sealed interface HomeUiEvent {
    data object RequestVpnPermission : HomeUiEvent
    data class ActionRejected(val reason: VpnErrorReason) : HomeUiEvent
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val vpnConnectionManager: VpnConnectionManager,
    private val tunnelHealthMonitor: TunnelHealthMonitor,
    private val userPreferencesRepository: UserPreferencesRepository,
    proxyRepository: ProxyRepository,
    sourceRepository: SourceRepository,
    private val proxyCore: ProxyCore,
    private val startupAutomationCoordinator: StartupAutomationCoordinator
) : ViewModel() {

    private val _events = MutableSharedFlow<HomeUiEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<HomeUiEvent> = _events.asSharedFlow()

    val uiState: StateFlow<HomeUiState> = combine(
        combine(
            vpnConnectionManager.vpnState,
            tunnelHealthMonitor.healthStatus,
            userPreferencesRepository.settingsFlow
        ) { vpnState, healthStatus, settings -> Triple(vpnState, healthStatus, settings) },
        combine(
            proxyRepository.observeAllConfigs(),
            sourceRepository.observeAllSources(),
            startupAutomationCoordinator.state
        ) { configs, sources, startupState -> Triple(configs, sources, startupState) }
    ) { (vpnState, healthStatus, settings), (configs, sources, startupState) ->
        val enabledConfigs = BuiltInRepositoryRegistry.filterEligibleConfigs(configs, sources, settings)
        val ranked = BestServerScorer.rankCandidates(enabledConfigs, settings)
        val bestScored = ranked.firstOrNull()
        val bestServer = bestScored?.config ?: enabledConfigs.maxWithOrNull(
            compareBy<ProxyConfig> { it.healthScore }
                .thenByDescending { -(it.lastLatencyMs ?: Int.MAX_VALUE) }
        )
        val explicitSelected = settings.activeConfigId?.let { id ->
            enabledConfigs.firstOrNull { it.id == id }
        }
        val currentSessionConfig = when (vpnState) {
            is VpnState.Connected -> vpnState.config
            is VpnState.Connecting -> vpnState.config
            is VpnState.Switching -> vpnState.toConfig
            is VpnState.Error -> vpnState.lastConfig
            VpnState.Disconnected -> null
        }

        HomeUiState(
            vpnState = vpnState,
            healthStatus = healthStatus,
            settings = settings,
            selectedServer = currentSessionConfig ?: explicitSelected ?: bestServer,
            bestAvailableServer = bestServer,
            bestScoredCandidate = bestScored,
            startupState = startupState,
            isManualServerSelected = explicitSelected != null,
            totalServersCount = configs.size,
            enabledServersCount = enabledConfigs.size,
            healthyServersCount = enabledConfigs.count { it.healthScore > 0 },
            coreName = proxyCore.coreName,
            isCoreAvailable = proxyCore.isCoreBinaryAvailable()
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = HomeUiState(
            coreName = proxyCore.coreName,
            isCoreAvailable = proxyCore.isCoreBinaryAvailable()
        )
    )

    fun onPrimaryConnectToggle() {
        viewModelScope.launch {
            when (val current = vpnConnectionManager.vpnState.value) {
                is VpnState.Connected,
                is VpnState.Connecting,
                is VpnState.Switching -> {
                    vpnConnectionManager.requestDisconnect(userInitiated = true)
                }
                is VpnState.Error -> {
                    if (current.killSwitchHoldingTun) {
                        vpnConnectionManager.requestDisconnect(userInitiated = true)
                    } else {
                        handleConnectResult(vpnConnectionManager.connectBest())
                    }
                }
                VpnState.Disconnected -> {
                    handleConnectResult(vpnConnectionManager.connectBest())
                }
            }
        }
    }

    fun switchToBestServer() {
        viewModelScope.launch {
            val state = uiState.value
            val best = state.bestAvailableServer
            if (best == null) {
                _events.tryEmit(HomeUiEvent.ActionRejected(VpnErrorReason.NO_VALID_CONFIG))
                return@launch
            }
            val result = when (state.vpnState) {
                is VpnState.Connected,
                is VpnState.Connecting,
                is VpnState.Switching -> vpnConnectionManager.switchTo(best, SwitchReason.MANUAL)
                else -> vpnConnectionManager.connect(best)
            }
            handleConnectResult(result)
        }
    }

    fun clearManualSelectionUseAutoBest() {
        viewModelScope.launch {
            val running = vpnConnectionManager.vpnState.value is VpnState.Connected ||
                vpnConnectionManager.vpnState.value is VpnState.Connecting
            userPreferencesRepository.setActiveVpnSession(null, running)
        }
    }

    fun retryStartupSync() {
        startupAutomationCoordinator.retryStartupSyncNow()
    }

    fun dismissStartupBanner() {
        startupAutomationCoordinator.dismissBanner()
    }

    fun acceptAutoConnectConsent() {
        startupAutomationCoordinator.acceptAutoConnectConsent()
    }

    fun declineAutoConnectConsent() {
        startupAutomationCoordinator.declineAutoConnectConsent()
    }

    fun triggerAutoConnectNow() {
        startupAutomationCoordinator.triggerAutoSelectAndConnectNow()
    }

    /**
     * Re-entry hook so entering the Dashboard guarantees the auto pipeline
     * (sync -> test -> auto-connect best) has been kicked off. Safe to call
     * repeatedly; the coordinator deduplicates per session.
     */
    fun ensureStartupAutomationStarted() {
        startupAutomationCoordinator.startIfNeeded()
    }

    private fun handleConnectResult(result: VpnConnectActionResult) {
        when (result) {
            VpnConnectActionResult.Started -> Unit
            is VpnConnectActionResult.PermissionRequired -> {
                _events.tryEmit(HomeUiEvent.RequestVpnPermission)
            }
            is VpnConnectActionResult.Rejected -> {
                _events.tryEmit(HomeUiEvent.ActionRejected(result.reason))
            }
        }
    }
}
