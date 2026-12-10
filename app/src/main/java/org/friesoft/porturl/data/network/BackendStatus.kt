package org.friesoft.porturl.data.network

import org.friesoft.porturl.data.model.VpnConfig
import org.friesoft.porturl.data.model.VpnProvider
import org.friesoft.porturl.data.repository.AppConfig
import retrofit2.HttpException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

enum class ReachabilityState {
    UNKNOWN,
    CHECKING,
    REACHABLE,
    ACTIVATING_VPN,
    UNREACHABLE
}

enum class NetworkTransport {
    NONE,
    WIFI,
    CELLULAR,
    ETHERNET,
    OTHER
}

enum class UnreachableReason {
    NONE,
    INVALID_URL,
    NO_NETWORK,
    LOCAL_NETWORK_PERMISSION_DENIED,
    DNS_FAILED,
    TIMEOUT,
    CONNECTION_REFUSED,
    SSL_ERROR,
    HTTP_ERROR,
    UNKNOWN
}

sealed interface VpnStatusMessage {
    data class AutoActivated(val provider: VpnProvider, val tunnelName: String?) : VpnStatusMessage
    data class ManualActivated(val provider: VpnProvider, val tunnelName: String?) : VpnStatusMessage
    data class ManualDeactivated(val provider: VpnProvider, val tunnelName: String?) : VpnStatusMessage
    data object PermissionMissing : VpnStatusMessage
    data class AppNotInstalled(val provider: VpnProvider) : VpnStatusMessage
    data class VpnDidNotConnect(
        val provider: VpnProvider,
        val vpnInterfaceActive: Boolean = false,
        val isBatteryOptimized: Boolean = false
    ) : VpnStatusMessage
    data class Failed(val detail: String) : VpnStatusMessage
}

data class BackendStatus(
    val state: ReachabilityState = ReachabilityState.UNKNOWN,
    val backendUrl: String = "",
    val backendVersion: String? = null,
    val latencyMs: Long? = null,
    val lastCheckedAtMs: Long? = null,
    val transport: NetworkTransport = NetworkTransport.NONE,
    val isVpnActive: Boolean = false,
    val isLocalNetworkPermissionGranted: Boolean = true,
    val unreachableReason: UnreachableReason = UnreachableReason.NONE,
    val errorDetail: String? = null,
    val vpnMessage: VpnStatusMessage? = null
)

sealed interface BackendProbeResult {
    data class Success(
        val config: AppConfig,
        val latencyMs: Long
    ) : BackendProbeResult

    data class Failure(
        val reason: UnreachableReason,
        val detail: String?,
        val latencyMs: Long
    ) : BackendProbeResult
}

/**
 * Classifies a backend probe exception into a user-facing [UnreachableReason] and short detail.
 */
fun classifyProbeException(error: Throwable): Pair<UnreachableReason, String?> {
    return when (error) {
        is IllegalArgumentException -> UnreachableReason.INVALID_URL to error.message
        is UnknownHostException -> UnreachableReason.DNS_FAILED to error.message
        is SocketTimeoutException -> UnreachableReason.TIMEOUT to error.message
        is NoRouteToHostException,
        is ConnectException -> UnreachableReason.CONNECTION_REFUSED to error.message
        is SSLException -> UnreachableReason.SSL_ERROR to error.message
        is HttpException -> UnreachableReason.HTTP_ERROR to "HTTP ${error.code()}"
        else -> {
            val cause = error.cause
            if (cause != null && cause !== error) {
                val (causeReason, causeDetail) = classifyProbeException(cause)
                if (causeReason != UnreachableReason.UNKNOWN) {
                    return causeReason to (causeDetail ?: error.message)
                }
            }
            UnreachableReason.UNKNOWN to (error.message ?: error::class.java.simpleName)
        }
    }
}

/**
 * Pure policy deciding whether PortUrl should automatically trigger the configured VPN tunnel
 * after an unsuccessful backend probe.
 */
fun shouldAutoActivateVpn(
    isAppInForeground: Boolean,
    vpnConfig: VpnConfig,
    isVpnActive: Boolean,
    transport: NetworkTransport,
    failureReason: UnreachableReason,
    nowMs: Long,
    lastAutoAttemptMs: Long?,
    cooldownMs: Long = AUTO_VPN_COOLDOWN_MS
): Boolean {
    if (!isAppInForeground) return false
    if (!vpnConfig.autoConnect || !vpnConfig.isConfigured) return false
    if (isVpnActive) return false
    if (transport == NetworkTransport.NONE) return false

    // Do not try VPN if the server itself answered with an HTTP/TLS error or URL is malformed
    when (failureReason) {
        UnreachableReason.INVALID_URL,
        UnreachableReason.NO_NETWORK,
        UnreachableReason.SSL_ERROR,
        UnreachableReason.HTTP_ERROR,
        UnreachableReason.NONE -> return false
        UnreachableReason.LOCAL_NETWORK_PERMISSION_DENIED,
        UnreachableReason.DNS_FAILED,
        UnreachableReason.TIMEOUT,
        UnreachableReason.CONNECTION_REFUSED,
        UnreachableReason.UNKNOWN -> Unit
    }

    if (lastAutoAttemptMs != null && (nowMs - lastAutoAttemptMs) < cooldownMs) {
        return false
    }

    return true
}

/**
 * Pure policy deciding whether returning to foreground should clear the auto-VPN cooldown.
 * Resets immediately if the user just launched the VPN app or the previous attempt failed
 * to connect, so switching to WireGuard to wake it and returning retries without delay.
 */
fun shouldResetAutoVpnCooldownOnForeground(
    backgroundedDurationMs: Long?,
    previousVpnMessage: VpnStatusMessage?,
    returnedFromVpnApp: Boolean,
    foregroundResetThresholdMs: Long = FOREGROUND_COOLDOWN_RESET_MS
): Boolean {
    if (returnedFromVpnApp) return true
    if (previousVpnMessage is VpnStatusMessage.VpnDidNotConnect) return true
    return backgroundedDurationMs != null && backgroundedDurationMs >= foregroundResetThresholdMs
}

const val AUTO_VPN_COOLDOWN_MS: Long = 60_000L
const val FOREGROUND_COOLDOWN_RESET_MS: Long = 10_000L
