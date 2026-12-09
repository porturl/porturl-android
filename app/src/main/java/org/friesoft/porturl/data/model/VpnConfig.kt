package org.friesoft.porturl.data.model

/**
 * Supported VPN clients that PortUrl can control via Android broadcast intents.
 */
enum class VpnProvider {
    NONE,
    WIREGUARD,
    WG_TUNNEL
}

/**
 * User configuration for automatic or manual VPN activation.
 */
data class VpnConfig(
    val provider: VpnProvider = VpnProvider.NONE,
    val tunnelName: String = "",
    val wgTunnelKey: String = "",
    val autoConnect: Boolean = false
) {
    /**
     * Whether the selected VPN provider has enough configuration to trigger a tunnel.
     * - Official WireGuard requires an exact tunnel name.
     * - WG Tunnel requires its remote control key; the tunnel name is optional
     *   (WG Tunnel falls back to its primary tunnel when omitted).
     */
    val isConfigured: Boolean
        get() = when (provider) {
            VpnProvider.NONE -> false
            VpnProvider.WIREGUARD -> tunnelName.isNotBlank()
            VpnProvider.WG_TUNNEL -> wgTunnelKey.isNotBlank()
        }

    fun normalized(): VpnConfig = copy(
        tunnelName = tunnelName.trim(),
        wgTunnelKey = wgTunnelKey.trim()
    )
}
