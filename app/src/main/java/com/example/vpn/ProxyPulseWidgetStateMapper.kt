package com.example.vpn

import android.content.Context
import com.example.R
import com.example.core.i18n.AppLanguage
import com.example.core.i18n.LocaleManager
import com.example.core.i18n.NumberFormatter
import com.example.core.i18n.bidiWrapForLocale
import com.example.domain.model.ProxyConfig
import java.util.Locale

enum class WidgetStatusTone {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR,
    KILL_SWITCH
}

data class WidgetDisplayState(
    val statusTone: WidgetStatusTone,
    val statusText: String,
    val serverText: String,
    val speedText: String?,
    val errorText: String?,
    val actionText: String,
    val isActionDisconnect: Boolean
)

/**
 * Pure mapper converting [VpnState] and selected/active [ProxyConfig] into localized,
 * bidi-safe widget display values. Never fabricates speed metrics when disconnected.
 */
object ProxyPulseWidgetStateMapper {

    fun map(
        baseContext: Context,
        localeManager: LocaleManager,
        vpnState: VpnState,
        language: AppLanguage,
        selectedConfig: ProxyConfig?
    ): WidgetDisplayState {
        val ctx = localeManager.createLocaleAwareContext(baseContext, language)
        val locale = localeManager.resolveLocale(language)

        val activeOrSelected = when (vpnState) {
            is VpnState.Connected -> vpnState.config
            is VpnState.Connecting -> vpnState.config
            is VpnState.Switching -> vpnState.toConfig
            is VpnState.Error -> vpnState.lastConfig ?: selectedConfig
            VpnState.Disconnected -> selectedConfig
        }

        val serverText = activeOrSelected?.formatDisplayLabel(locale)
            ?: ctx.getString(R.string.widget_no_server)

        return when (vpnState) {
            is VpnState.Connected -> {
                val up = NumberFormatter.formatTechnicalSpeed(vpnState.speedUpBps)
                val down = NumberFormatter.formatTechnicalSpeed(vpnState.speedDownBps)
                val speed = ctx.getString(R.string.widget_speed_format, up, down)
                WidgetDisplayState(
                    statusTone = WidgetStatusTone.CONNECTED,
                    statusText = ctx.getString(R.string.widget_status_connected),
                    serverText = serverText,
                    speedText = speed,
                    errorText = null,
                    actionText = ctx.getString(R.string.widget_action_disconnect),
                    isActionDisconnect = true
                )
            }

            is VpnState.Connecting -> WidgetDisplayState(
                statusTone = WidgetStatusTone.CONNECTING,
                statusText = ctx.getString(R.string.widget_status_connecting),
                serverText = serverText,
                speedText = null,
                errorText = null,
                actionText = ctx.getString(R.string.widget_action_disconnect),
                isActionDisconnect = true
            )

            is VpnState.Switching -> WidgetDisplayState(
                statusTone = WidgetStatusTone.CONNECTING,
                statusText = ctx.getString(R.string.widget_status_switching),
                serverText = serverText,
                speedText = null,
                errorText = null,
                actionText = ctx.getString(R.string.widget_action_disconnect),
                isActionDisconnect = true
            )

            is VpnState.Error -> {
                val tone = if (vpnState.killSwitchHoldingTun) {
                    WidgetStatusTone.KILL_SWITCH
                } else {
                    WidgetStatusTone.ERROR
                }
                val statusLabel = if (vpnState.killSwitchHoldingTun) {
                    ctx.getString(R.string.widget_status_kill_switch)
                } else {
                    ctx.getString(R.string.widget_status_error)
                }
                val reasonMsg = when (vpnState.reason) {
                    VpnErrorReason.PERMISSION_REQUIRED -> ctx.getString(R.string.vpn_error_permission)
                    VpnErrorReason.CORE_UNAVAILABLE -> ctx.getString(R.string.vpn_error_core)
                    VpnErrorReason.CONFIG_INVALID -> ctx.getString(R.string.vpn_error_config_invalid)
                    VpnErrorReason.START_FAILED -> ctx.getString(R.string.vpn_error_start_failed)
                    VpnErrorReason.TUN_OPEN_FAILED -> ctx.getString(R.string.vpn_error_tun_open)
                    VpnErrorReason.NO_VALID_CONFIG -> ctx.getString(R.string.vpn_error_no_valid_config)
                }
                WidgetDisplayState(
                    statusTone = tone,
                    statusText = statusLabel,
                    serverText = serverText,
                    speedText = null,
                    errorText = vpnState.detail?.takeIf { it.isNotBlank() } ?: reasonMsg,
                    actionText = ctx.getString(R.string.widget_action_reconnect),
                    isActionDisconnect = vpnState.killSwitchHoldingTun
                )
            }

            VpnState.Disconnected -> WidgetDisplayState(
                statusTone = WidgetStatusTone.DISCONNECTED,
                statusText = ctx.getString(R.string.widget_status_disconnected),
                serverText = serverText,
                speedText = null,
                errorText = null,
                actionText = ctx.getString(R.string.widget_action_connect),
                isActionDisconnect = false
            )
        }
    }

    private fun ProxyConfig.formatDisplayLabel(locale: Locale): String {
        val label = remark.takeIf { it.isNotBlank() } ?: "$server:$port"
        val withFlag = if (!countryFlag.isNullOrBlank()) "$countryFlag $label" else label
        return bidiWrapForLocale(withFlag, locale)
    }
}
