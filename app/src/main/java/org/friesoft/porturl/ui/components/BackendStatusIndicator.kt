package org.friesoft.porturl.ui.components

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.friesoft.porturl.R
import org.friesoft.porturl.data.model.VpnConfig
import org.friesoft.porturl.data.model.VpnProvider
import org.friesoft.porturl.data.network.BackendStatus
import org.friesoft.porturl.data.network.NetworkTransport
import org.friesoft.porturl.data.network.ReachabilityState
import org.friesoft.porturl.data.network.UnreachableReason
import org.friesoft.porturl.data.network.VpnController
import org.friesoft.porturl.data.network.VpnEnvironmentStatus
import org.friesoft.porturl.data.network.VpnStatusMessage
import org.friesoft.porturl.ui.utils.rememberLocalNetworkPermissionRequester
import java.text.DateFormat
import java.util.Date

private val StatusReachableGreen = Color(0xFF22C55E)
private val StatusWorkingAmber = Color(0xFFF59E0B)

/**
 * Compact backend reachability indicator button suitable for the bottom navigation bar
 * and Login top app bar. Tapping opens [BackendStatusSheet].
 */
@Composable
fun BackendStatusIndicatorButton(
    status: BackendStatus,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val isInProgress = status.state == ReachabilityState.CHECKING ||
        status.state == ReachabilityState.ACTIVATING_VPN

    val infiniteTransition = rememberInfiniteTransition(label = "backend_status_pulse")
    val pulseAlpha by infiniteTransition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 750),
            repeatMode = RepeatMode.Reverse
        ),
        label = "backend_status_pulse_alpha"
    )

    val dotColor = when (status.state) {
        ReachabilityState.REACHABLE -> StatusReachableGreen
        ReachabilityState.CHECKING,
        ReachabilityState.ACTIVATING_VPN -> StatusWorkingAmber
        ReachabilityState.UNREACHABLE -> MaterialTheme.colorScheme.error
        ReachabilityState.UNKNOWN -> MaterialTheme.colorScheme.outline
    }

    val icon = when (status.state) {
        ReachabilityState.REACHABLE -> if (status.isVpnActive) Icons.Default.VpnLock else Icons.Default.CloudDone
        ReachabilityState.CHECKING -> Icons.Default.CloudSync
        ReachabilityState.ACTIVATING_VPN -> Icons.Default.VpnKey
        ReachabilityState.UNREACHABLE -> Icons.Default.CloudOff
        ReachabilityState.UNKNOWN -> Icons.Default.CloudQueue
    }

    val iconTint = when (status.state) {
        ReachabilityState.REACHABLE -> StatusReachableGreen
        ReachabilityState.CHECKING,
        ReachabilityState.ACTIVATING_VPN -> StatusWorkingAmber
        ReachabilityState.UNREACHABLE -> MaterialTheme.colorScheme.error
        ReachabilityState.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val statusText = statusTitle(status.state)

    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
    ) {
        Box(
            modifier = Modifier.size(28.dp),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = stringResource(R.string.backend_status_content_description, statusText),
                tint = if (enabled) iconTint else iconTint.copy(alpha = 0.38f),
                modifier = Modifier
                    .size(22.dp)
                    .alpha(if (isInProgress) pulseAlpha else 1f)
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .size(9.dp)
                    .clip(CircleShape)
                    .background(if (enabled) dotColor else dotColor.copy(alpha = 0.38f))
                    .border(
                        width = 1.5.dp,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        shape = CircleShape
                    )
                    .alpha(if (isInProgress) pulseAlpha else 1f)
            )
        }
    }
}

