package org.friesoft.porturl.viewmodels

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import org.friesoft.porturl.AppLocaleManager
import org.friesoft.porturl.Language
import org.friesoft.porturl.R
import org.friesoft.porturl.appLanguages
import org.friesoft.porturl.client.model.Branding
import org.friesoft.porturl.client.model.BrandingUpdateRequest
import org.friesoft.porturl.client.model.IconCatalogEntry
import org.friesoft.porturl.data.auth.AuthStateManager
import org.friesoft.porturl.data.auth.RestoredSession
import org.friesoft.porturl.data.demo.DemoBackendStore
import org.friesoft.porturl.data.demo.DemoModeManager
import org.friesoft.porturl.data.model.ColorSource
import org.friesoft.porturl.data.model.CustomColors
import org.friesoft.porturl.data.model.ThemeMode
import org.friesoft.porturl.data.model.UserPreferences
import org.friesoft.porturl.data.model.VpnConfig
import org.friesoft.porturl.data.model.VpnProvider
import org.friesoft.porturl.data.network.BackendConnectivityMonitor
import org.friesoft.porturl.data.network.VpnController
import org.friesoft.porturl.data.network.VpnEnvironmentStatus
import org.friesoft.porturl.data.repository.AdminRepository
import org.friesoft.porturl.data.repository.BrandingInfo
import org.friesoft.porturl.data.repository.BrandingRepository
import org.friesoft.porturl.data.repository.ConfigRepository
import org.friesoft.porturl.data.repository.ImageRepository
import org.friesoft.porturl.data.repository.SettingsRepository
import org.friesoft.porturl.data.repository.TelemetryInfo
import org.friesoft.porturl.data.repository.UserRepository
import org.friesoft.porturl.data.repository.toBrandingInfo
import com.fasterxml.jackson.module.kotlin.readValue
import javax.inject.Inject

// Represents the different states of the URL validation process
enum class ValidationState {
    IDLE, LOADING, SUCCESS, ERROR
}

