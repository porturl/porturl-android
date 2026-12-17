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
import androidx.credentials.exceptions.ClearCredentialProviderConfigurationException
import androidx.credentials.exceptions.ClearCredentialUnsupportedException
import androidx.credentials.exceptions.CreateCredentialProviderConfigurationException
import androidx.credentials.exceptions.CreateCredentialUnsupportedException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import androidx.credentials.exceptions.restorecredential.CreateRestoreCredentialDomException
import androidx.credentials.exceptions.restorecredential.E2eeUnavailableException
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import net.openid.appauth.AppAuthConfiguration
import net.openid.appauth.AuthorizationService
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.friesoft.porturl.client.api.RestoreCredentialApi
import org.friesoft.porturl.client.model.RestoreCredentialAuthenticationRequest
import org.friesoft.porturl.client.model.RestoreCredentialOptionsResponse
import org.friesoft.porturl.client.model.RestoreCredentialRegistrationRequest
import org.friesoft.porturl.client.model.RestoreCredentialRevokeRequest
import org.friesoft.porturl.client.model.RestoredSessionResponse
import org.friesoft.porturl.data.repository.SettingsRepository
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Url
import java.io.File
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Named
import javax.inject.Singleton

/**
 * Retrofit endpoints for restore-credential authentication and revocation pinned to an explicit
 * issuing backend URL on the unauthenticated no-redirect client, so [DynamicBaseUrlInterceptor]
 * never rewrites the destination, [AuthInterceptor] can never substitute a replacement session's
 * bearer token, and HTTP redirects cannot carry assertions, refresh tokens, or bound bearers to
 * another origin.
 */
interface PinnedRestoreRevokeApi {
    @POST
    suspend fun getRestoreCredentialAuthenticationOptions(
        @Url fullUrl: String
    ): Response<RestoreCredentialOptionsResponse>

    @POST
    suspend fun verifyRestoreCredentialAuthentication(
        @Url fullUrl: String,
        @Body request: RestoreCredentialAuthenticationRequest
    ): Response<RestoredSessionResponse>

