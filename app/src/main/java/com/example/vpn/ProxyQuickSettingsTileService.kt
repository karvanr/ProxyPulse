package com.example.vpn

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.example.MainActivity
import com.example.R
import com.example.core.i18n.AppLanguage
import com.example.core.i18n.LocaleManager
import com.example.core.i18n.bidiWrapForLocale
import com.example.data.preferences.UserPreferencesRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Android Quick Settings Tile allowing one-tap VPN connect/disconnect from the system shade,
 * localized dynamically via [LocaleManager.createLocaleAwareContext] and updated via
 * [TileService.requestListeningState] (`ACTIVE_TILE=true`).
 */
@AndroidEntryPoint
class ProxyQuickSettingsTileService : TileService() {

    @Inject lateinit var vpnConnectionManager: VpnConnectionManager
    @Inject lateinit var userPreferencesRepository: UserPreferencesRepository
    @Inject lateinit var localeManager: LocaleManager

    private val tileScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listenerJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        tileScope.launch {
            if (!ProxyVpnService.isServiceAlive.get() && isStateActive(vpnConnectionManager.vpnState.value)) {
                vpnConnectionManager.reconcileAfterProcessDeath(
                    serviceRunning = false,
                    autoReconnectIfExpected = false
                )
            }
        }
        listenerJob?.cancel()
        listenerJob = tileScope.launch {
            combine(
                vpnConnectionManager.vpnState,
                userPreferencesRepository.settingsFlow
            ) { state, settings ->
                state to settings.language
            }.collect { (state, language) ->
                renderTile(state, language)
            }
        }
    }

    override fun onStopListening() {
        listenerJob?.cancel()
        listenerJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (isLocked) {
            unlockAndRun { handleTileClick() }
        } else {
            handleTileClick()
        }
    }

    private fun handleTileClick() {
        tileScope.launch {
            val currentState = vpnConnectionManager.vpnState.value
            val isAlive = ProxyVpnService.isServiceAlive.get()
            if (!isAlive && isStateActive(currentState)) {
                vpnConnectionManager.reconcileAfterProcessDeath(
                    serviceRunning = false,
                    autoReconnectIfExpected = false
                )
            }
            when (vpnConnectionManager.vpnState.value) {
                is VpnState.Connected,
                is VpnState.Connecting,
                is VpnState.Switching -> {
                    vpnConnectionManager.requestDisconnect(userInitiated = true)
                }

                is VpnState.Disconnected,
                is VpnState.Error -> {
                    if (VpnService.prepare(this@ProxyQuickSettingsTileService) != null) {
                        launchMainActivity(requestVpnPermission = true)
                    } else {
                        when (val result = vpnConnectionManager.connectBest()) {
                            is VpnConnectActionResult.PermissionRequired -> {
                                launchMainActivity(requestVpnPermission = true)
                            }
                            is VpnConnectActionResult.Rejected -> {
                                if (result.reason == VpnErrorReason.NO_VALID_CONFIG) {
                                    launchMainActivity(requestVpnPermission = false)
                                }
                            }
                            VpnConnectActionResult.Started -> Unit
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        listenerJob?.cancel()
        tileScope.cancel()
        super.onDestroy()
    }

    private fun isStateActive(state: VpnState): Boolean =
        state is VpnState.Connected || state is VpnState.Connecting || state is VpnState.Switching

    private fun renderTile(state: VpnState, language: AppLanguage) {
        val tile = qsTile ?: return
        val ctx = localeManager.createLocaleAwareContext(this, language)
        val locale = localeManager.resolveLocale(language)

        tile.label = ctx.getString(R.string.qs_tile_label)
        val subtitle: String
        when (state) {
            is VpnState.Connected -> {
                tile.state = Tile.STATE_ACTIVE
                val rawName = state.config.remark.ifBlank { "${state.config.server}:${state.config.port}" }
                val wrappedName = bidiWrapForLocale(rawName, locale)
                subtitle = ctx.getString(R.string.qs_tile_subtitle_connected, wrappedName)
            }
            is VpnState.Connecting -> {
                tile.state = Tile.STATE_ACTIVE
                subtitle = ctx.getString(R.string.qs_tile_subtitle_connecting)
            }
            is VpnState.Switching -> {
                tile.state = Tile.STATE_ACTIVE
                subtitle = ctx.getString(R.string.qs_tile_subtitle_switching)
            }
            is VpnState.Error -> {
                tile.state = if (state.killSwitchHoldingTun) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                subtitle = when {
                    state.killSwitchHoldingTun -> ctx.getString(R.string.qs_tile_subtitle_kill_switch)
                    state.reason == VpnErrorReason.CORE_UNAVAILABLE ->
                        ctx.getString(R.string.vpn_state_error_core_unavailable)
                    state.reason == VpnErrorReason.PERMISSION_REQUIRED ->
                        ctx.getString(R.string.vpn_state_error_permission)
                    state.reason == VpnErrorReason.NO_VALID_CONFIG ->
                        ctx.getString(R.string.qs_tile_no_server_hint)
                    else -> ctx.getString(R.string.qs_tile_subtitle_disconnected)
                }
            }
            VpnState.Disconnected -> {
                tile.state = Tile.STATE_INACTIVE
                subtitle = ctx.getString(R.string.qs_tile_subtitle_disconnected)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = subtitle
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            tile.stateDescription = subtitle
        }
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun launchMainActivity(requestVpnPermission: Boolean) {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (requestVpnPermission) {
                putExtra(MainActivity.EXTRA_REQUEST_VPN_PERMISSION, true)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val reqCode = if (requestVpnPermission) REQ_QS_PERMISSION else REQ_QS_OPEN_APP
            val pi = PendingIntent.getActivity(
                this,
                reqCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    companion object {
        private const val REQ_QS_PERMISSION = 4002
        private const val REQ_QS_OPEN_APP = 4003
    }
}