/**
 * ViewModel for the SettingsScreen.
 *
 * This ViewModel interacts with the [SettingsRepository] to fetch and save
 * application settings. It provides Flows of the settings data for the UI to observe
 * and a method to update them.
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val configRepository: ConfigRepository,
    private val brandingRepository: BrandingRepository,
    private val imageRepository: ImageRepository,
    private val userRepository: UserRepository,
    private val adminRepository: AdminRepository,
    private val appLocaleManager: AppLocaleManager,
    private val connectivityMonitor: BackendConnectivityMonitor,
    private val vpnController: VpnController,
    private val demoModeManager: DemoModeManager,
    private val demoBackendStore: DemoBackendStore,
    private val authStateManager: AuthStateManager,
    @param:javax.inject.Named("yaml_mapper") private val yamlMapper: com.fasterxml.jackson.databind.ObjectMapper,
    @param:ApplicationContext private val context: Context
) : ViewModel() {

    val isDemoMode: StateFlow<Boolean> = demoModeManager.isDemoMode

    /**
     * A Flow that emits the effective backend URL string (or the synthetic Demo Mode URL while
     * Demo Mode is active so icons, avatars, and logos resolve locally without touching persisted settings).
     */
    val backendUrl: Flow<String> = combine(
        settingsRepository.backendUrl,
        demoModeManager.isDemoMode
    ) { savedUrl, isDemo ->
        if (isDemo) DemoModeManager.DEMO_BACKEND_URL else savedUrl
    }

    val userPreferences: StateFlow<UserPreferences?> = settingsRepository.userPreferences
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = null
        )

    val vpnConfig: StateFlow<VpnConfig> = settingsRepository.vpnConfig
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = VpnConfig()
        )

    val vpnEnvironment: StateFlow<VpnEnvironmentStatus> = connectivityMonitor.vpnEnvironment
    val backendStatus: StateFlow<org.friesoft.porturl.data.network.BackendStatus> = connectivityMonitor.status

    private val _isAdmin = MutableStateFlow(false)
    val isAdmin: StateFlow<Boolean> = _isAdmin.asStateFlow()

    /**
     * A SharedFlow to emit one-time events to the UI, such as showing a Snackbar
     * message. This is used to inform the user that settings have been saved.
     * Used to send one-off messages to the UI (e.g., for Snackbars)
     */
    val userMessage = MutableSharedFlow<String>()

    private val _validationState = MutableStateFlow(ValidationState.IDLE)
    val validationState = _validationState.asStateFlow()

    private val _settingState = MutableStateFlow(SettingState())
    val settingState: StateFlow<SettingState> = _settingState.asStateFlow()

    private var iconSearchJob: Job? = null

    init {
        observeBranding()
        observeDemoMode()
        loadInitialLanguage()
        loadBackendInfo()
        checkAdminStatus()
        loadAppVersion()
        connectivityMonitor.refreshVpnEnvironment()
    }

    private fun observeDemoMode() {
        viewModelScope.launch {
            combine(
                demoModeManager.isDemoMode,
                demoModeManager.persona,
                demoModeManager.dataRevision
            ) { isDemo, _, _ -> isDemo }.collect { isDemo ->
                checkAdminStatus()
                if (isDemo) {
                    loadBackendInfo()
                } else {
                    _settingState.value = _settingState.value.copy(
                        branding = brandingRepository.branding.value,
                        brandingInfo = brandingRepository.branding.value?.toBrandingInfo(),
                        backendVersion = null
                    )
                    loadBackendInfo()
                }
            }
        }
    }

    private fun observeBranding() {
        viewModelScope.launch {
            brandingRepository.branding.collect { branding ->
                _settingState.value = _settingState.value.copy(
                    branding = branding,
                    brandingInfo = branding?.toBrandingInfo()
                )
            }
        }
    }

    private fun loadAppVersion() {
        try {
            val packageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            val isDebug = (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
            
            val installSource = try {
                context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
            } catch (e: Exception) {
                null
            }
            val isPlayStore = installSource == "com.android.vending"

            _settingState.value = _settingState.value.copy(
                appVersion = packageInfo.versionName ?: "Unknown",
                isDebugBuild = isDebug,
                isPlayStore = isPlayStore
            )
        } catch (e: Exception) {
            _settingState.value = _settingState.value.copy(appVersion = "Unknown")
        }
    }

    private fun checkAdminStatus() {
        viewModelScope.launch {
            try {
                val roles = userRepository.getCurrentUserRoles()
                _isAdmin.value = roles.contains("ROLE_ADMIN")
            } catch (e: Exception) {
                _isAdmin.value = false
            }
        }
    }

    fun exportData(onYamlReady: (String) -> Unit) {
        viewModelScope.launch {
            try {
                val data = adminRepository.exportData()
                val yaml = yamlMapper.writeValueAsString(data)
                onYamlReady(yaml)
                userMessage.emit(context.getString(R.string.settings_admin_export_success))
            } catch (e: Exception) {
                userMessage.emit(context.getString(R.string.settings_admin_error_export))
            }
        }
    }

    fun importData(yaml: String) {
        viewModelScope.launch {
            try {
                android.util.Log.d("SettingsViewModel", "Starting import. YAML length: ${yaml.length}")
                val data: org.friesoft.porturl.client.model.ExportData = yamlMapper.readValue(yaml)
                android.util.Log.d("SettingsViewModel", "YAML parsed successfully. Apps: ${data.applications?.size}, Categories: ${data.categories?.size}")
                adminRepository.importData(data)
                android.util.Log.d("SettingsViewModel", "Import finished successfully")
                brandingRepository.refreshBranding()
                userMessage.emit(context.getString(R.string.settings_admin_import_success))
            } catch (e: Exception) {
                android.util.Log.e("SettingsViewModel", "Error importing data", e)
                userMessage.emit(context.getString(R.string.settings_admin_error_import))
            }
        }
    }

    fun resetDemoData() {
        viewModelScope.launch {
            if (!demoModeManager.isDemoMode.value) return@launch
            demoBackendStore.reset()
            try {
                brandingRepository.refreshBranding()
            } catch (e: Exception) {
                android.util.Log.w("SettingsViewModel", "Failed to refresh demo branding after reset", e)
            }
            demoModeManager.notifyDataReset()
            userMessage.emit(context.getString(R.string.demo_data_reset_message))
        }
    }

    private fun loadInitialLanguage() {
        val currentLanguage = appLocaleManager.getLanguageCode()
        _settingState.value = _settingState.value.copy(
            selectedLanguage = currentLanguage,
            availableLanguages = appLanguages
        )
    }

    fun refreshBackendInfo() {
        loadBackendInfo()
    }

    private fun loadBackendInfo() {
        viewModelScope.launch {
            try {
                val config = configRepository.getAppConfig()
                brandingRepository.seedFromAppConfig(config.branding)
                _settingState.value = _settingState.value.copy(
                    telemetryInfo = config.telemetry,
                    backendVersion = config.build?.version,
                    brandingInfo = brandingRepository.branding.value?.toBrandingInfo() ?: config.branding
                )
                // Sync with local settings if we got a valid status (never overwrite persisted preference in Demo Mode)
                if (!demoModeManager.isDemoMode.value) {
                    config.telemetry?.let {
                        settingsRepository.saveTelemetryEnabled(it.enabled)
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("SettingsViewModel", "Failed to fetch backend info", e)
            }
            try {
                brandingRepository.refreshBranding()
            } catch (e: Exception) {
                android.util.Log.e("SettingsViewModel", "Failed to refresh full branding", e)
            }
        }
    }

    fun searchBrandingIcons(query: String) {
        iconSearchJob?.cancel()
        iconSearchJob = viewModelScope.launch {
            delay(200)
            _settingState.value = _settingState.value.copy(isSearchingBrandingIcons = true)
            try {
                val results = imageRepository.searchIcons(query.trim().ifBlank { null }, limit = 48)
                _settingState.value = _settingState.value.copy(
                    brandingIconCatalogResults = results,
                    isSearchingBrandingIcons = false
                )
            } catch (e: Exception) {
                android.util.Log.e("SettingsViewModel", "Failed to search icons", e)
                _settingState.value = _settingState.value.copy(
                    brandingIconCatalogResults = emptyList(),
                    isSearchingBrandingIcons = false
                )
            }
        }
    }

    fun uploadBrandingLogo(uri: Uri, onUploaded: (filename: String) -> Unit) {
        viewModelScope.launch {
            _settingState.value = _settingState.value.copy(isUploadingBrandingLogo = true)
            try {
                val filename = imageRepository.uploadImage(uri)
                if (!filename.isNullOrBlank()) {
                    onUploaded(filename)
                    userMessage.emit(context.getString(R.string.settings_branding_logo_uploaded))
                } else {
                    userMessage.emit(context.getString(R.string.settings_branding_logo_upload_failed))
                }
            } catch (e: Exception) {
                android.util.Log.e("SettingsViewModel", "Failed to upload branding logo", e)
                userMessage.emit(context.getString(R.string.settings_branding_logo_upload_failed))
            } finally {
                _settingState.value = _settingState.value.copy(isUploadingBrandingLogo = false)
            }
        }
    }

    fun fetchBrandingCatalogIcon(entry: IconCatalogEntry, onFetched: (filename: String, previewUrl: String?) -> Unit) {
        val reference = entry.reference ?: return
        viewModelScope.launch {
            _settingState.value = _settingState.value.copy(isUploadingBrandingLogo = true)
            try {
                val result = imageRepository.fetchIconFromCatalog(
                    reference = reference,
                    format = entry.format ?: "png"
                )
                val filename = result?.filename
                if (!filename.isNullOrBlank()) {
                    onFetched(filename, result.url ?: entry.previewUrl)
                    userMessage.emit(context.getString(R.string.settings_branding_logo_uploaded))
                } else {
                    userMessage.emit(context.getString(R.string.settings_branding_logo_upload_failed))
                }
            } catch (e: Exception) {
                android.util.Log.e("SettingsViewModel", "Failed to fetch catalog icon", e)
                userMessage.emit(context.getString(R.string.settings_branding_logo_upload_failed))
            } finally {
                _settingState.value = _settingState.value.copy(isUploadingBrandingLogo = false)
            }
        }
    }

    fun saveBranding(request: BrandingUpdateRequest, onSaved: () -> Unit = {}) {
        viewModelScope.launch {
            _settingState.value = _settingState.value.copy(isSavingBranding = true)
            try {
                brandingRepository.updateBranding(request)
                onSaved()
                userMessage.emit(context.getString(R.string.settings_branding_saved))
            } catch (e: Exception) {
                android.util.Log.e("SettingsViewModel", "Failed to save branding", e)
                userMessage.emit(context.getString(R.string.settings_branding_save_failed))
            } finally {
                _settingState.value = _settingState.value.copy(isSavingBranding = false)
            }
        }
    }

    fun resetBranding(onReset: () -> Unit = {}) {
        viewModelScope.launch {
            _settingState.value = _settingState.value.copy(isSavingBranding = true)
            try {
                brandingRepository.resetBranding()
                onReset()
                userMessage.emit(context.getString(R.string.settings_branding_reset_success))
            } catch (e: Exception) {
                android.util.Log.e("SettingsViewModel", "Failed to reset branding", e)
                userMessage.emit(context.getString(R.string.settings_branding_save_failed))
            } finally {
                _settingState.value = _settingState.value.copy(isSavingBranding = false)
            }
        }
    }

    fun changeLanguage(languageCode: String) {
        appLocaleManager.changeLanguage(languageCode)
        _settingState.value = _settingState.value.copy(selectedLanguage = languageCode)
    }

    /**
     * Saves the provided backend and Keycloak URLs to the DataStore via the repository.
     * After saving, it emits a confirmation message to the [toastMessage] flow.
     *
     * @param backendUrl The new backend URL to save.
     */
    fun saveAndValidateBackendUrl(url: String) {
        if (demoModeManager.isDemoMode.value) return
        viewModelScope.launch {
            _validationState.value = ValidationState.LOADING
            // Attempt to validate the new URL
            if (configRepository.validateBackendUrl(url)) {
                val previousUrl = try {
                    settingsRepository.backendUrl.first()
                } catch (e: Exception) {
                    android.util.Log.e("SettingsViewModel", "Failed to read current backend URL before switching", e)
                    _validationState.value = ValidationState.ERROR
                    userMessage.emit(context.getString(R.string.settingsviewmodel_error_could_not_connect_url))
                    return@launch
                }
                val backendChanged =
                    RestoredSession.normalizeBackendUrl(previousUrl) != RestoredSession.normalizeBackendUrl(url)
                var invalidationFailed = false
                try {
                    // Commit the new backend URL to Settings DataStore BEFORE irreversibly retiring
                    // the previous backend's restored session, while running session invalidation
                    // BEFORE publishing the new URL to the synchronous request-routing cache.
                    settingsRepository.saveBackendUrl(
                        backendUrl = url,
                        onPersistedBeforeRouting = if (backendChanged) {
                            {
                                try {
                                    authStateManager.onBackendUrlChanged(url)
                                } catch (e: IllegalStateException) {
                                    invalidationFailed = true
                                    throw e
                                }
                            }
                        } else {
                            null
                        }
                    )
                } catch (e: Exception) {
                    android.util.Log.e("SettingsViewModel", "Failed to save backend URL or invalidate previous session", e)
                    if (invalidationFailed) {
                        runCatching {
                            settingsRepository.saveBackendUrl(previousUrl)
                        }.onFailure { rollbackEx ->
                            android.util.Log.w("SettingsViewModel", "Failed to roll back backend URL after invalidation failure", rollbackEx)
                        }
                    }
                    _validationState.value = ValidationState.ERROR
                    userMessage.emit(context.getString(R.string.settingsviewmodel_error_could_not_connect_url))
                    return@launch
                }
                _validationState.value = ValidationState.SUCCESS
                loadBackendInfo()
                connectivityMonitor.checkNow(allowAutoVpn = false, resetCooldown = true)
            } else {
                // If invalid, report an error and do not save
                _validationState.value = ValidationState.ERROR
                userMessage.emit(context.getString(R.string.settingsviewmodel_error_could_not_connect_url))
            }
        }
    }

    // Resets the validation state, for example, after the user dismisses an error.
    fun resetValidationState() {
        _validationState.value = ValidationState.IDLE
    }

    fun saveThemeMode(themeMode: ThemeMode) {
        viewModelScope.launch {
            settingsRepository.saveThemeMode(themeMode)
        }
    }

    fun saveColorSource(colorSource: ColorSource) {
        viewModelScope.launch {
            settingsRepository.saveColorSource(colorSource)
        }
    }

    fun savePredefinedColorName(colorName: String) {
        viewModelScope.launch {
            settingsRepository.savePredefinedColorName(colorName)
        }
    }

    fun saveCustomColors(customColors: CustomColors) {
        viewModelScope.launch {
            settingsRepository.saveCustomColors(customColors)
        }
    }

    fun clearColorPreference() {
        viewModelScope.launch {
            settingsRepository.clearColorPreference()
        }
    }

    fun saveTranslucentBackground(translucent: Boolean) {
        viewModelScope.launch {
            settingsRepository.saveTranslucentBackground(translucent)
        }
    }

    fun saveTelemetryEnabled(enabled: Boolean) {
        if (demoModeManager.isDemoMode.value) return
        viewModelScope.launch {
            settingsRepository.saveTelemetryEnabled(enabled)
        }
    }

    fun saveLayoutMode(layoutMode: org.friesoft.porturl.data.model.LayoutMode) {
        viewModelScope.launch {
            settingsRepository.saveLayoutMode(layoutMode)
        }
    }

    fun saveVpnConfig(config: VpnConfig) {
        if (demoModeManager.isDemoMode.value) return
        viewModelScope.launch {
            settingsRepository.saveVpnConfig(config)
            connectivityMonitor.onVpnConfigSaved(config)
            userMessage.emit(context.getString(R.string.settings_vpn_saved_message))
        }
    }

    fun testVpnConnect(config: VpnConfig) {
        if (demoModeManager.isDemoMode.value) return
        viewModelScope.launch {
            connectivityMonitor.withVpnOperationGuard {
                settingsRepository.saveVpnConfig(config)
                connectivityMonitor.activateVpnManually(config)
            }
        }
    }

    fun testVpnDisconnect(config: VpnConfig) {
        if (demoModeManager.isDemoMode.value) return
        viewModelScope.launch {
            connectivityMonitor.withVpnOperationGuard {
                settingsRepository.saveVpnConfig(config)
                connectivityMonitor.deactivateVpnManually(config)
            }
        }
    }

    fun refreshVpnEnvironment() {
        connectivityMonitor.refreshVpnEnvironment()
    }

    fun openVpnApp(provider: VpnProvider) {
        connectivityMonitor.markOpeningVpnApp()
        vpnController.openVpnApp(provider)
    }

    fun openVpnAppAndConnect(provider: VpnProvider, config: VpnConfig) {
        if (demoModeManager.isDemoMode.value) return
        viewModelScope.launch {
            connectivityMonitor.withVpnOperationGuard {
                settingsRepository.saveVpnConfig(config)
                connectivityMonitor.openVpnAppAndConnect(provider, config)
            }
        }
    }

    fun openVpnAppSettings(provider: VpnProvider) {
        connectivityMonitor.markOpeningVpnApp()
        vpnController.openVpnAppSettings(provider)
    }

    fun openAppPermissionSettings() {
        vpnController.openAppPermissionSettings()
    }
}

data class SettingState(
    val selectedLanguage: String = "",
    val availableLanguages: List<Language> = emptyList(),
    val telemetryInfo: TelemetryInfo? = null,
    val backendVersion: String? = null,
    val branding: Branding? = null,
    val brandingInfo: BrandingInfo? = null,
    val isSavingBranding: Boolean = false,
    val isUploadingBrandingLogo: Boolean = false,
    val brandingIconCatalogResults: List<IconCatalogEntry> = emptyList(),
    val isSearchingBrandingIcons: Boolean = false,
    val appVersion: String = "",
    val isDebugBuild: Boolean = false,
    val isPlayStore: Boolean = false
)