    @POST
    suspend fun revokeRestoreCredential(
        @Url fullUrl: String,
        @Body request: RestoreCredentialRevokeRequest,
        @Header("Authorization") authorization: String? = null
    ): Response<Unit>
}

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
    private val pinnedRevokeApi: PinnedRestoreRevokeApi,
    private val authStateManager: AuthStateManager,
    private val settingsRepository: SettingsRepository,
    private val appAuthConfiguration: AppAuthConfiguration,
    private val json: Json,
    @param:Named("io_dispatcher") private val ioDispatcher: CoroutineDispatcher
) {
    private val credentialManager: CredentialManager by lazy { CredentialManager.create(context) }
    private val authorizationService: AuthorizationService by lazy {
        AuthorizationService(context, appAuthConfiguration)
    }
    private val revocationDrainScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val operationMutex = Mutex()
    private val perBackendRevocationMutexes = ConcurrentHashMap<String, Mutex>()
    private val logoutInProgressCount = AtomicInteger(0)

    private fun revocationMutexForBackend(backendUrl: String): Mutex =
        perBackendRevocationMutexes.computeIfAbsent(RestoredSession.normalizeBackendUrl(backendUrl)) { Mutex() }

    init {
        revocationDrainScope.launch {
            authStateManager.revocationEnqueuedSignals.collect {
                runCatching {
                    flushPendingBackendRevocations()
                }.onFailure { e ->
                    if (e is CancellationException) throw e
                    Log.w(TAG, "Background revocation drain failed", e)
                }
            }
        }
    }

    val isLogoutInProgress: Boolean
        get() = logoutInProgressCount.get() > 0

    fun beginLogout() {
        logoutInProgressCount.incrementAndGet()
    }

    fun endLogout() {
        logoutInProgressCount.updateAndGet { current -> maxOf(0, current - 1) }
    }

    @Serializable
    internal data class LocalSyncMarker(
        val credentialId: String,
        val backendUrl: String,
        val accountSubject: String = ""
    ) {
        fun matches(normalizedBackendUrl: String, currentAccountSubject: String): Boolean {
            if (RestoredSession.normalizeBackendUrl(backendUrl) != normalizedBackendUrl) {
                return false
            }
            if (currentAccountSubject.isBlank() || accountSubject.isBlank()) {
                return false
            }
            return accountSubject == currentAccountSubject
        }
    }

    private fun markerFile(): File = File(context.noBackupFilesDir, MARKER_FILE_NAME)

    internal fun readLocalMarker(): LocalSyncMarker? {
        val file = markerFile()
        if (!file.exists()) return null
        return runCatching {
            json.decodeFromString<LocalSyncMarker>(file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    internal fun writeLocalMarker(marker: LocalSyncMarker): Boolean {
        return runCatching {
            val file = markerFile()
            file.parentFile?.mkdirs()
            file.writeText(json.encodeToString(marker), Charsets.UTF_8)
            true
        }.getOrElse { e ->
            Log.w(TAG, "Failed to persist restore credential sync marker", e)
            false
        }
    }

    internal fun deleteLocalMarker() {
        try {
            val file = markerFile()
            if (file.exists() && !file.delete()) {
                Log.w(TAG, "Failed to delete restore credential sync marker at ${file.absolutePath}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to delete restore credential sync marker", e)
        }
    }

    private fun extractSubjectFromAuthState(state: net.openid.appauth.AuthState): String {
        return state.parsedIdToken?.subject
            ?: extractSubjectFromJwt(state.idToken)
            ?: extractSubjectFromJwt(state.accessToken)
            ?: ""
    }

    private fun currentKeycloakAccountSubject(): String =
        extractSubjectFromAuthState(authStateManager.current)

    /**
     * Ensures a restore credential has been created on this device for the current signed-in user
     * and backend URL. Safe to invoke on sign-in and on startup for already-signed-in users.
     */
    suspend fun ensureRestoreCredentialCreated(): Boolean = withContext(ioDispatcher) {
        operationMutex.withLock {
            if (isLogoutInProgress || !authStateManager.current.isAuthorized) {
                return@withLock false
            }
            val startGeneration = authStateManager.currentSessionGeneration
            val startPendingClearToken = authStateManager.currentPendingRestoreClearToken
            val normalizedBackendUrl = readCurrentNormalizedBackendUrlOrNull() ?: return@withLock false
            if (authStateManager.currentAuthStateBackendUrl != normalizedBackendUrl) {
                Log.i(TAG, "Skipping restore credential backfill: AppAuth session is not bound to current backend")
                return@withLock false
            }
            val accountSubject = currentKeycloakAccountSubject()
            val hasPendingClear = authStateManager.hasPendingRestoreCredentialClear()
            val existingMarker = readLocalMarker()
            if (!hasPendingClear && existingMarker != null && existingMarker.matches(normalizedBackendUrl, accountSubject)) {
                return@withLock true
            }
            if (existingMarker != null && !enqueueMarkerRevocationIfPresent(existingMarker)) {
                Log.w(TAG, "Deferring restore credential enrollment: failed to enqueue revocation for displaced marker")
                return@withLock false
            }
            createAndSyncRestoreCredential(
                normalizedBackendUrl = normalizedBackendUrl,
                accountSubject = accountSubject,
                startGeneration = startGeneration,
                startPendingClearToken = startPendingClearToken
            )
        }
    }

    private suspend fun createAndSyncRestoreCredential(
        normalizedBackendUrl: String,
        accountSubject: String,
        startGeneration: Long,
        startPendingClearToken: Long
    ): Boolean {
        return try {
            val requestJson = fetchRegistrationOptionsJson() ?: return false
            if (isRegistrationAborted(startGeneration, accountSubject, normalizedBackendUrl)) return false
            val registrationResponseJson = createDeviceRestoreCredential(requestJson) ?: return false
            if (isRegistrationAborted(startGeneration, accountSubject, normalizedBackendUrl)) return false
            verifyAndRecordRegistration(
                registrationResponseJson = registrationResponseJson,
                normalizedBackendUrl = normalizedBackendUrl,
                accountSubject = accountSubject,
                startGeneration = startGeneration,
                startPendingClearToken = startPendingClearToken
            )
        } catch (e: CancellationException) {
            throw e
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

    private fun isRegistrationAborted(
        startGeneration: Long,
        accountSubject: String,
        normalizedBackendUrl: String
    ): Boolean {
        if (isLogoutInProgress
            || !authStateManager.current.isAuthorized
            || authStateManager.currentSessionGeneration != startGeneration
            || authStateManager.currentAuthStateBackendUrl != normalizedBackendUrl
            || currentKeycloakAccountSubject() != accountSubject
        ) {
            Log.d(TAG, "Aborting restore credential registration due to logout, backend mismatch, or account change")
            return true
        }
        return false
    }

    private suspend fun fetchRegistrationOptionsJson(): String? {
        val optionsResponse = authenticatedApi.getRestoreCredentialRegistrationOptions()
        if (!optionsResponse.isSuccessful) {
            Log.w(TAG, "Registration options request failed: HTTP ${optionsResponse.code()}")
            return null
        }
        val requestJson = optionsResponse.body()?.optionsJson
        if (requestJson.isNullOrBlank()) {
            Log.w(TAG, "Registration options JSON was empty")
            return null
        }
        return requestJson
    }

    private suspend fun createDeviceRestoreCredential(requestJson: String): String? {
        val createResponse = try {
            credentialManager.createCredential(
                context = context,
                request = CreateRestoreCredentialRequest(
                    requestJson = requestJson,
                    isCloudBackupEnabled = true
                )
            )
        } catch (_: E2eeUnavailableException) {
            Log.i(TAG, "Cloud E2EE unavailable; retrying restore key creation for local D2D transfer only")
            credentialManager.createCredential(
                context = context,
                request = CreateRestoreCredentialRequest(
                    requestJson = requestJson,
                    isCloudBackupEnabled = false
                )
            )
        }
        val responseJson = (createResponse as? CreateRestoreCredentialResponse)?.responseJson
        if (responseJson.isNullOrBlank()) {
            Log.w(TAG, "CreateRestoreCredentialResponse did not contain responseJson")
            return null
        }
        return responseJson
    }

    private suspend fun verifyAndRecordRegistration(
        registrationResponseJson: String,
        normalizedBackendUrl: String,
        accountSubject: String,
        startGeneration: Long,
        startPendingClearToken: Long
    ): Boolean = withContext(kotlinx.coroutines.NonCancellable) {
        // Run registration verification & outcome recording non-cancellably so logout cancelling
        // restoreBackfillJob cannot sever delivery of a committed credentialId before we record
        // or reconcile it.
        val verifyResponse = authenticatedApi.verifyRestoreCredentialRegistration(
            RestoreCredentialRegistrationRequest(registrationResponseJson = registrationResponseJson)
        )
        if (!verifyResponse.isSuccessful) {
            Log.w(TAG, "Registration verify failed: HTTP ${verifyResponse.code()}")
            return@withContext false
        }
        val credentialId = verifyResponse.body()?.credentialId
        if (credentialId.isNullOrBlank()) {
            return@withContext false
        }
        if (isRegistrationAborted(startGeneration, accountSubject, normalizedBackendUrl)) {
            // The issuer already persisted this credential before logout/account-switch won the race;
            // queue issuer-side revocation and clear the newly created local provider key so it is
            // reconciled rather than left orphaned on the backend.
            val enqueued = authStateManager.enqueuePendingBackendRevocation(
                PendingBackendRevocation(
                    credentialId = credentialId,
                    refreshToken = null,
                    backendUrl = normalizedBackendUrl,
                    accountSubject = accountSubject,
                    requiresAuth = true
                )
            )
            val cleared = performDualClear()
            if (!cleared || !enqueued) {
                authStateManager.markPendingRestoreCredentialClear()
            }
            return@withContext false
        }
        val markerPersisted = writeLocalMarker(
            LocalSyncMarker(
                credentialId = credentialId,
                backendUrl = normalizedBackendUrl,
                accountSubject = accountSubject
            )
        )
        if (!markerPersisted) {
            // Without a durable local sync marker, AppAuth logout would have no credentialId to
            // revoke; treat enrollment as incomplete, queue issuer revocation, and clear the key.
            val enqueued = authStateManager.enqueuePendingBackendRevocation(
                PendingBackendRevocation(
                    credentialId = credentialId,
                    refreshToken = null,
                    backendUrl = normalizedBackendUrl,
                    accountSubject = accountSubject,
                    requiresAuth = true
                )
            )
            val cleared = performDualClear()
            if (!cleared || !enqueued) {
                authStateManager.markPendingRestoreCredentialClear()
            }
            return@withContext false
        }
        // Creating and registering a fresh restore key replaces any prior provider key slot,
        // but only clear a pending-clear flag that predated this enrollment (never a newer logout).
        if (!isLogoutInProgress) {
            authStateManager.clearPendingRestoreCredentialClearIfTokenMatches(startPendingClearToken)
        }
        Log.i(TAG, "Created and synced Restore Credential for backend $normalizedBackendUrl")
        true
    }

    /**
     * Completes an interrupted local/provider sign-out on startup using marker-first recovery so
     * any surviving sync marker or persisted restored session has its issuer-side revocation
     * durably enqueued BEFORE the local provider key and marker are removed.
     */
    suspend fun recoverPendingClearOnStartup(): Boolean = withContext(ioDispatcher) {
        operationMutex.withLock {
            recoverPendingClearLocked()
        }
    }

    private suspend fun recoverPendingClearLocked(): Boolean {
        val localCleared = authStateManager.retryPendingLocalAuthClearIfNeeded()
        val clearToken = authStateManager.currentPendingRestoreClearToken
        val markerEnqueued = enqueueMarkerRevocationIfPresent(readLocalMarker())
        val cleared = performDualClear()
        val fullyRecovered = localCleared
            && cleared
            && markerEnqueued
            && !authStateManager.hasUnpersistedRevocations()
        if (fullyRecovered && !isLogoutInProgress) {
            deleteLocalMarker()
            authStateManager.clearPendingRestoreCredentialClearIfTokenMatches(clearToken)
        }
        return fullyRecovered
    }

    /**
     * Attempts silent sign-in using a transferred Restore Credential.
     * Shared across Tier 1 ([org.friesoft.porturl.data.backup.PortUrlBackupAgent.onRestoreFinished])
     * and Tier 2 foreground fallback ([org.friesoft.porturl.viewmodels.AuthViewModel]).
     *
     * Captures [AuthStateManager.currentSessionGeneration] synchronously at entry so any logout,
     * login, or backend switch that occurs before the lock is acquired aborts silent sign-in.
     *
     * @return true if the user now has an active authenticated session, false otherwise.
     */
    suspend fun attemptRestoreSignIn(): Boolean {
        val startGeneration = authStateManager.currentSessionGeneration
        if (isLogoutInProgress) {
            return false
        }
        return withContext(ioDispatcher) {
            operationMutex.withLock {
                if (isLogoutInProgress || authStateManager.currentSessionGeneration != startGeneration) {
                    return@withLock false
                }
                when (authStateManager.getPendingRestoreCredentialClearStatus()) {
                    AuthStateManager.PendingRestoreClearStatus.CONFIRMED_PENDING -> {
                        Log.i(TAG, "Confirmed pending restore credential clear detected; retrying marker-first recovery and refusing silent sign-in")
                        recoverPendingClearLocked()
                        return@withLock false
                    }
                    AuthStateManager.PendingRestoreClearStatus.READ_FAILED -> {
                        Log.w(TAG, "Unable to read pending restore credential clear flag; deferring silent sign-in without deleting transferred key")
                        return@withLock false
                    }
                    AuthStateManager.PendingRestoreClearStatus.NOT_PENDING -> Unit
                }
                if (authStateManager.isAuthenticated) {
                    return@withLock true
                }
                if (!authStateManager.isSecureStorageAvailable) {
                    Log.w(TAG, "Skipping restore credential sign-in: secure storage unavailable")
                    return@withLock false
                }
                val isConfigured = try {
                    settingsRepository.isBackendUrlConfigured.first()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Failed to read backend configured flag", e)
                    return@withLock false
                }
                if (!isConfigured) {
                    Log.d(TAG, "Skipping restore credential sign-in: backend URL not configured")
                    return@withLock false
                }
                val normalizedBackendUrl = readCurrentNormalizedBackendUrlOrNull() ?: return@withLock false
                if (authStateManager.hasPendingRevocationForBackend(normalizedBackendUrl)) {
                    Log.i(TAG, "Pending revocation exists for backend $normalizedBackendUrl; flushing target backend before silent sign-in")
                    flushPendingBackendRevocationsForBackend(normalizedBackendUrl)
                    if (isLogoutInProgress
                        || authStateManager.currentSessionGeneration != startGeneration
                        || authStateManager.hasPendingRevocationForBackend(normalizedBackendUrl)
                    ) {
                        Log.i(TAG, "Deferring silent restore sign-in while pending revocation for backend $normalizedBackendUrl remains unresolved")
                        return@withLock false
                    }
                }
                executeRestoreSignIn(normalizedBackendUrl, startGeneration)
            }
        }
    }

    /**
     * Flushes ONLY pending issuer-side revocations bound to [targetBackendUrl] using that
     * backend's dedicated mutex, so startup restoration for one backend never waits behind
     * stalled or unrelated revocations targeting another backend.
     */
    private suspend fun flushPendingBackendRevocationsForBackend(targetBackendUrl: String) = withContext(ioDispatcher) {
        val normalizedTarget = RestoredSession.normalizeBackendUrl(targetBackendUrl)
        if (normalizedTarget.isEmpty()) return@withContext
        revocationMutexForBackend(normalizedTarget).withLock {
            val attemptedInCycle = HashSet<PendingBackendRevocation>()
            while (true) {
                val seqBefore = authStateManager.revocationEnqueueSequence.get()
                val pendingForTarget = authStateManager.getPendingBackendRevocations()
                    .filter { RestoredSession.normalizeBackendUrl(it.backendUrl) == normalizedTarget }
                    .filterNot { it in attemptedInCycle }
                if (pendingForTarget.isEmpty()) {
                    if (authStateManager.revocationEnqueueSequence.get() == seqBefore) {
                        return@withLock
                    }
                    continue
                }
                for (entry in pendingForTarget) {
                    attemptedInCycle.add(entry)
                    val outcome = dispatchSinglePendingRevocation(entry)
                    if (outcome == RevokeOutcome.CONFIRMED) {
                        authStateManager.removePendingBackendRevocation(entry)
                    }
                }
                if (authStateManager.revocationEnqueueSequence.get() == seqBefore) {
                    return@withLock
                }
            }
        }
    }

    /**
     * Retries durably queued issuer-side revocations using per-backend mutexes so an unreachable
     * backend never stalls foreground restoration or revocation draining for another backend.
     *
     * Loops when new revocation entries arrive mid-drain without immediately retrying entries that
     * already returned [RevokeOutcome.RETRY_LATER] during the same drain cycle.
     *
     * Authenticated revocations re-verify the active session, original backend binding, account
     * subject, and session generation immediately before each dispatch (refreshing an expired
     * refreshable AppAuth token when needed) and pass that exact session's access token directly
     * on the unauthenticated no-redirect pinned client (bypassing [AuthInterceptor]).
     */
    suspend fun flushPendingBackendRevocations() = withContext(ioDispatcher) {
        val attemptedInCycle = HashSet<PendingBackendRevocation>()
        while (true) {
            val seqBefore = authStateManager.revocationEnqueueSequence.get()
            val pending = authStateManager.getPendingBackendRevocations()
                .filterNot { it in attemptedInCycle }
            if (pending.isEmpty()) {
                if (authStateManager.revocationEnqueueSequence.get() == seqBefore) {
                    return@withContext
                }
                continue
            }
            for (entry in pending) {
                attemptedInCycle.add(entry)
                revocationMutexForBackend(entry.backendUrl).withLock {
                    if (!authStateManager.getPendingBackendRevocations().contains(entry)) {
                        return@withLock
                    }
                    val outcome = dispatchSinglePendingRevocation(entry)
                    if (outcome == RevokeOutcome.CONFIRMED) {
                        authStateManager.removePendingBackendRevocation(entry)
                    }
                }
            }
            if (authStateManager.revocationEnqueueSequence.get() == seqBefore) {
                return@withContext
            }
        }
    }

    private suspend fun dispatchSinglePendingRevocation(entry: PendingBackendRevocation): RevokeOutcome {
        return try {
            if (entry.requiresAuth) {
                dispatchBoundAuthenticatedRevocation(
                    credentialId = entry.credentialId,
                    expectedBackendUrl = entry.backendUrl,
                    expectedAccountSubject = entry.accountSubject,
                    allowDuringLogout = false
                )
            } else {
                revokeOnBackend(
                    credentialId = entry.credentialId,
                    refreshToken = entry.refreshToken,
                    bearerToken = null,
                    issuingBackendUrl = entry.backendUrl.ifBlank { null }
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Unexpected error flushing pending backend revocation; will retry later", e)
            RevokeOutcome.RETRY_LATER
        }
    }

    private suspend fun readCurrentNormalizedBackendUrlOrNull(): String? = try {
        RestoredSession.normalizeBackendUrl(settingsRepository.backendUrl.first())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Failed to read backendUrl from settings", e)
        null
    }

    private fun obtainFreshBoundAccessTokenCoordinated(
        capturedAppAuthSessionId: Long,
        expectedBackendUrl: String,
        expectedAccountSubject: String
    ): String? = synchronized(authStateManager.appAuthRefreshLock) {
        if (authStateManager.currentAppAuthSessionId != capturedAppAuthSessionId) {
            return@synchronized null
        }
        val pendingPair = authStateManager.pendingUnsavedRefreshedAppAuth.get()
        val pendingForSession = if (pendingPair != null && pendingPair.first == capturedAppAuthSessionId) {
            pendingPair.second
        } else {
            if (pendingPair != null && pendingPair.first != authStateManager.currentAppAuthSessionId) {
                authStateManager.clearPendingRefreshedAppAuthIfMatches(pendingPair)
            }
            null
        }
        val baseState = if (pendingForSession != null) {
            val saved = runCatching {
                authStateManager.replaceIfAppAuthSessionMatches(capturedAppAuthSessionId, pendingForSession)
            }.getOrDefault(false)
            if (!saved) {
                return@synchronized null
            }
            authStateManager.clearPendingRefreshedAppAuthIfMatches(pendingPair!!)
            pendingForSession
        } else {
            authStateManager.current
        }
        if (!baseState.isAuthorized
            || authStateManager.currentAuthStateBackendUrl != expectedBackendUrl
            || extractSubjectFromAuthState(baseState) != expectedAccountSubject
        ) {
            return@synchronized null
        }
        val existingAccessToken = baseState.accessToken
        if (!baseState.needsTokenRefresh && !existingAccessToken.isNullOrBlank()) {
            return@synchronized existingAccessToken
        }
        if (baseState.refreshToken.isNullOrBlank()) {
            return@synchronized null
        }
        // Perform the refresh against a detached clone so an OAuth token error or failed
        // persistence can NEVER mutate the shared cached AuthState into an unauthorized state.
        val workingCopy = net.openid.appauth.AuthState.jsonDeserialize(baseState.jsonSerializeString())
        val latch = java.util.concurrent.CountDownLatch(1)
        var freshToken: String? = null
        workingCopy.performActionWithFreshTokens(authorizationService) { accessToken, _, ex ->
            try {
                if (ex != null || accessToken.isNullOrBlank()) {
                    Log.w(TAG, "Coordinated AppAuth token refresh failed for bound revocation", ex)
                } else if (authStateManager.currentAppAuthSessionId == capturedAppAuthSessionId
                    && authStateManager.currentAuthStateBackendUrl == expectedBackendUrl
                    && extractSubjectFromAuthState(workingCopy) == expectedAccountSubject
                ) {
                    try {
                        if (authStateManager.replaceIfAppAuthSessionMatches(capturedAppAuthSessionId, workingCopy)) {
                            freshToken = accessToken
                        }
                    } catch (persistEx: IllegalStateException) {
                        authStateManager.retainPendingRefreshedAppAuth(capturedAppAuthSessionId, workingCopy)
                        Log.w(TAG, "Failed to persist rotated AppAuth token during bound revocation", persistEx)
                    }
                }
            } finally {
                latch.countDown()
            }
        }
        latch.await()
        freshToken
    }

    private suspend fun obtainDetachedAccessToken(state: net.openid.appauth.AuthState): String? =
        withContext(ioDispatcher) {
            if (!state.needsTokenRefresh && !state.accessToken.isNullOrBlank()) {
                return@withContext state.accessToken
            }
            if (state.refreshToken.isNullOrBlank()) {
                return@withContext null
            }
            val workingCopy = runCatching {
                net.openid.appauth.AuthState.jsonDeserialize(state.jsonSerializeString())
            }.getOrNull() ?: return@withContext state.accessToken?.takeIf { it.isNotBlank() }
            val latch = java.util.concurrent.CountDownLatch(1)
            var freshToken: String? = null
            workingCopy.performActionWithFreshTokens(authorizationService) { accessToken, _, ex ->
                try {
                    if (ex == null && !accessToken.isNullOrBlank()) {
                        freshToken = accessToken
                    }
                } finally {
                    latch.countDown()
                }
            }
            latch.await()
            freshToken
        }

    private suspend fun dispatchBoundAuthenticatedRevocation(
        credentialId: String?,
        expectedBackendUrl: String,
        expectedAccountSubject: String,
        allowDuringLogout: Boolean,
        detachedAppAuthState: net.openid.appauth.AuthState? = null,
        detachedBoundBackendUrl: String? = null
    ): RevokeOutcome {
        if (credentialId.isNullOrBlank()) {
            return RevokeOutcome.CONFIRMED
        }
        if (!allowDuringLogout && isLogoutInProgress) {
            return RevokeOutcome.RETRY_LATER
        }
        val normalizedExpected = RestoredSession.normalizeBackendUrl(expectedBackendUrl)
        if (normalizedExpected.isEmpty() || expectedAccountSubject.isBlank()) {
            return RevokeOutcome.RETRY_LATER
        }
        if (detachedAppAuthState != null) {
            if (!detachedAppAuthState.isAuthorized) {
                return RevokeOutcome.RETRY_LATER
            }
            val normalizedDetachedBound = detachedBoundBackendUrl?.let { RestoredSession.normalizeBackendUrl(it) }.orEmpty()
            if (normalizedDetachedBound != normalizedExpected) {
                return RevokeOutcome.RETRY_LATER
            }
            if (extractSubjectFromAuthState(detachedAppAuthState) != expectedAccountSubject) {
                return RevokeOutcome.RETRY_LATER
            }
            val currentBackendUrl = readCurrentNormalizedBackendUrlOrNull() ?: return RevokeOutcome.RETRY_LATER
            if (currentBackendUrl != normalizedExpected) {
                return RevokeOutcome.RETRY_LATER
            }
            val capturedAccessToken = obtainDetachedAccessToken(detachedAppAuthState)
                ?: return RevokeOutcome.RETRY_LATER
            return revokeOnBackend(
                credentialId = credentialId,
                refreshToken = null,
                bearerToken = capturedAccessToken,
                issuingBackendUrl = normalizedExpected
            )
        }
        val capturedGeneration = authStateManager.currentSessionGeneration
        val capturedAppAuthSessionId = authStateManager.currentAppAuthSessionId
        val capturedState = authStateManager.current
        val capturedBoundBackendUrl = authStateManager.currentAuthStateBackendUrl
        if (!capturedState.isAuthorized) {
            return RevokeOutcome.RETRY_LATER
        }
        // Strictly require the captured AppAuth session itself to be bound to the queued issuer
        // backend so switching Settings can never direct an old backend's token to a newly selected
        // backend with the same subject.
        if (capturedBoundBackendUrl != normalizedExpected) {
            return RevokeOutcome.RETRY_LATER
        }
        val capturedSubject = extractSubjectFromAuthState(capturedState)
        if (capturedSubject != expectedAccountSubject) {
            return RevokeOutcome.RETRY_LATER
        }
        val currentBackendUrl = readCurrentNormalizedBackendUrlOrNull() ?: return RevokeOutcome.RETRY_LATER
        if (currentBackendUrl != normalizedExpected
            || authStateManager.currentSessionGeneration != capturedGeneration
        ) {
            return RevokeOutcome.RETRY_LATER
        }
        val capturedAccessToken = obtainFreshBoundAccessTokenCoordinated(
            capturedAppAuthSessionId = capturedAppAuthSessionId,
            expectedBackendUrl = normalizedExpected,
            expectedAccountSubject = expectedAccountSubject
        ) ?: return RevokeOutcome.RETRY_LATER
        val postRefreshBackend = readCurrentNormalizedBackendUrlOrNull() ?: return RevokeOutcome.RETRY_LATER
        if (authStateManager.currentAppAuthSessionId != capturedAppAuthSessionId
            || postRefreshBackend != normalizedExpected
            || authStateManager.currentAuthStateBackendUrl != normalizedExpected
        ) {
            return RevokeOutcome.RETRY_LATER
        }
        return revokeOnBackend(
            credentialId = credentialId,
            refreshToken = null,
            bearerToken = capturedAccessToken,
            issuingBackendUrl = normalizedExpected
        )
    }

    private suspend fun executeRestoreSignIn(
        normalizedBackendUrl: String,
        startGeneration: Long
    ): Boolean {
        return try {
            val authenticationJson = fetchAuthenticationOptionsJson(normalizedBackendUrl) ?: return false
            val assertionJson = requestDeviceRestoreAssertion(authenticationJson) ?: return false
            verifyAssertionAndPersistSession(assertionJson, normalizedBackendUrl, startGeneration)
        } catch (e: CancellationException) {
            throw e
        } catch (_: NoCredentialException) {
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

    private suspend fun fetchAuthenticationOptionsJson(normalizedBackendUrl: String): String? {
        val pinnedUrl = buildPinnedEndpointUrl(normalizedBackendUrl, AUTH_OPTIONS_ENDPOINT_PATH)
        if (pinnedUrl == null) {
            Log.w(TAG, "Skipping restore authentication options: invalid backend URL")
            return null
        }
        val optionsResponse = pinnedRevokeApi.getRestoreCredentialAuthenticationOptions(pinnedUrl)
        if (!optionsResponse.isSuccessful) {
            Log.w(TAG, "Authentication options request failed: HTTP ${optionsResponse.code()}")
            return null
        }
        val authenticationJson = optionsResponse.body()?.optionsJson
        if (authenticationJson.isNullOrBlank()) {
            Log.w(TAG, "Authentication options JSON was empty")
            return null
        }
        return authenticationJson
    }

    private suspend fun requestDeviceRestoreAssertion(authenticationJson: String): String? {
        val getRequest = GetCredentialRequest(
            listOf(GetRestoreCredentialOption(authenticationJson))
        )
        val response = credentialManager.getCredential(
            context = context,
            request = getRequest
        )
        val credential = response.credential
        if (credential !is RestoreCredential) {
            Log.w(TAG, "Unexpected credential type returned: ${credential.type}")
            return null
        }
        return credential.authenticationResponseJson.takeIf { it.isNotBlank() }
    }

    private data class UnadoptedSessionHandoff(
        val pending: PendingBackendRevocation,
        val durablyRecorded: Boolean
    )

    private suspend fun verifyAssertionAndPersistSession(
        assertionJson: String,
        normalizedBackendUrl: String,
        startGeneration: Long
    ): Boolean {
        val pinnedUrl = buildPinnedEndpointUrl(normalizedBackendUrl, AUTH_VERIFY_ENDPOINT_PATH)
        if (pinnedUrl == null) {
            Log.w(TAG, "Skipping restore assertion verification: invalid backend URL")
            return false
        }
        val verifyResponse = pinnedRevokeApi.verifyRestoreCredentialAuthentication(
            fullUrl = pinnedUrl,
            request = RestoreCredentialAuthenticationRequest(authenticationResponseJson = assertionJson)
        )
        if (!verifyResponse.isSuccessful) {
            Log.w(TAG, "Restore credential verification rejected: HTTP ${verifyResponse.code()}")
            return false
        }
        val sessionBody = verifyResponse.body() ?: return false
        val verifiedSubject = extractSubjectFromJwt(sessionBody.accessToken).orEmpty()

        // Protect the local commit-or-enqueue decision from cancellation (e.g. BackupAgent's
        // 15s deadline) before any suspending settings read can intervene, so the delivered
        // session is guaranteed to be either committed or handed off for revocation.
        val unadoptedHandoff: UnadoptedSessionHandoff? = withContext(kotlinx.coroutines.NonCancellable) {
            val currentBackendUrl = readCurrentNormalizedBackendUrlOrNull()
            if (currentBackendUrl != normalizedBackendUrl) {
                Log.i(TAG, "Discarding stale restore sign-in because backend URL changed")
                val pending = PendingBackendRevocation(
                    credentialId = sessionBody.credentialId,
                    refreshToken = sessionBody.refreshToken,
                    backendUrl = normalizedBackendUrl,
                    accountSubject = verifiedSubject,
                    requiresAuth = false
                )
                val enqueued = authStateManager.enqueuePendingBackendRevocation(pending)
                return@withContext UnadoptedSessionHandoff(pending = pending, durablyRecorded = enqueued)
            }
            val restoredSession = RestoredSession(
                accessToken = sessionBody.accessToken,
                refreshToken = sessionBody.refreshToken,
                expiresAtEpochSeconds = (System.currentTimeMillis() / 1000L) + sessionBody.expiresIn,
                credentialId = sessionBody.credentialId,
                backendUrl = normalizedBackendUrl,
                accountSubject = verifiedSubject
            )
            if (!authStateManager.commitRestoredSessionIfGenerationMatches(startGeneration, restoredSession)) {
                Log.w(TAG, "Aborted committing restored session (competing login/backend change or persistence failure)")
                val pending = PendingBackendRevocation(
                    credentialId = sessionBody.credentialId,
                    refreshToken = sessionBody.refreshToken,
                    backendUrl = normalizedBackendUrl,
                    accountSubject = verifiedSubject,
                    requiresAuth = false
                )
                val enqueued = authStateManager.enqueuePendingBackendRevocation(pending)
                return@withContext UnadoptedSessionHandoff(pending = pending, durablyRecorded = enqueued)
            }
            if (!sessionBody.credentialId.isNullOrBlank()) {
                val previousMarker = readLocalMarker()
                val sameCredential = previousMarker != null
                    && previousMarker.credentialId == sessionBody.credentialId
                    && previousMarker.matches(normalizedBackendUrl, verifiedSubject)
                val previousAccountedFor = if (previousMarker != null && !sameCredential) {
                    enqueueMarkerRevocationIfPresent(previousMarker)
                } else {
                    true
                }
                if (previousAccountedFor) {
                    writeLocalMarker(
                        LocalSyncMarker(
                            credentialId = sessionBody.credentialId,
                            backendUrl = normalizedBackendUrl,
                            accountSubject = verifiedSubject
                        )
                    )
                } else {
                    Log.w(TAG, "Retaining prior local sync marker: failed to durably enqueue its revocation")
                }
            }
            null
        }

        if (unadoptedHandoff != null) {
            var durablyRecorded = unadoptedHandoff.durablyRecorded
            if (!durablyRecorded) {
                durablyRecorded = withContext(kotlinx.coroutines.NonCancellable) {
                    authStateManager.enqueuePendingBackendRevocation(unadoptedHandoff.pending)
                }
            }
            if (durablyRecorded) {
                // Durable queue entry (DataStore or Tink-encrypted fallback file) is recorded;
                // immediate network revocation stays cancellable so caller deadlines remain effective.
                val immediateOutcome = revokeOnBackend(
                    credentialId = unadoptedHandoff.pending.credentialId,
                    refreshToken = unadoptedHandoff.pending.refreshToken,
                    bearerToken = null,
                    issuingBackendUrl = unadoptedHandoff.pending.backendUrl
                )
                if (immediateOutcome == RevokeOutcome.CONFIRMED) {
                    authStateManager.removePendingBackendRevocation(unadoptedHandoff.pending)
                }
                return false
            }

            // Incomplete handoff: durable token enqueue failed twice, so the refresh token exists
            // only in memory. Bound the non-cancellable immediate revoke with its own short deadline
            // so operationMutex can never be held indefinitely.
            return withContext(kotlinx.coroutines.NonCancellable) {
                val immediateOutcome = withTimeoutOrNull(INCOMPLETE_HANDOFF_REVOKE_TIMEOUT_MS) {
                    revokeOnBackend(
                        credentialId = unadoptedHandoff.pending.credentialId,
                        refreshToken = unadoptedHandoff.pending.refreshToken,
                        bearerToken = null,
                        issuingBackendUrl = unadoptedHandoff.pending.backendUrl
                    )
                } ?: RevokeOutcome.RETRY_LATER
                if (immediateOutcome == RevokeOutcome.CONFIRMED) {
                    authStateManager.removePendingBackendRevocation(unadoptedHandoff.pending)
                    return@withContext false
                }
                if (!authStateManager.enqueuePendingBackendRevocation(unadoptedHandoff.pending)) {
                    val metadataSaved = authStateManager.enqueueRecoveryMetadataFallback(unadoptedHandoff.pending)
                    authStateManager.markPendingRestoreCredentialClear()
                    Log.e(
                        TAG,
                        "Incomplete unadopted restored-session revocation handoff: immediate revoke unconfirmed and durable token enqueue failed (recoveryMetadataSaved=$metadataSaved)"
                    )
                }
                false
            }
        }
        Log.i(TAG, "Silent Restore Credential sign-in succeeded")
        return true
    }

    private fun enqueueMarkerRevocationIfPresent(marker: LocalSyncMarker?): Boolean {
        if (marker == null) return true
        val normalizedUrl = RestoredSession.normalizeBackendUrl(marker.backendUrl)
        if (marker.credentialId.isBlank() || normalizedUrl.isEmpty()) {
            return true
        }
        return authStateManager.enqueuePendingBackendRevocation(
            PendingBackendRevocation(
                credentialId = marker.credentialId,
                refreshToken = null,
                backendUrl = normalizedUrl,
                accountSubject = marker.accountSubject,
                requiresAuth = true
            )
        )
    }

    /**
     * Deletes the local restore credential using Credential Manager's mandatory dual clear,
     * removes the local sync marker (only once provider clear succeeds and any issuer revocation
     * has been confirmed or durably persisted), and durably tracks issuer-side revocation
     * separately so offline sign-outs, expirations, or declined stale-marker revocations are
     * retried without blocking local sign-out or leaking bearer tokens.
     *
     * @return true if the provider restore credential clear succeeded (or is unsupported on device).
     */
    suspend fun clearRestoreCredential(
        revokeOnServer: Boolean = true,
        credentialIdOverride: String? = null,
        refreshTokenOverride: String? = null,
        backendUrlOverride: String? = null,
        useAuthenticatedRevoke: Boolean? = null,
        expectedGeneration: Long? = null,
        priorRevocationPersisted: Boolean = true,
        detachedAppAuthState: net.openid.appauth.AuthState? = null,
        detachedBoundBackendUrl: String? = null
    ): Boolean = withContext(ioDispatcher) {
        operationMutex.withLock {
            if (expectedGeneration != null && authStateManager.currentSessionGeneration != expectedGeneration) {
                Log.d(TAG, "Skipping stale restore credential clear (session generation changed)")
                return@withLock false
            }
            if (authStateManager.hasPendingLocalAuthClear()) {
                authStateManager.retryPendingLocalAuthClearIfNeeded()
            }
            val clearToken = authStateManager.currentPendingRestoreClearToken
            val marker = readLocalMarker()
            val restoredSession = authStateManager.currentRestoredSession
            val credentialId = credentialIdOverride ?: marker?.credentialId ?: restoredSession?.credentialId
            val refreshToken = refreshTokenOverride ?: restoredSession?.refreshToken
            val issuingBackendUrl = backendUrlOverride?.takeIf { it.isNotBlank() }
                ?: restoredSession?.backendUrl?.takeIf { it.isNotBlank() }
                ?: marker?.backendUrl?.takeIf { it.isNotBlank() }
            val useAuth = useAuthenticatedRevoke ?: authStateManager.isAuthenticated

            var revocationAccountedFor = priorRevocationPersisted && !authStateManager.hasUnpersistedRevocations()
            if (revokeOnServer && (credentialId != null || refreshToken != null)) {
                if (useAuth) {
                    val currentBackendUrl = readCurrentNormalizedBackendUrlOrNull()
                    val currentSubject = detachedAppAuthState?.let { extractSubjectFromAuthState(it) }
                        ?: currentKeycloakAccountSubject()
                    val normalizedIssuing = RestoredSession.normalizeBackendUrl(issuingBackendUrl.orEmpty())
                    val targetSubject = marker?.accountSubject?.ifBlank { currentSubject } ?: currentSubject
                    val pendingEntry = if (credentialId != null && normalizedIssuing.isNotEmpty()) {
                        PendingBackendRevocation(
                            credentialId = credentialId,
                            refreshToken = null,
                            backendUrl = normalizedIssuing,
                            accountSubject = targetSubject,
                            requiresAuth = true
                        )
                    } else {
                        null
                    }
                    val enqueued = pendingEntry?.let { authStateManager.enqueuePendingBackendRevocation(it) } ?: true
                    if (currentBackendUrl != null && canUseAuthenticatedRevoke(
                            issuingBackendUrl = issuingBackendUrl,
                            currentBackendUrl = currentBackendUrl,
                            marker = marker,
                            credentialIdOverride = credentialIdOverride,
                            currentAccountSubject = currentSubject
                        )
                    ) {
                        val outcome = dispatchBoundAuthenticatedRevocation(
                            credentialId = credentialId,
                            expectedBackendUrl = currentBackendUrl,
                            expectedAccountSubject = currentSubject,
                            allowDuringLogout = true,
                            detachedAppAuthState = detachedAppAuthState,
                            detachedBoundBackendUrl = detachedBoundBackendUrl
                        )
                        if (outcome == RevokeOutcome.CONFIRMED) {
                            if (pendingEntry != null) {
                                authStateManager.removePendingBackendRevocation(pendingEntry)
                            }
                            revocationAccountedFor = priorRevocationPersisted
                        } else {
                            revocationAccountedFor = priorRevocationPersisted && enqueued
                        }
                    } else {
                        Log.i(TAG, "Deferring authenticated backend revoke: restore marker is not bound to current backend/account")
                        revocationAccountedFor = priorRevocationPersisted && enqueued
                    }
                } else {
                    val pendingEntry = PendingBackendRevocation(
                        credentialId = credentialId,
                        refreshToken = refreshToken,
                        backendUrl = RestoredSession.normalizeBackendUrl(issuingBackendUrl.orEmpty()),
                        accountSubject = marker?.accountSubject.orEmpty(),
                        requiresAuth = refreshToken.isNullOrBlank()
                    )
                    revocationAccountedFor = priorRevocationPersisted
                        && authStateManager.enqueuePendingBackendRevocation(pendingEntry)
                }
            }
            if (expectedGeneration != null && authStateManager.currentSessionGeneration != expectedGeneration) {
                Log.d(TAG, "Skipping Credential Manager clear because a newer session became active")
                return@withLock false
            }
            val cleared = performDualClear()
            if (cleared
                && revocationAccountedFor
                && !authStateManager.hasUnpersistedRevocations()
                && !authStateManager.hasPendingLocalAuthClear()
            ) {
                deleteLocalMarker()
                authStateManager.clearPendingRestoreCredentialClearIfTokenMatches(clearToken)
            } else {
                authStateManager.markPendingRestoreCredentialClear()
            }
            cleared
        }
    }

    internal enum class RevokeOutcome {
        CONFIRMED,
        RETRY_LATER
    }

    private suspend fun revokeOnBackend(
        credentialId: String?,
        refreshToken: String?,
        bearerToken: String?,
        issuingBackendUrl: String?
    ): RevokeOutcome {
        val useAuthenticatedApi = !bearerToken.isNullOrBlank()
        return try {
            val request = RestoreCredentialRevokeRequest(
                credentialId = credentialId,
                refreshToken = refreshToken
            )
            val response = if (!issuingBackendUrl.isNullOrBlank()) {
                val pinnedUrl = buildPinnedRevokeUrl(issuingBackendUrl)
                if (pinnedUrl == null) {
                    Log.w(TAG, "Skipping backend revoke due to invalid issuingBackendUrl")
                    return RevokeOutcome.CONFIRMED
                }
                pinnedRevokeApi.revokeRestoreCredential(
                    fullUrl = pinnedUrl,
                    request = request,
                    authorization = bearerToken?.let { "Bearer $it" }
                )
            } else if (useAuthenticatedApi) {
                Log.w(TAG, "Refusing unpinned authenticated revoke without issuingBackendUrl")
                return RevokeOutcome.RETRY_LATER
            } else {
                unauthenticatedApi.revokeRestoreCredential(request)
            }
            classifyRevokeResponse(response.code(), useAuthenticatedApi)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Backend revoke of restore credential failed; preserving for retry", e)
            RevokeOutcome.RETRY_LATER
        }
    }

    private suspend fun performDualClear(): Boolean {
        // Dual clear per Android Credential Manager Restore Credentials specification:
        // 1. Clear active non-restore credential provider session state
        try {
            credentialManager.clearCredentialState(ClearCredentialStateRequest())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "clearCredentialState(default) skipped/failed: ${e.message}")
        }
        // 2. Explicitly clear the RestoreCredential key
        return try {
            credentialManager.clearCredentialState(
                ClearCredentialStateRequest(ClearCredentialStateRequest.TYPE_CLEAR_RESTORE_CREDENTIAL)
            )
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: ClearCredentialUnsupportedException) {
            Log.i(TAG, "Restore Credential clear unsupported on this device: ${e.message}")
            true
        } catch (e: ClearCredentialProviderConfigurationException) {
            Log.i(TAG, "Restore Credential provider unavailable during clear: ${e.message}")
            true
        } catch (e: Exception) {
            Log.w(TAG, "clearCredentialState(TYPE_CLEAR_RESTORE_CREDENTIAL) failed", e)
            false
        }
    }

    companion object {
        private const val TAG = "RestoreCredentialMgr"
        internal const val MARKER_FILE_NAME = "restore_credential_sync.json"
        internal const val AUTH_OPTIONS_ENDPOINT_PATH = "api/auth/restore-credential/authentication/options"
        internal const val AUTH_VERIFY_ENDPOINT_PATH = "api/auth/restore-credential/authentication/verify"
        internal const val REVOKE_ENDPOINT_PATH = "api/auth/restore-credential/revoke"
        private const val INCOMPLETE_HANDOFF_REVOKE_TIMEOUT_MS = 5_000L

        internal fun classifyRevokeResponse(statusCode: Int, useAuthenticatedApi: Boolean): RevokeOutcome {
            if (statusCode in 200..299 || statusCode == 400 || statusCode == 404) {
                return RevokeOutcome.CONFIRMED
            }
            if (!useAuthenticatedApi && (statusCode == 401 || statusCode == 403)) {
                return RevokeOutcome.CONFIRMED
            }
            return RevokeOutcome.RETRY_LATER
        }

        /**
         * Ensures an authenticated revoke only dispatches the current session's bearer token when
         * the credential being revoked is bound to the currently configured backend (and, when
         * sourced from the local sync marker, to the current authenticated account subject).
         */
        internal fun canUseAuthenticatedRevoke(
            issuingBackendUrl: String?,
            currentBackendUrl: String,
            marker: LocalSyncMarker?,
            credentialIdOverride: String?,
            currentAccountSubject: String
        ): Boolean {
            val normalizedCurrent = RestoredSession.normalizeBackendUrl(currentBackendUrl)
            val normalizedIssuing = RestoredSession.normalizeBackendUrl(issuingBackendUrl.orEmpty())
            if (normalizedCurrent.isEmpty() || normalizedIssuing != normalizedCurrent) {
                return false
            }
            if (credentialIdOverride == null) {
                return marker != null && marker.matches(normalizedCurrent, currentAccountSubject)
            }
            return true
        }

        internal fun buildPinnedEndpointUrl(backendUrl: String, endpointPath: String): String? {
            val trimmed = backendUrl.trim()
            if (trimmed.isEmpty() || trimmed.toHttpUrlOrNull() == null) {
                return null
            }
            val placeholder = "${DynamicBaseUrlInterceptor.PLACEHOLDER_BASE_URL}$endpointPath".toHttpUrl()
            val rewritten = DynamicBaseUrlInterceptor.rewriteUrl(placeholder, trimmed)
            if (rewritten.host == DynamicBaseUrlInterceptor.PLACEHOLDER_HOST) {
                return null
            }
            return rewritten.toString()
        }

        internal fun buildPinnedRevokeUrl(backendUrl: String): String? =
            buildPinnedEndpointUrl(backendUrl, REVOKE_ENDPOINT_PATH)

        internal fun extractSubjectFromJwt(jwt: String?): String? {
            if (jwt.isNullOrBlank()) return null
            val parts = jwt.split('.')
            if (parts.size < 2) return null
            return runCatching {
                val payloadJson = String(Base64.getUrlDecoder().decode(parts[1]), Charsets.UTF_8)
                Json.parseToJsonElement(payloadJson).jsonObject["sub"]?.jsonPrimitive?.contentOrNull
                    ?.takeIf { it.isNotBlank() }
            }.getOrNull()
        }
    }
}
