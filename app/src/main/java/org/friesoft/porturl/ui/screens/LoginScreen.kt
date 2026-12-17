package org.friesoft.porturl.ui.screens

import org.friesoft.porturl.ui.components.PortUrlTopAppBar
import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.VpnLock
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.friesoft.porturl.R
import org.friesoft.porturl.data.network.BackendStatus
import org.friesoft.porturl.data.network.ReachabilityState
import org.friesoft.porturl.ui.navigation.Navigator
import org.friesoft.porturl.ui.navigation.Routes
import org.friesoft.porturl.viewmodels.AuthViewModel

private val LoginReachableGreen = Color(0xFF22C55E)
private val LoginWorkingAmber = Color(0xFFF59E0B)

/**
 * The login screen of the application.
 *
 * This screen is the entry point for unauthenticated users. It provides options
 * to log in via SSO, try the offline Demo Mode, or configure the application's backend settings.
 * It observes the authentication state from the [AuthViewModel] and automatically
 * navigates to the application list upon successful login.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LoginScreen(
    navigator: Navigator,
    authViewModel: AuthViewModel = hiltViewModel(),
    backendStatus: BackendStatus = BackendStatus(),
    vpnConfig: org.friesoft.porturl.data.model.VpnConfig = org.friesoft.porturl.data.model.VpnConfig(),
    onBackendStatusClick: () -> Unit = {},
    onActivateVpn: () -> Unit = {},
    onRetryBackendCheck: () -> Unit = {}
) {
    val isAuthenticated by authViewModel.isAuthenticated.collectAsStateWithLifecycle()
    val loginErrorResId by authViewModel.loginError.collectAsStateWithLifecycle()
    val isBackendUrlValid by authViewModel.isBackendUrlValid.collectAsStateWithLifecycle()
    val configuredBackendUrl by authViewModel.backendUrl.collectAsStateWithLifecycle()
    val isBackendUrlConfigured by authViewModel.isBackendUrlConfigured.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val effectiveBackendUrl = backendStatus.backendUrl.ifBlank { configuredBackendUrl }
    val isReachable = when (backendStatus.state) {
        ReachabilityState.REACHABLE -> true
        ReachabilityState.UNREACHABLE,
        ReachabilityState.ACTIVATING_VPN,
        ReachabilityState.CHECKING -> false
        ReachabilityState.UNKNOWN -> isBackendUrlValid
    }

    // Create an ActivityResultLauncher to handle the result from the AppAuth activity.
    // When the Keycloak login flow completes, it returns to the app here.
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.let {
                // If the result contains data, pass it to the ViewModel to handle the auth response.
                authViewModel.handleAuthorizationResponse(it)
            }
        }
    }

    // This effect runs whenever authentication state changes.
    // If the user becomes authorized (via SSO, Restore Credentials, or Demo Mode), navigate to the main app screen.
    LaunchedEffect(isAuthenticated) {
        if (isAuthenticated) {
            navigator.navigate(Routes.AppList)
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            PortUrlTopAppBar(
                title = { Text(stringResource(id = R.string.login_title)) },
                actions = {
                    IconButton(onClick = { navigator.navigate(Routes.Settings) }) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = stringResource(id = R.string.settings_description)
                        )
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(stringResource(id = R.string.login_welcome), style = MaterialTheme.typography.headlineMedium)
            Spacer(modifier = Modifier.height(12.dp))

            LoginBackendBadge(
                backendUrl = effectiveBackendUrl,
                isConfigured = isBackendUrlConfigured,
                isReachable = isReachable,
                backendStatus = backendStatus,
                onClick = {
                    if (isBackendUrlConfigured == false && !isReachable) {
                        navigator.navigate(Routes.Settings)
                    } else {
                        onBackendStatusClick()
                    }
                }
            )

            Spacer(modifier = Modifier.height(24.dp))

            // A prominent error card is now displayed if the login fails.
            AnimatedVisibility(visible = loginErrorResId != null) {
                loginErrorResId?.let { errorId ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp)
                        ) {
                            Text(
                                text = stringResource(id = errorId),
                                color = MaterialTheme.colorScheme.onErrorContainer
                            )
                            Spacer(Modifier.height(8.dp))
                            Button(
                                onClick = { authViewModel.clearLoginError() },
                                modifier = Modifier.align(Alignment.End)
                            ) {
                                Text(stringResource(id = R.string.login_dismiss_error))
                            }
                        }
                    }
                }
            }

            val isActivatingVpn = backendStatus.state == ReachabilityState.ACTIVATING_VPN
            val isUnconfigured = isBackendUrlConfigured == false
            val showUnavailableCard = !isReachable &&
                (isActivatingVpn || isUnconfigured || backendStatus.state == ReachabilityState.UNREACHABLE)

            if (showUnavailableCard) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isActivatingVpn || isUnconfigured) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.tertiaryContainer
                        }
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (isActivatingVpn) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.5.dp
                                )
                                Text(
                                    text = stringResource(id = R.string.login_activating_vpn),
                                    color = MaterialTheme.colorScheme.onSecondaryContainer
                                )
                            }
                        } else {
                            Text(
                                text = stringResource(
                                    id = if (isUnconfigured) {
                                        R.string.login_backend_not_configured
                                    } else {
                                        R.string.login_backend_not_valid
                                    }
                                ),
                                color = if (isUnconfigured) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onTertiaryContainer
                                }
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(
                                horizontalArrangement = Arrangement.End,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                val requestLocalNetworkThenRetry = org.friesoft.porturl.ui.utils.rememberLocalNetworkPermissionRequester {
                                    authViewModel.checkBackendUrlValid()
                                    onRetryBackendCheck()
                                }
                                if (!isUnconfigured) {
                                    TextButton(
                                        onClick = { requestLocalNetworkThenRetry() }
                                    ) {
                                        Text(stringResource(id = R.string.login_retry_backend_check))
                                    }
                                    if (vpnConfig.isConfigured && !backendStatus.isVpnActive) {
                                        Spacer(Modifier.width(8.dp))
                                        TextButton(onClick = onActivateVpn) {
                                            Text(stringResource(id = R.string.backend_status_connect_vpn))
                                        }
                                    }
                                    Spacer(Modifier.width(8.dp))
                                }
                                Button(
                                    onClick = { navigator.navigate(Routes.Settings) }
                                ) {
                                    Text(stringResource(id = R.string.login_go_to_settings))
                                }
                            }
                        }
                    }
                }
            }

            Button(
                onClick = { authViewModel.login(launcher) },
                modifier = Modifier.fillMaxWidth(),
                enabled = isReachable
            ) {
                Text(stringResource(id = R.string.login_sso_button))
            }

            Spacer(modifier = Modifier.height(12.dp))

            OutlinedButton(
                onClick = { authViewModel.enterDemoMode() },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(stringResource(id = R.string.login_try_demo_button))
            }

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = stringResource(id = R.string.login_try_demo_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun LoginBackendBadge(
    backendUrl: String,
    isConfigured: Boolean?,
    isReachable: Boolean,
    backendStatus: BackendStatus,
    onClick: () -> Unit
) {
    val unconfiguredAndOffline = isConfigured == false && !isReachable
    val isInProgress = backendStatus.state == ReachabilityState.CHECKING ||
        backendStatus.state == ReachabilityState.ACTIVATING_VPN

    val icon = when {
        unconfiguredAndOffline -> Icons.Default.CloudQueue
        isReachable -> if (backendStatus.isVpnActive) Icons.Default.VpnLock else Icons.Default.CloudDone
        backendStatus.state == ReachabilityState.ACTIVATING_VPN -> Icons.Default.VpnKey
        isInProgress -> Icons.Default.CloudSync
        backendStatus.state == ReachabilityState.UNREACHABLE -> Icons.Default.CloudOff
        else -> Icons.Default.CloudQueue
    }

    val tint = when {
        unconfiguredAndOffline -> MaterialTheme.colorScheme.onSurfaceVariant
        isReachable -> LoginReachableGreen
        isInProgress -> LoginWorkingAmber
        backendStatus.state == ReachabilityState.UNREACHABLE -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(20.dp)
            )
            Column {
                if (unconfiguredAndOffline) {
                    Text(
                        text = stringResource(id = R.string.login_no_backend_configured_badge),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    val labelRes = when {
                        isReachable -> R.string.login_connected_backend_label
                        backendStatus.state == ReachabilityState.ACTIVATING_VPN -> R.string.backend_status_activating_vpn
                        isInProgress -> R.string.login_connecting_backend_label
                        backendStatus.state == ReachabilityState.UNREACHABLE -> R.string.backend_status_unreachable
                        else -> R.string.backend_status_unknown
                    }
                    Text(
                        text = stringResource(id = labelRes),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (backendStatus.state == ReachabilityState.UNREACHABLE) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Text(
                        text = backendUrl,
                        style = MaterialTheme.typography.bodyMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (isConfigured == false) {
                        Text(
                            text = stringResource(id = R.string.login_default_backend_hint),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
