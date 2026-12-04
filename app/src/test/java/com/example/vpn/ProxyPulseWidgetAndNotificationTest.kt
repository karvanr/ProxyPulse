package com.example.vpn

import com.example.core.i18n.AppLanguage
import com.example.core.i18n.LocaleManager
import com.example.domain.model.ProxyConfig
import com.example.domain.model.ProxyProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ProxyPulseWidgetAndNotificationTest {

    private val context = RuntimeEnvironment.getApplication()
    private val localeManager = LocaleManager(context)

    @Test
    fun testWidgetStateMapperMapsDisconnectedAndConnected() {
        val disconnectedDisplay = ProxyPulseWidgetStateMapper.map(
            baseContext = context,
            localeManager = localeManager,
            vpnState = VpnState.Disconnected,
            language = AppLanguage.SYSTEM,
            selectedConfig = null
        )
        assertEquals(WidgetStatusTone.DISCONNECTED, disconnectedDisplay.statusTone)
        assertEquals(false, disconnectedDisplay.isActionDisconnect)

        val config = ProxyConfig(
            id = 1L,
            normalizedHash = "h1",
            protocol = ProxyProtocol.VLESS,
            server = "srv.example.com",
            port = 443,
            credential = "uuid",
            remark = "Frankfurt",
            rawUri = "vless://uuid@srv.example.com:443#Frankfurt"
        )
        val connectedState = VpnState.Connected(
            config = config,
            connectedAtMs = System.currentTimeMillis(),
            bytesUp = 1024L,
            bytesDown = 2048L,
            speedUpBps = 100L,
            speedDownBps = 500L
        )

        val connectedDisplay = ProxyPulseWidgetStateMapper.map(
            baseContext = context,
            localeManager = localeManager,
            vpnState = connectedState,
            language = AppLanguage.SYSTEM,
            selectedConfig = config
        )
        assertEquals(WidgetStatusTone.CONNECTED, connectedDisplay.statusTone)
        assertEquals(true, connectedDisplay.isActionDisconnect)
        assertNotNull(connectedDisplay.speedText)
    }

    @Test
    fun testVpnNotificationHelperBuildsNotification() {
        val helper = VpnNotificationHelper(localeManager)
        val notif = helper.buildNotification(
            baseContext = context,
            language = AppLanguage.SYSTEM,
            state = VpnState.Disconnected
        )
        assertNotNull(notif)
    }
}
