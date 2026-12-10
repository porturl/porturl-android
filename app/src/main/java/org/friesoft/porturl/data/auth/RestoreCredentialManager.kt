package org.friesoft.porturl.data.auth

import android.content.Context
import android.util.Log
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CreateRestoreCredentialRequest
import androidx.credentials.CreateRestoreCredentialResponse
import androidx.credentials.CredentialManager
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetRestoreCredentialOption
import androidx.credentials.RestoreCredential
import androidx.credentials.exceptions.CreateCredentialProviderConfigurationException
import androidx.credentials.exceptions.CreateCredentialUnsupportedException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.restorecredential.CreateRestoreCredentialDomException
import androidx.credentials.exceptions.restorecredential.E2eeUnavailableException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.friesoft.porturl.client.api.RestoreCredentialApi
import org.friesoft.porturl.client.model.RestoreCredentialAuthenticationRequest
import org.friesoft.porturl.client.model.RestoreCredentialRegistrationRequest
import org.friesoft.porturl.client.model.RestoreCredentialRevokeRequest
import org.friesoft.porturl.data.repository.SettingsRepository
import java.io.File
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Manages the full lifecycle of Android Credential Manager Restore Credentials:
 * - Creating and syncing a restore key after sign-in or for existing signed-in users
 * - Silently signing in with a transferred restore key (Tier 1 BackupAgent + Tier 2 foreground fallback)
 * - Clearing the restore key (dual clear + backend revocation) on sign-out or session expiration
 *
 * The local sync marker is stored in [Context.getNoBackupFilesDir] so Android automatically
 * excludes it from Auto Backup and never copies it to a new device.
 */
