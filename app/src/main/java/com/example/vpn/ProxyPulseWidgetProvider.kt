package com.example.vpn

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.view.View
import android.widget.RemoteViews
import com.example.MainActivity
import com.example.R
import com.example.core.i18n.LocaleManager
import com.example.core.proxy.SingBoxConfigBuilder
import com.example.data.local.dao.ConfigSourceDao
import com.example.data.local.dao.ProxyConfigDao
import com.example.data.local.mapper.toDomain
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.repository.BuiltInRepositoryRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Home screen AppWidget showing VPN connection state, selected server, live transfer speeds
 * when connected, error indicators, and a one-tap connect/disconnect toggle routed through
 * [VpnConnectionManager] so duplicate VPN services cannot be created.
 */
class ProxyPulseWidgetProvider : AppWidgetProvider() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface WidgetEntryPoint {
        fun vpnConnectionManager(): VpnConnectionManager
        fun configDao(): ProxyConfigDao
        fun sourceDao(): ConfigSourceDao
        fun userPreferencesRepository(): UserPreferencesRepository
        fun localeManager(): LocaleManager
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        if (appWidgetIds.isEmpty()) return
        val pendingResult = goAsync()
        widgetScope.launch {
            try {
                renderWidgets(context, appWidgetManager, appWidgetIds)
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_WIDGET_TOGGLE_VPN) {
            val pendingResult = goAsync()
            widgetScope.launch {
                try {
                    handleToggleAction(context)
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }

    private suspend fun handleToggleAction(context: Context) {
        val ep = entryPoint(context) ?: return
        val manager = ep.vpnConnectionManager()

        // Reconcile stale in-memory state if OS killed the service outside lifecycle callbacks
        if (!ProxyVpnService.isServiceAlive.get()) {
            manager.reconcileAfterProcessDeath(
                serviceRunning = false,
                autoReconnectIfExpected = false
            )
        }

        when (val state = manager.vpnState.value) {
            is VpnState.Connected,
            is VpnState.Connecting,
            is VpnState.Switching -> {
                manager.requestDisconnect(userInitiated = true)
            }

            is VpnState.Error -> {
                if (state.killSwitchHoldingTun) {
                    manager.requestDisconnect(userInitiated = true)
                } else {
                    connectOrPromptPermission(context, manager)
                }
            }

            VpnState.Disconnected -> {
                connectOrPromptPermission(context, manager)
            }
        }

        requestWidgetRefresh(context)
    }

    private suspend fun connectOrPromptPermission(
        context: Context,
        manager: VpnConnectionManager
    ) {
        if (VpnService.prepare(context) != null) {
            val permIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(MainActivity.EXTRA_REQUEST_VPN_PERMISSION, true)
            }
            runCatching { context.startActivity(permIntent) }
        } else {
            val result = manager.connectBest()
            if (result is VpnConnectActionResult.PermissionRequired) {
                val permIntent = Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(MainActivity.EXTRA_REQUEST_VPN_PERMISSION, true)
                }
                runCatching { context.startActivity(permIntent) }
            }
        }
    }

    companion object {
        const val ACTION_WIDGET_TOGGLE_VPN = "com.example.vpn.ACTION_WIDGET_TOGGLE_VPN"
        private const val REQ_WIDGET_OPEN_APP = 5101
        private const val REQ_WIDGET_TOGGLE = 5102
        private val widgetScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        fun requestWidgetRefresh(context: Context) {
            val appWidgetManager = AppWidgetManager.getInstance(context) ?: return
            val component = ComponentName(context, ProxyPulseWidgetProvider::class.java)
            val ids = runCatching { appWidgetManager.getAppWidgetIds(component) }.getOrNull()
                ?: return
            if (ids.isEmpty()) return
            widgetScope.launch {
                renderWidgets(context, appWidgetManager, ids)
            }
        }

        internal suspend fun renderWidgets(
            context: Context,
            appWidgetManager: AppWidgetManager,
            appWidgetIds: IntArray
        ) {
            if (appWidgetIds.isEmpty()) return
            val ep = entryPoint(context) ?: return
            val manager = ep.vpnConnectionManager()
            val prefs = ep.userPreferencesRepository().getCurrentSettings()
            val sources = runCatching { ep.sourceDao().getAllSources().map { it.toDomain() } }
                .getOrDefault(emptyList())
            val sourcesById = sources.associateBy { it.id }
            val selectedConfig = prefs.activeConfigId
                ?.let { runCatching { ep.configDao().getById(it)?.toDomain() }.getOrNull() }
                ?.takeIf {
                    it.isEnabled &&
                        SingBoxConfigBuilder.isConfigEngineCompatible(it) &&
                        BuiltInRepositoryRegistry.isConfigEligible(it, sourcesById, prefs)
                }
                ?: runCatching {
                    val enabled = ep.configDao().getEnabledOrderedByBest().map { it.toDomain() }
                    BuiltInRepositoryRegistry
                        .filterEligibleConfigs(enabled, sources, prefs)
                        .firstOrNull { SingBoxConfigBuilder.isConfigEngineCompatible(it) }
                        ?: enabled.firstOrNull { SingBoxConfigBuilder.isConfigEngineCompatible(it) }
                        ?: enabled.firstOrNull()
                }.getOrNull()

            val display = ProxyPulseWidgetStateMapper.map(
                baseContext = context,
                localeManager = ep.localeManager(),
                vpnState = manager.vpnState.value,
                language = prefs.language,
                selectedConfig = selectedConfig
            )

            val views = buildRemoteViews(context, display)
            appWidgetIds.forEach { widgetId ->
                runCatching { appWidgetManager.updateAppWidget(widgetId, views) }
            }
        }

        internal fun buildRemoteViews(
            context: Context,
            display: WidgetDisplayState
        ): RemoteViews {
            val openIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val openPi = PendingIntent.getActivity(
                context,
                REQ_WIDGET_OPEN_APP,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val toggleIntent = Intent(context, ProxyPulseWidgetProvider::class.java).apply {
                action = ACTION_WIDGET_TOGGLE_VPN
            }
            val togglePi = PendingIntent.getBroadcast(
                context,
                REQ_WIDGET_TOGGLE,
                toggleIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val dotDrawable = when (display.statusTone) {
                WidgetStatusTone.CONNECTED -> R.drawable.widget_status_dot_connected
                WidgetStatusTone.CONNECTING -> R.drawable.widget_status_dot_connecting
                WidgetStatusTone.ERROR,
                WidgetStatusTone.KILL_SWITCH -> R.drawable.widget_status_dot_error
                WidgetStatusTone.DISCONNECTED -> R.drawable.widget_status_dot_disconnected
            }

            val buttonBg = if (display.isActionDisconnect) {
                R.drawable.widget_button_disconnect
            } else {
                R.drawable.widget_button_connect
            }

            return RemoteViews(context.packageName, R.layout.widget_proxypulse).apply {
                setOnClickPendingIntent(R.id.widget_root, openPi)
                setOnClickPendingIntent(R.id.widget_action_button, togglePi)
                setImageViewResource(R.id.widget_status_dot, dotDrawable)
                setTextViewText(R.id.widget_status_text, display.statusText)
                setTextViewText(R.id.widget_server_text, display.serverText)
                setTextViewText(R.id.widget_action_button, display.actionText)
                setInt(R.id.widget_action_button, "setBackgroundResource", buttonBg)

                if (!display.speedText.isNullOrBlank()) {
                    setViewVisibility(R.id.widget_speed_text, View.VISIBLE)
                    setTextViewText(R.id.widget_speed_text, display.speedText)
                } else {
                    setViewVisibility(R.id.widget_speed_text, View.GONE)
                }

                if (!display.errorText.isNullOrBlank()) {
                    setViewVisibility(R.id.widget_error_text, View.VISIBLE)
                    setTextViewText(R.id.widget_error_text, display.errorText)
                } else {
                    setViewVisibility(R.id.widget_error_text, View.GONE)
                }
            }
        }

        private fun entryPoint(context: Context): WidgetEntryPoint? {
            return runCatching {
                EntryPointAccessors.fromApplication(
                    context.applicationContext,
                    WidgetEntryPoint::class.java
                )
            }.getOrNull()
        }
    }
}
