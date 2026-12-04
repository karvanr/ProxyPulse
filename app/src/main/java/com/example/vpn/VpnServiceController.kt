package com.example.vpn

import android.content.Context
import android.content.Intent
import android.net.VpnService
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Platform bridge decoupling [VpnConnectionManager] from Android `VpnService.prepare` and
 * `Context.startForegroundService` so the state machine can be thoroughly JVM unit-tested.
 */
interface VpnServiceController {
    fun isVpnPermissionGranted(): Boolean
    fun preparePermissionIntent(): Intent?
    fun startConnectService(configId: Long, isSwitch: Boolean, sessionToken: Long = 0L)
    fun stopService(keepKillSwitchTun: Boolean, sessionToken: Long = 0L)
}

@Singleton
class AndroidVpnServiceController @Inject constructor(
    @ApplicationContext private val context: Context
) : VpnServiceController {

    override fun isVpnPermissionGranted(): Boolean = VpnService.prepare(context) == null

    override fun preparePermissionIntent(): Intent? = VpnService.prepare(context)

    override fun startConnectService(configId: Long, isSwitch: Boolean, sessionToken: Long) {
        val action = if (isSwitch) {
            ProxyVpnService.ACTION_SWITCH
        } else {
            ProxyVpnService.ACTION_CONNECT
        }
        val intent = Intent(context, ProxyVpnService::class.java).apply {
            this.action = action
            putExtra(ProxyVpnService.EXTRA_CONFIG_ID, configId)
            putExtra(ProxyVpnService.EXTRA_EXPLICIT_USER_START, true)
            if (sessionToken > 0L) {
                putExtra(ProxyVpnService.EXTRA_SESSION_TOKEN, sessionToken)
            }
        }
        ContextCompat.startForegroundService(context, intent)
    }

    override fun stopService(keepKillSwitchTun: Boolean, sessionToken: Long) {
        val intent = Intent(context, ProxyVpnService::class.java).apply {
            action = if (keepKillSwitchTun) {
                ProxyVpnService.ACTION_HOLD_KILL_SWITCH
            } else {
                ProxyVpnService.ACTION_DISCONNECT
            }
            putExtra(ProxyVpnService.EXTRA_EXPLICIT_USER_START, true)
            if (sessionToken > 0L) {
                putExtra(ProxyVpnService.EXTRA_SESSION_TOKEN, sessionToken)
            }
        }
        if (keepKillSwitchTun) {
            ContextCompat.startForegroundService(context, intent)
        } else {
            context.startService(intent)
        }
    }
}
