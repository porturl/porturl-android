package org.friesoft.porturl.data.network

import org.friesoft.porturl.data.model.VpnConfig
import org.friesoft.porturl.data.model.VpnProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLHandshakeException

class BackendConnectivityPolicyTest {

    private val configuredAutoWireGuard = VpnConfig(
        provider = VpnProvider.WIREGUARD,
        tunnelName = "home",
        autoConnect = true
    )

    @Test
    fun `shouldAutoActivateVpn returns true when foreground, unreachable on cellular, no VPN, outside cooldown`() {
        assertTrue(
            shouldAutoActivateVpn(
                isAppInForeground = true,
                vpnConfig = configuredAutoWireGuard,
                isVpnActive = false,
                transport = NetworkTransport.CELLULAR,
                failureReason = UnreachableReason.TIMEOUT,
                nowMs = 100_000L,
                lastAutoAttemptMs = null
            )
        )
    }

    @Test
    fun `shouldAutoActivateVpn returns false when app is in background or VPN already active`() {
        assertFalse(
            shouldAutoActivateVpn(
                isAppInForeground = false,
                vpnConfig = configuredAutoWireGuard,
                isVpnActive = false,
                transport = NetworkTransport.CELLULAR,
                failureReason = UnreachableReason.DNS_FAILED,
                nowMs = 100_000L,
                lastAutoAttemptMs = null
            )
        )
        assertFalse(
            shouldAutoActivateVpn(
                isAppInForeground = true,
                vpnConfig = configuredAutoWireGuard,
                isVpnActive = true,
                transport = NetworkTransport.CELLULAR,
                failureReason = UnreachableReason.DNS_FAILED,
                nowMs = 100_000L,
                lastAutoAttemptMs = null
            )
        )
    }

    @Test
    fun `shouldAutoActivateVpn respects autoConnect flag, offline state, and server-side errors`() {
        assertFalse(
            shouldAutoActivateVpn(
                isAppInForeground = true,
                vpnConfig = configuredAutoWireGuard.copy(autoConnect = false),
                isVpnActive = false,
                transport = NetworkTransport.CELLULAR,
                failureReason = UnreachableReason.TIMEOUT,
                nowMs = 100_000L,
                lastAutoAttemptMs = null
            )
        )
        assertFalse(
            shouldAutoActivateVpn(
                isAppInForeground = true,
                vpnConfig = configuredAutoWireGuard,
                isVpnActive = false,
                transport = NetworkTransport.NONE,
                failureReason = UnreachableReason.NO_NETWORK,
                nowMs = 100_000L,
                lastAutoAttemptMs = null
            )
        )
        assertFalse(
            shouldAutoActivateVpn(
                isAppInForeground = true,
                vpnConfig = configuredAutoWireGuard,
                isVpnActive = false,
                transport = NetworkTransport.WIFI,
                failureReason = UnreachableReason.SSL_ERROR,
                nowMs = 100_000L,
                lastAutoAttemptMs = null
            )
        )
        assertFalse(
            shouldAutoActivateVpn(
                isAppInForeground = true,
                vpnConfig = configuredAutoWireGuard,
                isVpnActive = false,
                transport = NetworkTransport.WIFI,
                failureReason = UnreachableReason.HTTP_ERROR,
                nowMs = 100_000L,
                lastAutoAttemptMs = null
            )
        )
    }

    @Test
    fun `shouldAutoActivateVpn enforces cooldown window`() {
        assertFalse(
            shouldAutoActivateVpn(
                isAppInForeground = true,
                vpnConfig = configuredAutoWireGuard,
                isVpnActive = false,
                transport = NetworkTransport.CELLULAR,
                failureReason = UnreachableReason.CONNECTION_REFUSED,
                nowMs = 130_000L,
                lastAutoAttemptMs = 100_000L,
                cooldownMs = 60_000L
            )
        )
        assertTrue(
            shouldAutoActivateVpn(
                isAppInForeground = true,
                vpnConfig = configuredAutoWireGuard,
                isVpnActive = false,
                transport = NetworkTransport.CELLULAR,
                failureReason = UnreachableReason.CONNECTION_REFUSED,
                nowMs = 160_000L,
                lastAutoAttemptMs = 100_000L,
                cooldownMs = 60_000L
            )
        )
    }

    @Test
    fun `classifyProbeException maps network exceptions accurately`() {
        assertEquals(UnreachableReason.DNS_FAILED, classifyProbeException(UnknownHostException("host")).first)
        assertEquals(UnreachableReason.TIMEOUT, classifyProbeException(SocketTimeoutException("timed out")).first)
        assertEquals(UnreachableReason.CONNECTION_REFUSED, classifyProbeException(ConnectException("refused")).first)
        assertEquals(UnreachableReason.CONNECTION_REFUSED, classifyProbeException(NoRouteToHostException("no route")).first)
        assertEquals(UnreachableReason.SSL_ERROR, classifyProbeException(SSLHandshakeException("cert")).first)
        assertEquals(UnreachableReason.INVALID_URL, classifyProbeException(IllegalArgumentException("bad url")).first)

        val wrapped = IOException("wrapper", UnknownHostException("inner"))
        assertEquals(UnreachableReason.DNS_FAILED, classifyProbeException(wrapped).first)
    }

    @Test
    fun `shouldResetAutoVpnCooldownOnForeground resets immediately after VPN app switch or failure`() {
        assertTrue(
            shouldResetAutoVpnCooldownOnForeground(
                backgroundedDurationMs = 1_000L,
                previousVpnMessage = null,
                returnedFromVpnApp = true
            )
        )
        assertTrue(
            shouldResetAutoVpnCooldownOnForeground(
                backgroundedDurationMs = 1_500L,
                previousVpnMessage = VpnStatusMessage.VpnDidNotConnect(VpnProvider.WIREGUARD),
                returnedFromVpnApp = false
            )
        )
        assertFalse(
            shouldResetAutoVpnCooldownOnForeground(
                backgroundedDurationMs = 2_000L,
                previousVpnMessage = null,
                returnedFromVpnApp = false,
                foregroundResetThresholdMs = 10_000L
            )
        )
        assertTrue(
            shouldResetAutoVpnCooldownOnForeground(
                backgroundedDurationMs = 10_000L,
                previousVpnMessage = null,
                returnedFromVpnApp = false,
                foregroundResetThresholdMs = 10_000L
            )
        )
    }
}
