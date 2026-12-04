package com.example.data.testing

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.example.core.proxy.ProxyCore
import com.example.core.proxy.VpnBypassSocketFactory
import com.example.data.preferences.UserPreferencesRepository
import com.example.data.preferences.UserSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

data class BaselineStatus(
    val networkPassed: Boolean,
    val coreAvailable: Boolean
) {
    val allPassed: Boolean get() = networkPassed && coreAvailable
}

/**
 * Checks whether the OS currently reports a validated, internet-capable non-VPN network.
 * Used as a secondary baseline signal when direct `generate_204` endpoints are blocked by an ISP/firewall.
 */
fun interface ValidatedNetworkChecker {
    fun hasValidatedNonVpnNetwork(): Boolean
}

/**
 * Reports whether the active system network is metered (e.g., cellular data) so Stage 3
 * download speed tests can be skipped automatically to protect user data plans.
 */
fun interface NetworkMeteredChecker {
    fun isActiveNetworkMetered(): Boolean
}

@Singleton
class AndroidValidatedNetworkChecker @Inject constructor(
    @ApplicationContext private val context: Context
) : ValidatedNetworkChecker {

    @SuppressLint("MissingPermission")
    override fun hasValidatedNonVpnNetwork(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            @Suppress("DEPRECATION")
            val networks = cm.allNetworks
            networks.any { network ->
                val caps = cm.getNetworkCapabilities(network) ?: return@any false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            }
        } catch (_: Throwable) {
            false
        }
    }
}

@Singleton
class AndroidNetworkMeteredChecker @Inject constructor(
    @ApplicationContext private val context: Context
) : NetworkMeteredChecker {

    @SuppressLint("MissingPermission")
    override fun isActiveNetworkMetered(): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            cm.isActiveNetworkMetered
        } catch (_: Throwable) {
            false
        }
    }
}

/**
 * Verifies device baseline internet connectivity (direct request expecting strict HTTP 204
 * without following redirects, or validated non-VPN network capability) and proxy core
 * availability BEFORE and AFTER test runs.
 */
interface BaselineChecker {
    suspend fun check(requireCore: Boolean = true): BaselineStatus
}

@Singleton
class OkHttpBaselineChecker(
    private val baseOkHttpClient: OkHttpClient,
    private val proxyCore: ProxyCore,
    private val vpnBypassSocketFactory: VpnBypassSocketFactory,
    private val baselineUrlsProvider: suspend () -> List<String>,
    private val validatedNetworkChecker: ValidatedNetworkChecker
) : BaselineChecker {

    @Inject
    constructor(
        baseOkHttpClient: OkHttpClient,
        proxyCore: ProxyCore,
        vpnBypassSocketFactory: VpnBypassSocketFactory,
        userPreferencesRepository: UserPreferencesRepository,
        validatedNetworkChecker: ValidatedNetworkChecker
    ) : this(
        baseOkHttpClient = baseOkHttpClient,
        proxyCore = proxyCore,
        vpnBypassSocketFactory = vpnBypassSocketFactory,
        baselineUrlsProvider = { userPreferencesRepository.getCurrentSettings().baselineProbeUrls },
        validatedNetworkChecker = validatedNetworkChecker
    )

    override suspend fun check(requireCore: Boolean): BaselineStatus = withContext(Dispatchers.IO) {
        val coreOk = if (requireCore) proxyCore.isCoreBinaryAvailable() else true
        val probeUrls = baselineUrlsProvider()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { BASELINE_URLS }

        val directProbeOk = checkDirectConnectivity(probeUrls)
        val networkOk = directProbeOk || validatedNetworkChecker.hasValidatedNonVpnNetwork()
        BaselineStatus(
            networkPassed = networkOk,
            coreAvailable = coreOk
        )
    }

    private fun checkDirectConnectivity(probeUrls: List<String>): Boolean {
        // Probes must NEVER follow redirects (3xx = captive portal/failure) and ONLY HTTP 204 passes.
        val directClient = baseOkHttpClient.newBuilder()
            .apply { interceptors().clear() }
            .followRedirects(false)
            .followSslRedirects(false)
            .socketFactory(vpnBypassSocketFactory.createDirectSocketFactory())
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    vpnBypassSocketFactory.resolveHost(hostname).toList()
            })
            .connectTimeout(BASELINE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(BASELINE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(BASELINE_TOTAL_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()

        for (probeUrl in probeUrls) {
            try {
                val request = Request.Builder()
                    .url(probeUrl)
                    .header("Cache-Control", "no-cache")
                    .build()
                directClient.newCall(request).execute().use { response ->
                    if (response.code == 204) {
                        return true
                    }
                }
            } catch (_: Throwable) {
                // Try fallback URL next
            }
        }
        return false
    }

    companion object {
        const val PRIMARY_GENERATE_204_URL = "https://www.gstatic.com/generate_204"
        const val FALLBACK_GENERATE_204_URL = "https://cp.cloudflare.com/generate_204"
        val BASELINE_URLS = UserSettings.DEFAULT_BASELINE_PROBE_URLS

        private const val BASELINE_TIMEOUT_MS = 3_500L
        private const val BASELINE_TOTAL_CALL_TIMEOUT_MS = 5_000L
    }
}
