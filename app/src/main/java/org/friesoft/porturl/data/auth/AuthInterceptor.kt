package org.friesoft.porturl.data.auth

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.runBlocking
import net.openid.appauth.AppAuthConfiguration
import net.openid.appauth.AuthorizationService
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.CountDownLatch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * An OkHttp Interceptor that adds the Authorization header with a valid bearer token to API requests.
 *
 * Supports both:
 * - Primary Keycloak OAuth2/OIDC sessions managed by AppAuth ([AuthStateManager.current])
 * - Backend-issued restored sessions obtained via Android Credential Manager Restore Credentials
 *   ([AuthStateManager.currentRestoredSession])
 */
@Singleton
class AuthInterceptor @Inject constructor(
    private val authStateManager: AuthStateManager,
    private val restoredSessionRefresher: RestoredSessionRefresher,
    private val sessionNotifier: SessionExpiredNotifier,
    @param:ApplicationContext private val context: Context,
    private val appAuthConfiguration: AppAuthConfiguration
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        var attempt = 0
        var lastException: IOException? = null

        while (attempt < 3) {
            try {
                return proceedWithAuth(chain, request)
            } catch (e: IOException) {
                lastException = e
                if (e is java.net.UnknownHostException || e is java.net.SocketTimeoutException) {
                    Log.w(TAG, "Network error on attempt ${attempt + 1}: ${e.message}. Retrying...")
                    attempt++
                    if (attempt < 3) {
                        Thread.sleep(500L * attempt) // Exponential backoff
                        continue
                    }
                }
                throw e
            }
        }
        throw lastException ?: IOException("Unknown network error after retries")
    }

    private fun proceedWithAuth(chain: Interceptor.Chain, originalRequest: okhttp3.Request): Response {
        val startGeneration = authStateManager.currentSessionGeneration
        val initialAppAuth = authStateManager.currentAppAuthSnapshot()
        if (initialAppAuth.state.isAuthorized) {
            return proceedWithAppAuth(chain, originalRequest, initialAppAuth.sessionId)
        }

        if (authStateManager.currentRestoredSession != null) {
            return proceedWithRestoredSession(chain, originalRequest, startGeneration)
        }

        return chain.proceed(originalRequest)
    }

    private fun proceedWithAppAuth(
        chain: Interceptor.Chain,
        originalRequest: okhttp3.Request,
        startAppAuthSessionId: Long
    ): Response {
        var request = originalRequest
        var newRequest: okhttp3.Request? = null
        var transientRefreshError: Throwable? = null
        var backendMismatch = false

        synchronized(authStateManager.appAuthRefreshLock) {
            if (authStateManager.currentAppAuthSessionId != startAppAuthSessionId) {
                Log.d(TAG, "Skipping stale AppAuth refresh before dispatch due to session replacement or logout")
                return@synchronized
            }

            // If a previous refresh rotated the token but failed to persist, retain that rotated
            // state across backend switches while this AppAuth session remains installed, and retry
            // persisting it before attaching any token or starting another refresh.
            val pendingPair = authStateManager.pendingUnsavedRefreshedAppAuth.get()
            val pendingForSession = if (pendingPair != null && pendingPair.first == startAppAuthSessionId) {
                pendingPair.second
            } else {
                if (pendingPair != null && pendingPair.first != authStateManager.currentAppAuthSessionId) {
                    authStateManager.clearPendingRefreshedAppAuthIfMatches(pendingPair)
                }
                null
            }

            val activeSnapshot: AuthStateManager.AppAuthSnapshot
            if (pendingForSession != null) {
                try {
                    val committed = authStateManager.replaceIfAppAuthSessionMatchesSnapshot(
                        startAppAuthSessionId,
                        pendingForSession
                    )
                    if (committed == null) {
                        authStateManager.clearPendingRefreshedAppAuthIfMatches(pendingPair!!)
                        return@synchronized
                    }
                    authStateManager.clearPendingRefreshedAppAuthIfMatches(pendingPair!!)
                    activeSnapshot = committed
                } catch (persistEx: IllegalStateException) {
                    Log.e(TAG, "Retry persisting previously rotated AppAuth state failed", persistEx)
                    transientRefreshError = persistEx
                    return@synchronized
                }
            } else {
                val snapshot = authStateManager.currentAppAuthSnapshot()
                if (snapshot.sessionId != startAppAuthSessionId) {
                    Log.d(TAG, "Skipping stale AppAuth request due to concurrent session replacement")
                    return@synchronized
                }
                activeSnapshot = snapshot
            }

            val baseState = activeSnapshot.state
            if (!baseState.isAuthorized) {
                return@synchronized
            }

            // Strictly bind the AppAuth bearer token to the resolved request destination URL using
            // the exact atomic snapshot that supplied the token; treat null/mismatch as fail-closed.
            if (!RestoredSession.matchesRequestUrl(activeSnapshot.boundBackendUrl, originalRequest.url)) {
                Log.w(TAG, "Refusing to attach AppAuth bearer token: request target URL does not match session backend")
                backendMismatch = true
                return@synchronized
            }

            val existingAccessToken = baseState.accessToken
            if (!baseState.needsTokenRefresh && !existingAccessToken.isNullOrBlank()) {
                newRequest = originalRequest.newBuilder()
                    .header("Authorization", "Bearer $existingAccessToken")
                    .build()
                return@synchronized
            }

            // Refresh against a detached clone so neither a failed save nor an OAuth error can
            // mutate the shared cached AuthState before durable persistence succeeds.
            val workingCopy = net.openid.appauth.AuthState.jsonDeserialize(baseState.jsonSerializeString())
            val latch = CountDownLatch(1)
            val authService = AuthorizationService(context, appAuthConfiguration)
            try {
                workingCopy.performActionWithFreshTokens(authService) { accessToken, _, ex ->
                    try {
                        if (ex != null) {
                            Log.e(TAG, "Token refresh failed. Type: ${ex.type}, Code: ${ex.code}, Error: ${ex.error}, Description: ${ex.errorDescription}", ex)
                            if (isSessionExpiredAuthError(ex)) {
                                expireAppAuthSessionIfMatches(startAppAuthSessionId)
                            } else {
                                transientRefreshError = ex
                            }
                        } else if (accessToken != null) {
                            try {
                                val refreshedSnapshot = authStateManager.replaceIfAppAuthSessionMatchesSnapshot(
                                    startAppAuthSessionId,
                                    workingCopy
                                )
                                if (refreshedSnapshot != null) {
                                    if (!RestoredSession.matchesRequestUrl(refreshedSnapshot.boundBackendUrl, originalRequest.url)) {
                                        Log.w(TAG, "Refusing to attach refreshed AppAuth bearer token: request target URL does not match session backend")
                                        backendMismatch = true
                                    } else {
                                        Log.d(TAG, "Fresh token obtained: ${accessToken.take(10)}...")
                                        newRequest = originalRequest.newBuilder()
                                            .header("Authorization", "Bearer $accessToken")
                                            .build()
                                    }
                                } else {
                                    Log.d(TAG, "Discarding stale AppAuth token refresh due to AppAuth session change")
                                }
                            } catch (persistEx: IllegalStateException) {
                                // Retain the rotated AuthState scoped to this installed AppAuth session
                                // so the next request retries saving it instead of resending a spent token.
                                authStateManager.retainPendingRefreshedAppAuth(startAppAuthSessionId, workingCopy)
                                Log.e(TAG, "Failed to securely persist refreshed AppAuth state", persistEx)
                                transientRefreshError = persistEx
                            }
                        } else {
                            Log.w(TAG, "No access token and no exception.")
                        }
                    } finally {
                        latch.countDown()
                    }
                }
                latch.await()
            } finally {
                authService.dispose()
            }
        }

        if (backendMismatch) {
            throw IOException("AppAuth session backend does not match request target URL")
        }

        transientRefreshError?.let { error ->
            throw IOException("Token refresh failed", error)
        }

        newRequest?.let { request = it }
        return chain.proceed(request)
    }

    private fun proceedWithRestoredSession(
        chain: Interceptor.Chain,
        originalRequest: okhttp3.Request,
        startGeneration: Long
    ): Response {
        val initialResult = restoredSessionRefresher.ensureFreshAccessToken(
            forceRefresh = false,
            expectedGeneration = startGeneration
        )
        val initialSuccess = when (initialResult) {
            is RestoredSessionRefresher.RefreshResult.Success -> initialResult
            is RestoredSessionRefresher.RefreshResult.SessionExpired -> {
                expireSessionIfGenerationMatches(initialResult.generation)
                return chain.proceed(originalRequest)
            }
            is RestoredSessionRefresher.RefreshResult.StaleSession -> {
                return chain.proceed(originalRequest)
            }
            is RestoredSessionRefresher.RefreshResult.TransientError -> {
                throw IOException("Restored session token refresh failed due to connectivity error", initialResult.cause)
            }
        }

        // Bind the restored bearer strictly to the backend URL that DynamicBaseUrlInterceptor
        // resolved for this request so a concurrent settings switch can never leak a token to
        // another backend. Fail closed on mismatch instead of forwarding to the wrong backend.
        if (!initialSuccess.session.matchesRequestUrl(originalRequest.url)) {
            Log.w(TAG, "Refusing to attach restored bearer token: request target URL does not match session backend")
            throw IOException("Restored session backend does not match request target URL")
        }

        val authenticatedRequest = originalRequest.newBuilder()
            .header("Authorization", "Bearer ${initialSuccess.session.accessToken}")
            .build()
        val response = chain.proceed(authenticatedRequest)

        if (response.code == 401) {
            response.close()
            when (
                val retry = restoredSessionRefresher.ensureFreshAccessToken(
                    forceRefresh = true,
                    expectedGeneration = initialSuccess.generation
                )
            ) {
                is RestoredSessionRefresher.RefreshResult.Success -> {
                    if (!retry.session.matchesRequestUrl(originalRequest.url)) {
                        Log.w(TAG, "Refusing to attach retried restored bearer token: request target URL does not match session backend")
                        throw IOException("Restored session backend does not match retry request target URL")
                    }
                    val retriedRequest = originalRequest.newBuilder()
                        .header("Authorization", "Bearer ${retry.session.accessToken}")
                        .build()
                    val retriedResponse = chain.proceed(retriedRequest)
                    if (retriedResponse.code == 401) {
                        expireSessionIfGenerationMatches(initialSuccess.generation)
                    }
                    return retriedResponse
                }
                is RestoredSessionRefresher.RefreshResult.SessionExpired -> {
                    expireSessionIfGenerationMatches(initialSuccess.generation)
                    return chain.proceed(originalRequest)
                }
                is RestoredSessionRefresher.RefreshResult.StaleSession -> {
                    return chain.proceed(originalRequest)
                }
                is RestoredSessionRefresher.RefreshResult.TransientError -> {
                    throw IOException("Restored session retry refresh failed", retry.cause)
                }
            }
        }

        return response
    }

    private fun expireSessionIfGenerationMatches(expectedGeneration: Long) {
        val expiredGeneration = authStateManager.clearAuthStateIfGenerationMatches(expectedGeneration)
        if (expiredGeneration != null) {
            runBlocking {
                sessionNotifier.notifySessionExpired(expiredGeneration)
            }
        }
    }

    private fun expireAppAuthSessionIfMatches(expectedAppAuthSessionId: Long) {
        val expiredGeneration = authStateManager.clearAuthStateIfAppAuthSessionMatches(expectedAppAuthSessionId)
        if (expiredGeneration != null) {
            runBlocking {
                sessionNotifier.notifySessionExpired(expiredGeneration)
            }
        }
    }

    companion object {
        private const val TAG = "AuthInterceptor"
    }
}