@Singleton
class RestoreCredentialManager @Inject constructor(
    @param:ApplicationContext private val context: Context,
    @param:Named("authenticated_restore_api") private val authenticatedApi: RestoreCredentialApi,
    @param:Named("unauthenticated_restore_api") private val unauthenticatedApi: RestoreCredentialApi,
    private val authStateManager: AuthStateManager,
    private val settingsRepository: SettingsRepository,
    private val json: Json
) {
    private val credentialManager: CredentialManager by lazy { CredentialManager.create(context) }
    private val operationMutex = Mutex()

    @Serializable
    internal data class LocalSyncMarker(
        val credentialId: String,
        val backendUrl: String
    )

    private fun markerFile(): File = File(context.noBackupFilesDir, MARKER_FILE_NAME)

    internal fun readLocalMarker(): LocalSyncMarker? {
        val file = markerFile()
        if (!file.exists()) return null
        return runCatching {
            json.decodeFromString<LocalSyncMarker>(file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    internal fun writeLocalMarker(marker: LocalSyncMarker) {
        runCatching {
            val file = markerFile()
            file.parentFile?.mkdirs()
            file.writeText(json.encodeToString(marker), Charsets.UTF_8)
        }.onFailure { e ->
            Log.w(TAG, "Failed to persist restore credential sync marker", e)
        }
    }

    internal fun deleteLocalMarker() {
        try {
            val file = markerFile()
            if (file.exists()) {
                file.delete()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to delete restore credential sync marker", e)
        }
    }

    /**
     * Ensures a restore credential has been created on this device for the current signed-in user
     * and backend URL. Safe to invoke on sign-in and on startup for already-signed-in users.
     */
    suspend fun ensureRestoreCredentialCreated(): Boolean = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            if (!authStateManager.isAuthenticated) {
                return@withLock false
            }
            val backendUrl = settingsRepository.backendUrl.first().trim()
            val existingMarker = readLocalMarker()
            if (existingMarker != null && existingMarker.backendUrl == backendUrl) {
                return@withLock true
            }

            try {
                val optionsResponse = authenticatedApi.getRestoreCredentialRegistrationOptions()
                if (!optionsResponse.isSuccessful) {
                    Log.w(TAG, "Registration options request failed: HTTP ${optionsResponse.code()}")
                    return@withLock false
                }
                val requestJson = optionsResponse.body()?.optionsJson
                if (requestJson.isNullOrBlank()) {
                    Log.w(TAG, "Registration options JSON was empty")
                    return@withLock false
                }

                val createResponse = try {
                    credentialManager.createCredential(
                        context = context,
                        request = CreateRestoreCredentialRequest(
                            requestJson = requestJson,
                            isCloudBackupEnabled = true
                        )
                    )
                } catch (e: E2eeUnavailableException) {
                    Log.i(TAG, "Cloud E2EE unavailable; retrying restore key creation for local D2D transfer only")
                    credentialManager.createCredential(
                        context = context,
                        request = CreateRestoreCredentialRequest(
                            requestJson = requestJson,
                            isCloudBackupEnabled = false
                        )
                    )
                }

                val registrationResponseJson = (createResponse as? CreateRestoreCredentialResponse)?.responseJson
                if (registrationResponseJson.isNullOrBlank()) {
                    Log.w(TAG, "CreateRestoreCredentialResponse did not contain responseJson")
                    return@withLock false
                }

                val verifyResponse = authenticatedApi.verifyRestoreCredentialRegistration(
                    RestoreCredentialRegistrationRequest(registrationResponseJson = registrationResponseJson)
                )
                if (!verifyResponse.isSuccessful) {
                    Log.w(TAG, "Registration verify failed: HTTP ${verifyResponse.code()}")
                    return@withLock false
                }

                val credentialId = verifyResponse.body()?.credentialId
                if (!credentialId.isNullOrBlank()) {
                    writeLocalMarker(LocalSyncMarker(credentialId = credentialId, backendUrl = backendUrl))
                    Log.i(TAG, "Created and synced Restore Credential for backend $backendUrl")
                    true
                } else {
                    false
                }
            } catch (e: CreateCredentialProviderConfigurationException) {
                Log.i(TAG, "Restore Credentials provider unavailable on this device: ${e.message}")
                false
            } catch (e: CreateCredentialUnsupportedException) {
                Log.i(TAG, "Restore Credentials unsupported on this device: ${e.message}")
                false
            } catch (e: CreateRestoreCredentialDomException) {
                Log.w(TAG, "Invalid WebAuthn creation options for Restore Credential: ${e.message}")
                false
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Invalid argument creating Restore Credential: ${e.message}")
                false
            } catch (e: Exception) {
                Log.w(TAG, "Failed to create Restore Credential", e)
                false
            }
        }
    }

    /**
     * Attempts silent sign-in using a transferred Restore Credential.
     * Shared across Tier 1 ([org.friesoft.porturl.data.backup.PortUrlBackupAgent.onRestoreFinished])
     * and Tier 2 foreground fallback ([org.friesoft.porturl.viewmodels.AuthViewModel]).
     *
     * @return true if the user now has an active authenticated session, false otherwise.
     */
    suspend fun attemptRestoreSignIn(): Boolean = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            if (authStateManager.isAuthenticated) {
                return@withLock true
            }
            if (!settingsRepository.isBackendUrlConfigured.first()) {
                Log.d(TAG, "Skipping restore credential sign-in: backend URL not configured")
                return@withLock false
            }
            val backendUrl = settingsRepository.backendUrl.first().trim()

            try {
                val optionsResponse = unauthenticatedApi.getRestoreCredentialAuthenticationOptions()
                if (!optionsResponse.isSuccessful) {
                    Log.w(TAG, "Authentication options request failed: HTTP ${optionsResponse.code()}")
                    return@withLock false
                }
                val authenticationJson = optionsResponse.body()?.optionsJson
                if (authenticationJson.isNullOrBlank()) {
                    Log.w(TAG, "Authentication options JSON was empty")
                    return@withLock false
                }

                val getRequest = GetCredentialRequest(
                    listOf(GetRestoreCredentialOption(authenticationJson))
                )
                val response = credentialManager.getCredential(
                    context = context,
                    request = getRequest
                )

                val assertionJson = when (val credential = response.credential) {
                    is RestoreCredential -> credential.authenticationResponseJson
                    else -> {
                        Log.w(TAG, "Unexpected credential type returned: ${credential.type}")
                        null
                    }
                }
                if (assertionJson.isNullOrBlank()) {
                    return@withLock false
                }

                val verifyResponse = unauthenticatedApi.verifyRestoreCredentialAuthentication(
                    RestoreCredentialAuthenticationRequest(authenticationResponseJson = assertionJson)
                )
                if (!verifyResponse.isSuccessful) {
                    Log.w(TAG, "Restore credential verification rejected: HTTP ${verifyResponse.code()}")
                    return@withLock false
                }

                val sessionBody = verifyResponse.body() ?: return@withLock false
                val restoredSession = RestoredSession(
                    accessToken = sessionBody.accessToken,
                    refreshToken = sessionBody.refreshToken,
                    expiresAtEpochSeconds = (System.currentTimeMillis() / 1000L) + sessionBody.expiresIn,
                    credentialId = sessionBody.credentialId
                )
                authStateManager.saveRestoredSession(restoredSession)
                if (!sessionBody.credentialId.isNullOrBlank()) {
                    writeLocalMarker(LocalSyncMarker(credentialId = sessionBody.credentialId, backendUrl = backendUrl))
                }
                Log.i(TAG, "Silent Restore Credential sign-in succeeded")
                true
            } catch (e: NoCredentialException) {
                Log.d(TAG, "No Restore Credential present on this device")
                false
            } catch (e: GetCredentialProviderConfigurationException) {
                Log.i(TAG, "Restore Credentials provider unavailable on this device: ${e.message}")
                false
            } catch (e: GetCredentialUnsupportedException) {
                Log.i(TAG, "Restore Credentials unsupported on this device: ${e.message}")
                false
            } catch (e: Exception) {
                Log.w(TAG, "Restore Credential sign-in failed", e)
                false
            }
        }
    }

    /**
     * Deletes the local restore credential using Credential Manager's mandatory dual clear,
     * removes the local sync marker, and best-effort revokes the credential/session on the backend.
     */
    suspend fun clearRestoreCredential(revokeOnServer: Boolean = true) = withContext(Dispatchers.IO) {
        operationMutex.withLock {
            val marker = readLocalMarker()
            val restoredSession = authStateManager.currentRestoredSession
            val credentialId = marker?.credentialId ?: restoredSession?.credentialId
            val refreshToken = restoredSession?.refreshToken

            if (revokeOnServer && (credentialId != null || refreshToken != null)) {
                runCatching {
                    val request = RestoreCredentialRevokeRequest(
                        credentialId = credentialId,
                        refreshToken = refreshToken
                    )
                    if (authStateManager.isAuthenticated) {
                        authenticatedApi.revokeRestoreCredential(request)
                    } else {
                        unauthenticatedApi.revokeRestoreCredential(request)
                    }
                }.onFailure { e ->
                    Log.w(TAG, "Best-effort backend revoke of restore credential failed", e)
                }
            }

            // Dual clear per Android Credential Manager Restore Credentials specification:
            // 1. Clear active non-restore credential provider session state
            runCatching {
                credentialManager.clearCredentialState(ClearCredentialStateRequest())
            }.onFailure { e ->
                Log.d(TAG, "clearCredentialState(default) skipped/failed: ${e.message}")
            }
            // 2. Explicitly clear the RestoreCredential key
            runCatching {
                credentialManager.clearCredentialState(
                    ClearCredentialStateRequest(ClearCredentialStateRequest.TYPE_CLEAR_RESTORE_CREDENTIAL)
                )
            }.onFailure { e ->
                Log.w(TAG, "clearCredentialState(TYPE_CLEAR_RESTORE_CREDENTIAL) failed", e)
            }

            deleteLocalMarker()
        }
    }

    companion object {
        private const val TAG = "RestoreCredentialMgr"
        private const val MARKER_FILE_NAME = "restore_credential_sync.json"
    }
}
