package org.friesoft.porturl.data.network

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.util.Log
import androidx.core.content.ContextCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import org.friesoft.porturl.data.model.VpnConfig
import org.friesoft.porturl.data.model.VpnProvider
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Snapshot of installed VPN apps and permissions on the device.
 */
data class VpnEnvironmentStatus(
    val isWireGuardInstalled: Boolean = false,
    val isWireGuardPermissionGranted: Boolean = false,
    val isWireGuardPermissionDefined: Boolean = false,
    val isWireGuardBatteryUnrestricted: Boolean? = null,
    val isWgTunnelInstalled: Boolean = false,
    val isWgTunnelBatteryUnrestricted: Boolean? = null
) {
    fun isBatteryOptimized(provider: VpnProvider): Boolean = when (provider) {
        VpnProvider.WIREGUARD -> isWireGuardBatteryUnrestricted == false
        VpnProvider.WG_TUNNEL -> isWgTunnelBatteryUnrestricted == false
        VpnProvider.NONE -> false
    }
}

/**
 * Result of attempting to send an activate/deactivate broadcast to a VPN app.
 */
sealed interface VpnActionResult {
    data object Sent : VpnActionResult
    data object NotConfigured : VpnActionResult
    data class AppNotInstalled(val provider: VpnProvider) : VpnActionResult
    data object PermissionMissing : VpnActionResult
    data class Failed(val message: String) : VpnActionResult
}

/**
 * Sends remote-control broadcast intents to the official WireGuard Android app
 * (`com.wireguard.android`) and WG Tunnel (`com.zaneschepke.wireguardautotunnel`).
 */
