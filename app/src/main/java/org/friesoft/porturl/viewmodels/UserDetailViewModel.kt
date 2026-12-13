package org.friesoft.porturl.viewmodels

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.friesoft.porturl.client.model.Application
import org.friesoft.porturl.client.model.ApplicationWithRolesDto
import org.friesoft.porturl.client.model.User
import org.friesoft.porturl.data.repository.ApplicationRepository
import org.friesoft.porturl.data.repository.ImageRepository
import org.friesoft.porturl.data.repository.UserRepository
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

@HiltViewModel
class UserDetailViewModel @Inject constructor(
    private val userRepository: UserRepository,
    private val applicationRepository: ApplicationRepository,
    private val imageRepository: ImageRepository
) : ViewModel() {

    private var userId: Long = -1
    private val nextEventId = AtomicLong(0L)

    data class UiState(
        val user: User? = null,
        val userRoles: List<String> = emptyList(),
        val allApplications: List<ApplicationWithRolesDto> = emptyList(),
        val isLoading: Boolean = false,
        val isSaving: Boolean = false,
        val sendingPasswordEmailUserIds: Set<Long> = emptySet(),
        /** Monotonic event ID emitted when a password email send succeeds (one-shot UI event). */
        val passwordEmailSentEventId: Long? = null,
        val error: String? = null
    ) {
        val isSendingPasswordEmail: Boolean
            get() = user?.id != null && user.id in sendingPasswordEmailUserIds
    }

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    fun loadUser(userIdStr: String) {
        val id = userIdStr.toLongOrNull()
        if (id == null) {
            _uiState.update { it.copy(error = "Invalid User ID") }
            return
        }
        val switchingUser = this.userId != id
        this.userId = id
        if (switchingUser) {
            _uiState.update {
                it.copy(
                    user = null,
                    userRoles = emptyList(),
                    passwordEmailSentEventId = null,
                    error = null
                )
            }
        }
        loadData(id)
    }

    fun clearError() {
        _uiState.update { it.copy(error = null) }
    }

    fun clearPasswordEmailSent(eventId: Long) {
        _uiState.update { state ->
            if (state.passwordEmailSentEventId == eventId) {
                state.copy(passwordEmailSentEventId = null)
            } else {
                state
            }
        }
    }

    /**
     * Asks the backend to (re-)send the Keycloak password email, e.g. when the user forgot their
     * password or the first email went to a wrong address.
     */
    fun sendPasswordEmail() {
        val currentUser = _uiState.value.user ?: return
        val targetId = currentUser.id ?: return
        if (targetId != userId || targetId in _uiState.value.sendingPasswordEmailUserIds) return

        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    sendingPasswordEmailUserIds = it.sendingPasswordEmailUserIds + targetId,
                    error = null
                )
            }
            try {
                userRepository.sendPasswordEmail(targetId)
                _uiState.update { state ->
                    val remaining = state.sendingPasswordEmailUserIds - targetId
                    if (state.user?.id == targetId) {
                        state.copy(
                            sendingPasswordEmailUserIds = remaining,
                            passwordEmailSentEventId = nextEventId.incrementAndGet()
                        )
                    } else {
                        state.copy(sendingPasswordEmailUserIds = remaining)
                    }
                }
            } catch (e: Exception) {
                _uiState.update { state ->
                    val remaining = state.sendingPasswordEmailUserIds - targetId
                    if (state.user?.id == targetId) {
                        state.copy(
                            sendingPasswordEmailUserIds = remaining,
                            error = e.message
                        )
                    } else {
                        state.copy(sendingPasswordEmailUserIds = remaining)
                    }
                }
            }
        }
    }

    private fun loadData(requestedUserId: Long) {
        if (requestedUserId == -1L) return
        viewModelScope.launch {
            _uiState.update { it.copy(isLoading = true, error = null) }
            try {
                val user = userRepository.getUserById(requestedUserId)
                val roles = userRepository.getUserRoles(requestedUserId)
                val apps = applicationRepository.getAllApplicationsWithRoles()
                if (requestedUserId != userId) return@launch
                _uiState.update { state ->
                    state.copy(
                        user = user,
                        userRoles = roles,
                        allApplications = apps,
                        isLoading = false,
                        error = null
                    )
                }
            } catch (e: Exception) {
                if (requestedUserId != userId) return@launch
                _uiState.update { it.copy(isLoading = false, error = e.message) }
            }
        }
    }

    fun updateUser(
        username: String,
        email: String?,
        firstName: String?,
        lastName: String?,
        newImageUri: Uri?,
        removeImage: Boolean,
        onSuccess: (User) -> Unit = {}
    ) {
        val currentUser = _uiState.value.user ?: return
        val targetId = currentUser.id ?: userId
        if (targetId == -1L) return

        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isSaving = true, error = null)
            try {
                val imageFilename = when {
                    newImageUri != null -> {
                        imageRepository.uploadImage(newImageUri)
                            ?: throw Exception("Failed to upload profile picture")
                    }
                    removeImage -> null
                    else -> currentUser.image
                }

                val updated = userRepository.updateUser(
                    targetId,
                    currentUser.copy(
                        username = username.trim(),
                        email = email?.trim()?.ifBlank { null },
                        firstName = firstName?.trim()?.ifBlank { null },
                        lastName = lastName?.trim()?.ifBlank { null },
                        image = imageFilename
                    )
                )

                _uiState.value = _uiState.value.copy(
                    user = updated,
                    isSaving = false,
                    error = null
                )
                onSuccess(updated)
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(isSaving = false, error = e.message)
            }
        }
    }

    fun toggleRole(app: Application, role: String, isChecked: Boolean) {
        if (isChecked) assignRole(app, role) else unassignRole(app, role)
    }

    private fun assignRole(app: Application, role: String) {
        val loadedUserId = _uiState.value.user?.id ?: return
        if (loadedUserId != userId) return
        viewModelScope.launch {
            try {
                val appId = app.id ?: return@launch
                userRepository.assignRole(appId, loadedUserId, role)
                val newRoles = userRepository.getUserRoles(loadedUserId)
                if (loadedUserId == userId) {
                    _uiState.update { it.copy(userRoles = newRoles) }
                }
            } catch (e: Exception) {
                if (loadedUserId == userId) {
                    _uiState.update { it.copy(error = e.message) }
                }
            }
        }
    }

    private fun unassignRole(app: Application, role: String) {
        val loadedUserId = _uiState.value.user?.id ?: return
        if (loadedUserId != userId) return
        viewModelScope.launch {
            try {
                val appId = app.id ?: return@launch
                userRepository.unassignRole(appId, loadedUserId, role)
                val newRoles = userRepository.getUserRoles(loadedUserId)
                if (loadedUserId == userId) {
                    _uiState.update { it.copy(userRoles = newRoles) }
                }
            } catch (e: Exception) {
                if (loadedUserId == userId) {
                    _uiState.update { it.copy(error = e.message) }
                }
            }
        }
    }

    fun hasRole(app: Application, role: String): Boolean {
        if (!app.clientId.isNullOrBlank()) {
            // Linked apps: APP_{id}_{role}
            return _uiState.value.userRoles.contains("APP_${app.id}_$role")
        }
        return false // Unlinked apps no longer have functional roles besides access
    }

    fun hasAccess(app: Application): Boolean {
        val accessRoleName = "APP_${app.name?.uppercase()?.replace(Regex("[^A-Z0-9]"), "_")}_ACCESS"
        return _uiState.value.userRoles.contains(accessRoleName)
    }

    fun toggleAccess(app: Application, isChecked: Boolean) {
        val accessRoleName = "APP_${app.name?.uppercase()?.replace(Regex("[^A-Z0-9]"), "_")}_ACCESS"
        if (isChecked) assignRole(app, accessRoleName) else unassignRole(app, accessRoleName)
    }
}