package org.friesoft.porturl.viewmodels

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.friesoft.porturl.client.model.User
import org.friesoft.porturl.data.repository.ImageRepository
import org.friesoft.porturl.data.repository.UserRepository
import javax.inject.Inject

@HiltViewModel
class UserListViewModel @Inject constructor(
    private val userRepository: UserRepository,
    private val imageRepository: ImageRepository
) : ViewModel() {

    data class UiState(
        val users: List<User> = emptyList(),
        val selectedUser: User? = null,
        val isLoading: Boolean = false,
        val isCreating: Boolean = false,
        val error: String? = null
    )

    private val _uiState = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = _uiState.asStateFlow()

    init {
        loadUsers()
        viewModelScope.launch {
            userRepository.userUpdates.collect { updated ->
                refreshUserInList(updated)
            }
        }
    }

    fun selectUser(user: User?) {
        _uiState.value = _uiState.value.copy(selectedUser = user)
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    fun refreshUserInList(updatedUser: User) {
        val currentState = _uiState.value
        val updatedList = currentState.users.map { existing ->
            if (existing.id == updatedUser.id) updatedUser else existing
        }
        val updatedSelected = if (currentState.selectedUser?.id == updatedUser.id) {
            updatedUser
        } else {
            currentState.selectedUser
        }
        _uiState.value = currentState.copy(
            users = updatedList,
            selectedUser = updatedSelected
        )
    }

    fun loadUsers(showLoading: Boolean = true) {
        viewModelScope.launch {
            if (showLoading || _uiState.value.users.isEmpty()) {
                _uiState.value = _uiState.value.copy(isLoading = true, error = null)
            }
            try {
                val users = userRepository.getAllUsers()
                val currentSelectedId = _uiState.value.selectedUser?.id
                val refreshedSelected = currentSelectedId?.let { id -> users.find { it.id == id } }
                _uiState.value = _uiState.value.copy(
                    users = users,
                    selectedUser = refreshedSelected,
                    isLoading = false
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(isLoading = false, error = e.message)
            }
        }
    }

    fun deleteUser(user: User) {
        viewModelScope.launch {
            try {
                user.id?.let {
                    userRepository.deleteUser(it)
                    if (_uiState.value.selectedUser?.id == it) {
                        selectUser(null)
                    }
                    loadUsers()
                }
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(error = e.message)
            }
        }
    }

    fun createUser(
        username: String,
        email: String?,
        firstName: String? = null,
        lastName: String? = null,
        imageUri: Uri? = null,
        onSuccess: () -> Unit = {}
    ) {
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(isCreating = true, error = null)
            try {
                val uploadedFilename = if (imageUri != null) {
                    imageRepository.uploadImage(imageUri)
                        ?: throw Exception("Failed to upload profile picture")
                } else {
                    null
                }
                userRepository.createUser(
                    User(
                        username = username.trim(),
                        email = email?.trim()?.ifBlank { null },
                        firstName = firstName?.trim()?.ifBlank { null },
                        lastName = lastName?.trim()?.ifBlank { null },
                        image = uploadedFilename
                    )
                )
                _uiState.value = _uiState.value.copy(isCreating = false)
                loadUsers()
                onSuccess()
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(isCreating = false, error = e.message)
            }
        }
    }
}
