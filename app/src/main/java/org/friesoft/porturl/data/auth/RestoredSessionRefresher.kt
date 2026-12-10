package org.friesoft.porturl.data.auth

import android.util.Log
import kotlinx.coroutines.runBlocking
import org.friesoft.porturl.client.api.RestoreCredentialApi
import org.friesoft.porturl.client.model.RestoredSessionRefreshRequest
import java.io.IOException
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Refreshes backend-issued [RestoredSession] tokens using the unauthenticated Retrofit client,
 * keeping [AuthInterceptor] free of dependency cycles with authenticated APIs.
 */
@Singleton
class RestoredSessionRefresher @Inject constructor(
    @param:Named("unauthenticated_restore_api") private val unauthenticatedApi: RestoreCredentialApi,
    private val authStateManager: AuthStateManager
) {
    private val refreshLock = Any()

    sealed interface RefreshResult {
        data class Success(val session: RestoredSession) : RefreshResult
        data object SessionExpired : RefreshResult
        data class TransientError(val cause: Throwable) : RefreshResult
    }

    /**
     * Ensures the current [RestoredSession] has a non-expired access token.
     * Synchronized so concurrent API requests share a single refresh-token rotation.
     */
    fun ensureFreshAccessToken(forceRefresh: Boolean = false): RefreshResult {
        val current = authStateManager.currentRestoredSession ?: return RefreshResult.SessionExpired
        if (!forceRefresh && !current.isAccessTokenExpired()) {
            return RefreshResult.Success(current)
        }

        synchronized(refreshLock) {
            val latest = authStateManager.currentRestoredSession ?: return RefreshResult.SessionExpired
            if (!forceRefresh && !latest.isAccessTokenExpired()) {
                return RefreshResult.Success(latest)
            }
            if (forceRefresh && latest.accessToken != current.accessToken && !latest.isAccessTokenExpired()) {
                return RefreshResult.Success(latest)
            }

            return try {
                val response = runBlocking {
                    unauthenticatedApi.refreshRestoredSession(
                        RestoredSessionRefreshRequest(refreshToken = latest.refreshToken)
                    )
                }
                if (response.isSuccessful) {
                    val body = response.body()
                    if (body == null) {
                        RefreshResult.TransientError(IOException("Empty refresh response body"))
                    } else {
                        val refreshed = RestoredSession(
                            accessToken = body.accessToken,
                            refreshToken = body.refreshToken,
                            expiresAtEpochSeconds = (System.currentTimeMillis() / 1000L) + body.expiresIn,
                            credentialId = body.credentialId ?: latest.credentialId
                        )
                        authStateManager.saveRestoredSession(refreshed)
                        Log.d(TAG, "Restored session access token refreshed")
                        RefreshResult.Success(refreshed)
                    }
                } else if (response.code() == 401 || response.code() == 403) {
                    Log.w(TAG, "Restored session refresh rejected (${response.code()}); session expired")
                    RefreshResult.SessionExpired
                } else {
                    Log.w(TAG, "Transient HTTP error refreshing restored session: ${response.code()}")
                    RefreshResult.TransientError(IOException("HTTP ${response.code()} refreshing restored session"))
                }
            } catch (e: Exception) {
                Log.w(TAG, "Network/error refreshing restored session", e)
                RefreshResult.TransientError(e)
            }
        }
    }

    companion object {
        private const val TAG = "RestoredSessionRefresher"
    }
}
