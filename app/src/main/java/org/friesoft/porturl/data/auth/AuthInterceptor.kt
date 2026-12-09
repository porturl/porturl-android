package org.friesoft.porturl.data.auth

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.runBlocking
import net.openid.appauth.AppAuthConfiguration
import net.openid.appauth.AuthorizationService
import okhttp3.Interceptor
import okhttp3.Response
import java.util.concurrent.CountDownLatch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * An OkHttp Interceptor that adds the Authorization header with a valid bearer token to API requests.
 *
 * This interceptor is responsible for:
 * 1. Retrieving the current authentication state.
 * 2. If authenticated, using AppAuth's `performActionWithFreshTokens` to ensure the access
 * token is not expired. This will automatically refresh the token if necessary.
 * 3. Adding the fresh token to the request's `Authorization` header.
 * 4. Handling the asynchronous nature of token refresh within a synchronous interceptor chain
 * using a CountDownLatch.
 */
@Singleton
class AuthInterceptor @Inject constructor(
    private val authStateManager: AuthStateManager,
    private val sessionNotifier: SessionExpiredNotifier,
    @param:ApplicationContext private val context: Context,
    private val appAuthConfiguration: AppAuthConfiguration
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        var request = chain.request()
        var attempt = 0
        var response: Response? = null
        var lastException: java.io.IOException? = null

        while (attempt < 3) {
            try {
                response = proceedWithAuth(chain, request)
                return response
            } catch (e: java.io.IOException) {
                lastException = e
                if (e is java.net.UnknownHostException || e is java.net.SocketTimeoutException) {
                    Log.w("AuthInterceptor", "Network error on attempt ${attempt + 1}: ${e.message}. Retrying...")
                    attempt++
                    if (attempt < 3) {
                        Thread.sleep(500L * attempt) // Exponential backoff
                        continue
                    }
                }
                throw e
            }
        }
        throw lastException ?: java.io.IOException("Unknown network error after retries")
    }

    private fun proceedWithAuth(chain: Interceptor.Chain, originalRequest: okhttp3.Request): Response {
        val authState = authStateManager.current
        var request = originalRequest

        if (authState.isAuthorized) {
            val latch = CountDownLatch(1)
            var newRequest: okhttp3.Request? = null
            var transientRefreshError: Throwable? = null
            val authService = AuthorizationService(context, appAuthConfiguration)

            try {
                authState.performActionWithFreshTokens(authService) { accessToken, _, ex ->
                    try {
                        if (ex != null) {
                            Log.e("AuthInterceptor", "Token refresh failed. Type: ${ex.type}, Code: ${ex.code}, Error: ${ex.error}, Description: ${ex.errorDescription}", ex)
                            if (isSessionExpiredAuthError(ex)) {
                                runBlocking {
                                    authStateManager.clearAuthState()
                                    sessionNotifier.notifySessionExpired()
                                }
                            } else {
                                transientRefreshError = ex
                            }
                        } else if (accessToken != null) {
                            Log.d("AuthInterceptor", "Fresh token obtained: ${accessToken.take(10)}...")
                            newRequest = chain.request().newBuilder()
                                .header("Authorization", "Bearer $accessToken")
                                .build()
                            authStateManager.replace(authState)
                        } else {
                            Log.w("AuthInterceptor", "No access token and no exception.")
                        }
                    } finally {
                        latch.countDown()
                    }
                }
                latch.await()
            } finally {
                authService.dispose()
            }

            transientRefreshError?.let { error ->
                throw java.io.IOException("Token refresh failed due to connectivity error", error)
            }

            newRequest?.let { request = it }
        }

        return chain.proceed(request)
    }
}
