package org.friesoft.porturl.data.auth

import android.content.Context
import android.content.Intent
import androidx.activity.result.ActivityResultLauncher
import androidx.core.net.toUri
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import net.openid.appauth.AppAuthConfiguration
import net.openid.appauth.AuthorizationRequest
import net.openid.appauth.AuthorizationResponse
import net.openid.appauth.AuthorizationService
import net.openid.appauth.AuthorizationServiceConfiguration
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthState
import net.openid.appauth.EndSessionRequest
import net.openid.appauth.ResponseTypeValues
import net.openid.appauth.TokenResponse
import net.openid.appauth.connectivity.ConnectionBuilder
import org.friesoft.porturl.data.demo.DemoModeManager
import org.friesoft.porturl.data.repository.ConfigRepository
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Manages the OAuth 2.0 authorization flow using the AppAuth library.
 */
@Singleton
class AuthService @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val configRepository: ConfigRepository,
    private val sessionExpiredNotifier: SessionExpiredNotifier,
    private val authStateManager: AuthStateManager,
    private val restoredSessionRefresher: RestoredSessionRefresher,
    private val appAuthConfiguration: AppAuthConfiguration,
    private val connectionBuilder: ConnectionBuilder,
    private val demoModeManager: DemoModeManager,
    @param:Named("io_dispatcher") private val ioDispatcher: CoroutineDispatcher
) {
    private val authService = AuthorizationService(context, appAuthConfiguration)

    private suspend fun getAuthServiceConfig(): AuthorizationServiceConfiguration {
        val issuerUri = configRepository.getIssuerUri().toUri()
        android.util.Log.d("AuthService", "Fetching OIDC config from $issuerUri using $connectionBuilder")
        return suspendCancellableCoroutine { continuation ->
            AuthorizationServiceConfiguration.fetchFromIssuer(
                issuerUri,
                { config, ex ->
                    if (config != null) {
                        continuation.resume(config)
                    } else {
                        continuation.resumeWithException(
                            ex ?: RuntimeException("Failed to fetch OIDC configuration.")
                        )
                    }
                },
                connectionBuilder
            )
        }
    }

    suspend fun performAuthorizationRequest(launcher: ActivityResultLauncher<Intent>) {
        val config = getAuthServiceConfig()
        val authRequest = AuthorizationRequest.Builder(
            config,
            "porturl-android",
            ResponseTypeValues.CODE,
            "org.friesoft.porturl:/oauth2redirect".toUri()
        ).setScope("openid profile email offline_access")
            .build()

        val authIntent = authService.getAuthorizationRequestIntent(authRequest)
        launcher.launch(authIntent)
    }

    suspend fun handleAuthorizationResponse(intent: Intent): AuthState {
        val resp = AuthorizationResponse.fromIntent(intent)
        val authEx = AuthorizationException.fromIntent(intent)
        val authState = AuthState(resp, authEx)

        if (resp != null) {
            try {
                // This suspendCoroutine will now throw an exception on failure
                val tokenResponse = suspendCancellableCoroutine { continuation ->
                    authService.performTokenRequest(resp.createTokenExchangeRequest()) { response, tokenEx ->
                        when {
                            response != null -> continuation.resume(response)
                            tokenEx != null -> continuation.resumeWithException(tokenEx)
                            else -> continuation.resumeWithException(RuntimeException("Unknown token request error"))
                        }
                    }
                }
                // If the token exchange was successful, update the state with the new tokens
                authState.update(tokenResponse, null)
                android.util.Log.d("AuthService", "Token exchange successful. Access Token: ${tokenResponse.accessToken?.take(10)}..., Refresh Token present: ${tokenResponse.refreshToken != null}")
            } catch (tokenEx: AuthorizationException) {
                android.util.Log.e("AuthService", "Token exchange failed", tokenEx)
                // If the token exchange failed, update the state with that specific exception
                // We explicitly cast null to TokenResponse? to resolve the compiler ambiguity.
                authState.update(null as TokenResponse?, tokenEx)
            }
        }
        return authState
    }

    /**
     * Creates and launches an intent to log the user out of the Keycloak session.
     */
    suspend fun performEndSessionRequest(idToken: String, launcher: ActivityResultLauncher<Intent>) {
        val config = getAuthServiceConfig()
        // The postLogoutRedirectUri tells Keycloak where to redirect after logout.
        // It must be a valid redirect URI configured in your Keycloak client.
        val endSessionRequest = EndSessionRequest.Builder(config)
            .setIdTokenHint(idToken)
            .setPostLogoutRedirectUri("org.friesoft.porturl:/oauth2redirect".toUri())
            .build()

        val endSessionIntent = authService.getEndSessionRequestIntent(endSessionRequest)
        launcher.launch(endSessionIntent)
    }

    /**
     * Explicitly requests a new access token using the refresh token,
     * bypassing AppAuth's automatic expiration check.
     */
    suspend fun forceTokenRefresh() {
        if (demoModeManager.isDemoMode.value) {
            return
        }

        val startGeneration = authStateManager.currentSessionGeneration
        val state = authStateManager.current
        if (!state.isAuthorized && authStateManager.currentRestoredSession != null) {
            val result = withContext(ioDispatcher) {
                restoredSessionRefresher.ensureFreshAccessToken(
                    forceRefresh = true,
                    expectedGeneration = startGeneration
                )
            }
            when (result) {
                is RestoredSessionRefresher.RefreshResult.Success -> return
                is RestoredSessionRefresher.RefreshResult.StaleSession -> return
                is RestoredSessionRefresher.RefreshResult.SessionExpired -> {
                    val expiredGeneration = authStateManager.clearAuthStateIfGenerationMatches(result.generation)
                    if (expiredGeneration != null) {
                        sessionExpiredNotifier.notifySessionExpired(expiredGeneration)
                    }
                    return
                }
                is RestoredSessionRefresher.RefreshResult.TransientError -> throw result.cause
            }
        }

        val refreshToken = state.refreshToken

        if (refreshToken == null) {
            android.util.Log.w("AuthService", "No refresh token available for forced refresh")
            val expiredGeneration = authStateManager.clearAuthStateIfGenerationMatches(startGeneration)
            if (expiredGeneration != null) {
                sessionExpiredNotifier.notifySessionExpired(expiredGeneration)
            }
            return
        }

        try {
            val tokenResponse = suspendCancellableCoroutine { continuation ->
                val request = state.createTokenRefreshRequest()
                authService.performTokenRequest(request) { response, ex ->
                    when {
                        response != null -> continuation.resume(response)
                        ex != null -> continuation.resumeWithException(ex)
                        else -> continuation.resumeWithException(RuntimeException("Unknown refresh error"))
                    }
                }
            }
            state.update(tokenResponse, null)
            if (authStateManager.replaceIfGenerationMatches(startGeneration, state)) {
                android.util.Log.d("AuthService", "Forced token refresh successful")
            } else {
                android.util.Log.d("AuthService", "Discarding stale forced token refresh due to generation change")
            }
        } catch (ex: kotlinx.coroutines.CancellationException) {
            throw ex
        } catch (ex: Exception) {
            android.util.Log.e("AuthService", "Forced token refresh failed", ex)
            if (isSessionExpiredAuthError(ex)) {
                val expiredGeneration = authStateManager.clearAuthStateIfGenerationMatches(startGeneration)
                if (expiredGeneration != null) {
                    sessionExpiredNotifier.notifySessionExpired(expiredGeneration)
                }
            } else {
                throw ex
            }
        }
    }

}

