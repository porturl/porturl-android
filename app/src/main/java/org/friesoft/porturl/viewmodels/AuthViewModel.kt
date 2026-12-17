package org.friesoft.porturl.viewmodels

import android.content.Intent
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.openid.appauth.AuthState
import org.friesoft.porturl.R
import org.friesoft.porturl.client.model.User
import org.friesoft.porturl.data.auth.AuthService
import org.friesoft.porturl.data.auth.AuthStateManager
import org.friesoft.porturl.data.auth.RestoreCredentialManager
import org.friesoft.porturl.data.auth.SessionExpiredNotifier
import org.friesoft.porturl.data.demo.DemoBackendStore
import org.friesoft.porturl.data.demo.DemoModeManager
import org.friesoft.porturl.data.demo.DemoPersona
import org.friesoft.porturl.data.network.BackendConnectivityMonitor
import org.friesoft.porturl.data.network.ReachabilityState
import org.friesoft.porturl.data.repository.BrandingRepository
import org.friesoft.porturl.data.repository.ConfigRepository
import org.friesoft.porturl.data.repository.ImageRepository
import org.friesoft.porturl.data.repository.SettingsRepository
import org.friesoft.porturl.data.repository.UserRepository
import javax.inject.Inject

/**
 * ViewModel responsible for managing authentication state and logic,
 * including Credential Manager Restore Credentials lifecycle (creation on sign-in / startup,
 * Tier 2 foreground fallback restoration, and dual clear on sign-out or session expiration).
 */