/**
 * Detailed connectivity & VPN status sheet opened when tapping [BackendStatusIndicatorButton].
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BackendStatusSheet(
    status: BackendStatus,
    vpnConfig: VpnConfig,
    vpnEnvironment: VpnEnvironmentStatus,
    showOpenSettingsButton: Boolean,
    onDismiss: () -> Unit,
    onRetry: () -> Unit,
    onConnectVpn: () -> Unit,
    onDisconnectVpn: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenVpnApp: (VpnProvider) -> Unit,
    onOpenVpnAppAndConnect: (VpnProvider) -> Unit = onOpenVpnApp,
    onOpenVpnAppSettings: (VpnProvider) -> Unit = {},
    onOpenAppSettings: () -> Unit,
    onRefreshEnvironment: () -> Unit,
    onLocalNetworkPermissionGranted: () -> Unit,
    isDemoMode: Boolean = false,
    onResetDemoData: () -> Unit = {},
    onExitDemoMode: () -> Unit = {}
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    if (isDemoMode) {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        ) {
            DemoStatusSheetContent(
                showOpenSettingsButton = showOpenSettingsButton,
                onDismiss = onDismiss,
                onResetDemoData = onResetDemoData,
                onExitDemoMode = onExitDemoMode,
                onOpenSettings = onOpenSettings
            )
        }
        return
    }

    val isInProgress = status.state == ReachabilityState.CHECKING ||
        status.state == ReachabilityState.ACTIVATING_VPN

    val wireGuardPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        onRefreshEnvironment()
    }

    val requestLocalNetwork = rememberLocalNetworkPermissionRequester { granted ->
        onRefreshEnvironment()
        if (granted) {
            onLocalNetworkPermissionGranted()
        }
    }

    val badgeColor = when (status.state) {
        ReachabilityState.REACHABLE -> StatusReachableGreen
        ReachabilityState.CHECKING,
        ReachabilityState.ACTIVATING_VPN -> StatusWorkingAmber
        ReachabilityState.UNREACHABLE -> MaterialTheme.colorScheme.error
        ReachabilityState.UNKNOWN -> MaterialTheme.colorScheme.outline
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = badgeColor.copy(alpha = 0.16f),
                    modifier = Modifier.size(44.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (isInProgress) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                strokeWidth = 2.5.dp,
                                color = badgeColor
                            )
                        } else {
                            Icon(
                                imageVector = when (status.state) {
                                    ReachabilityState.REACHABLE -> if (status.isVpnActive) Icons.Default.VpnLock else Icons.Default.CloudDone
                                    ReachabilityState.UNREACHABLE -> Icons.Default.CloudOff
                                    else -> Icons.Default.CloudQueue
                                },
                                contentDescription = null,
                                tint = badgeColor,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = statusTitle(status.state),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = stringResource(R.string.backend_status_sheet_title),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                status.latencyMs?.let { latency ->
                    if (status.state == ReachabilityState.REACHABLE) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = StatusReachableGreen.copy(alpha = 0.16f)
                        ) {
                            Text(
                                text = stringResource(R.string.backend_status_latency, latency),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                                color = StatusReachableGreen,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            // Details Card
            OutlinedCard(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.outlinedCardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StatusDetailRow(
                        label = stringResource(R.string.backend_status_url_label),
                        value = status.backendUrl.ifBlank { "—" },
                        monospace = true
                    )

                    status.backendVersion?.let { version ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        StatusDetailRow(
                            label = stringResource(R.string.backend_status_version_label),
                            value = version
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.backend_status_network_label),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = transportLabel(status.transport),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (status.isVpnActive) {
                                    StatusReachableGreen.copy(alpha = 0.16f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainerHighest
                                }
                            ) {
                                Text(
                                    text = "${stringResource(R.string.backend_status_vpn_label)}: " +
                                        stringResource(
                                            if (status.isVpnActive) R.string.backend_status_vpn_active
                                            else R.string.backend_status_vpn_inactive
                                        ),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = if (status.isVpnActive) {
                                        StatusReachableGreen
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }

                    status.lastCheckedAtMs?.let { ts ->
                        val formatted = remember(ts) {
                            DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(ts))
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        StatusDetailRow(
                            label = stringResource(R.string.backend_status_last_checked_label),
                            value = formatted
                        )
                    }

                    if (Build.VERSION.SDK_INT >= 37) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(R.string.backend_status_local_network_label),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = stringResource(
                                        if (status.isLocalNetworkPermissionGranted) {
                                            R.string.backend_status_permission_granted
                                        } else {
                                            R.string.backend_status_permission_denied
                                        }
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = if (status.isLocalNetworkPermissionGranted) {
                                        StatusReachableGreen
                                    } else {
                                        MaterialTheme.colorScheme.error
                                    }
                                )
                                if (!status.isLocalNetworkPermissionGranted) {
                                    Spacer(Modifier.width(8.dp))
                                    TextButton(onClick = { requestLocalNetwork() }) {
                                        Text(stringResource(R.string.backend_status_grant_permission))
                                    }
                                }
                            }
                        }
                    }

                    if (status.state == ReachabilityState.UNREACHABLE && status.unreachableReason != UnreachableReason.NONE) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(R.string.backend_status_reason_label),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = unreachableReasonText(status.unreachableReason),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error
                            )
                            status.errorDetail?.takeIf { it.isNotBlank() }?.let { detail ->
                                Text(
                                    text = detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            // VPN Status Banner (if any VPN message is present)
            status.vpnMessage?.let { vpnMsg ->
                VpnStatusBanner(
                    message = vpnMsg,
                    vpnEnvironment = vpnEnvironment,
                    onRequestWireGuardPermission = {
                        if (vpnEnvironment.isWireGuardPermissionDefined) {
                            wireGuardPermissionLauncher.launch(VpnController.WIREGUARD_PERMISSION_CONTROL_TUNNELS)
                        } else {
                            onOpenAppSettings()
                        }
                    },
                    onOpenAppSettings = onOpenAppSettings,
                    onOpenVpnApp = onOpenVpnApp,
                    onOpenVpnAppAndConnect = onOpenVpnAppAndConnect,
                    onOpenVpnAppSettings = onOpenVpnAppSettings
                )
            }

            // Quick Actions
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onRetry,
                    enabled = !isInProgress
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.backend_status_retry))
                }

                if (vpnConfig.isConfigured) {
                    if (status.isVpnActive) {
                        FilledTonalButton(
                            onClick = onDisconnectVpn,
                            enabled = !isInProgress
                        ) {
                            Icon(
                                imageVector = Icons.Default.VpnKey,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.backend_status_disconnect_vpn))
                        }
                    } else {
                        Button(
                            onClick = onConnectVpn,
                            enabled = !isInProgress
                        ) {
                            Icon(
                                imageVector = Icons.Default.VpnKey,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.backend_status_connect_vpn))
                        }
                    }
                }

                if (showOpenSettingsButton) {
                    TextButton(
                        onClick = {
                            onDismiss()
                            onOpenSettings()
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Settings,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.backend_status_open_settings))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VpnStatusBanner(
    message: VpnStatusMessage,
    vpnEnvironment: VpnEnvironmentStatus,
    onRequestWireGuardPermission: () -> Unit,
    onOpenAppSettings: () -> Unit,
    onOpenVpnApp: (VpnProvider) -> Unit,
    onOpenVpnAppAndConnect: (VpnProvider) -> Unit,
    onOpenVpnAppSettings: (VpnProvider) -> Unit
) {
    val isWarning = message is VpnStatusMessage.PermissionMissing ||
        message is VpnStatusMessage.AppNotInstalled ||
        message is VpnStatusMessage.VpnDidNotConnect ||
        message is VpnStatusMessage.Failed

    val containerColor = if (isWarning) {
        MaterialTheme.colorScheme.tertiaryContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (isWarning) {
        MaterialTheme.colorScheme.onTertiaryContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }

    val primaryTunnelLabel = stringResource(R.string.backend_status_vpn_primary_tunnel)
    val text = when (message) {
        is VpnStatusMessage.AutoActivated -> stringResource(
            R.string.backend_status_vpn_auto_activated,
            providerLabel(message.provider),
            message.tunnelName ?: primaryTunnelLabel
        )
        is VpnStatusMessage.ManualActivated -> stringResource(
            R.string.backend_status_vpn_manual_activated,
            providerLabel(message.provider),
            message.tunnelName ?: primaryTunnelLabel
        )
        is VpnStatusMessage.ManualDeactivated -> stringResource(
            R.string.backend_status_vpn_manual_deactivated,
            providerLabel(message.provider),
            message.tunnelName ?: primaryTunnelLabel
        )
        VpnStatusMessage.PermissionMissing -> stringResource(R.string.backend_status_vpn_permission_missing)
        is VpnStatusMessage.AppNotInstalled -> stringResource(
            R.string.backend_status_vpn_app_not_installed,
            providerLabel(message.provider)
        )
        is VpnStatusMessage.VpnDidNotConnect -> when {
            message.vpnInterfaceActive -> stringResource(
                R.string.backend_status_vpn_active_but_unreachable,
                providerLabel(message.provider)
            )
            message.isBatteryOptimized || vpnEnvironment.isBatteryOptimized(message.provider) -> stringResource(
                R.string.backend_status_vpn_battery_restricted,
                providerLabel(message.provider)
            )
            else -> stringResource(
                R.string.backend_status_vpn_did_not_connect,
                providerLabel(message.provider)
            )
        }
        is VpnStatusMessage.Failed -> stringResource(R.string.backend_status_vpn_failed, message.detail)
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = contentColor
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall
            )
            when (message) {
                VpnStatusMessage.PermissionMissing -> {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (vpnEnvironment.isWireGuardPermissionDefined) {
                            TextButton(onClick = onRequestWireGuardPermission) {
                                Text(stringResource(R.string.settings_vpn_wireguard_permission_button))
                            }
                        }
                        TextButton(onClick = onOpenAppSettings) {
                            Text(stringResource(R.string.settings_vpn_open_app_settings))
                        }
                    }
                }
                is VpnStatusMessage.VpnDidNotConnect -> {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!message.vpnInterfaceActive) {
                            TextButton(onClick = { onOpenVpnAppAndConnect(message.provider) }) {
                                Text(
                                    stringResource(
                                        if (message.provider == VpnProvider.WIREGUARD) {
                                            R.string.settings_vpn_open_wireguard_and_connect
                                        } else {
                                            R.string.settings_vpn_open_wg_tunnel_and_connect
                                        }
                                    )
                                )
                            }
                            TextButton(onClick = { onOpenVpnAppSettings(message.provider) }) {
                                Text(stringResource(R.string.settings_vpn_battery_settings_button))
                            }
                        } else {
                            TextButton(onClick = { onOpenVpnApp(message.provider) }) {
                                Text(
                                    stringResource(
                                        if (message.provider == VpnProvider.WIREGUARD) {
                                            R.string.settings_vpn_open_wireguard
                                        } else {
                                            R.string.settings_vpn_open_wg_tunnel
                                        }
                                    )
                                )
                            }
                        }
                    }
                }
                else -> Unit
            }
        }
    }
}

@Composable
private fun StatusDetailRow(
    label: String,
    value: String,
    monospace: Boolean = false
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun statusTitle(state: ReachabilityState): String = when (state) {
    ReachabilityState.REACHABLE -> stringResource(R.string.backend_status_reachable)
    ReachabilityState.CHECKING -> stringResource(R.string.backend_status_checking)
    ReachabilityState.ACTIVATING_VPN -> stringResource(R.string.backend_status_activating_vpn)
    ReachabilityState.UNREACHABLE -> stringResource(R.string.backend_status_unreachable)
    ReachabilityState.UNKNOWN -> stringResource(R.string.backend_status_unknown)
}

@Composable
private fun transportLabel(transport: NetworkTransport): String = when (transport) {
    NetworkTransport.WIFI -> stringResource(R.string.backend_status_transport_wifi)
    NetworkTransport.CELLULAR -> stringResource(R.string.backend_status_transport_cellular)
    NetworkTransport.ETHERNET -> stringResource(R.string.backend_status_transport_ethernet)
    NetworkTransport.OTHER -> stringResource(R.string.backend_status_transport_other)
    NetworkTransport.NONE -> stringResource(R.string.backend_status_transport_none)
}

@Composable
private fun unreachableReasonText(reason: UnreachableReason): String = when (reason) {
    UnreachableReason.NONE -> ""
    UnreachableReason.NO_NETWORK -> stringResource(R.string.backend_status_reason_no_network)
    UnreachableReason.LOCAL_NETWORK_PERMISSION_DENIED -> stringResource(R.string.backend_status_reason_local_network_denied)
    UnreachableReason.INVALID_URL -> stringResource(R.string.backend_status_reason_invalid_url)
    UnreachableReason.DNS_FAILED -> stringResource(R.string.backend_status_reason_dns)
    UnreachableReason.TIMEOUT -> stringResource(R.string.backend_status_reason_timeout)
    UnreachableReason.CONNECTION_REFUSED -> stringResource(R.string.backend_status_reason_connection_refused)
    UnreachableReason.SSL_ERROR -> stringResource(R.string.backend_status_reason_ssl)
    UnreachableReason.HTTP_ERROR -> stringResource(R.string.backend_status_reason_http)
    UnreachableReason.UNKNOWN -> stringResource(R.string.backend_status_reason_unknown)
}

@Composable
private fun providerLabel(provider: VpnProvider): String = when (provider) {
    VpnProvider.NONE -> stringResource(R.string.settings_vpn_provider_none)
    VpnProvider.WIREGUARD -> stringResource(R.string.settings_vpn_provider_wireguard)
    VpnProvider.WG_TUNNEL -> stringResource(R.string.settings_vpn_provider_wg_tunnel)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DemoStatusSheetContent(
    showOpenSettingsButton: Boolean,
    onDismiss: () -> Unit,
    onResetDemoData: () -> Unit,
    onExitDemoMode: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = CircleShape,
                color = StatusReachableGreen.copy(alpha = 0.16f),
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Science,
                        contentDescription = null,
                        tint = StatusReachableGreen,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.demo_status_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = stringResource(R.string.demo_status_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        OutlinedCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.outlinedCardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Text(
                text = stringResource(R.string.demo_status_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(14.dp)
            )
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    onResetDemoData()
                    onDismiss()
                }
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.demo_reset_data_button))
            }

            Button(
                onClick = {
                    onDismiss()
                    onExitDemoMode()
                }
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Logout,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.demo_exit_mode_button))
            }

            if (showOpenSettingsButton) {
                TextButton(
                    onClick = {
                        onDismiss()
                        onOpenSettings()
                    }
                ) {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.backend_status_open_settings))
                }
            }
        }
    }
}
