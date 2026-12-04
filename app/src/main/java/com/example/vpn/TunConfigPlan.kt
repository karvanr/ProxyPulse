package com.example.vpn

import com.example.core.proxy.SplitTunnelMode
import com.example.core.proxy.TunInterfaceOptions
import com.example.core.proxy.VpnTunnelConfig
import com.example.domain.model.ProxyConfig

data class CidrRoute(
    val address: String,
    val prefixLength: Int
)

/**
 * Pure, testable specification of addresses, routes, DNS servers, and per-app split-tunneling
 * applied to `VpnService.Builder` for both active proxy tunnels and Kill Switch hold TUNs.
 */
data class TunConfigPlan(
    val sessionName: String,
    val mtu: Int,
    val addresses: List<CidrRoute>,
    val routes: List<CidrRoute>,
    val dnsServers: List<String>,
    val allowBypass: Boolean = false,
    val blocking: Boolean = false,
    val allowedPackages: Set<String> = emptySet(),
    val disallowedPackages: Set<String> = emptySet()
) {
    companion object {
        fun forTunnel(
            config: ProxyConfig,
            vpnConfig: VpnTunnelConfig,
            options: TunInterfaceOptions
        ): TunConfigPlan {
            val addresses = buildList {
                add(CidrRoute(options.inet4Address, options.inet4PrefixLength))
                val ipv6Addr = options.inet6Address?.takeIf { it.isNotBlank() }
                    ?: TunInterfaceOptions.DEFAULT_TUN_IPV6
                val ipv6Prefix = if (options.inet6Address.isNullOrBlank()) {
                    TunInterfaceOptions.DEFAULT_TUN_IPV6_PREFIX
                } else {
                    options.inet6PrefixLength
                }
                add(CidrRoute(ipv6Addr, ipv6Prefix))
            }

            // Always capture both 0.0.0.0/0 and ::/0 in the TUN so IPv6 never leaks around VPN
            // when enableIpv6 = false (sing-box drops/rejects ::/0 internally).
            val ipv4Routes = options.inet4Routes.ifEmpty { listOf("0.0.0.0/0") }.map(::parseCidr)
            val ipv6Routes = options.inet6Routes.ifEmpty { listOf("::/0") }.map(::parseCidr)
            val routes = (ipv4Routes + ipv6Routes).distinct()

            val dns = options.dnsAddresses.filter { it.isNotBlank() }
                .ifEmpty { listOf(TunInterfaceOptions.DEFAULT_TUN_IPV4_DNS) }

            return TunConfigPlan(
                sessionName = config.remark.ifBlank { "ProxyPulse" },
                mtu = options.mtu.coerceIn(1280, 9000),
                addresses = addresses,
                routes = routes,
                dnsServers = dns,
                allowBypass = false,
                blocking = false,
                allowedPackages = options.includePackages,
                disallowedPackages = if (options.includePackages.isEmpty()) options.excludePackages else emptySet()
            )
        }

        fun forKillSwitchHold(vpnConfig: VpnTunnelConfig): TunConfigPlan {
            // Always capture both IPv4 and IPv6 default routes in Kill Switch hold mode so
            // IPv6 cannot bypass the blackhole TUN even when enableIpv6 = false.
            val dns = buildList {
                add(TunInterfaceOptions.DEFAULT_TUN_IPV4_DNS)
                if (vpnConfig.enableIpv6) {
                    add(TunInterfaceOptions.DEFAULT_TUN_IPV6_DNS)
                }
            }
            return TunConfigPlan(
                sessionName = "ProxyPulse Kill Switch",
                mtu = vpnConfig.mtu.coerceIn(1280, 9000),
                addresses = listOf(
                    CidrRoute(TunInterfaceOptions.DEFAULT_TUN_IPV4, TunInterfaceOptions.DEFAULT_TUN_IPV4_PREFIX),
                    CidrRoute(TunInterfaceOptions.DEFAULT_TUN_IPV6, TunInterfaceOptions.DEFAULT_TUN_IPV6_PREFIX)
                ),
                routes = listOf(
                    CidrRoute("0.0.0.0", 0),
                    CidrRoute("::", 0)
                ),
                dnsServers = dns,
                allowBypass = false,
                blocking = false
            )
        }

        private fun parseCidr(cidr: String): CidrRoute {
            val parts = cidr.split('/')
            val addr = parts[0].trim()
            val prefix = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
            return CidrRoute(addr, prefix)
        }
    }
}

/**
 * Evaluates whether the app's own process traffic traverses the VPN TUN interface under the
 * configured [SplitTunnelMode].
 */
object TunnelRoutePolicy {
    fun isAppRoutedThroughTunnel(ownPackageName: String, vpnConfig: VpnTunnelConfig): Boolean {
        return when (vpnConfig.splitTunnelMode) {
            SplitTunnelMode.DISABLED -> true
            SplitTunnelMode.INCLUDE_ONLY -> {
                vpnConfig.splitTunnelPackages.isEmpty() ||
                    vpnConfig.splitTunnelPackages.contains(ownPackageName)
            }
            SplitTunnelMode.EXCLUDE_SELECTED -> {
                !vpnConfig.splitTunnelPackages.contains(ownPackageName)
            }
        }
    }
}
