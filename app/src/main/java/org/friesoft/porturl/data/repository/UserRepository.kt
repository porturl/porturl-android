package org.friesoft.porturl.data.repository

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import org.friesoft.porturl.client.api.ApplicationApi
import org.friesoft.porturl.client.api.UserApi
import org.friesoft.porturl.client.model.User
import org.friesoft.porturl.client.model.UserUpdateRequest
import retrofit2.Response
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UserRepository @Inject constructor(
    private val userApi: UserApi,
    private val applicationApi: ApplicationApi
) {
    private val _userUpdates = MutableSharedFlow<User>(extraBufferCapacity = 8)
    val userUpdates: SharedFlow<User> = _userUpdates.asSharedFlow()

    suspend fun getCurrentUser(): User {
        return userApi.getCurrentUser().body() ?: throw Exception("User not found")
    }

    suspend fun updateCurrentUser(
        image: String?,
        firstName: String? = null,
        lastName: String? = null
    ): User {
        val response = userApi.updateCurrentUser(
            UserUpdateRequest(
                firstName = firstName,
                lastName = lastName,
                image = image
            )
        )
        return requireSuccess(response, "Failed to update user").also {
            _userUpdates.tryEmit(it)
        }
    }

    suspend fun getAllUsers(): List<User> {
        return userApi.getAllUsers().body() ?: emptyList()
    }

    suspend fun getUserById(userId: Long): User {
        val response = userApi.getUserById(userId)
        return requireSuccess(response, "User not found")
    }

    suspend fun createUser(user: User): User {
        val response = userApi.createUser(user)
        return requireSuccess(response, "Failed to create user")
    }

    suspend fun updateUser(userId: Long, user: User): User {
        val response = userApi.updateUser(userId, user)
        return requireSuccess(response, "Failed to update user").also {
            _userUpdates.tryEmit(it)
        }
    }

    suspend fun getCurrentUserRoles(): List<String> {
        return userApi.getCurrentUserRoles().body() ?: emptyList()
    }

    suspend fun getUserRoles(userId: Long): List<String> {
        return userApi.getUserRoles(userId).body() ?: emptyList()
    }

    suspend fun deleteUser(userId: Long) {
        val response = userApi.deleteUser(userId)
        if (!response.isSuccessful) {
            throw Exception(extractErrorMessage(response, "Failed to delete user"))
        }
    }

    suspend fun sendPasswordEmail(userId: Long) {
        val response = userApi.sendUserPasswordEmail(userId)
        if (!response.isSuccessful) {
            throw Exception(extractErrorMessage(response, "Failed to send password email"))
        }
    }

    suspend fun assignRole(appId: Long, userId: Long, role: String) {
        applicationApi.assignRoleToUser(appId, userId, role)
    }

    suspend fun unassignRole(appId: Long, userId: Long, role: String) {
        applicationApi.removeRoleFromUser(appId, userId, role)
    }

    private fun <T> requireSuccess(response: Response<T>, defaultMessage: String): T {
        if (response.isSuccessful) {
            response.body()?.let { return it }
        }
        throw Exception(extractErrorMessage(response, defaultMessage))
    }

    private fun extractErrorMessage(response: Response<*>, defaultMessage: String): String {
        val errorBody = try {
            response.errorBody()?.string()?.trim()
        } catch (_: Exception) {
            null
        }
        if (!errorBody.isNullOrBlank()) {
            val detailMatch = Regex("\"detail\"\\s*:\\s*\"([^\"]+)\"").find(errorBody)?.groupValues?.get(1)
            val messageMatch = Regex("\"message\"\\s*:\\s*\"([^\"]+)\"").find(errorBody)?.groupValues?.get(1)
            val parsed = detailMatch ?: messageMatch
            if (!parsed.isNullOrBlank()) {
                return parsed
            }
        }
        return "$defaultMessage (${response.code()})"
    }
}
