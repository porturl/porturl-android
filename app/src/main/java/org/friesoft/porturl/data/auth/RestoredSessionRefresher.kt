package org.friesoft.porturl.data.auth

import android.util.Log
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.friesoft.porturl.client.model.RestoreCredentialRevokeRequest
import org.friesoft.porturl.client.model.RestoredSessionRefreshRequest
import org.friesoft.porturl.client.model.RestoredSessionResponse
import org.friesoft.porturl.data.repository.SettingsRepository
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.POST
import retrofit2.http.Url
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Retrofit endpoint for restored-session token refreshes pinned to an explicit issuing backend URL
 * so [DynamicBaseUrlInterceptor] never rewrites the request to a newly selected backend.
 */
interface PinnedRestoreRefreshApi {
    @POST
    suspend fun refreshRestoredSession(
        @Url fullUrl: String,
        @Body request: RestoredSessionRefreshRequest
    ): Response<RestoredSessionResponse>
}

/**
 * Refreshes backend-issued [RestoredSession] tokens using a pinned unauthenticated Retrofit call,
 * keeping [AuthInterceptor] free of dependency cycles with authenticated APIs and preventing
 * refresh tokens from ever being dispatched to a different backend after a URL switch.
 */
@Singleton
class RestoredSessionRefresher @Inject constructor(
    private val pinnedRefreshApi: PinnedRestoreRefreshApi,
    private val pinnedRevokeApi: PinnedRestoreRevokeApi,
    private val authStateManager: AuthStateManager,
    private val settingsRepository: SettingsRepository
) {
    private val refreshLock = Any()

    sealed interface RefreshResult {
        data class Success(val session: RestoredSession, val generation: Long) : RefreshResult
        data class SessionExpired(val generation: Long) : RefreshResult
        data object StaleSession : RefreshResult
        data class TransientError(val cause: Throwable) : RefreshResult
    }

    /**
     * Ensures the current [RestoredSession] has a non-expired access token bound to the currently
     * configured backend URL. Synchronized so concurrent API requests share a single rotation.
     *
     * When [expectedGeneration] is provided (e.g. during a 401 retry), returns
     * [RefreshResult.StaleSession] if the active session generation has already changed.
     */
    fun ensureFreshAccessToken(
        forceRefresh: Boolean = false,
        expectedGeneration: Long? = null
    ): RefreshResult {
        val initialGeneration = authStateManager.currentSessionGeneration
        if (expectedGeneration != null && initialGeneration != expectedGeneration) {
            return RefreshResult.StaleSession
        }
        val current = authStateManager.currentRestoredSession
            ?: return RefreshResult.SessionExpired(initialGeneration)
        val currentBackendUrl = resolveCurrentBackendUrl()
        if (!current.matchesBackendUrl(currentBackendUrl)) {
            Log.w(TAG, "Restored session backendUrl does not match current backend; expiring session")
            return RefreshResult.SessionExpired(initialGeneration)
        }
        if (!forceRefresh && !current.isAccessTokenExpired()) {
            return RefreshResult.Success(current, initialGeneration)
        }

        synchronized(refreshLock) {
            return refreshLocked(current, currentBackendUrl, initialGeneration, forceRefresh, expectedGeneration)
        }
    }

    private fun refreshLocked(
        initialSession: RestoredSession,
        currentBackendUrl: String,
        initialGeneration: Long,
        forceRefresh: Boolean,
        expectedGeneration: Long?
    ): RefreshResult {
        val startGeneration = authStateManager.currentSessionGeneration
        if (startGeneration != initialGeneration || (expectedGeneration != null && startGeneration != expectedGeneration)) {
            return RefreshResult.StaleSession
        }
        val latest = authStateManager.currentRestoredSession
            ?: return RefreshResult.SessionExpired(startGeneration)
        if (!latest.matchesBackendUrl(currentBackendUrl)) {
            return RefreshResult.SessionExpired(startGeneration)
        }
        if (isAlreadyFresh(latest, initialSession, forceRefresh)) {
            return RefreshResult.Success(latest, startGeneration)
        }
        return executeRefresh(latest, currentBackendUrl, startGeneration)
    }

    private fun isAlreadyFresh(
        latest: RestoredSession,
        initialSession: RestoredSession,
        forceRefresh: Boolean
    ): Boolean {
        if (latest.isAccessTokenExpired()) {
            return false
        }
        return !forceRefresh || latest.accessToken != initialSession.accessToken
    }

    private fun executeRefresh(
        latest: RestoredSession,
        currentBackendUrl: String,
        startGeneration: Long
    ): RefreshResult {
        if (!authStateManager.isSecureStorageAvailable) {
            Log.w(TAG, "Skipping restored session refresh because secure storage is unavailable")
            return RefreshResult.TransientError(IOException("Secure storage unavailable for token refresh"))
        }
        val issuingBackendUrl = latest.backendUrl.ifBlank { currentBackendUrl }
        val pinnedRefreshUrl = buildPinnedRefreshUrl(issuingBackendUrl)
            ?: return RefreshResult.SessionExpired(startGeneration)
        return try {
            val response = runBlocking {
                pinnedRefreshApi.refreshRestoredSession(
                    fullUrl = pinnedRefreshUrl,
                    request = RestoredSessionRefreshRequest(refreshToken = latest.refreshToken)
                )
            }
            handleRefreshResponse(response, latest, issuingBackendUrl, startGeneration)
        } catch (e: Exception) {
            Log.w(TAG, "Network/error refreshing restored session", e)
            RefreshResult.TransientError(e)
        }
    }

    private fun handleRefreshResponse(
        response: Response<RestoredSessionResponse>,
        latest: RestoredSession,
        issuingBackendUrl: String,
        startGeneration: Long
    ): RefreshResult {
        if (response.isSuccessful) {
            val body = response.body()
                ?: return RefreshResult.TransientError(IOException("Empty refresh response body"))
            val subject = RestoreCredentialManager.extractSubjectFromJwt(body.accessToken)
                ?: latest.accountSubject
            val refreshed = RestoredSession(
                accessToken = body.accessToken,
                refreshToken = body.refreshToken,
                expiresAtEpochSeconds = (System.currentTimeMillis() / 1000L) + body.expiresIn,
                credentialId = body.credentialId ?: latest.credentialId,
                backendUrl = RestoredSession.normalizeBackendUrl(issuingBackendUrl),
                accountSubject = subject
            )
            val saved = authStateManager.saveRestoredSessionIfGenerationMatches(startGeneration, refreshed)
            if (saved) {
                Log.d(TAG, "Restored session access token refreshed")
                return RefreshResult.Success(refreshed, startGeneration)
            }
            // The issuer already rotated the refresh token and invalidated the previous one, but
            // Android could not adopt the replacement (either due to a competing logout/login or a
            // secure-persistence refusal). Queue revocation BEFORE waiting on the network so
            // interruption cannot lose it, then try immediate confirmation.
            reconcileUnadoptedRotatedToken(refreshed)
            if (authStateManager.currentSessionGeneration != startGeneration) {
                return RefreshResult.StaleSession
            }
            Log.w(TAG, "Secure persistence refused rotated restored session; expiring session after issuer reconciliation")
            return RefreshResult.SessionExpired(startGeneration)
        }
        if (response.code() == 401 || response.code() == 403) {
            Log.w(TAG, "Restored session refresh rejected (${response.code()}); session expired")
            return if (authStateManager.currentSessionGeneration != startGeneration) {
                RefreshResult.StaleSession
            } else {
                RefreshResult.SessionExpired(startGeneration)
            }
        }
        Log.w(TAG, "Transient HTTP error refreshing restored session: ${response.code()}")
        return RefreshResult.TransientError(IOException("HTTP ${response.code()} refreshing restored session"))
    }

    private fun reconcileUnadoptedRotatedToken(refreshed: RestoredSession) {
        val pending = PendingBackendRevocation(
            credentialId = refreshed.credentialId,
            refreshToken = refreshed.refreshToken,
            backendUrl = refreshed.backendUrl,
            accountSubject = refreshed.accountSubject.ifBlank {
                RestoreCredentialManager.extractSubjectFromJwt(refreshed.accessToken).orEmpty()
            },
            requiresAuth = false
        )
        var durablyRecorded = authStateManager.enqueuePendingBackendRevocation(pending)
        val pinnedRevokeUrl = RestoreCredentialManager.buildPinnedRevokeUrl(refreshed.backendUrl)
        val confirmed = if (pinnedRevokeUrl != null) {
            runCatching {
                val resp = runBlocking {
                    pinnedRevokeApi.revokeRestoreCredential(
                        fullUrl = pinnedRevokeUrl,
                        request = RestoreCredentialRevokeRequest(
                            credentialId = refreshed.credentialId,
                            refreshToken = refreshed.refreshToken
                        ),
                        authorization = null
                    )
                }
                RestoreCredentialManager.classifyRevokeResponse(resp.code(), useAuthenticatedApi = false) ==
                    RestoreCredentialManager.RevokeOutcome.CONFIRMED
            }.getOrDefault(false)
        } else {
            false
        }
        if (confirmed) {
            authStateManager.removePendingBackendRevocation(pending)
            return
        }
        if (!durablyRecorded) {
            durablyRecorded = authStateManager.enqueuePendingBackendRevocation(pending)
        }
        if (!durablyRecorded) {
            val metadataSaved = authStateManager.enqueueRecoveryMetadataFallback(pending)
            authStateManager.markPendingRestoreCredentialClear()
            Log.e(
                TAG,
                "Incomplete unadopted rotated-token revocation handoff: immediate revoke unconfirmed and durable enqueue failed (recoveryMetadataSaved=$metadataSaved)"
            )
        }
    }

    private fun resolveCurrentBackendUrl(): String = runBlocking {
        settingsRepository.backendUrl.first()
    }

    companion object {
        private const val TAG = "RestoredSessionRefresher"
        internal const val REFRESH_ENDPOINT_PATH = "api/auth/restore-credential/refresh"

        internal fun buildPinnedRefreshUrl(backendUrl: String): String? {
            val trimmed = backendUrl.trim()
            if (trimmed.isEmpty() || trimmed.toHttpUrlOrNull() == null) {
                return null
            }
            val placeholder = "${DynamicBaseUrlInterceptor.PLACEHOLDER_BASE_URL}$REFRESH_ENDPOINT_PATH".toHttpUrl()
            val rewritten = DynamicBaseUrlInterceptor.rewriteUrl(placeholder, trimmed)
            if (rewritten.host == DynamicBaseUrlInterceptor.PLACEHOLDER_HOST) {
                return null
            }
            return rewritten.toString()
        }
    }
}
