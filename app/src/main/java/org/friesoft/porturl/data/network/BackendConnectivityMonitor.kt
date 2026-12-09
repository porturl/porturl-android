package org.friesoft.porturl.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.friesoft.porturl.data.model.VpnConfig
import org.friesoft.porturl.data.repository.ConfigRepository
import org.friesoft.porturl.data.repository.SettingsRepository
import org.friesoft.porturl.ui.utils.isLocalNetworkPermissionGranted
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Monitors backend reachability, active network transport, and VPN state across the app.
 *
 * Automatically probes `/actuator/info` on app foreground, backend URL changes, and network
 * changes. When the backend is unreachable and automatic VPN activation is configured, triggers
 * the configured WireGuard / WG Tunnel profile and waits for connectivity to recover.
 */
@Singleton
class BackendConnectivityMonitor @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val configRepository: ConfigRepository,
    private val settingsRepository: SettingsRepository,
    private val vpnController: VpnController
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _status = MutableStateFlow(
        BackendStatus(
            backendUrl = settingsRepository.getBackendUrlBlocking(),
            isLocalNetworkPermissionGranted = isLocalNetworkPermissionGranted(context)
        )
    )
    val status: StateFlow<BackendStatus> = _status.asStateFlow()

    private val _vpnEnvironment = MutableStateFlow(vpnController.getEnvironmentStatus())
    val vpnEnvironment: StateFlow<VpnEnvironmentStatus> = _vpnEnvironment.asStateFlow()

    private val _backendRecoveredEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val backendRecoveredEvents: SharedFlow<Unit> = _backendRecoveredEvents.asSharedFlow()

    private val activeVpnNetworks = ConcurrentHashMap.newKeySet<Network>()
    private val isAppInForeground = AtomicBoolean(false)
    private val currentVpnConfig = AtomicReference(VpnConfig())
    private val vpnActivatedSignal = AtomicReference<CompletableDeferred<Unit>?>(null)

    @Volatile
    private var lastAutoVpnAttemptMs: Long? = null

    @Volatile
    private var lastBackgroundedAtMs: Long? = null

    @Volatile
    private var lastDefaultNetworkHandle: Long? = null

    private var probeJob: Job? = null
    private val probeLock = Any()

    init {
        refreshNetworkSnapshot()
        registerNetworkCallbacks()
        observeSettings()
    }

    private fun observeSettings() {
        scope.launch {
            settingsRepository.backendUrl
                .distinctUntilChanged()
                .collect { url ->
                    _status.update { it.copy(backendUrl = url) }
                    lastAutoVpnAttemptMs = null
                    if (isAppInForeground.get()) {
                        checkNow(allowAutoVpn = true, resetCooldown = true)
                    }
                }
        }

        scope.launch {
            settingsRepository.vpnConfig
                .distinctUntilChanged()
                .collect { config ->
                    val previous = currentVpnConfig.getAndSet(config)
                    lastAutoVpnAttemptMs = null
                    val becameAutoEnabled = config.autoConnect && config.isConfigured &&
                        (!previous.autoConnect || !previous.isConfigured || previous != config)
                    if (becameAutoEnabled &&
                        isAppInForeground.get() &&
                        _status.value.state != ReachabilityState.REACHABLE &&
                        _status.value.state != ReachabilityState.ACTIVATING_VPN &&
                        !_status.value.isVpnActive
                    ) {
                        checkNow(allowAutoVpn = true, resetCooldown = true)
                    }
                }
        }
    }

    private fun registerNetworkCallbacks() {
        val cm = connectivityManager ?: return

        try {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val handle = network.networkHandle
                    val networkChanged = lastDefaultNetworkHandle != null && lastDefaultNetworkHandle != handle
                    lastDefaultNetworkHandle = handle
                    refreshNetworkSnapshot()
                    if (networkChanged) {
                        lastAutoVpnAttemptMs = null
                    }
                    if (isAppInForeground.get() && _status.value.state != ReachabilityState.ACTIVATING_VPN) {
                        scheduleDebouncedCheck(delayMs = 450L, allowAutoVpn = true)
                    }
                }

                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    val transport = extractTransport(capabilities)
                    val previousTransport = _status.value.transport
                    val isVpnOnDefault = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    val vpnActive = activeVpnNetworks.isNotEmpty() || isVpnOnDefault
                    _status.update {
                        it.copy(
                            transport = transport,
                            isVpnActive = vpnActive
                        )
                    }
                    if (previousTransport != transport && previousTransport != NetworkTransport.NONE) {
                        lastAutoVpnAttemptMs = null
                        if (isAppInForeground.get() && _status.value.state != ReachabilityState.ACTIVATING_VPN) {
                            scheduleDebouncedCheck(delayMs = 500L, allowAutoVpn = true)
                        }
                    }
                }

                override fun onLost(network: Network) {
                    refreshNetworkSnapshot()
                    lastAutoVpnAttemptMs = null
                    if (isAppInForeground.get() && _status.value.state != ReachabilityState.ACTIVATING_VPN) {
                        // If another transport (e.g. mobile data) is still active after losing Wi-Fi,
                        // allow auto-VPN; if completely offline, shouldAutoActivateVpn skips VPN.
                        scheduleDebouncedCheck(delayMs = 450L, allowAutoVpn = true)
                    }
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register default network callback", e)
        }

        // Dedicated VPN callback catches split-tunnel WireGuard profiles that don't replace default network
        try {
            val vpnRequest = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            cm.registerNetworkCallback(vpnRequest, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    activeVpnNetworks.add(network)
                    _status.update { it.copy(isVpnActive = true) }
                    vpnActivatedSignal.getAndSet(null)?.complete(Unit)
                    if (isAppInForeground.get() && _status.value.state != ReachabilityState.ACTIVATING_VPN) {
                        scheduleDebouncedCheck(delayMs = 600L, allowAutoVpn = false)
                    }
                }

                override fun onLost(network: Network) {
                    activeVpnNetworks.remove(network)
                    val stillActive = activeVpnNetworks.isNotEmpty() || isDefaultNetworkVpn()
                    _status.update { it.copy(isVpnActive = stillActive) }
                    if (isAppInForeground.get() && _status.value.state != ReachabilityState.ACTIVATING_VPN) {
                        // Do not auto-reactivate VPN if user manually turned it off
                        scheduleDebouncedCheck(delayMs = 500L, allowAutoVpn = false)
                    }
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register VPN network callback", e)
        }
    }

    fun onForeground() {
        val wasForeground = isAppInForeground.getAndSet(true)
        refreshVpnEnvironment()
        refreshNetworkSnapshot()
        if (!wasForeground) {
            val backgroundedAt = lastBackgroundedAtMs
            if (backgroundedAt != null && (System.currentTimeMillis() - backgroundedAt) >= FOREGROUND_COOLDOWN_RESET_MS) {
                lastAutoVpnAttemptMs = null
            }
            checkNow(allowAutoVpn = true, resetCooldown = false)
        }
    }

    fun onBackground() {
        isAppInForeground.set(false)
        lastBackgroundedAtMs = System.currentTimeMillis()
    }

    fun refreshVpnEnvironment() {
        val previousEnv = _vpnEnvironment.value
        val newEnv = vpnController.getEnvironmentStatus()
        _vpnEnvironment.value = newEnv
        _status.update {
            it.copy(isLocalNetworkPermissionGranted = isLocalNetworkPermissionGranted(context))
        }
        val wireGuardPermissionJustGranted = !previousEnv.isWireGuardPermissionGranted &&
            newEnv.isWireGuardPermissionGranted
        if (wireGuardPermissionJustGranted) {
            lastAutoVpnAttemptMs = null
            val config = currentVpnConfig.get()
            if (isAppInForeground.get() &&
                config.autoConnect &&
                config.isConfigured &&
                _status.value.state != ReachabilityState.REACHABLE &&
                _status.value.state != ReachabilityState.ACTIVATING_VPN &&
                !_status.value.isVpnActive
            ) {
                checkNow(allowAutoVpn = true, resetCooldown = true)
            }
        }
    }

    fun onVpnConfigSaved(config: VpnConfig) {
        val normalized = config.normalized()
        currentVpnConfig.set(normalized)
        lastAutoVpnAttemptMs = null
        refreshVpnEnvironment()
        if (normalized.autoConnect &&
            normalized.isConfigured &&
            isAppInForeground.get() &&
            _status.value.state != ReachabilityState.REACHABLE &&
            _status.value.state != ReachabilityState.ACTIVATING_VPN &&
            !_status.value.isVpnActive
        ) {
            checkNow(allowAutoVpn = true, resetCooldown = true)
        }
    }

    fun checkNow(allowAutoVpn: Boolean = true, resetCooldown: Boolean = false) {
        if (resetCooldown) {
            lastAutoVpnAttemptMs = null
        }
        scheduleDebouncedCheck(delayMs = 0L, allowAutoVpn = allowAutoVpn)
    }

    /**
     * Triggers an immediate reachability probe (and auto-VPN activation if allowed),
     * suspending until the probe finishes and returning whether the backend is reachable.
     */
    suspend fun checkNowAndAwait(allowAutoVpn: Boolean = true, resetCooldown: Boolean = false): Boolean {
        if (resetCooldown) {
            lastAutoVpnAttemptMs = null
        }
        val job = scheduleDebouncedCheck(delayMs = 0L, allowAutoVpn = allowAutoVpn)
        job.join()
        return _status.value.state == ReachabilityState.REACHABLE
    }

    fun activateVpnManually(overrideConfig: VpnConfig? = null) {
        val config = (overrideConfig ?: currentVpnConfig.get()).normalized()
        synchronized(probeLock) {
            probeJob?.cancel()
            probeJob = scope.launch {
                activateVpnAndAwaitProbe(config, isAutomatic = false)
            }
        }
    }

    fun deactivateVpnManually(overrideConfig: VpnConfig? = null) {
        val config = (overrideConfig ?: currentVpnConfig.get()).normalized()
        synchronized(probeLock) {
            probeJob?.cancel()
            probeJob = scope.launch {
                val result = vpnController.deactivateTunnel(config)
                when (result) {
                    VpnActionResult.Sent -> {
                        _status.update {
                            it.copy(
                                vpnMessage = VpnStatusMessage.ManualDeactivated(
                                    provider = config.provider,
                                    tunnelName = config.tunnelName.ifBlank { null }
                                )
                            )
                        }
                        delay(900L)
                        runProbe(allowAutoVpn = false)
                    }
                    VpnActionResult.NotConfigured -> Unit
                    is VpnActionResult.AppNotInstalled -> {
                        _status.update { it.copy(vpnMessage = VpnStatusMessage.AppNotInstalled(result.provider)) }
                    }
                    VpnActionResult.PermissionMissing -> {
                        _status.update { it.copy(vpnMessage = VpnStatusMessage.PermissionMissing) }
                    }
                    is VpnActionResult.Failed -> {
                        _status.update { it.copy(vpnMessage = VpnStatusMessage.Failed(result.message)) }
                    }
                }
            }
        }
    }

    private fun scheduleDebouncedCheck(delayMs: Long, allowAutoVpn: Boolean): Job {
        return synchronized(probeLock) {
            probeJob?.cancel()
            scope.launch {
                if (delayMs > 0L) {
                    delay(delayMs)
                }
                runProbe(allowAutoVpn = allowAutoVpn)
            }.also { probeJob = it }
        }
    }

    private suspend fun runProbe(allowAutoVpn: Boolean) {
        refreshNetworkSnapshot()
        val localPermGranted = isLocalNetworkPermissionGranted(context)
        val url = _status.value.backendUrl.ifBlank { settingsRepository.getBackendUrlBlocking() }
        val wasReachable = _status.value.state == ReachabilityState.REACHABLE

        _status.update {
            it.copy(
                backendUrl = url,
                isLocalNetworkPermissionGranted = localPermGranted
            )
        }

        if (_status.value.transport == NetworkTransport.NONE && !_status.value.isVpnActive) {
            _status.update {
                it.copy(
                    state = ReachabilityState.UNREACHABLE,
                    lastCheckedAtMs = System.currentTimeMillis(),
                    latencyMs = null,
                    unreachableReason = UnreachableReason.NO_NETWORK,
                    errorDetail = null,
                    vpnMessage = null
                )
            }
            return
        }

        _status.update {
            it.copy(
                state = ReachabilityState.CHECKING,
                vpnMessage = null
            )
        }

        when (val result = configRepository.probeBackend(url)) {
            is BackendProbeResult.Success -> {
                _status.update {
                    it.copy(
                        state = ReachabilityState.REACHABLE,
                        backendVersion = result.config.build?.version ?: it.backendVersion,
                        latencyMs = result.latencyMs,
                        lastCheckedAtMs = System.currentTimeMillis(),
                        unreachableReason = UnreachableReason.NONE,
                        errorDetail = null,
                        vpnMessage = null
                    )
                }
                if (!wasReachable) {
                    _backendRecoveredEvents.tryEmit(Unit)
                }
            }
            is BackendProbeResult.Failure -> {
                val effectiveReason = if (
                    !localPermGranted &&
                    (result.reason == UnreachableReason.CONNECTION_REFUSED ||
                        result.reason == UnreachableReason.TIMEOUT ||
                        result.reason == UnreachableReason.UNKNOWN)
                ) {
                    UnreachableReason.LOCAL_NETWORK_PERMISSION_DENIED
                } else {
                    result.reason
                }

                val now = System.currentTimeMillis()
                val vpnConfig = currentVpnConfig.get()
                val snapshot = _status.value

                if (allowAutoVpn && shouldAutoActivateVpn(
                        isAppInForeground = isAppInForeground.get(),
                        vpnConfig = vpnConfig,
                        isVpnActive = snapshot.isVpnActive,
                        transport = snapshot.transport,
                        failureReason = effectiveReason,
                        nowMs = now,
                        lastAutoAttemptMs = lastAutoVpnAttemptMs
                    )
                ) {
                    lastAutoVpnAttemptMs = now
                    activateVpnAndAwaitProbe(
                        config = vpnConfig,
                        isAutomatic = true,
                        fallbackReason = effectiveReason,
                        fallbackDetail = result.detail
                    )
                } else {
                    _status.update {
                        it.copy(
                            state = ReachabilityState.UNREACHABLE,
                            latencyMs = null,
                            lastCheckedAtMs = now,
                            unreachableReason = effectiveReason,
                            errorDetail = result.detail
                        )
                    }
                }
            }
        }
    }

    private suspend fun activateVpnAndAwaitProbe(
        config: VpnConfig,
        isAutomatic: Boolean,
        fallbackReason: UnreachableReason = _status.value.unreachableReason,
        fallbackDetail: String? = _status.value.errorDetail
    ) {
        val url = _status.value.backendUrl.ifBlank { settingsRepository.getBackendUrlBlocking() }
        val wasReachable = _status.value.state == ReachabilityState.REACHABLE
        val signal = CompletableDeferred<Unit>()
        vpnActivatedSignal.set(signal)

        when (val actionResult = vpnController.activateTunnel(config)) {
            VpnActionResult.Sent -> {
                val tunnelLabel = config.tunnelName.ifBlank { null }
                val message = if (isAutomatic) {
                    VpnStatusMessage.AutoActivated(config.provider, tunnelLabel)
                } else {
                    VpnStatusMessage.ManualActivated(config.provider, tunnelLabel)
                }
                _status.update {
                    it.copy(
                        state = ReachabilityState.ACTIVATING_VPN,
                        vpnMessage = message
                    )
                }

                // Wait briefly for the VPN interface to come up, or fall back to polling probes
                withTimeoutOrNull(VPN_INTERFACE_WAIT_MS) {
                    signal.await()
                }
                vpnActivatedSignal.set(null)
                // Give routes & DNS a short moment to settle after VPN interface appears
                delay(VPN_SETTLE_DELAY_MS)
                refreshNetworkSnapshot()

                var lastFailure: BackendProbeResult.Failure? = null
                repeat(VPN_POST_ACTIVATION_RETRIES) { attempt ->
                    when (val probe = configRepository.probeBackend(url)) {
                        is BackendProbeResult.Success -> {
                            refreshNetworkSnapshot()
                            _status.update {
                                it.copy(
                                    state = ReachabilityState.REACHABLE,
                                    backendVersion = probe.config.build?.version ?: it.backendVersion,
                                    latencyMs = probe.latencyMs,
                                    lastCheckedAtMs = System.currentTimeMillis(),
                                    unreachableReason = UnreachableReason.NONE,
                                    errorDetail = null,
                                    vpnMessage = message
                                )
                            }
                            if (!wasReachable) {
                                _backendRecoveredEvents.tryEmit(Unit)
                            }
                            return
                        }
                        is BackendProbeResult.Failure -> {
                            lastFailure = probe
                            if (attempt < VPN_POST_ACTIVATION_RETRIES - 1) {
                                delay(VPN_RETRY_INTERVAL_MS)
                                refreshNetworkSnapshot()
                            }
                        }
                    }
                }

                _status.update {
                    it.copy(
                        state = ReachabilityState.UNREACHABLE,
                        latencyMs = null,
                        lastCheckedAtMs = System.currentTimeMillis(),
                        unreachableReason = lastFailure?.reason ?: fallbackReason,
                        errorDetail = lastFailure?.detail ?: fallbackDetail,
                        vpnMessage = VpnStatusMessage.VpnDidNotConnect(config.provider)
                    )
                }
            }
            VpnActionResult.NotConfigured -> {
                vpnActivatedSignal.set(null)
            }
            is VpnActionResult.AppNotInstalled -> {
                vpnActivatedSignal.set(null)
                _status.update {
                    it.copy(
                        state = ReachabilityState.UNREACHABLE,
                        lastCheckedAtMs = System.currentTimeMillis(),
                        unreachableReason = fallbackReason,
                        errorDetail = fallbackDetail,
                        vpnMessage = VpnStatusMessage.AppNotInstalled(actionResult.provider)
                    )
                }
            }
            VpnActionResult.PermissionMissing -> {
                vpnActivatedSignal.set(null)
                _status.update {
                    it.copy(
                        state = ReachabilityState.UNREACHABLE,
                        lastCheckedAtMs = System.currentTimeMillis(),
                        unreachableReason = fallbackReason,
                        errorDetail = fallbackDetail,
                        vpnMessage = VpnStatusMessage.PermissionMissing
                    )
                }
            }
            is VpnActionResult.Failed -> {
                vpnActivatedSignal.set(null)
                _status.update {
                    it.copy(
                        state = ReachabilityState.UNREACHABLE,
                        lastCheckedAtMs = System.currentTimeMillis(),
                        unreachableReason = fallbackReason,
                        errorDetail = fallbackDetail,
                        vpnMessage = VpnStatusMessage.Failed(actionResult.message)
                    )
                }
            }
        }
    }

    private fun refreshNetworkSnapshot() {
        val cm = connectivityManager
        if (cm == null) {
            _status.update { it.copy(transport = NetworkTransport.OTHER) }
            return
        }
        val activeNetwork = cm.activeNetwork
        val capabilities = activeNetwork?.let { cm.getNetworkCapabilities(it) }
        val transport = extractTransport(capabilities)
        val vpnActive = activeVpnNetworks.isNotEmpty() ||
            (capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true)

        _status.update {
            it.copy(
                transport = transport,
                isVpnActive = vpnActive
            )
        }
    }

    private fun isDefaultNetworkVpn(): Boolean {
        val cm = connectivityManager ?: return false
        val active = cm.activeNetwork ?: return false
        return cm.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }

    private fun extractTransport(capabilities: NetworkCapabilities?): NetworkTransport {
        if (capabilities == null) return NetworkTransport.NONE
        val hasInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        return when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransport.WIFI
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransport.CELLULAR
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkTransport.ETHERNET
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> NetworkTransport.OTHER
            hasInternet -> NetworkTransport.OTHER
            else -> NetworkTransport.NONE
        }
    }

    companion object {
        private const val TAG = "BackendConnectivityMon"
        private const val FOREGROUND_COOLDOWN_RESET_MS = 15_000L
        private const val VPN_INTERFACE_WAIT_MS = 3_500L
        private const val VPN_SETTLE_DELAY_MS = 650L
        private const val VPN_POST_ACTIVATION_RETRIES = 4
        private const val VPN_RETRY_INTERVAL_MS = 1_500L
    }
}
