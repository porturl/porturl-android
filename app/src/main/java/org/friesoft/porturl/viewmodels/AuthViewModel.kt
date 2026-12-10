package org.friesoft.porturl.viewmodels

import android.content.Intent
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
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
import org.friesoft.porturl.data.auth.AuthStateManager
import org.friesoft.porturl.data.auth.AuthService
import org.friesoft.porturl.data.auth.SessionExpiredNotifier
import org.friesoft.porturl.data.demo.DemoBackendStore
import org.friesoft.porturl.data.demo.DemoModeManager
import org.friesoft.porturl.data.demo.DemoPersona
import org.friesoft.porturl.data.network.BackendConnectivityMonitor
import org.friesoft.porturl.data.network.ReachabilityState
import org.friesoft.porturl.data.repository.BrandingRepository
import org.friesoft.porturl.data.repository.ConfigRepository
import org.friesoft.porturl.data.repository.SettingsRepository
import org.friesoft.porturl.data.repository.UserRepository
import org.friesoft.porturl.data.repository.ImageRepository
import javax.inject.Inject

/**
 * ViewModel responsible for managing authentication state and logic.
 */
@HiltViewModel
class AuthViewModel @Inject constructor(
    private val authService: AuthService,
    private val authStateManager: AuthStateManager,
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

    val isDemoMode: StateFlow<Boolean> = demoModeManager.isDemoMode
    val demoPersona: StateFlow<DemoPersona> = demoModeManager.persona
    val demoDataRevision: StateFlow<Long> = demoModeManager.dataRevision

    val isAuthenticated: StateFlow<Boolean> = combine(
        _authState,
        demoModeManager.isDemoMode
    ) { state, demo ->
        state.isAuthorized || demo
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = authStateManager.current.isAuthorized || demoModeManager.isDemoMode.value
    )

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

    private fun isCurrentlyAuthorized(): Boolean =
        _authState.value.isAuthorized || demoModeManager.isDemoMode.value

    init {
        viewModelScope.launch {
            val currentAuthState = authStateManager.current
            _authState.value = currentAuthState
            if (isCurrentlyAuthorized()) {
                // Fetch user first to ensure they exist on the backend
                fetchCurrentUser()
                // Then check roles
                checkIsAdminInternal()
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
                } else if (!_authState.value.isAuthorized) {
                    _currentUser.value = null
                    _isAdmin.value = false
                    _userRoles.value = emptyList()
                }
            }
        }

        viewModelScope.launch {
            settingsRepository.backendUrl.collect { url ->
                if (!demoModeManager.isDemoMode.value) {
                    _loginError.value = null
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
            sessionNotifier.sessionExpiredEvents.collect {
                if (demoModeManager.isDemoMode.value) return@collect
                _authState.value = AuthState()
                _currentUser.value = null
                _isAdmin.value = false
                _userRoles.value = emptyList()
                _showSessionExpiredDialog.value = true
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
            _isBackendUrlValid.value = configRepository.validateBackendUrl(url)
            if (isCurrentlyAuthorized()) {
                fetchCurrentUser()
                checkIsAdminInternal()
            }
        }
    }

    fun onBackendRecovered() {
        viewModelScope.launch {
            _isBackendUrlValid.value = true
            _loginError.value = null
            if (isCurrentlyAuthorized() && _currentUser.value == null) {
                fetchCurrentUser()
                checkIsAdminInternal()
            }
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
                authService.performAuthorizationRequest(launcher)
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
            val authState = authService.handleAuthorizationResponse(intent)
            if (demoModeManager.isDemoMode.value) return@launch
            authStateManager.replace(authState)
            _authState.value = authState
            // Sequentially fetch user then roles to avoid backend race conditions and ensure user creation
            fetchCurrentUser()
            checkIsAdminInternal()
        }
    }

    fun logout(launcher: ActivityResultLauncher<Intent>) {
        if (demoModeManager.isDemoMode.value) {
            exitDemoMode()
            return
        }
        viewModelScope.launch {
            val currentState = authStateManager.current
            if (currentState.isAuthorized && currentState.idToken != null) {
                authService.performEndSessionRequest(currentState.idToken!!, launcher)
            }
            authStateManager.clearAuthState()
            _authState.value = AuthState()
            _isAdmin.value = false
            _userRoles.value = emptyList()
            _currentUser.value = null
            checkBackendUrlValid()
        }
    }
}
