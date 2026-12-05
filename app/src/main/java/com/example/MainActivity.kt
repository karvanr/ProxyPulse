package com.example

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.example.core.i18n.LocaleManager
import com.example.data.preferences.ThemeMode
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.preferences.UserSettings
import com.example.ui.navigation.ProxyPulseAppScaffold
import com.example.ui.theme.ProxyPulseTheme
import com.example.vpn.VpnConnectionManager
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Main entry point hosted in [AppCompatActivity] as required by AppCompatDelegate
 * per-app locale switching (`setApplicationLocales`) across all API levels.
 */
@AndroidEntryPoint
class MainActivity : AppCompatActivity() {

    @Inject lateinit var preferencesRepository: UserPreferencesRepository
    @Inject lateinit var localeManager: LocaleManager
    @Inject lateinit var vpnConnectionManager: VpnConnectionManager
    @Inject lateinit var startupAutomationCoordinator: com.example.worker.StartupAutomationCoordinator

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val granted = result.resultCode == Activity.RESULT_OK
        lifecycleScope.launch {
            vpnConnectionManager.onVpnPermissionResult(granted)
            if (granted &&
                startupAutomationCoordinator.state.value.autoConnectPhase is com.example.worker.AutoConnectPhase.NeedsVpnPermission
            ) {
                startupAutomationCoordinator.resumeAutoConnectAfterPermission()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleVpnPermissionIntent(intent)

        setContent {
            val settings by preferencesRepository.settingsFlow.collectAsStateWithLifecycle(
                initialValue = UserSettings()
            )
            val darkTheme = when (settings.themeMode) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK, ThemeMode.AMOLED -> true
            }
            val isAmoled = settings.themeMode == ThemeMode.AMOLED
            val layoutDirection = localeManager.resolveLayoutDirection(settings.language)

            CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                ProxyPulseTheme(darkTheme = darkTheme, dynamicColor = settings.dynamicColor, amoled = isAmoled) {
                    ProxyPulseAppScaffold(
                        settings = settings,
                        onRequestVpnPermission = {
                            val alreadyGranted = requestVpnPermissionIfNeeded()
                            if (alreadyGranted) {
                                lifecycleScope.launch {
                                    vpnConnectionManager.onVpnPermissionResult(true)
                                }
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleVpnPermissionIntent(intent)
    }

    fun requestVpnPermissionIfNeeded(): Boolean {
        val prepareIntent = VpnService.prepare(this) ?: return true
        vpnPermissionLauncher.launch(prepareIntent)
        return false
    }

    private fun handleVpnPermissionIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_REQUEST_VPN_PERMISSION, false) == true) {
            intent.removeExtra(EXTRA_REQUEST_VPN_PERMISSION)
            val grantedAlready = requestVpnPermissionIfNeeded()
            if (grantedAlready) {
                lifecycleScope.launch {
                    vpnConnectionManager.onVpnPermissionResult(true)
                }
            }
        }
    }

    companion object {
        const val EXTRA_REQUEST_VPN_PERMISSION = "extra_request_vpn_permission"
    }
}
