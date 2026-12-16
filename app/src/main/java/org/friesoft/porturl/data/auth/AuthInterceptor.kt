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
        val authState = authStateManager.current
        if (authState.isAuthorized) {
            return proceedWithAppAuth(chain, originalRequest, authState, startGeneration)
        }

        if (authStateManager.currentRestoredSession != null) {
            return proceedWithRestoredSession(chain, originalRequest, startGeneration)
        }

        return chain.proceed(originalRequest)
    }

    private fun proceedWithAppAuth(
        chain: Interceptor.Chain,
        originalRequest: okhttp3.Request,
        authState: net.openid.appauth.AuthState,
        startGeneration: Long
    ): Response {
        var request = originalRequest
        var newRequest: okhttp3.Request? = null
        var transientRefreshError: Throwable? = null

        synchronized(authStateManager.appAuthRefreshLock) {
            if (authStateManager.currentSessionGeneration != startGeneration) {
                Log.d(TAG, "Skipping stale AppAuth refresh before dispatch due to generation change")
                return@synchronized
            }

            // If a previous refresh rotated the token but failed to persist, retain that rotated
            // state and retry persisting it before attaching any token or starting another refresh.
            val pendingPair = authStateManager.pendingUnsavedRefreshedAppAuth.get()
            val pendingForGeneration = if (pendingPair != null && pendingPair.first == startGeneration) {
                pendingPair.second
            } else {
                if (pendingPair != null) {
                    authStateManager.pendingUnsavedRefreshedAppAuth.compareAndSet(pendingPair, null)
                }
                null
            }

            val baseState: net.openid.appauth.AuthState
            if (pendingForGeneration != null) {
                try {
                    if (!authStateManager.replaceIfGenerationMatches(startGeneration, pendingForGeneration)) {
                        authStateManager.pendingUnsavedRefreshedAppAuth.set(null)
                        return@synchronized
                    }
                    authStateManager.pendingUnsavedRefreshedAppAuth.set(null)
                    baseState = pendingForGeneration
                } catch (persistEx: IllegalStateException) {
                    Log.e(TAG, "Retry persisting previously rotated AppAuth state failed", persistEx)
                    transientRefreshError = persistEx
                    return@synchronized
                }
            } else {
                baseState = authStateManager.current
            }

            if (!baseState.isAuthorized) {
                return@synchronized
            }
            val existingAccessToken = baseState.accessToken
            if (!baseState.needsTokenRefresh && !existingAccessToken.isNullOrBlank()) {
                newRequest = chain.request().newBuilder()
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
                                authStateManager.pendingUnsavedRefreshedAppAuth.set(null)
                                expireSessionIfGenerationMatches(startGeneration)
                            } else {
                                transientRefreshError = ex
                            }
                        } else if (accessToken != null) {
                            try {
                                if (authStateManager.replaceIfGenerationMatches(startGeneration, workingCopy)) {
                                    authStateManager.pendingUnsavedRefreshedAppAuth.set(null)
                                    Log.d(TAG, "Fresh token obtained: ${accessToken.take(10)}...")
                                    newRequest = chain.request().newBuilder()
                                        .header("Authorization", "Bearer $accessToken")
                                        .build()
                                } else {
                                    authStateManager.pendingUnsavedRefreshedAppAuth.set(null)
                                    Log.d(TAG, "Discarding stale AppAuth token refresh due to session generation change")
                                }
                            } catch (persistEx: IllegalStateException) {
                                // Retain the rotated AuthState so the next request retries saving it
                                // instead of sending an unsaved token or reusing a rotated refresh token.
                                authStateManager.pendingUnsavedRefreshedAppAuth.set(startGeneration to workingCopy)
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

    companion object {
        private const val TAG = "AuthInterceptor"
    }
}