@HiltViewModel
class AuthViewModel @Inject constructor(
    private val authService: AuthService,
    private val authStateManager: AuthStateManager,
    private val restoreCredentialManager: RestoreCredentialManager,
    private val sessionNotifier: SessionExpiredNotifier,
    private val settingsRepository: SettingsRepository,
    private val configRepository: ConfigRepository,
    private val userRepository: UserRepository,
    private val imageRepository: ImageRepository,
    private val brandingRepository: BrandingRepository,
    private val connectivityMonitor: BackendConnectivityMonitor,
    private val demoModeManager: DemoModeManager,
    private val demoBackendStore: DemoBackendStore
) : ViewModel() {

    private val _authState = MutableStateFlow(AuthState())
    val authState: StateFlow<AuthState> = _authState

    private val _boundAppAuthBackendUrl = MutableStateFlow<String?>(null)
    private val _selectedBackendUrl = MutableStateFlow<String?>(null)

    val isDemoMode: StateFlow<Boolean> = demoModeManager.isDemoMode
    val demoPersona: StateFlow<DemoPersona> = demoModeManager.persona
    val demoDataRevision: StateFlow<Long> = demoModeManager.dataRevision

    private val _hasRestoredSession = MutableStateFlow(false)

    val isAuthenticated: StateFlow<Boolean> = combine(
        _authState,
        _boundAppAuthBackendUrl,
        _hasRestoredSession,
        _selectedBackendUrl,
        demoModeManager.isDemoMode
    ) { state, boundUrl, hasRestored, selectedUrl, demo ->
        isAppAuthUsableForBackend(state, boundUrl, selectedUrl) || hasRestored || demo
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = demoModeManager.isDemoMode.value
    )

    private val _isRestoringSession = MutableStateFlow(!demoModeManager.isDemoMode.value)
    val isRestoringSession: StateFlow<Boolean> = _isRestoringSession.asStateFlow()

    private val _currentUser = MutableStateFlow<User?>(null)
    val currentUser: StateFlow<User?> = _currentUser.asStateFlow()

    private val _isAdmin = MutableStateFlow(false)
    val isAdmin: StateFlow<Boolean> = _isAdmin.asStateFlow()

    private val _userRoles = MutableStateFlow<List<String>>(emptyList())
    val userRoles: StateFlow<List<String>> = _userRoles.asStateFlow()

    private val _showSessionExpiredDialog = MutableStateFlow(false)
    val showSessionExpiredDialog = _showSessionExpiredDialog.asStateFlow()

    private val _loginError = MutableStateFlow<Int?>(null)
    val loginError = _loginError.asStateFlow()

    private val _isBackendUrlValid = MutableStateFlow(false)
    val isBackendUrlValid = _isBackendUrlValid.asStateFlow()

    private var authExchangeJob: kotlinx.coroutines.Job? = null
    private var restoreBackfillJob: kotlinx.coroutines.Job? = null

    val backendUrl: StateFlow<String> = settingsRepository.backendUrl
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = SettingsRepository.DEFAULT_BACKEND_URL
        )

    val isBackendUrlConfigured: StateFlow<Boolean?> = settingsRepository.isBackendUrlConfigured
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null
        )

    private fun isAppAuthUsableForBackend(
        state: AuthState,
        boundBackendUrl: String?,
        selectedBackendUrl: String?
    ): Boolean {
        if (!state.isAuthorized) return false
        val normalizedBound = boundBackendUrl?.let {
            org.friesoft.porturl.data.auth.RestoredSession.normalizeBackendUrl(it)
        }.orEmpty()
        val normalizedSelected = selectedBackendUrl?.let {
            org.friesoft.porturl.data.auth.RestoredSession.normalizeBackendUrl(it)
        }.orEmpty()
        return normalizedBound.isNotEmpty() && normalizedBound == normalizedSelected
    }

    private fun isRestoredSessionUsableForBackend(
        session: org.friesoft.porturl.data.auth.RestoredSession?,
        selectedBackendUrl: String?
    ): Boolean {
        if (session == null || session.backendUrl.isBlank()) return false
        val normalizedSelected = selectedBackendUrl?.let {
            org.friesoft.porturl.data.auth.RestoredSession.normalizeBackendUrl(it)
        }.orEmpty()
        return normalizedSelected.isNotEmpty() && session.matchesBackendUrl(normalizedSelected)
    }

    private fun syncAuthStateFromManager(
        selectedBackendUrl: String? = _selectedBackendUrl.value,
        exposeRestoredSession: Boolean = true
    ) {
        if (restoreCredentialManager.isLogoutInProgress) {
            return
        }
        val snapshot = authStateManager.currentAppAuthSnapshot()
        _authState.value = snapshot.state
        _boundAppAuthBackendUrl.value = snapshot.boundBackendUrl
        _hasRestoredSession.value = if (exposeRestoredSession) {
            isRestoredSessionUsableForBackend(authStateManager.currentRestoredSession, selectedBackendUrl)
        } else {
            false
        }
    }

    private fun isCurrentlyAuthorized(): Boolean =
        isAppAuthUsableForBackend(_authState.value, _boundAppAuthBackendUrl.value, _selectedBackendUrl.value)
            || _hasRestoredSession.value
            || demoModeManager.isDemoMode.value

    private fun scheduleRestoreCredentialBackfill() {
        if (demoModeManager.isDemoMode.value
            || restoreCredentialManager.isLogoutInProgress
            || !authStateManager.isAppAuthBoundToBackend(_selectedBackendUrl.value)
        ) {
            return
        }
        restoreBackfillJob?.cancel()
        restoreBackfillJob = viewModelScope.launch {
            if (!restoreCredentialManager.isLogoutInProgress) {
                restoreCredentialManager.ensureRestoreCredentialCreated()
            }
        }
    }

    init {
        viewModelScope.launch {
            if (!demoModeManager.isDemoMode.value) {
                restoreCredentialManager.flushPendingBackendRevocations()
            }
        }

        viewModelScope.launch {
            if (!demoModeManager.isDemoMode.value && authStateManager.hasPendingLocalAuthClear()) {
                val recovered = restoreCredentialManager.recoverPendingClearOnStartup()
                _authState.value = AuthState()
                _boundAppAuthBackendUrl.value = null
                _hasRestoredSession.value = false
                _isRestoringSession.value = false
                if (!recovered) {
                    Log.w("AuthViewModel", "Pending durable local/provider auth clear still incomplete at startup")
                }
                return@launch
            }
            val selectedUrl = runCatching { settingsRepository.backendUrl.first() }.getOrNull()
            _selectedBackendUrl.value = selectedUrl
            syncAuthStateFromManager(selectedBackendUrl = selectedUrl)
            if (isCurrentlyAuthorized()) {
                _isRestoringSession.value = false
                // Fetch user first to ensure they exist on the backend
                fetchCurrentUser()
                // Then check roles
                checkIsAdminInternal()
                // Backfill a Restore Credential for existing Keycloak-signed-in users
                scheduleRestoreCredentialBackfill()
            } else if (_authState.value.isAuthorized) {
                // An AppAuth session exists without a trusted binding for the selected backend
                // (e.g. upgraded legacy session or switched backend); require fresh sign-in.
                _isRestoringSession.value = false
            } else {
                // Tier 2 foreground fallback: attempt silent Restore Credential sign-in
                // in case Tier 1 BackupAgent.onRestoreFinished() couldn't complete (e.g. offline during setup).
                try {
                    val restored = restoreCredentialManager.attemptRestoreSignIn()
                    syncAuthStateFromManager(selectedBackendUrl = _selectedBackendUrl.value)
                    if (restored && isCurrentlyAuthorized()) {
                        fetchCurrentUser()
                        checkIsAdminInternal()
                    }
                } finally {
                    _isRestoringSession.value = false
                }
            }
        }

        viewModelScope.launch {
            combine(
                demoModeManager.isDemoMode,
                demoModeManager.persona,
                demoModeManager.dataRevision
            ) { isDemo, _, _ -> isDemo }.collect { isDemo ->
                if (isDemo) {
                    _loginError.value = null
                    fetchCurrentUser()
                    checkIsAdminInternal()
                    try {
                        brandingRepository.refreshBranding()
                    } catch (e: Exception) {
                        Log.w("AuthViewModel", "Failed to refresh demo branding", e)
                    }
                } else if (!isCurrentlyAuthorized()) {
                    _currentUser.value = null
                    _isAdmin.value = false
                    _userRoles.value = emptyList()
                }
            }
        }

        viewModelScope.launch {
            var lastObservedNormalizedUrl: String? = null
            settingsRepository.backendUrl.collect { url ->
                if (!demoModeManager.isDemoMode.value && !restoreCredentialManager.isLogoutInProgress) {
                    _loginError.value = null
                    _selectedBackendUrl.value = url
                    val normalized = org.friesoft.porturl.data.auth.RestoredSession.normalizeBackendUrl(url)
                    val backendChanged = lastObservedNormalizedUrl != null && lastObservedNormalizedUrl != normalized
                    lastObservedNormalizedUrl = normalized
                    var invalidationFailed = false
                    try {
                        if (backendChanged) {
                            authStateManager.onBackendUrlChanged(url)
                        } else {
                            authStateManager.clearRestoredSessionIfDifferentBackend(url)
                        }
                    } catch (e: IllegalStateException) {
                        Log.e("AuthViewModel", "Failed to durably invalidate previous backend restored session", e)
                        invalidationFailed = true
                    }
                    if (invalidationFailed) {
                        syncAuthStateFromManager(selectedBackendUrl = url, exposeRestoredSession = false)
                        _loginError.value = R.string.authviewmodel_error_could_not_connect_backend
                        if (!isCurrentlyAuthorized()) {
                            _currentUser.value = null
                            _isAdmin.value = false
                            _userRoles.value = emptyList()
                        }
                    } else {
                        val wasAuthorized = isCurrentlyAuthorized()
                        syncAuthStateFromManager(selectedBackendUrl = url, exposeRestoredSession = true)
                        if (!isCurrentlyAuthorized()) {
                            _currentUser.value = null
                            _isAdmin.value = false
                            _userRoles.value = emptyList()
                        } else if (!wasAuthorized || _currentUser.value == null) {
                            fetchCurrentUser()
                            checkIsAdminInternal()
                        }
                    }
                    _isBackendUrlValid.value = configRepository.validateBackendUrl(url)
                }
            }
        }

        viewModelScope.launch {
            connectivityMonitor.status.collect { status ->
                when (status.state) {
                    ReachabilityState.REACHABLE -> {
                        _isBackendUrlValid.value = true
                        _loginError.value = null
                    }
                    ReachabilityState.UNREACHABLE,
                    ReachabilityState.ACTIVATING_VPN -> {
                        _isBackendUrlValid.value = false
                    }
                    ReachabilityState.UNKNOWN,
                    ReachabilityState.CHECKING -> Unit
                }
            }
        }

        viewModelScope.launch {
            sessionNotifier.sessionExpiredEvents.collect { event ->
                if (demoModeManager.isDemoMode.value || restoreCredentialManager.isLogoutInProgress) return@collect
                if (event.expiredGeneration != authStateManager.currentSessionGeneration) {
                    Log.d("AuthViewModel", "Ignoring stale session expired event for generation ${event.expiredGeneration}")
                    return@collect
                }
                _authState.value = AuthState()
                _boundAppAuthBackendUrl.value = null
                _hasRestoredSession.value = false
                _currentUser.value = null
                _isAdmin.value = false
                _userRoles.value = emptyList()
                _showSessionExpiredDialog.value = true
                // Clear local restore credential only if no successor login has started since
                // expiration, and drain any durably queued issuer-side revocations separately
                // so unreachable backends never block provider cleanup.
                launch {
                    restoreCredentialManager.clearRestoreCredential(
                        revokeOnServer = false,
                        expectedGeneration = event.expiredGeneration
                    )
                }
                launch {
                    restoreCredentialManager.flushPendingBackendRevocations()
                }
            }
        }

        viewModelScope.launch {
            userRepository.userUpdates.collect { updated ->
                if (_currentUser.value?.id == updated.id) {
                    _currentUser.value = updated
                }
            }
        }
    }

    fun enterDemoMode() {
        authExchangeJob?.cancel()
        authExchangeJob = null
        viewModelScope.launch {
            clearLoginError()
            demoBackendStore.reset()
            demoModeManager.enterDemoMode(DemoPersona.ADMIN)
        }
    }

    fun switchDemoPersona(persona: DemoPersona) {
        demoModeManager.switchPersona(persona)
    }

    fun resetDemoData() {
        viewModelScope.launch {
            if (!demoModeManager.isDemoMode.value) return@launch
            demoBackendStore.reset()
            try {
                brandingRepository.refreshBranding()
            } catch (e: Exception) {
                Log.w("AuthViewModel", "Failed to refresh demo branding after reset", e)
            }
            demoModeManager.notifyDataReset()
        }
    }

    fun exitDemoMode() {
        viewModelScope.launch {
            if (!demoModeManager.isDemoMode.value) return@launch
            demoModeManager.exitDemoMode()
            demoBackendStore.reset()
            brandingRepository.clearBranding()
            _isAdmin.value = false
            _userRoles.value = emptyList()
            _currentUser.value = null
            checkBackendUrlValid()
        }
    }

    fun refreshCurrentUser() {
        viewModelScope.launch {
            fetchCurrentUser()
        }
    }

    private suspend fun fetchCurrentUser() {
        if (isCurrentlyAuthorized()) {
            try {
                val user = userRepository.getCurrentUser()
                Log.d("AuthViewModel", "Fetched user: ${user.email}, imageUrl: ${user.imageUrl}")
                _currentUser.value = user
            } catch (e: Exception) {
                Log.e("AuthViewModel", "Failed to fetch current user", e)
                _currentUser.value = null
            }
        } else {
            _currentUser.value = null
        }
    }

    fun updateUserImage(uri: android.net.Uri) {
        viewModelScope.launch {
            try {
                val filename = imageRepository.uploadImage(uri)
                if (filename != null) {
                    val updatedUser = userRepository.updateCurrentUser(filename)
                    _currentUser.value = updatedUser
                }
            } catch (e: Exception) {
                Log.e("AuthViewModel", "Failed to update user image", e)
            }
        }
    }

    fun onSessionExpiredDialogDismissed() {
        _showSessionExpiredDialog.value = false
    }

    fun clearLoginError() {
        _loginError.value = null
    }

    fun checkBackendUrlValid() {
        viewModelScope.launch {
            if (demoModeManager.isDemoMode.value) {
                _isBackendUrlValid.value = true
                return@launch
            }
            val url = settingsRepository.backendUrl.first()
            _isBackendUrlValid.value = configRepository.validateBackendUrl(url)
        }
    }

    fun onLocalNetworkPermissionGranted() {
        viewModelScope.launch {
            if (demoModeManager.isDemoMode.value) return@launch
            val url = settingsRepository.backendUrl.first()
            _selectedBackendUrl.value = url
            syncAuthStateFromManager(selectedBackendUrl = url)
            _isBackendUrlValid.value = configRepository.validateBackendUrl(url)
            if (isCurrentlyAuthorized()) {
                fetchCurrentUser()
                checkIsAdminInternal()
                scheduleRestoreCredentialBackfill()
            } else if (!_authState.value.isAuthorized) {
                attemptForegroundRestoreIfNeeded()
            }
        }
    }

    fun onBackendRecovered() {
        viewModelScope.launch {
            _isBackendUrlValid.value = true
            _loginError.value = null
            if (demoModeManager.isDemoMode.value || restoreCredentialManager.isLogoutInProgress) return@launch
            val currentUrl = runCatching { settingsRepository.backendUrl.first() }.getOrNull()
            if (!currentUrl.isNullOrBlank()) {
                _selectedBackendUrl.value = currentUrl
                try {
                    authStateManager.clearRestoredSessionIfDifferentBackend(currentUrl)
                } catch (e: IllegalStateException) {
                    Log.w("AuthViewModel", "Restored session reconciliation still failing on backend recovery", e)
                    syncAuthStateFromManager(selectedBackendUrl = currentUrl, exposeRestoredSession = false)
                    _loginError.value = R.string.authviewmodel_error_could_not_connect_backend
                    return@launch
                }
            }
            syncAuthStateFromManager(selectedBackendUrl = currentUrl ?: _selectedBackendUrl.value)
            launch {
                restoreCredentialManager.flushPendingBackendRevocations()
            }
            if (isCurrentlyAuthorized()) {
                if (_currentUser.value == null) {
                    fetchCurrentUser()
                    checkIsAdminInternal()
                }
                scheduleRestoreCredentialBackfill()
            } else if (!_authState.value.isAuthorized) {
                attemptForegroundRestoreIfNeeded()
            }
        }
    }

    private suspend fun attemptForegroundRestoreIfNeeded() {
        if (restoreCredentialManager.isLogoutInProgress) {
            return
        }
        syncAuthStateFromManager(selectedBackendUrl = _selectedBackendUrl.value)
        if (isCurrentlyAuthorized() || _authState.value.isAuthorized) {
            return
        }
        val restored = restoreCredentialManager.attemptRestoreSignIn()
        syncAuthStateFromManager(selectedBackendUrl = _selectedBackendUrl.value)
        if (restored && isCurrentlyAuthorized()) {
            fetchCurrentUser()
            checkIsAdminInternal()
        }
    }

    fun checkIsAdmin() {
        viewModelScope.launch {
            checkIsAdminInternal()
        }
    }

    private suspend fun checkIsAdminInternal() {
        if (isCurrentlyAuthorized()) {
            try {
                val roles = userRepository.getCurrentUserRoles()
                _userRoles.value = roles
                _isAdmin.value = roles.contains("ROLE_ADMIN")
            } catch (e: Exception) {
                Log.e("AuthViewModel", "Failed to check admin status", e)
                _userRoles.value = emptyList()
                _isAdmin.value = false
            }
        } else {
            _userRoles.value = emptyList()
            _isAdmin.value = false
        }
    }

    fun login(launcher: ActivityResultLauncher<Intent>) {
        viewModelScope.launch {
            try {
                clearLoginError()
                val selectedBackendUrl = settingsRepository.backendUrl.first()
                authService.performAuthorizationRequest(launcher, selectedBackendUrl)
            } catch (e: Exception) {
                Log.e("AuthViewModel", "Login failed: Could not get SSO config from backend.", e)
                _loginError.value = R.string.authviewmodel_error_could_not_connect_backend
            }
        }
    }

    fun handleAuthorizationResponse(intent: Intent) {
        if (demoModeManager.isDemoMode.value) return
        authExchangeJob?.cancel()
        authExchangeJob = viewModelScope.launch {
            val result = authService.handleAuthorizationResponse(intent)
            if (demoModeManager.isDemoMode.value) return@launch
            val boundBackendUrl = result.boundBackendUrl
            val authState = result.authState
            val currentSelectedUrl = try {
                settingsRepository.backendUrl.first().also { _selectedBackendUrl.value = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("AuthViewModel", "Failed to read selected backend URL during authorization callback", e)
                _selectedBackendUrl.value
            }
            if (boundBackendUrl == null || !authState.isAuthorized) {
                if (boundBackendUrl == null) {
                    Log.w("AuthViewModel", "Missing authorization transaction backend binding; requiring a fresh login")
                }
                _loginError.value = R.string.authviewmodel_error_could_not_connect_backend
                syncAuthStateFromManager(selectedBackendUrl = currentSelectedUrl)
                return@launch
            }
            if (!isAppAuthUsableForBackend(authState, boundBackendUrl, currentSelectedUrl)) {
                Log.w(
                    "AuthViewModel",
                    "Ignoring authorization response for backend $boundBackendUrl; selected backend is $currentSelectedUrl"
                )
                syncAuthStateFromManager(selectedBackendUrl = currentSelectedUrl)
                return@launch
            }
            ensureActive()
            if (restoreCredentialManager.isLogoutInProgress) {
                return@launch
            }
            try {
                authStateManager.replace(authState, backendUrl = boundBackendUrl)
            } catch (e: IllegalStateException) {
                Log.e("AuthViewModel", "Failed to securely persist AuthState after login", e)
                _loginError.value = R.string.authviewmodel_error_could_not_connect_backend
                syncAuthStateFromManager(selectedBackendUrl = currentSelectedUrl)
                return@launch
            }
            syncAuthStateFromManager(selectedBackendUrl = currentSelectedUrl)
            // Sequentially fetch user then roles to avoid backend race conditions and ensure user creation
            fetchCurrentUser()
            checkIsAdminInternal()
            if (authState.isAuthorized) {
                launch {
                    restoreCredentialManager.flushPendingBackendRevocations()
                }
                scheduleRestoreCredentialBackfill()
            }
        }
    }

    fun logout(launcher: ActivityResultLauncher<Intent>) {
        if (demoModeManager.isDemoMode.value) {
            exitDemoMode()
            return
        }
        // Immediately block concurrent registration and cancel in-flight login/backfill jobs, then
        // atomically clear local auth state + persist the durable pending-clear flag + queue any
        // issuer revocation BEFORE any provider clear or Keycloak end-session redirect so a process
        // kill at any point can never resume the signed-out session.
        restoreCredentialManager.beginLogout()
        restoreBackfillJob?.cancel()
        restoreBackfillJob = null
        authExchangeJob?.cancel()
        authExchangeJob = null
        val clearResult = authStateManager.clearAuthStateForLogout(markPendingRestoreClear = true)
        if (!clearResult.localClearDurablyRecorded) {
            Log.e(
                "AuthViewModel",
                "Aborting external logout cleanup: neither local auth clear nor durable pending-clear marker succeeded"
            )
            restoreCredentialManager.endLogout()
            return
        }

        viewModelScope.launch {
            try {
                val clearedAppAuth = clearResult.clearedAppAuthState
                val idToken = clearedAppAuth?.idToken

                if (clearResult.clearedRestoredSession != null && clearedAppAuth == null) {
                    _authState.value = AuthState()
                    _boundAppAuthBackendUrl.value = null
                    _hasRestoredSession.value = false
                    _isAdmin.value = false
                    _userRoles.value = emptyList()
                    _currentUser.value = null

                    val clearedSession = clearResult.clearedRestoredSession
                    restoreCredentialManager.clearRestoreCredential(
                        revokeOnServer = false,
                        credentialIdOverride = clearedSession.credentialId,
                        refreshTokenOverride = clearedSession.refreshToken,
                        backendUrlOverride = clearedSession.backendUrl,
                        useAuthenticatedRevoke = false,
                        priorRevocationPersisted = clearResult.revocationPersisted
                    )
                } else {
                    // Primary AppAuth session: local auth is already durably cleared above, while
                    // UI state remains mounted until after ProfileScreen's logoutLauncher finishes
                    // launching the Keycloak end-session redirect.
                    restoreCredentialManager.clearRestoreCredential(
                        revokeOnServer = true,
                        useAuthenticatedRevoke = clearedAppAuth != null,
                        priorRevocationPersisted = clearResult.revocationPersisted,
                        detachedAppAuthState = clearedAppAuth,
                        detachedBoundBackendUrl = clearResult.clearedAppAuthBackendUrl
                    )
                    if (idToken != null) {
                        runCatching {
                            authService.performEndSessionRequest(idToken, launcher)
                        }.onFailure { e ->
                            Log.w("AuthViewModel", "End-session redirect failed during logout", e)
                        }
                    }
                    _authState.value = AuthState()
                    _boundAppAuthBackendUrl.value = null
                    _hasRestoredSession.value = false
                    _isAdmin.value = false
                    _userRoles.value = emptyList()
                    _currentUser.value = null
                }
                checkBackendUrlValid()
            } finally {
                _authState.value = AuthState()
                _boundAppAuthBackendUrl.value = null
                _hasRestoredSession.value = false
                _isAdmin.value = false
                _userRoles.value = emptyList()
                _currentUser.value = null
                restoreCredentialManager.endLogout()
                viewModelScope.launch {
                    restoreCredentialManager.flushPendingBackendRevocations()
                }
            }
        }
    }
}
