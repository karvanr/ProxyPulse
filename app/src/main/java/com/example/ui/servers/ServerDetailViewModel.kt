package com.example.ui.servers

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.repository.ProxyRepository
import com.example.domain.model.TestResult
import com.example.ui.navigation.ServerDetailRoute
import com.example.vpn.SwitchReason
import com.example.vpn.VpnConnectActionResult
import com.example.vpn.VpnConnectionManager
import com.example.vpn.VpnErrorReason
import com.example.vpn.VpnState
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

data class ServerDetailUiState(
    val isLoading: Boolean = true,
    val config: com.example.domain.model.ProxyConfig? = null,
    val history: List<TestResult> = emptyList(),
    val vpnState: VpnState = VpnState.Disconnected,
    val isPreferredConfig: Boolean = false
)

sealed interface ServerDetailEvent {
    data object NavigateBack : ServerDetailEvent
    data object RequestVpnPermission : ServerDetailEvent
    data class ConnectRejected(val reason: VpnErrorReason) : ServerDetailEvent
}

@HiltViewModel
class ServerDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val proxyRepository: ProxyRepository,
    private val vpnConnectionManager: VpnConnectionManager,
    private val userPreferencesRepository: UserPreferencesRepository
) : ViewModel() {

    private val route = savedStateHandle.toRoute<ServerDetailRoute>()
    private val configId: Long = route.configId

    private val _events = MutableSharedFlow<ServerDetailEvent>(extraBufferCapacity = 4)
    val events: SharedFlow<ServerDetailEvent> = _events.asSharedFlow()

    val uiState: StateFlow<ServerDetailUiState> = combine(
        proxyRepository.observeConfig(configId),
        proxyRepository.observeTestHistory(configId, limit = 30),
        vpnConnectionManager.vpnState,
        userPreferencesRepository.settingsFlow
    ) { config, history, vpnState, settings ->
        ServerDetailUiState(
            isLoading = false,
            config = config,
            history = history,
            vpnState = vpnState,
            isPreferredConfig = config != null && settings.activeConfigId == config.id
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = ServerDetailUiState()
    )

    fun activateOrDisconnect() {
        val cfg = uiState.value.config ?: return
        viewModelScope.launch {
            val current = vpnConnectionManager.vpnState.value
            val isThisActive = (current is VpnState.Connected && current.config.id == cfg.id) ||
                (current is VpnState.Connecting && current.config.id == cfg.id) ||
                (current is VpnState.Switching && current.toConfig.id == cfg.id)
            if (isThisActive) {
                vpnConnectionManager.requestDisconnect(userInitiated = true)
                return@launch
            }
            if (!cfg.isEnabled) {
                proxyRepository.setEnabled(cfg.id, true)
            }
            val result = when (current) {
                is VpnState.Connected,
                is VpnState.Connecting,
                is VpnState.Switching -> vpnConnectionManager.switchTo(cfg, SwitchReason.MANUAL)
                else -> vpnConnectionManager.connect(cfg)
            }
            when (result) {
                VpnConnectActionResult.Started -> Unit
                is VpnConnectActionResult.PermissionRequired -> _events.tryEmit(ServerDetailEvent.RequestVpnPermission)
                is VpnConnectActionResult.Rejected -> _events.tryEmit(ServerDetailEvent.ConnectRejected(result.reason))
            }
        }
    }

    fun toggleFavorite() {
        val cfg = uiState.value.config ?: return
        viewModelScope.launch {
            proxyRepository.setFavorite(cfg.id, !cfg.isFavorite)
        }
    }

    fun setEnabled(enabled: Boolean) {
        val cfg = uiState.value.config ?: return
        viewModelScope.launch {
            proxyRepository.setEnabled(cfg.id, enabled)
        }
    }

    fun updateRemark(newRemark: String) {
        val cleaned = newRemark.trim()
        if (cleaned.isEmpty()) return
        viewModelScope.launch {
            proxyRepository.updateRemark(configId, cleaned)
        }
    }

    fun deleteAndClose() {
        viewModelScope.launch {
            val current = vpnConnectionManager.vpnState.value
            val isThisActive = (current is VpnState.Connected && current.config.id == configId) ||
                (current is VpnState.Connecting && current.config.id == configId) ||
                (current is VpnState.Switching && current.toConfig.id == configId)
            if (isThisActive) {
                vpnConnectionManager.requestDisconnect(userInitiated = true)
            }
            proxyRepository.deleteConfigs(listOf(configId))
            _events.tryEmit(ServerDetailEvent.NavigateBack)
        }
    }
}
