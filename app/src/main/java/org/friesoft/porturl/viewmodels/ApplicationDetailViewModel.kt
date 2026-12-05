package org.friesoft.porturl.viewmodels

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.friesoft.porturl.client.model.Application
import org.friesoft.porturl.client.model.ApplicationCreateRequest
import org.friesoft.porturl.client.model.ApplicationUpdateRequest
import org.friesoft.porturl.client.model.Category
import org.friesoft.porturl.client.model.IconCatalogEntry
import org.friesoft.porturl.client.model.KeycloakClientDto
import org.friesoft.porturl.data.auth.AuthService
import org.friesoft.porturl.data.repository.AdminRepository
import org.friesoft.porturl.data.repository.ApplicationRepository
import org.friesoft.porturl.data.repository.CategoryRepository
import org.friesoft.porturl.data.repository.ImageRepository
import javax.inject.Inject

@HiltViewModel
class ApplicationDetailViewModel @Inject constructor(
    private val applicationRepository: ApplicationRepository,
    private val categoryRepository: CategoryRepository,
    private val imageRepository: ImageRepository,
    private val adminRepository: AdminRepository,
    private val authService: AuthService
) : ViewModel() {

    data class UiState(
        val application: Application? = null,
        val allCategories: List<Category> = emptyList(),
        val selectedImageUri: Uri? = null,
        val fetchedIconFilename: String? = null,
        val fetchedIconUrl: String? = null,
        val isFetchingIcon: Boolean = false,
        val iconSuggestions: List<IconCatalogEntry> = emptyList(),
        val iconSearchResults: List<IconCatalogEntry> = emptyList(),
        val isSearchingIcons: Boolean = false,
        val isLoading: Boolean = true,
        val isSaving: Boolean = false,
        val roles: List<String> = emptyList(),
        val isScanning: Boolean = false,
        val scannedClients: List<KeycloakClientDto> = emptyList(),
        val availableRealms: List<String> = emptyList(),
        val isLinked: Boolean = false
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    val finishScreen = MutableSharedFlow<Boolean>()
    val errorMessage = MutableSharedFlow<String>()

    private var suggestionJob: Job? = null
    private var searchJob: Job? = null

    fun onImageSelected(uri: Uri?) {
        _uiState.update {
            it.copy(
                selectedImageUri = uri,
                fetchedIconFilename = if (uri != null) null else it.fetchedIconFilename,
                fetchedIconUrl = if (uri != null) null else it.fetchedIconUrl
            )
        }
    }

    fun updateIconSuggestions(appName: String) {
        suggestionJob?.cancel()
        if (appName.trim().length < 2) {
            _uiState.update { it.copy(iconSuggestions = emptyList()) }
            return
        }
        suggestionJob = viewModelScope.launch {
            delay(300)
            try {
                val results = imageRepository.searchIcons(appName.trim(), limit = 6)
                _uiState.update { it.copy(iconSuggestions = results) }
            } catch (_: Exception) {
                // Non-fatal when offline
            }
        }
    }

    fun searchIconCatalog(query: String) {
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _uiState.update { it.copy(isSearchingIcons = true) }
            delay(if (query.isBlank()) 0 else 250)
            try {
                val results = imageRepository.searchIcons(query.trim().ifEmpty { null }, limit = 36)
                _uiState.update { it.copy(iconSearchResults = results, isSearchingIcons = false) }
            } catch (_: Exception) {
                _uiState.update { it.copy(iconSearchResults = emptyList(), isSearchingIcons = false) }
            }
        }
    }

    fun selectCatalogIcon(entry: IconCatalogEntry) {
        val ref = entry.reference ?: return
        viewModelScope.launch {
            _uiState.update { it.copy(isFetchingIcon = true) }
            try {
                val response = imageRepository.fetchIconFromCatalog(ref, entry.format ?: "png")
                if (response?.filename != null) {
                    _uiState.update {
                        it.copy(
                            selectedImageUri = null,
                            fetchedIconFilename = response.filename,
                            fetchedIconUrl = response.url ?: entry.previewUrl,
                            isFetchingIcon = false
                        )
                    }
                } else {
                    _uiState.update { it.copy(isFetchingIcon = false) }
                    errorMessage.emit("Failed to fetch icon from catalog.")
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(isFetchingIcon = false) }
                errorMessage.emit("Failed to fetch icon: ${e.message}")
            }
        }
    }

    fun fetchFaviconFromUrl(url: String) {
        if (url.isBlank()) {
            viewModelScope.launch { errorMessage.emit("Please enter an application URL first.") }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isFetchingIcon = true) }
            try {
                val response = imageRepository.fetchFaviconFromUrl(url.trim())
                if (response?.filename != null) {
                    _uiState.update {
                        it.copy(
                            selectedImageUri = null,
                            fetchedIconFilename = response.filename,
                            fetchedIconUrl = response.url,
                            isFetchingIcon = false
                        )
                    }
                } else {
                    _uiState.update { it.copy(isFetchingIcon = false) }
                    errorMessage.emit("No favicon found at that URL.")
                }
            } catch (e: Exception) {
                _uiState.update { it.copy(isFetchingIcon = false) }
                errorMessage.emit("Could not fetch icon from URL: ${e.message}")
            }
        }
    }

    fun checkLinkStatus(realm: String, clientId: String) {
        if (realm.isBlank() || clientId.isBlank()) {
            _uiState.update { it.copy(isLinked = false) }
            return
        }
        viewModelScope.launch {
            try {
                val clients = adminRepository.scanRealmClients(realm)
                val exists = clients.any { it.clientId == clientId }
                _uiState.update { it.copy(isLinked = exists) }
            } catch (e: Exception) {
                _uiState.update { it.copy(isLinked = false) }
            }
        }
    }

    fun loadApplication(id: Long) {
        viewModelScope.launch {
            _uiState.value = UiState(isLoading = true)
            try {
                val allCategories = categoryRepository.getAllCategories(includeEmpty = true)
                    .filter { it.isPersonal != true }
                val realms = try {
                    adminRepository.listRealms()
                } catch (e: Exception) {
                    emptyList()
                }
                val app = if (id == -1L) {
                    Application(
                        id = null, name = "", url = "", categories = emptyList()
                    )
                } else {
                    applicationRepository.getApplicationById(id)
                }

                val roles = if (app.id != null) {
                    applicationRepository.getApplicationRoles(app.id)
                } else {
                    emptyList()
                }

                _uiState.update { 
                    it.copy(
                        application = app,
                        allCategories = allCategories,
                        availableRealms = realms,
                        isLoading = false,
                        roles = roles
                    )
                }
                if (!app.name.isNullOrBlank()) {
                    updateIconSuggestions(app.name)
                }
                if (!app.realm.isNullOrBlank() && !app.clientId.isNullOrBlank()) {
                    checkLinkStatus(app.realm, app.clientId)
                }
                if (!app.realm.isNullOrBlank()) {
                    scanRealmClients(app.realm)
                }
            } catch (e: Exception) {
                errorMessage.emit("Failed to load application data.")
                finishScreen.emit(true)
            }
        }
    }

    fun saveApplication(name: String, url: String, selectedCategoryIds: Set<Long>, availableRoles: List<String>, clientId: String?, realm: String?) {
        val originalApplication = _uiState.value.application ?: return
        if (_uiState.value.isSaving) return

        if (name.isBlank() || url.isBlank() || selectedCategoryIds.isEmpty()) {
            viewModelScope.launch { errorMessage.emit("Name, URL, and at least one category are required.") }
            return
        }

        viewModelScope.launch {
            _uiState.update { it.copy(isSaving = true) }
            try {
                val iconFilename = handleImageUpload() ?: _uiState.value.fetchedIconFilename
                val selectedCategories = _uiState.value.allCategories.filter { it.id in selectedCategoryIds }

                if (originalApplication.id == null) {
                    val appToSave = ApplicationCreateRequest(
                        name = name,
                        url = url,
                        icon = iconFilename,
                        categories = selectedCategories,
                        roles = availableRoles,
                        clientId = clientId,
                        realm = realm
                    )
                    applicationRepository.createApplication(appToSave)
                } else {
                    val appUpdateRequest = ApplicationUpdateRequest(
                        name = name,
                        url = url,
                        icon = iconFilename ?: originalApplication.icon,
                        categories = selectedCategories,
                        availableRoles = availableRoles,
                        clientId = clientId,
                        realm = realm
                    )
                    applicationRepository.updateApplication(originalApplication.id, appUpdateRequest)
                }
                authService.forceTokenRefresh()
                finishScreen.emit(true)
            } catch (e: Exception) {
                errorMessage.emit("Failed to save application: ${e.message}")
            } finally {
                _uiState.update { it.copy(isSaving = false) }
            }
        }
    }

    fun scanRealmClients(realm: String) {
        if (realm.isBlank()) {
            _uiState.update { it.copy(scannedClients = emptyList()) }
            return
        }
        viewModelScope.launch {
            _uiState.update { it.copy(isScanning = true, scannedClients = emptyList()) }
            try {
                val clients = adminRepository.scanRealmClients(realm)
                _uiState.update { it.copy(scannedClients = clients) }
            } catch (e: Exception) {
                errorMessage.emit("Failed to scan realm: ${e.message}")
            } finally {
                _uiState.update { it.copy(isScanning = false) }
            }
        }
    }

    fun refreshRealms() {
        viewModelScope.launch {
            try {
                val realms = adminRepository.listRealms()
                _uiState.update { it.copy(availableRealms = realms) }
            } catch (e: Exception) {
                errorMessage.emit("Failed to refresh realms: ${e.message}")
            }
        }
    }

    fun clearScannedClients() {
        _uiState.update { it.copy(scannedClients = emptyList()) }
    }

    private suspend fun handleImageUpload(): String? {
        val selectedUri = _uiState.value.selectedImageUri
        if (selectedUri != null) {
            val newIconFilename = imageRepository.uploadImage(selectedUri)
                ?: throw Exception("Failed to upload image.")
            return newIconFilename
        }
        return null
    }
}