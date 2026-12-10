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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import org.friesoft.porturl.data.demo.DemoModeManager
import org.friesoft.porturl.data.model.VpnConfig
import org.friesoft.porturl.data.model.VpnProvider
import org.friesoft.porturl.data.repository.ConfigRepository
import org.friesoft.porturl.data.repository.SettingsRepository
import org.friesoft.porturl.ui.utils.isLocalNetworkPermissionGranted
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Named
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
    private val vpnController: VpnController,
    private val demoModeManager: DemoModeManager,
    @param:Named("probe_client") private val probeOkHttpClient: OkHttpClient,
    @param:Named("unauthenticated_client") private val unauthenticatedOkHttpClient: OkHttpClient,
    @param:Named("authenticated_client") private val authenticatedOkHttpClient: OkHttpClient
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
    private val currentVpnConfig = AtomicReference<VpnConfig?>(null)
    private val initialVpnConfigLoaded = CompletableDeferred<VpnConfig>()
    private val hasSeenInitialBackendUrl = AtomicBoolean(false)
    private val hasSeenInitialVpnConfig = AtomicBoolean(false)
    private val activeVpnOperations = ConcurrentHashMap.newKeySet<Long>()
    private val nextVpnOperationId = AtomicLong(0L)
    private val returnedFromVpnApp = AtomicBoolean(false)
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

    private fun isVpnOperationActive(): Boolean = activeVpnOperations.isNotEmpty()

    private fun beginVpnOperation(): Long {
        val id = nextVpnOperationId.incrementAndGet()
        activeVpnOperations.add(id)
        return id
    }

    private fun endVpnOperation(operationId: Long) {
        activeVpnOperations.remove(operationId)
    }

    /**
     * Runs [block] while holding an owned VPN-operation guard so DataStore updates committed
     * inside [block] do not trigger competing auto-VPN probes before the manual action starts.
     */
    suspend fun <T> withVpnOperationGuard(block: suspend () -> T): T {
        val guardId = beginVpnOperation()
        return try {
            block()
        } finally {
            endVpnOperation(guardId)
        }
    }

    private fun applyDemoReachableStatus() {
        _status.update {
            it.copy(
                state = ReachabilityState.REACHABLE,
                backendUrl = DemoModeManager.DEMO_BACKEND_URL,
                backendVersion = DemoModeManager.DEMO_VERSION,
                latencyMs = 1L,
                lastCheckedAtMs = System.currentTimeMillis(),
                unreachableReason = UnreachableReason.NONE,
                errorDetail = null,
                vpnMessage = null
            )
        }
    }

    private fun observeSettings() {
        scope.launch {
            var wasDemo = false
            demoModeManager.isDemoMode
                .collect { isDemo ->
                    if (isDemo) {
                        wasDemo = true
                        synchronized(probeLock) {
                            probeJob?.cancel()
                            probeJob = null
                        }
                        lastAutoVpnAttemptMs = null
                        applyDemoReachableStatus()
                    } else if (wasDemo) {
                        wasDemo = false
                        val realUrl = settingsRepository.getBackendUrlBlocking()
                        lastAutoVpnAttemptMs = null
                        _status.update {
                            it.copy(
                                state = ReachabilityState.UNKNOWN,
                                backendUrl = realUrl,
                                backendVersion = null,
                                latencyMs = null,
                                unreachableReason = UnreachableReason.NONE,
                                errorDetail = null,
                                vpnMessage = null
                            )
                        }
                        if (isAppInForeground.get()) {
                            scheduleGuardedCheck(allowAutoVpn = false, resetCooldown = true)
                        }
                    }
                }
        }

        scope.launch {
            settingsRepository.backendUrl
                .distinctUntilChanged()
                .collect { url ->
                    val isInitialEmission = !hasSeenInitialBackendUrl.getAndSet(true)
                    if (demoModeManager.isDemoMode.value) {
                        return@collect
                    }
                    val previousUrl = _status.value.backendUrl
                    _status.update { it.copy(backendUrl = url) }
                    if (isInitialEmission && previousUrl == url) {
                        return@collect
                    }
                    lastAutoVpnAttemptMs = null
                    if (isAppInForeground.get()) {
                        scheduleGuardedCheck(allowAutoVpn = true, resetCooldown = true)
                    }
                }
        }

        scope.launch {
            settingsRepository.vpnConfig
                .distinctUntilChanged()
                .collect { config ->
                    val normalized = config.normalized()
                    val previous = currentVpnConfig.getAndSet(normalized)
                    val isInitialEmission = !hasSeenInitialVpnConfig.getAndSet(true)
                    initialVpnConfigLoaded.complete(normalized)

                    if (demoModeManager.isDemoMode.value || isVpnOperationActive()) {
                        return@collect
                    }

                    if (isInitialEmission) {
                        if (normalized.autoConnect &&
                            normalized.isConfigured &&
                            isAppInForeground.get() &&
                            _status.value.state == ReachabilityState.UNREACHABLE &&
                            !_status.value.isVpnActive
                        ) {
                            scheduleGuardedCheck(allowAutoVpn = true, resetCooldown = true)
                        }
                        return@collect
                    }

                    lastAutoVpnAttemptMs = null
                    val becameAutoEnabled = normalized.autoConnect && normalized.isConfigured &&
                        (previous == null || !previous.autoConnect || !previous.isConfigured || previous != normalized)
                    if (becameAutoEnabled &&
                        isAppInForeground.get() &&
                        _status.value.state != ReachabilityState.REACHABLE &&
                        !_status.value.isVpnActive
                    ) {
                        scheduleGuardedCheck(allowAutoVpn = true, resetCooldown = true)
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
                    val previousHandle = lastDefaultNetworkHandle
                    val networkChanged = previousHandle != null && previousHandle != handle
                    lastDefaultNetworkHandle = handle
                    val previousStatus = _status.value
                    val wasVpnActive = previousStatus.isVpnActive
                    val wasOffline = previousStatus.transport == NetworkTransport.NONE ||
                        previousStatus.unreachableReason == UnreachableReason.NO_NETWORK
                    refreshNetworkSnapshot()
                    if (!wasVpnActive && _status.value.isVpnActive) {
                        evictConnectionPools()
                        vpnActivatedSignal.getAndSet(null)?.complete(Unit)
                    }
                    if (networkChanged || wasOffline) {
                        lastAutoVpnAttemptMs = null
                        evictConnectionPools()
                    }
                    if ((previousHandle != null || wasOffline) && isAppInForeground.get()) {
                        scheduleGuardedCheck(delayMs = 450L, allowAutoVpn = true)
                    }
                }

                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                    val transport = extractTransport(capabilities)
                    val previousTransport = _status.value.transport
                    val wasVpnActive = _status.value.isVpnActive
                    val isVpnOnDefault = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                    val vpnActive = activeVpnNetworks.isNotEmpty() || isVpnOnDefault
                    _status.update {
                        it.copy(
                            transport = transport,
                            isVpnActive = vpnActive
                        )
                    }
                    if (!wasVpnActive && vpnActive) {
                        evictConnectionPools()
                        vpnActivatedSignal.getAndSet(null)?.complete(Unit)
                    }
                    if (previousTransport != transport && previousTransport != NetworkTransport.NONE) {
                        lastAutoVpnAttemptMs = null
                        evictConnectionPools()
                        if (isAppInForeground.get()) {
                            scheduleGuardedCheck(delayMs = 500L, allowAutoVpn = true)
                        }
                    }
                }

                override fun onLost(network: Network) {
                    refreshNetworkSnapshot()
                    lastAutoVpnAttemptMs = null
                    evictConnectionPools()
                    if (isAppInForeground.get()) {
                        // If another transport (e.g. mobile data) is still active after losing Wi-Fi,
                        // allow auto-VPN; if completely offline, shouldAutoActivateVpn skips VPN.
                        scheduleGuardedCheck(delayMs = 450L, allowAutoVpn = true)
                    }
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register default network callback", e)
        }

        // Dedicated VPN callback catches split-tunnel WireGuard profiles that don't replace default network.
        // Clearing default capabilities ensures we match VPN networks regardless of restricted/VCN flags.
        try {
            val vpnRequest = NetworkRequest.Builder()
                .clearCapabilities()
                .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
                .build()
            cm.registerNetworkCallback(vpnRequest, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val wasEmpty = activeVpnNetworks.isEmpty()
                    activeVpnNetworks.add(network)
                    _status.update { it.copy(isVpnActive = true) }
                    evictConnectionPools()
                    vpnActivatedSignal.getAndSet(null)?.complete(Unit)
                    if (wasEmpty && isAppInForeground.get()) {
                        scheduleGuardedCheck(delayMs = VPN_SETTLE_DELAY_MS, allowAutoVpn = false)
                    }
                }

                override fun onLost(network: Network) {
                    activeVpnNetworks.remove(network)
                    val stillActive = activeVpnNetworks.isNotEmpty() || isDefaultNetworkVpn()
                    _status.update { it.copy(isVpnActive = stillActive) }
                    evictConnectionPools()
                    if (isAppInForeground.get()) {
                        // Do not auto-reactivate VPN if user manually turned it off
                        scheduleGuardedCheck(delayMs = 500L, allowAutoVpn = false)
                    }
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "Failed to register VPN network callback", e)
        }
    }

    fun onForeground() {
        val wasForeground = isAppInForeground.getAndSet(true)
        if (demoModeManager.isDemoMode.value) {
            applyDemoReachableStatus()
            return
        }
        refreshVpnEnvironment()
        refreshNetworkSnapshot()
        if (!wasForeground) {
            val backgroundedDurationMs = lastBackgroundedAtMs?.let { System.currentTimeMillis() - it }
            val cameBackFromVpnApp = returnedFromVpnApp.getAndSet(false)
            if (shouldResetAutoVpnCooldownOnForeground(
                    backgroundedDurationMs = backgroundedDurationMs,
                    previousVpnMessage = _status.value.vpnMessage,
                    returnedFromVpnApp = cameBackFromVpnApp
                )
            ) {
                lastAutoVpnAttemptMs = null
            }
            scheduleGuardedCheck(allowAutoVpn = true, resetCooldown = false)
        }
    }

    fun onBackground() {
        isAppInForeground.set(false)
        lastBackgroundedAtMs = System.currentTimeMillis()
    }

    fun markOpeningVpnApp() {
        returnedFromVpnApp.set(true)
        lastAutoVpnAttemptMs = null
    }

    fun refreshVpnEnvironment() {
        val previousEnv = _vpnEnvironment.value
        val newEnv = vpnController.getEnvironmentStatus()
        _vpnEnvironment.value = newEnv
        _status.update {
            it.copy(isLocalNetworkPermissionGranted = isLocalNetworkPermissionGranted(context))
        }
        if (demoModeManager.isDemoMode.value) {
            return
        }
        val wireGuardPermissionJustGranted = !previousEnv.isWireGuardPermissionGranted &&
            newEnv.isWireGuardPermissionGranted
        val wireGuardBatteryJustUnrestricted = previousEnv.isWireGuardBatteryUnrestricted == false &&
            newEnv.isWireGuardBatteryUnrestricted == true
        if (wireGuardPermissionJustGranted || wireGuardBatteryJustUnrestricted) {
            lastAutoVpnAttemptMs = null
            val config = currentVpnConfig.get() ?: return
            if (isAppInForeground.get() &&
                config.autoConnect &&
                config.isConfigured &&
                _status.value.state != ReachabilityState.REACHABLE &&
                !_status.value.isVpnActive
            ) {
                scheduleGuardedCheck(allowAutoVpn = true, resetCooldown = true)
            }
        }
    }

    fun onVpnConfigSaved(config: VpnConfig) {
        val normalized = config.normalized()
        currentVpnConfig.set(normalized)
        initialVpnConfigLoaded.complete(normalized)
        lastAutoVpnAttemptMs = null
        refreshVpnEnvironment()
        if (demoModeManager.isDemoMode.value) {
            return
        }
        if (normalized.autoConnect &&
            normalized.isConfigured &&
            isAppInForeground.get() &&
            _status.value.state != ReachabilityState.REACHABLE &&
            !_status.value.isVpnActive
        ) {
            scheduleGuardedCheck(allowAutoVpn = true, resetCooldown = true)
        }
    }

    fun checkNow(allowAutoVpn: Boolean = true, resetCooldown: Boolean = false) {
        if (demoModeManager.isDemoMode.value) {
            applyDemoReachableStatus()
            return
        }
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
        if (demoModeManager.isDemoMode.value) {
            applyDemoReachableStatus()
            return true
        }
        if (resetCooldown) {
            lastAutoVpnAttemptMs = null
        }
        val job = scheduleDebouncedCheck(delayMs = 0L, allowAutoVpn = allowAutoVpn)
        job.join()
        return _status.value.state == ReachabilityState.REACHABLE
    }

    private fun launchVpnOperation(block: suspend () -> Unit) {
        synchronized(probeLock) {
            probeJob?.cancel()
            val opId = beginVpnOperation()
            val job = try {
                scope.launch {
                    block()
                }
            } catch (t: Throwable) {
                endVpnOperation(opId)
                throw t
            }
            job.invokeOnCompletion { endVpnOperation(opId) }
            probeJob = job
        }
    }

    fun activateVpnManually(overrideConfig: VpnConfig? = null) {
        if (demoModeManager.isDemoMode.value) {
            return
        }
        val snapshotConfig = (overrideConfig ?: currentVpnConfig.get())?.normalized()
        launchVpnOperation {
            val config = snapshotConfig ?: awaitVpnConfig().normalized()
            activateVpnAndAwaitProbe(config, isAutomatic = false)
        }
    }

    /**
     * Launches the configured VPN app to bring it into the foreground (so Android allows
     * WireGuard to start its VpnService even when battery-optimized), then sends the tunnel
     * activation broadcast and waits for backend connectivity to recover.
     */
    fun openVpnAppAndConnect(provider: VpnProvider, overrideConfig: VpnConfig? = null): Boolean {
        if (demoModeManager.isDemoMode.value) {
            return false
        }
        val snapshotConfig = (overrideConfig ?: currentVpnConfig.get())?.normalized()
        if (snapshotConfig != null && (snapshotConfig.provider != provider || !snapshotConfig.isConfigured)) {
            return false
        }
        markOpeningVpnApp()
        val wasVpnActiveBeforeLaunch = isVpnCurrentlyActive()
        val launched = vpnController.openVpnApp(provider)
        if (!launched) return false

        launchVpnOperation {
            val config = snapshotConfig ?: awaitVpnConfig().normalized()
            if (config.provider != provider || !config.isConfigured) {
                return@launchVpnOperation
            }
            val wakeSignal = CompletableDeferred<Unit>()
            vpnActivatedSignal.set(wakeSignal)
            val tunnelLabel = config.tunnelName.ifBlank { null }
            _status.update {
                it.copy(
                    state = ReachabilityState.ACTIVATING_VPN,
                    vpnMessage = VpnStatusMessage.ManualActivated(config.provider, tunnelLabel)
                )
            }
            withTimeoutOrNull(VPN_APP_WAKE_DELAY_MS) {
                wakeSignal.await()
            }
            // Treat wakeSignal only as a wake-up notification and recheck live VPN state.
            // Skip the initial broadcast only if no VPN was active before launch, one came up
            // during the wake delay, and the interface is still active right now.
            refreshNetworkSnapshot()
            val connectedDuringWake = !wasVpnActiveBeforeLaunch &&
                wakeSignal.isCompleted &&
                isVpnCurrentlyActive()
            activateVpnAndAwaitProbe(
                config = config,
                isAutomatic = false,
                skipInitialBroadcast = connectedDuringWake
            )
        }
        return true
    }

    fun deactivateVpnManually(overrideConfig: VpnConfig? = null) {
        if (demoModeManager.isDemoMode.value) {
            return
        }
        val snapshotConfig = (overrideConfig ?: currentVpnConfig.get())?.normalized()
        launchVpnOperation {
            val config = snapshotConfig ?: awaitVpnConfig().normalized()
            when (val result = vpnController.deactivateTunnel(config)) {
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
                    evictConnectionPools()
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

    private fun scheduleGuardedCheck(
        delayMs: Long = 0L,
        allowAutoVpn: Boolean = true,
        resetCooldown: Boolean = false
    ) {
        if (demoModeManager.isDemoMode.value) {
            return
        }
        synchronized(probeLock) {
            if (isVpnOperationActive()) {
                return
            }
            if (resetCooldown) {
                lastAutoVpnAttemptMs = null
            }
            probeJob?.cancel()
            probeJob = scope.launch {
                if (delayMs > 0L) {
                    delay(delayMs)
                }
                runProbe(allowAutoVpn = allowAutoVpn)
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

    private suspend fun awaitVpnConfig(): VpnConfig {
        currentVpnConfig.get()?.let { return it }
        val loaded = withTimeoutOrNull(VPN_CONFIG_LOAD_TIMEOUT_MS) {
            initialVpnConfigLoaded.await()
        } ?: runCatching { settingsRepository.vpnConfig.first().normalized() }
            .getOrDefault(VpnConfig())
        currentVpnConfig.compareAndSet(null, loaded)
        initialVpnConfigLoaded.complete(loaded)
        return currentVpnConfig.get() ?: loaded
    }

    private suspend fun runProbe(allowAutoVpn: Boolean) {
        if (demoModeManager.isDemoMode.value) {
            applyDemoReachableStatus()
            return
        }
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
                val vpnConfig = awaitVpnConfig()
                refreshNetworkSnapshot()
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
                    val opId = beginVpnOperation()
                    try {
                        activateVpnAndAwaitProbe(
                            config = vpnConfig,
                            isAutomatic = true,
                            fallbackReason = effectiveReason,
                            fallbackDetail = result.detail
                        )
                    } finally {
                        endVpnOperation(opId)
                    }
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
        fallbackDetail: String? = _status.value.errorDetail,
        skipInitialBroadcast: Boolean = false
    ) {
        if (demoModeManager.isDemoMode.value) {
            applyDemoReachableStatus()
            return
        }
        val url = _status.value.backendUrl.ifBlank { settingsRepository.getBackendUrlBlocking() }
        val wasReachable = _status.value.state == ReachabilityState.REACHABLE
        val wasVpnActiveBeforeBroadcast = isVpnCurrentlyActive()
        var signal = CompletableDeferred<Unit>().also { vpnActivatedSignal.set(it) }

        val actionResult = if (skipInitialBroadcast) {
            VpnActionResult.Sent
        } else {
            if (demoModeManager.isDemoMode.value) {
                vpnActivatedSignal.set(null)
                applyDemoReachableStatus()
                return
            }
            vpnController.activateTunnel(config)
        }

        when (actionResult) {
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

                if (!skipInitialBroadcast) {
                    // Stage 1: Wait for a new VPN interface event (works both when starting from
                    // scratch and when switching from another active tunnel).
                    if (!signal.isCompleted && (wasVpnActiveBeforeBroadcast || !isVpnCurrentlyActive())) {
                        withTimeoutOrNull(VPN_INITIAL_WAIT_MS) {
                            signal.await()
                        }
                    }

                    // Stage 2: Cold-start follow-up broadcast. When the VPN app process wasn't
                    // running, the first broadcast can wake the process while its TunnelManager is
                    // still loading; if no VPN interface is active (or a transient signal dropped),
                    // reset the wait signal and send a follow-up idempotent broadcast once warm.
                    if (demoModeManager.isDemoMode.value) {
                        vpnActivatedSignal.set(null)
                        applyDemoReachableStatus()
                        return
                    }
                    refreshNetworkSnapshot()
                    if (!isVpnCurrentlyActive()) {
                        Log.i(
                            TAG,
                            "VPN interface not active after ${VPN_INITIAL_WAIT_MS}ms; sending follow-up broadcast to ${config.provider}"
                        )
                        signal = CompletableDeferred<Unit>().also { vpnActivatedSignal.set(it) }
                        if (demoModeManager.isDemoMode.value) {
                            vpnActivatedSignal.set(null)
                            applyDemoReachableStatus()
                            return
                        }
                        vpnController.activateTunnel(config)
                        withTimeoutOrNull(VPN_RETRY_WAIT_MS) {
                            signal.await()
                        }
                    }
                }

                refreshNetworkSnapshot()
                var observedVpnActive = isVpnCurrentlyActive()
                if (observedVpnActive) {
                    evictConnectionPools()
                }
                // Give routes & DNS a short moment to settle after VPN interface appears
                delay(VPN_SETTLE_DELAY_MS)
                refreshNetworkSnapshot()
                if (!observedVpnActive && isVpnCurrentlyActive()) {
                    observedVpnActive = true
                    evictConnectionPools()
                }

                var lastFailure: BackendProbeResult.Failure? = null
                var attemptsRemaining = if (observedVpnActive) {
                    VPN_POST_ACTIVATION_RETRIES
                } else {
                    VPN_NO_INTERFACE_PROBE_RETRIES
                }
                var grantedLateVpnBonus = false

                while (attemptsRemaining > 0) {
                    attemptsRemaining--
                    val nowVpnActive = isVpnCurrentlyActive()
                    if (nowVpnActive && !observedVpnActive) {
                        observedVpnActive = true
                        evictConnectionPools()
                        delay(VPN_SETTLE_DELAY_MS)
                        if (!grantedLateVpnBonus) {
                            grantedLateVpnBonus = true
                            attemptsRemaining = maxOf(attemptsRemaining + 1, VPN_POST_ACTIVATION_RETRIES)
                        }
                    }

                    when (val probe = configRepository.probeBackend(url)) {
                        is BackendProbeResult.Success -> {
                            vpnActivatedSignal.set(null)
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
                            if (attemptsRemaining > 0) {
                                if (!observedVpnActive && !signal.isCompleted) {
                                    withTimeoutOrNull(VPN_RETRY_INTERVAL_MS) {
                                        signal.await()
                                    }
                                } else {
                                    delay(VPN_RETRY_INTERVAL_MS)
                                }
                                refreshNetworkSnapshot()
                            }
                        }
                    }
                }

                vpnActivatedSignal.set(null)
                refreshNetworkSnapshot()
                refreshVpnEnvironment()
                val vpnUp = isVpnCurrentlyActive()
                val batteryOptimized = _vpnEnvironment.value.isBatteryOptimized(config.provider)
                _status.update {
                    it.copy(
                        state = ReachabilityState.UNREACHABLE,
                        latencyMs = null,
                        lastCheckedAtMs = System.currentTimeMillis(),
                        unreachableReason = lastFailure?.reason ?: fallbackReason,
                        errorDetail = lastFailure?.detail ?: fallbackDetail,
                        vpnMessage = VpnStatusMessage.VpnDidNotConnect(
                            provider = config.provider,
                            vpnInterfaceActive = vpnUp,
                            isBatteryOptimized = batteryOptimized
                        )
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

    private fun evictConnectionPools() {
        listOf(probeOkHttpClient, unauthenticatedOkHttpClient, authenticatedOkHttpClient).forEach { client ->
            try {
                client.connectionPool.evictAll()
            } catch (e: Exception) {
                Log.w(TAG, "Failed to evict OkHttp connection pool", e)
            }
        }
    }

    private fun isVpnCurrentlyActive(): Boolean {
        return activeVpnNetworks.isNotEmpty() || isDefaultNetworkVpn()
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
        private const val VPN_CONFIG_LOAD_TIMEOUT_MS = 1_500L
        private const val VPN_APP_WAKE_DELAY_MS = 800L
        private const val VPN_INITIAL_WAIT_MS = 2_000L
        private const val VPN_RETRY_WAIT_MS = 3_000L
        private const val VPN_SETTLE_DELAY_MS = 750L
        private const val VPN_POST_ACTIVATION_RETRIES = 5
        private const val VPN_NO_INTERFACE_PROBE_RETRIES = 2
        private const val VPN_RETRY_INTERVAL_MS = 1_200L
    }
}
