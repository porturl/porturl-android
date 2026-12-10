package org.friesoft.porturl.viewmodels

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import org.friesoft.porturl.data.model.VpnConfig
import org.friesoft.porturl.data.model.VpnProvider
import org.friesoft.porturl.data.network.BackendConnectivityMonitor
import org.friesoft.porturl.data.network.BackendStatus
import org.friesoft.porturl.data.network.VpnController
import org.friesoft.porturl.data.network.VpnEnvironmentStatus
import org.friesoft.porturl.data.repository.SettingsRepository
import javax.inject.Inject

@HiltViewModel
class ConnectivityViewModel @Inject constructor(
    private val connectivityMonitor: BackendConnectivityMonitor,
    private val settingsRepository: SettingsRepository,
    private val vpnController: VpnController
) : ViewModel() {

    val status: StateFlow<BackendStatus> = connectivityMonitor.status
    val vpnEnvironment: StateFlow<VpnEnvironmentStatus> = connectivityMonitor.vpnEnvironment
    val backendRecoveredEvents: SharedFlow<Unit> = connectivityMonitor.backendRecoveredEvents

    val vpnConfig: StateFlow<VpnConfig> = settingsRepository.vpnConfig
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = VpnConfig()
        )

    fun onForeground() {
        connectivityMonitor.onForeground()
    }

    fun onBackground() {
        connectivityMonitor.onBackground()
    }

    fun retryNow(allowAutoVpn: Boolean = false) {
        connectivityMonitor.checkNow(allowAutoVpn = allowAutoVpn, resetCooldown = true)
    }

    fun activateVpn() {
        connectivityMonitor.activateVpnManually()
    }

    fun deactivateVpn() {
        connectivityMonitor.deactivateVpnManually()
    }

    fun refreshVpnEnvironment() {
        connectivityMonitor.refreshVpnEnvironment()
    }

    fun openVpnApp(provider: VpnProvider) {
        connectivityMonitor.markOpeningVpnApp()
        vpnController.openVpnApp(provider)
    }

    fun openVpnAppAndConnect(provider: VpnProvider) {
        connectivityMonitor.openVpnAppAndConnect(provider)
    }

    fun openVpnAppSettings(provider: VpnProvider) {
        connectivityMonitor.markOpeningVpnApp()
        vpnController.openVpnAppSettings(provider)
    }

    fun openAppPermissionSettings() {
        vpnController.openAppPermissionSettings()
    }
}
