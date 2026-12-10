package org.friesoft.porturl.data.network

import org.friesoft.porturl.data.model.VpnConfig
import org.friesoft.porturl.data.model.VpnProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnControllerTest {

    @Test
    fun `disabled provider is never configured and produces null spec`() {
        val config = VpnConfig(
            provider = VpnProvider.NONE,
            tunnelName = "home",
            wgTunnelKey = "secret",
            autoConnect = true
        )
        assertFalse(config.isConfigured)
        assertNull(VpnController.buildBroadcastSpec(config, activate = true))
        assertNull(VpnController.buildBroadcastSpec(config, activate = false))
    }

    @Test
    fun `official WireGuard requires non-blank tunnel name`() {
        val blank = VpnConfig(provider = VpnProvider.WIREGUARD, tunnelName = "   ")
        assertFalse(blank.isConfigured)
        assertNull(VpnController.buildBroadcastSpec(blank, activate = true))

        val valid = VpnConfig(provider = VpnProvider.WIREGUARD, tunnelName = "  home-vpn  ")
        assertTrue(valid.isConfigured)

        val upSpec = VpnController.buildBroadcastSpec(valid, activate = true)
        assertNotNull(upSpec)
        assertEquals(VpnController.WIREGUARD_PACKAGE, upSpec!!.packageName)
        assertEquals(VpnController.WIREGUARD_RECEIVER_CLASS, upSpec.receiverClass)
        assertEquals(VpnController.WIREGUARD_ACTION_SET_TUNNEL_UP, upSpec.action)
        assertEquals(mapOf("tunnel" to "home-vpn"), upSpec.extras)
        assertEquals(VpnController.DEFAULT_BROADCAST_FLAGS, upSpec.flags)
        assertTrue((upSpec.flags and android.content.Intent.FLAG_INCLUDE_STOPPED_PACKAGES) != 0)
        assertTrue((upSpec.flags and android.content.Intent.FLAG_RECEIVER_FOREGROUND) != 0)

        val downSpec = VpnController.buildBroadcastSpec(valid, activate = false)
        assertNotNull(downSpec)
        assertEquals(VpnController.WIREGUARD_ACTION_SET_TUNNEL_DOWN, downSpec!!.action)
        assertEquals(mapOf("tunnel" to "home-vpn"), downSpec.extras)
    }

    @Test
    fun `WG Tunnel requires remote key and allows optional tunnel name`() {
        val missingKey = VpnConfig(provider = VpnProvider.WG_TUNNEL, tunnelName = "home", wgTunnelKey = "  ")
        assertFalse(missingKey.isConfigured)
        assertNull(VpnController.buildBroadcastSpec(missingKey, activate = true))

        val primaryOnly = VpnConfig(provider = VpnProvider.WG_TUNNEL, tunnelName = " ", wgTunnelKey = " my-key ")
        assertTrue(primaryOnly.isConfigured)
        val primaryUp = VpnController.buildBroadcastSpec(primaryOnly, activate = true)
        assertNotNull(primaryUp)
        assertEquals(VpnController.WG_TUNNEL_PACKAGE, primaryUp!!.packageName)
        assertEquals(VpnController.WG_TUNNEL_RECEIVER_CLASS, primaryUp.receiverClass)
        assertEquals(VpnController.WG_TUNNEL_ACTION_START_TUNNEL, primaryUp.action)
        assertEquals(mapOf("key" to "my-key"), primaryUp.extras)
        assertEquals(VpnController.DEFAULT_BROADCAST_FLAGS, primaryUp.flags)

        val named = VpnConfig(provider = VpnProvider.WG_TUNNEL, tunnelName = " lab ", wgTunnelKey = "my-key")
        val namedDown = VpnController.buildBroadcastSpec(named, activate = false)
        assertNotNull(namedDown)
        assertEquals(VpnController.WG_TUNNEL_ACTION_STOP_TUNNEL, namedDown!!.action)
        assertEquals(mapOf("key" to "my-key", "tunnelName" to "lab"), namedDown.extras)
    }

    @Test
    fun `VpnEnvironmentStatus reports battery optimization per provider`() {
        val optimized = VpnEnvironmentStatus(
            isWireGuardInstalled = true,
            isWireGuardBatteryUnrestricted = false,
            isWgTunnelInstalled = true,
            isWgTunnelBatteryUnrestricted = true
        )
        assertTrue(optimized.isBatteryOptimized(VpnProvider.WIREGUARD))
        assertFalse(optimized.isBatteryOptimized(VpnProvider.WG_TUNNEL))
        assertFalse(optimized.isBatteryOptimized(VpnProvider.NONE))

        val unknown = VpnEnvironmentStatus()
        assertFalse(unknown.isBatteryOptimized(VpnProvider.WIREGUARD))
        assertFalse(unknown.isBatteryOptimized(VpnProvider.WG_TUNNEL))
    }
}
