package com.example.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.core.i18n.AppLanguage
import com.example.core.i18n.LocaleManager
import com.example.core.i18n.NumberFormatter
import com.example.core.i18n.bidiWrapForLocale
import com.example.domain.model.ProxyConfig
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Builds persistent VPN status notifications localized via [LocaleManager.createLocaleAwareContext]
 * so language updates apply even on background Service contexts below API 33.
 */
@Singleton
class VpnNotificationHelper @Inject constructor(
    private val localeManager: LocaleManager
) {

    fun ensureChannel(baseContext: Context, language: AppLanguage) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val localized = localeManager.createLocaleAwareContext(baseContext, language)
        val manager = baseContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        val channel = NotificationChannel(
            CHANNEL_ID,
            localized.getString(R.string.vpn_notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = localized.getString(R.string.vpn_notification_channel_desc)
            setShowBadge(false)
            enableLights(false)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
    }

    fun buildNotification(
        baseContext: Context,
        language: AppLanguage,
        state: VpnState
    ): Notification {
        ensureChannel(baseContext, language)
        val ctx = localeManager.createLocaleAwareContext(baseContext, language)
        val locale = localeManager.resolveLocale(language)

        val openAppIntent = Intent(baseContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            baseContext,
            REQ_OPEN_APP,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val title: String
        val body: String
        when (state) {
            is VpnState.Connected -> {
                title = ctx.getString(R.string.vpn_state_connected, state.config.displayLabel(locale))
                val up = bidiWrapForLocale(
                    NumberFormatter.formatBytes(state.bytesUp, language = language, systemLocale = locale),
                    locale
                )
                val down = bidiWrapForLocale(
                    NumberFormatter.formatBytes(state.bytesDown, language = language, systemLocale = locale),
                    locale
                )
                body = ctx.getString(R.string.vpn_notification_traffic_stats, up, down)
            }
            is VpnState.Connecting -> {
                title = ctx.getString(R.string.vpn_state_connecting, state.config.displayLabel(locale))
                body = ctx.getString(R.string.app_name)
            }
            is VpnState.Switching -> {
                title = ctx.getString(R.string.vpn_state_switching, state.toConfig.displayLabel(locale))
                body = if (state.killSwitchHoldingTun) {
                    ctx.getString(R.string.vpn_state_kill_switch_holding)
                } else {
                    ctx.getString(R.string.app_name)
                }
            }
            is VpnState.Error -> {
                title = when {
                    state.killSwitchHoldingTun -> ctx.getString(R.string.vpn_state_kill_switch_holding)
                    state.reason == VpnErrorReason.CORE_UNAVAILABLE ->
                        ctx.getString(R.string.vpn_state_error_core_unavailable)
                    state.reason == VpnErrorReason.PERMISSION_REQUIRED ->
                        ctx.getString(R.string.vpn_state_error_permission)
                    state.reason == VpnErrorReason.NO_VALID_CONFIG ->
                        ctx.getString(R.string.qs_tile_no_server_hint)
                    else -> ctx.getString(R.string.vpn_state_disconnected)
                }
                body = state.lastConfig?.displayLabel(locale) ?: ctx.getString(R.string.app_name)
            }
            VpnState.Disconnected -> {
                title = ctx.getString(R.string.vpn_state_disconnected)
                body = ctx.getString(R.string.app_name)
            }
        }

        val isActiveOrKillSwitch = state is VpnState.Connected ||
            state is VpnState.Connecting ||
            state is VpnState.Switching ||
            (state is VpnState.Error && state.killSwitchHoldingTun)

        val builder = NotificationCompat.Builder(baseContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn_tile)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(contentPendingIntent)
            .setOngoing(isActiveOrKillSwitch)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

        if (isActiveOrKillSwitch) {
            val switchPendingIntent = serviceActionPendingIntent(
                baseContext = baseContext,
                requestCode = REQ_SWITCH_BEST,
                action = ProxyVpnService.ACTION_SWITCH_BEST,
                useForegroundService = true
            )
            val disconnectPendingIntent = serviceActionPendingIntent(
                baseContext = baseContext,
                requestCode = REQ_DISCONNECT,
                action = ProxyVpnService.ACTION_DISCONNECT,
                useForegroundService = false
            )
            builder.addAction(
                0,
                ctx.getString(R.string.vpn_action_switch_best),
                switchPendingIntent
            )
            builder.addAction(
                0,
                ctx.getString(R.string.vpn_action_disconnect),
                disconnectPendingIntent
            )
        } else {
            val connectPendingIntent = serviceActionPendingIntent(
                baseContext = baseContext,
                requestCode = REQ_CONNECT,
                action = ProxyVpnService.ACTION_CONNECT,
                useForegroundService = true
            )
            builder.addAction(
                0,
                ctx.getString(R.string.vpn_action_connect),
                connectPendingIntent
            )
        }

        return builder.build()
    }

    private fun serviceActionPendingIntent(
        baseContext: Context,
        requestCode: Int,
        action: String,
        useForegroundService: Boolean
    ): PendingIntent {
        val intent = Intent(baseContext, ProxyVpnService::class.java).apply {
            this.action = action
            putExtra(ProxyVpnService.EXTRA_EXPLICIT_USER_START, true)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        return if (useForegroundService && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            PendingIntent.getForegroundService(baseContext, requestCode, intent, flags)
        } else {
            PendingIntent.getService(baseContext, requestCode, intent, flags)
        }
    }

    private fun ProxyConfig.displayLabel(locale: Locale): String {
        val raw = remark.takeIf { it.isNotBlank() } ?: "$server:$port"
        return bidiWrapForLocale(raw, locale)
    }

    companion object {
        const val CHANNEL_ID = "vpn_tunnel_status"
        const val NOTIFICATION_ID = 4001
        private const val REQ_OPEN_APP = 101
        private const val REQ_DISCONNECT = 102
        private const val REQ_SWITCH_BEST = 103
        private const val REQ_CONNECT = 104
    }
}
