package com.example.vpn

/**
 * Normalized snapshot of an Android [android.net.Network] used by [UnderlyingNetworkTracker]
 * to select the best physical non-VPN network without falling back to "last onAvailable wins"
 * or deprecated `ConnectivityManager.allNetworks`.
 */
data class NetworkSnapshot(
    val networkId: Long,
    val isNotVpn: Boolean,
    val hasInternet: Boolean,
    val isValidated: Boolean,
    val isCaptivePortal: Boolean,
    val isNotMetered: Boolean,
    val transportRank: Int,
    val discoveredOrder: Long = 0L
) {
    companion object {
        const val TRANSPORT_ETHERNET = 4
        const val TRANSPORT_WIFI = 3
        const val TRANSPORT_CELLULAR = 2
        const val TRANSPORT_OTHER = 1
    }
}

/**
 * Tracks all currently active non-VPN networks and picks the best underlying physical network
 * deterministically:
 * 1. Eligible only if `isNotVpn && hasInternet && !isCaptivePortal`.
 * 2. Prefer `isValidated == true` over unvalidated networks.
 * 3. Prefer the current system default non-VPN network (when known and non-VPN).
 * 4. Prefer `isNotMetered == true` (e.g., Wi-Fi/Ethernet over metered cellular).
 * 5. Higher [NetworkSnapshot.transportRank] (`ETHERNET > WIFI > CELLULAR > OTHER`).
 * 6. Earlier [NetworkSnapshot.discoveredOrder] so a newly appearing unvalidated/secondary network
 *    cannot hijack an already stable validated connection.
 */
class UnderlyingNetworkTracker {

    private val lock = Any()
    private val networks = LinkedHashMap<Long, NetworkSnapshot>()
    private var defaultNonVpnNetworkId: Long? = null
    private var seq = 0L

    fun onAvailableOrUpdated(snapshot: NetworkSnapshot): Long? = synchronized(lock) {
        if (!snapshot.isNotVpn || !snapshot.hasInternet || snapshot.isCaptivePortal) {
            networks.remove(snapshot.networkId)
            if (defaultNonVpnNetworkId == snapshot.networkId) {
                defaultNonVpnNetworkId = null
            }
        } else {
            val existing = networks[snapshot.networkId]
            val order = existing?.discoveredOrder ?: (++seq)
            networks[snapshot.networkId] = snapshot.copy(discoveredOrder = order)
        }
        selectBestLocked()
    }

    fun onLost(networkId: Long): Long? = synchronized(lock) {
        networks.remove(networkId)
        if (defaultNonVpnNetworkId == networkId) {
            defaultNonVpnNetworkId = null
        }
        selectBestLocked()
    }

    fun onDefaultNetworkChanged(snapshot: NetworkSnapshot?): Long? = synchronized(lock) {
        if (snapshot == null) {
            defaultNonVpnNetworkId = null
        } else if (snapshot.isNotVpn && snapshot.hasInternet && !snapshot.isCaptivePortal) {
            defaultNonVpnNetworkId = snapshot.networkId
            val existing = networks[snapshot.networkId]
            val order = existing?.discoveredOrder ?: (++seq)
            networks[snapshot.networkId] = snapshot.copy(discoveredOrder = order)
        }
        // Note: if the system default callback reports the active VPN itself (isNotVpn == false),
        // ignore it rather than clearing the known physical default network.
        selectBestLocked()
    }

    fun currentBestNetworkId(): Long? = synchronized(lock) {
        selectBestLocked()
    }

    fun clear() = synchronized(lock) {
        networks.clear()
        defaultNonVpnNetworkId = null
    }

    private fun selectBestLocked(): Long? {
        val currentDefaultId = defaultNonVpnNetworkId
        return networks.values
            .filter { it.isNotVpn && it.hasInternet && !it.isCaptivePortal }
            .maxWithOrNull(
                compareBy<NetworkSnapshot> { it.isValidated }
                    .thenBy { currentDefaultId != null && it.networkId == currentDefaultId }
                    .thenBy { it.isNotMetered }
                    .thenBy { it.transportRank }
                    .thenByDescending { it.discoveredOrder }
            )
            ?.networkId
    }
}