@Singleton
class VpnController @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    fun getEnvironmentStatus(): VpnEnvironmentStatus {
        val wireGuardInstalled = isAppInstalled(VpnProvider.WIREGUARD)
        val wgTunnelInstalled = isAppInstalled(VpnProvider.WG_TUNNEL)
        return VpnEnvironmentStatus(
            isWireGuardInstalled = wireGuardInstalled,
            isWireGuardPermissionGranted = isWireGuardPermissionGranted(),
            isWireGuardPermissionDefined = isWireGuardPermissionDefined(),
            isWireGuardBatteryUnrestricted = if (wireGuardInstalled) {
                isBatteryOptimizationIgnored(VpnProvider.WIREGUARD)
            } else {
                null
            },
            isWgTunnelInstalled = wgTunnelInstalled,
            isWgTunnelBatteryUnrestricted = if (wgTunnelInstalled) {
                isBatteryOptimizationIgnored(VpnProvider.WG_TUNNEL)
            } else {
                null
            }
        )
    }

    fun isBatteryOptimizationIgnored(provider: VpnProvider): Boolean? {
        val packageName = packageNameFor(provider) ?: return null
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return null
        return try {
            pm.isIgnoringBatteryOptimizations(packageName)
        } catch (e: Exception) {
            Log.w(TAG, "Error checking battery optimization status for $packageName", e)
            null
        }
    }

    fun isAppInstalled(provider: VpnProvider): Boolean {
        val packageName = packageNameFor(provider) ?: return false
        return try {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (e: Exception) {
            Log.w(TAG, "Error checking package $packageName", e)
            false
        }
    }

    fun isWireGuardPermissionGranted(): Boolean {
        return ContextCompat.checkSelfPermission(
            context,
            WIREGUARD_PERMISSION_CONTROL_TUNNELS
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isWireGuardPermissionDefined(): Boolean {
        return try {
            context.packageManager.getPermissionInfo(WIREGUARD_PERMISSION_CONTROL_TUNNELS, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    fun activateTunnel(config: VpnConfig): VpnActionResult {
        return sendTunnelBroadcast(config, activate = true)
    }

    fun deactivateTunnel(config: VpnConfig): VpnActionResult {
        return sendTunnelBroadcast(config, activate = false)
    }

    private fun sendTunnelBroadcast(config: VpnConfig, activate: Boolean): VpnActionResult {
        val normalized = config.normalized()
        if (!normalized.isConfigured) {
            return VpnActionResult.NotConfigured
        }

        if (!isAppInstalled(normalized.provider)) {
            return VpnActionResult.AppNotInstalled(normalized.provider)
        }

        if (normalized.provider == VpnProvider.WIREGUARD && !isWireGuardPermissionGranted()) {
            return VpnActionResult.PermissionMissing
        }

        val intent = if (activate) {
            buildActivateIntent(normalized)
        } else {
            buildDeactivateIntent(normalized)
        } ?: return VpnActionResult.NotConfigured

        return try {
            context.sendBroadcast(intent)
            Log.i(
                TAG,
                "Sent ${if (activate) "activate" else "deactivate"} broadcast to ${normalized.provider} " +
                    "(tunnel='${normalized.tunnelName.ifBlank { "<primary>" }}')"
            )
            VpnActionResult.Sent
        } catch (e: SecurityException) {
            Log.w(TAG, "SecurityException sending VPN broadcast", e)
            if (normalized.provider == VpnProvider.WIREGUARD) {
                VpnActionResult.PermissionMissing
            } else {
                VpnActionResult.Failed(e.message ?: "Security error")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send VPN broadcast", e)
            VpnActionResult.Failed(e.message ?: "Unknown error")
        }
    }

    fun openVpnApp(provider: VpnProvider): Boolean {
        val packageName = packageNameFor(provider) ?: return false
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        return try {
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(launchIntent)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to launch $packageName", e)
            false
        }
    }

    fun openVpnAppSettings(provider: VpnProvider): Boolean {
        val packageName = packageNameFor(provider) ?: return false
        return try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open app settings for $packageName", e)
            false
        }
    }

    fun openAppPermissionSettings() {
        try {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open app permission settings", e)
        }
    }

    companion object {
        private const val TAG = "VpnController"

        /**
         * Combines [Intent.FLAG_INCLUDE_STOPPED_PACKAGES] (so broadcasts can wake stopped apps)
         * with [Intent.FLAG_RECEIVER_FOREGROUND] (so Android dispatches on the foreground
         * broadcast queue instead of deferring while the VPN app is cached).
         */
        const val DEFAULT_BROADCAST_FLAGS: Int =
            Intent.FLAG_INCLUDE_STOPPED_PACKAGES or Intent.FLAG_RECEIVER_FOREGROUND

        const val WIREGUARD_PACKAGE = "com.wireguard.android"
        const val WIREGUARD_RECEIVER_CLASS = "com.wireguard.android.model.TunnelManager\$IntentReceiver"
        const val WIREGUARD_ACTION_SET_TUNNEL_UP = "com.wireguard.android.action.SET_TUNNEL_UP"
        const val WIREGUARD_ACTION_SET_TUNNEL_DOWN = "com.wireguard.android.action.SET_TUNNEL_DOWN"
        const val WIREGUARD_EXTRA_TUNNEL = "tunnel"
        const val WIREGUARD_PERMISSION_CONTROL_TUNNELS = "com.wireguard.android.permission.CONTROL_TUNNELS"

        const val WG_TUNNEL_PACKAGE = "com.zaneschepke.wireguardautotunnel"
        const val WG_TUNNEL_RECEIVER_CLASS = "com.zaneschepke.wireguardautotunnel.core.broadcast.RemoteControlReceiver"
        const val WG_TUNNEL_ACTION_START_TUNNEL = "com.zaneschepke.wireguardautotunnel.START_TUNNEL"
        const val WG_TUNNEL_ACTION_STOP_TUNNEL = "com.zaneschepke.wireguardautotunnel.STOP_TUNNEL"
        const val WG_TUNNEL_EXTRA_KEY = "key"
        const val WG_TUNNEL_EXTRA_TUNNEL_NAME = "tunnelName"

        fun packageNameFor(provider: VpnProvider): String? = when (provider) {
            VpnProvider.NONE -> null
            VpnProvider.WIREGUARD -> WIREGUARD_PACKAGE
            VpnProvider.WG_TUNNEL -> WG_TUNNEL_PACKAGE
        }

        fun buildBroadcastSpec(config: VpnConfig, activate: Boolean): VpnBroadcastSpec? {
            val normalized = config.normalized()
            if (!normalized.isConfigured) return null

            return when (normalized.provider) {
                VpnProvider.NONE -> null
                VpnProvider.WIREGUARD -> VpnBroadcastSpec(
                    packageName = WIREGUARD_PACKAGE,
                    receiverClass = WIREGUARD_RECEIVER_CLASS,
                    action = if (activate) WIREGUARD_ACTION_SET_TUNNEL_UP else WIREGUARD_ACTION_SET_TUNNEL_DOWN,
                    extras = mapOf(WIREGUARD_EXTRA_TUNNEL to normalized.tunnelName)
                )
                VpnProvider.WG_TUNNEL -> {
                    val extras = buildMap {
                        put(WG_TUNNEL_EXTRA_KEY, normalized.wgTunnelKey)
                        if (normalized.tunnelName.isNotBlank()) {
                            put(WG_TUNNEL_EXTRA_TUNNEL_NAME, normalized.tunnelName)
                        }
                    }
                    VpnBroadcastSpec(
                        packageName = WG_TUNNEL_PACKAGE,
                        receiverClass = WG_TUNNEL_RECEIVER_CLASS,
                        action = if (activate) WG_TUNNEL_ACTION_START_TUNNEL else WG_TUNNEL_ACTION_STOP_TUNNEL,
                        extras = extras
                    )
                }
            }
        }

        fun buildActivateIntent(config: VpnConfig): Intent? = buildIntent(config, activate = true)

        fun buildDeactivateIntent(config: VpnConfig): Intent? = buildIntent(config, activate = false)

        private fun buildIntent(config: VpnConfig, activate: Boolean): Intent? {
            val spec = buildBroadcastSpec(config, activate) ?: return null
            return Intent().apply {
                action = spec.action
                component = ComponentName(spec.packageName, spec.receiverClass)
                `package` = spec.packageName
                addFlags(spec.flags)
                spec.extras.forEach { (k, v) -> putExtra(k, v) }
            }
        }
    }
}

data class VpnBroadcastSpec(
    val packageName: String,
    val receiverClass: String,
    val action: String,
    val extras: Map<String, String>,
    val flags: Int = VpnController.DEFAULT_BROADCAST_FLAGS
)
