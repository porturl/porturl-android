package org.friesoft.porturl.data.auth

import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.annotation.AnyThread
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import net.openid.appauth.AuthState
import org.friesoft.porturl.data.security.SecretStore
import java.lang.ref.WeakReference
import java.net.URI
import java.security.KeyStore
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "auth_state_secure")

/**
 * Backend-issued session tokens obtained via Android Credential Manager Restore Credentials.
 */
@Serializable
data class RestoredSession(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtEpochSeconds: Long,
    val credentialId: String? = null,
    val backendUrl: String = ""
) {
    fun isAccessTokenExpired(nowEpochSeconds: Long = System.currentTimeMillis() / 1000L, skewSeconds: Long = 60L): Boolean =
        nowEpochSeconds + skewSeconds >= expiresAtEpochSeconds

    fun matchesBackendUrl(currentBackendUrl: String): Boolean {
        val normalizedSessionUrl = normalizeBackendUrl(backendUrl)
        if (normalizedSessionUrl.isEmpty()) {
            return true
        }
        return normalizedSessionUrl == normalizeBackendUrl(currentBackendUrl)
    }

    companion object {
        /**
         * Normalizes scheme and host (case-insensitive) and strips trailing slashes while
         * preserving path case (e.g., `/TeamA` vs `/teama`) to match [DynamicBaseUrlInterceptor].
         */
        fun normalizeBackendUrl(url: String): String {
            val trimmed = url.trim().trimEnd('/')
            if (trimmed.isEmpty()) return ""
            return try {
                val uri = URI(trimmed)
                val scheme = uri.scheme?.lowercase()
                val host = uri.host?.lowercase()
                if (scheme != null && host != null) {
                    val isDefaultPort = (scheme == "https" && uri.port == 443) || (scheme == "http" && uri.port == 80)
                    val portPart = if (uri.port != -1 && !isDefaultPort) ":${uri.port}" else ""
                    val pathPart = (uri.rawPath ?: "").trimEnd('/')
                    "$scheme://$host$portPart$pathPart"
                } else {
                    trimmed
                }
            } catch (_: Exception) {
                trimmed
            }
        }
    }
}

/**
 * Durable issuer-side revocation work preserved separately from local Credential Manager cleanup
 * so offline sign-outs, session expirations, in-flight refresh rotations, or deferred stale-marker
 * revocations are retried safely without leaking bearer tokens across backends.
 */
@Serializable
data class PendingBackendRevocation(
    val credentialId: String? = null,
    val refreshToken: String? = null,
    val backendUrl: String = "",
    val accountSubject: String = "",
    val requiresAuth: Boolean = false
)

class AuthStateManager private constructor(private val context: Context) {
    private val stateLock = Any()
    private val sessionGeneration = AtomicLong(0L)
    private var lastObservedBackendUrl: String? = null
    private val currentAuthState: AtomicReference<AuthState?> = AtomicReference(null)
    private val currentRestoredSessionRef: AtomicReference<RestoredSession?> = AtomicReference(null)
    @Volatile
    private var restoredSessionLoaded = false
    @Volatile
    private var pendingRestoreClearCached: Boolean? = null
    @Volatile
    private var pendingRevocationsCached: List<PendingBackendRevocation>? = null
    private val unpersistedRevocations = LinkedHashSet<PendingBackendRevocation>()
    private val aead: Aead?
    private val json = Json { ignoreUnknownKeys = true }

    init {
        aead = initializeAead()
    }

    @AnyThread
    fun markPendingRestoreCredentialClear() = synchronized(stateLock) {
        pendingRestoreClearCached = true
        runCatching {
            runBlocking {
                context.dataStore.edit { prefs ->
                    prefs[KEY_PENDING_RESTORE_CLEAR] = true
                }
            }
        }.onFailure { e ->
            Log.w(TAG, "Failed to persist pending restore credential clear flag in DataStore", e)
        }
    }

    @AnyThread
    fun hasPendingRestoreCredentialClear(): Boolean = synchronized(stateLock) {
        pendingRestoreClearCached?.let { return it }
        val stored = try {
            runBlocking {
                context.dataStore.data.map { it[KEY_PENDING_RESTORE_CLEAR] ?: false }.first()
            }
        } catch (e: Exception) {
            // Fail closed: if the auth DataStore cannot be read, suppress silent restore until clear succeeds
            Log.w(TAG, "Failed to read pending restore credential clear flag; suppressing silent restore", e)
            return true
        }
        pendingRestoreClearCached = stored
        stored
    }

    @AnyThread
    fun clearPendingRestoreCredentialClear() = synchronized(stateLock) {
        runCatching {
            runBlocking {
                context.dataStore.edit { prefs ->
                    prefs.remove(KEY_PENDING_RESTORE_CLEAR)
                }
            }
            pendingRestoreClearCached = false
        }.onFailure { e ->
            Log.w(TAG, "Failed to clear pending restore credential clear flag in DataStore", e)
        }
    }

    @AnyThread
    fun getPendingBackendRevocations(): List<PendingBackendRevocation> = synchronized(stateLock) {
        val persisted = loadPendingBackendRevocationsLocked()
        if (persisted == null) {
            // Persisted read failed: do NOT cache an empty list or discard unpersisted entries;
            // return any in-memory entries while preserving persisted storage for retry.
            return unpersistedRevocations.toList()
        }
        if (unpersistedRevocations.isNotEmpty()) {
            val merged = mergePendingRevocations(persisted, unpersistedRevocations)
            if (writePendingBackendRevocationsLocked(merged)) {
                pendingRevocationsCached = merged
                unpersistedRevocations.clear()
                return merged
            }
            return merged
        }
        return persisted
    }

    /**
     * Enqueues issuer-side revocation work. If DataStore read or write fails, retains the entry in
     * memory (without overwriting unread persisted storage) and returns `false` so callers know
     * durable persistence has not yet succeeded.
     */
    @AnyThread
    fun enqueuePendingBackendRevocation(revocation: PendingBackendRevocation): Boolean = synchronized(stateLock) {
        if (revocation.credentialId.isNullOrBlank() && revocation.refreshToken.isNullOrBlank()) {
            return true
        }
        val normalized = normalizePendingRevocation(revocation)
        val persisted = loadPendingBackendRevocationsLocked()
        if (persisted == null) {
            unpersistedRevocations.add(normalized)
            return false
        }
        val merged = mergePendingRevocations(persisted, unpersistedRevocations + normalized)
        if (writePendingBackendRevocationsLocked(merged)) {
            pendingRevocationsCached = merged
            unpersistedRevocations.clear()
            return true
        }
        unpersistedRevocations.add(normalized)
        false
    }

    @AnyThread
    fun removePendingBackendRevocation(revocation: PendingBackendRevocation) {
        synchronized(stateLock) {
            val normalized = normalizePendingRevocation(revocation)
            unpersistedRevocations.remove(normalized)
            unpersistedRevocations.remove(revocation)
            val persisted = loadPendingBackendRevocationsLocked() ?: return
            val updated = persisted.filterNot { it == revocation || it == normalized }
            if (updated.size == persisted.size) {
                return
            }
            if (writePendingBackendRevocationsLocked(updated)) {
                pendingRevocationsCached = updated
            }
        }
    }

    private fun normalizePendingRevocation(revocation: PendingBackendRevocation): PendingBackendRevocation =
        revocation.copy(backendUrl = RestoredSession.normalizeBackendUrl(revocation.backendUrl))

    private fun mergePendingRevocations(
        existing: List<PendingBackendRevocation>,
        additions: Collection<PendingBackendRevocation>
    ): List<PendingBackendRevocation> {
        val result = ArrayList<PendingBackendRevocation>(existing.size + additions.size)
        for (item in existing) {
            addOrDeduplicateRevocation(result, normalizePendingRevocation(item))
        }
        for (item in additions) {
            addOrDeduplicateRevocation(result, normalizePendingRevocation(item))
        }
        return result
    }

    private fun addOrDeduplicateRevocation(
        target: MutableList<PendingBackendRevocation>,
        candidate: PendingBackendRevocation
    ) {
        if (target.contains(candidate)) {
            return
        }
        // If a newer anonymous entry has the same credentialId & backendUrl, replace any older
        // superseded refresh token for that same credential so distinct unconfirmed revocations
        // are never silently evicted while rotated tokens for the same credential stay compact.
        if (!candidate.requiresAuth && !candidate.credentialId.isNullOrBlank() && !candidate.refreshToken.isNullOrBlank()) {
            target.removeAll { existing ->
                !existing.requiresAuth
                    && existing.credentialId == candidate.credentialId
                    && existing.backendUrl == candidate.backendUrl
            }
        }
        target.add(candidate)
    }

    /**
     * Loads persisted pending revocations from DataStore. Returns `null` if AEAD is unavailable or
     * reading/decrypting failed so callers never mistake a failed read for an empty queue.
     */
    private fun loadPendingBackendRevocationsLocked(): List<PendingBackendRevocation>? {
        pendingRevocationsCached?.let { return it }
        val primitive = aead ?: return null
        val loaded = try {
            val encryptedBase64 = runBlocking {
                context.dataStore.data.map { it[KEY_PENDING_BACKEND_REVOCATIONS_ENCRYPTED] }.first()
            } ?: return emptyList<PendingBackendRevocation>().also { pendingRevocationsCached = it }
            val decrypted = primitive.decrypt(Base64.decode(encryptedBase64, Base64.DEFAULT), null)
            json.decodeFromString<List<PendingBackendRevocation>>(String(decrypted, Charsets.UTF_8))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read pending backend revocations; keeping cache unset for retry", e)
            return null
        }
        pendingRevocationsCached = loaded
        return loaded
    }

    private fun encryptPendingBackendRevocations(list: List<PendingBackendRevocation>): String? {
        if (list.isEmpty()) return null
        val primitive = aead ?: return null
        val serialized = json.encodeToString(list)
        val encrypted = primitive.encrypt(serialized.toByteArray(Charsets.UTF_8), null)
        return Base64.encodeToString(encrypted, Base64.NO_WRAP)
    }

    private fun writePendingBackendRevocationsLocked(list: List<PendingBackendRevocation>): Boolean {
        return try {
            val encrypted = encryptPendingBackendRevocations(list)
            if (list.isNotEmpty() && encrypted == null) {
                Log.w(TAG, "Cannot persist pending backend revocations: Tink AEAD unavailable")
                return false
            }
            runBlocking {
                context.dataStore.edit { prefs ->
                    if (encrypted == null) {
                        prefs.remove(KEY_PENDING_BACKEND_REVOCATIONS_ENCRYPTED)
                    } else {
                        prefs[KEY_PENDING_BACKEND_REVOCATIONS_ENCRYPTED] = encrypted
                    }
                }
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist pending backend revocations", e)
            false
        }
    }

    private fun initializeAead(): Aead? {
        try {
            AeadConfig.register()
            return buildAead()
        } catch (firstError: Exception) {
            Log.w(TAG, "Initial Tink AEAD setup failed for AuthStateManager; retrying once before recovery", firstError)
            val secondError = try {
                return buildAead()
            } catch (retryError: Exception) {
                retryError
            }
            if (!SecretStore.isUnrecoverableKeysetError(firstError)
                && !SecretStore.isUnrecoverableKeysetError(secondError)
            ) {
                Log.e(TAG, "Transient Tink/Keystore error in AuthStateManager; preserving existing keyset", secondError)
                return null
            }
            Log.w(TAG, "Unrecoverable Tink keyset in AuthStateManager; resetting stale keyset", secondError)
            resetCorruptedKeysetAndData()
            return try {
                buildAead()
            } catch (postResetError: Exception) {
                Log.e(TAG, "Failed to initialize Tink AEAD for AuthStateManager after reset", postResetError)
                null
            }
        }
    }

    private fun buildAead(): Aead =
        AndroidKeysetManager.Builder()
            .withSharedPref(context, KEYSET_NAME, PREF_FILE_NAME)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
            .keysetHandle
            .getPrimitive(RegistryConfiguration.get(), Aead::class.java)

    private fun resetCorruptedKeysetAndData() {
        try {
            if (!context.deleteSharedPreferences(PREF_FILE_NAME)) {
                Log.d(TAG, "AuthStateManager SharedPreferences $PREF_FILE_NAME did not exist during reset")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to delete stale Tink SharedPreferences", e)
        }
        try {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (keyStore.containsAlias(MASTER_KEY_ALIAS)) {
                keyStore.deleteEntry(MASTER_KEY_ALIAS)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to delete stale AndroidKeyStore alias", e)
        }
        try {
            runBlocking {
                context.dataStore.edit {
                    if (it.contains(KEY_PENDING_BACKEND_REVOCATIONS_ENCRYPTED)) {
                        it.remove(KEY_PENDING_BACKEND_REVOCATIONS_ENCRYPTED)
                        it[KEY_PENDING_RESTORE_CLEAR] = true
                        pendingRestoreClearCached = true
                    }
                    it.remove(KEY_STATE_ENCRYPTED)
                    it.remove(KEY_RESTORED_SESSION_ENCRYPTED)
                }
            }
            pendingRevocationsCached = null
        } catch (e: Exception) {
            Log.w(TAG, "Failed to clear stale encrypted auth DataStore", e)
        }
    }

    @get:AnyThread
    val currentSessionGeneration: Long
        get() = sessionGeneration.get()

    @get:AnyThread
    val current: AuthState
        get() {
            val cached = currentAuthState.get()
            if (cached != null) {
                return cached
            }
            val state = readState()
            return if (currentAuthState.compareAndSet(null, state)) {
                state
            } else {
                currentAuthState.get() ?: state
            }
        }

    @get:AnyThread
    val currentRestoredSession: RestoredSession?
        get() {
            if (restoredSessionLoaded) {
                return currentRestoredSessionRef.get()
            }
            synchronized(stateLock) {
                if (!restoredSessionLoaded) {
                    currentRestoredSessionRef.set(readRestoredSession())
                    restoredSessionLoaded = true
                }
                return currentRestoredSessionRef.get()
            }
        }

    @get:AnyThread
    val isAuthenticated: Boolean
        get() = current.isAuthorized || currentRestoredSession != null

    @AnyThread
    fun replace(state: AuthState): AuthState = synchronized(stateLock) {
        if (!writeState(state, clearRestoredSession = state.isAuthorized)) {
            throw IllegalStateException("Failed to persist AuthState securely")
        }
        currentAuthState.set(state)
        if (state.isAuthorized) {
            sessionGeneration.incrementAndGet()
            currentRestoredSessionRef.set(null)
            restoredSessionLoaded = true
        }
        state
    }

    /**
     * Atomically updates an active AppAuth [AuthState] (for example after a token refresh) only if
     * no logout, competing login, restored sign-in, or backend switch changed [sessionGeneration]
     * since [expectedGeneration] was captured.
     */
    @AnyThread
    fun replaceIfGenerationMatches(expectedGeneration: Long, state: AuthState): Boolean = synchronized(stateLock) {
        if (sessionGeneration.get() != expectedGeneration) {
            Log.d(TAG, "Discarding stale AppAuth state update due to generation change")
            return false
        }
        if (!writeState(state, clearRestoredSession = state.isAuthorized)) {
            throw IllegalStateException("Failed to persist AuthState securely")
        }
        currentAuthState.set(state)
        if (state.isAuthorized) {
            currentRestoredSessionRef.set(null)
            restoredSessionLoaded = true
        }
        true
    }

    @AnyThread
    fun update(state: AuthState): AuthState {
        return replace(state)
    }

    @AnyThread
    fun saveRestoredSession(session: RestoredSession): Boolean = synchronized(stateLock) {
        if (!writeRestoredSession(session)) {
            return false
        }
        sessionGeneration.incrementAndGet()
        currentRestoredSessionRef.set(session)
        restoredSessionLoaded = true
        currentAuthState.set(AuthState())
        true
    }

    /**
     * Atomically commits an initial restored sign-in session only if no competing login, logout,
     * or backend switch occurred since [expectedGeneration] was captured.
     */
    @AnyThread
    fun commitRestoredSessionIfGenerationMatches(expectedGeneration: Long, session: RestoredSession): Boolean =
        synchronized(stateLock) {
            if (sessionGeneration.get() != expectedGeneration || current.isAuthorized) {
                Log.d(TAG, "Discarding stale restore sign-in due to competing auth or backend change")
                return false
            }
            if (!writeRestoredSession(session)) {
                return false
            }
            sessionGeneration.incrementAndGet()
            currentRestoredSessionRef.set(session)
            restoredSessionLoaded = true
            currentAuthState.set(AuthState())
            true
        }

    @AnyThread
    fun saveRestoredSessionIfGenerationMatches(expectedGeneration: Long, session: RestoredSession): Boolean =
        synchronized(stateLock) {
            if (sessionGeneration.get() != expectedGeneration) {
                Log.d(TAG, "Discarding stale restored session refresh due to generation change")
                return false
            }
            if (!writeRestoredSession(session)) {
                return false
            }
            currentRestoredSessionRef.set(session)
            restoredSessionLoaded = true
            currentAuthState.set(AuthState())
            true
        }

    @AnyThread
    fun clearAuthState(
        markPendingRestoreClear: Boolean = true,
        pendingRevocation: PendingBackendRevocation? = null
    ): Long = synchronized(stateLock) {
        val updatedRevocations = computeUpdatedPendingRevocations(pendingRevocation)
        val encryptedRevocations = updatedRevocations?.let { encryptPendingBackendRevocations(it) }
        val persisted = clearPersistedAuthEntries(
            markPendingRestoreClear = markPendingRestoreClear,
            encryptedPendingRevocations = encryptedRevocations
        )
        if (markPendingRestoreClear) {
            pendingRestoreClearCached = true
        }
        if (persisted && updatedRevocations != null && encryptedRevocations != null) {
            pendingRevocationsCached = updatedRevocations
            unpersistedRevocations.clear()
        } else if (pendingRevocation != null
            && (!pendingRevocation.credentialId.isNullOrBlank() || !pendingRevocation.refreshToken.isNullOrBlank())
        ) {
            unpersistedRevocations.add(normalizePendingRevocation(pendingRevocation))
        }
        val newGeneration = sessionGeneration.incrementAndGet()
        currentAuthState.set(AuthState())
        currentRestoredSessionRef.set(null)
        restoredSessionLoaded = true
        newGeneration
    }

    /**
     * Clears local authentication state only if [sessionGeneration] still equals [expectedGeneration].
     * Atomically persists both the durable pending-restore-clear flag and an encrypted issuer-side
     * revocation entry (from either an active [RestoredSession] or a backfilled AppAuth local sync
     * marker) in the same DataStore transaction that removes local auth tokens.
     *
     * @return the new post-clear session generation if cleared, or `null` if the generation was stale.
     */
    @AnyThread
    fun clearAuthStateIfGenerationMatches(expectedGeneration: Long): Long? = synchronized(stateLock) {
        if (sessionGeneration.get() != expectedGeneration) {
            Log.d(TAG, "Ignoring stale session expiration due to generation change")
            return null
        }
        val expiredSession = currentRestoredSession
        val expiredRevocation = if (expiredSession != null) {
            expiredSession
                .takeIf { !it.credentialId.isNullOrBlank() || it.refreshToken.isNotBlank() }
                ?.let {
                    PendingBackendRevocation(
                        credentialId = it.credentialId,
                        refreshToken = it.refreshToken,
                        backendUrl = RestoredSession.normalizeBackendUrl(it.backendUrl),
                        requiresAuth = false
                    )
                }
        } else {
            readLocalSyncMarkerForExpiryRevocation()
        }
        val updatedRevocations = computeUpdatedPendingRevocations(expiredRevocation)
        val encryptedRevocations = updatedRevocations?.let { encryptPendingBackendRevocations(it) }
        val persisted = clearPersistedAuthEntries(
            markPendingRestoreClear = true,
            encryptedPendingRevocations = encryptedRevocations
        )
        pendingRestoreClearCached = true
        if (persisted && updatedRevocations != null && encryptedRevocations != null) {
            pendingRevocationsCached = updatedRevocations
            unpersistedRevocations.clear()
        } else if (expiredRevocation != null) {
            unpersistedRevocations.add(normalizePendingRevocation(expiredRevocation))
        }
        val newGeneration = sessionGeneration.incrementAndGet()
        currentAuthState.set(AuthState())
        currentRestoredSessionRef.set(null)
        restoredSessionLoaded = true
        newGeneration
    }

    private fun readLocalSyncMarkerForExpiryRevocation(): PendingBackendRevocation? {
        return runCatching {
            val markerFile = java.io.File(context.noBackupFilesDir, RestoreCredentialManager.MARKER_FILE_NAME)
            if (!markerFile.exists()) return null
            val marker = json.decodeFromString<RestoreCredentialManager.LocalSyncMarker>(
                markerFile.readText(Charsets.UTF_8)
            )
            val normalizedUrl = RestoredSession.normalizeBackendUrl(marker.backendUrl)
            if (marker.credentialId.isBlank() || normalizedUrl.isEmpty()) {
                return null
            }
            PendingBackendRevocation(
                credentialId = marker.credentialId,
                refreshToken = null,
                backendUrl = normalizedUrl,
                accountSubject = marker.accountSubject,
                requiresAuth = true
            )
        }.getOrNull()
    }

    private fun computeUpdatedPendingRevocations(
        addition: PendingBackendRevocation?
    ): List<PendingBackendRevocation>? {
        if (addition == null || (addition.credentialId.isNullOrBlank() && addition.refreshToken.isNullOrBlank())) {
            return null
        }
        val persisted = loadPendingBackendRevocationsLocked() ?: return null
        return mergePendingRevocations(persisted, unpersistedRevocations + addition)
    }

    /**
     * Invalidates any in-flight restoration tied to the previous backend (even when no session is
     * currently stored) and clears any active restored session bound to a different backend URL.
     * Deduplicates repeated notifications for the same normalized backend URL so multiple observers
     * reacting to the same backend switch only advance [sessionGeneration] once.
     *
     * @return true if an active restored session was cleared.
     */
    @AnyThread
    fun onBackendUrlChanged(newBackendUrl: String): Boolean = synchronized(stateLock) {
        val normalized = RestoredSession.normalizeBackendUrl(newBackendUrl)
        val isDuplicate = normalized.isNotEmpty() && lastObservedBackendUrl == normalized
        if (!isDuplicate) {
            if (normalized.isNotEmpty()) {
                lastObservedBackendUrl = normalized
            }
            sessionGeneration.incrementAndGet()
        }
        val session = currentRestoredSession ?: return false
        if (session.matchesBackendUrl(newBackendUrl)) {
            return false
        }
        if (isDuplicate) {
            sessionGeneration.incrementAndGet()
        }
        clearPersistedRestoredSessionOnly()
        currentRestoredSessionRef.set(null)
        restoredSessionLoaded = true
        true
    }

    @AnyThread
    fun clearRestoredSessionIfDifferentBackend(newBackendUrl: String): Boolean = synchronized(stateLock) {
        val normalized = RestoredSession.normalizeBackendUrl(newBackendUrl)
        if (lastObservedBackendUrl == null && normalized.isNotEmpty()) {
            lastObservedBackendUrl = normalized
        }
        val session = currentRestoredSession ?: return false
        if (session.matchesBackendUrl(newBackendUrl)) {
            return false
        }
        sessionGeneration.incrementAndGet()
        clearPersistedRestoredSessionOnly()
        currentRestoredSessionRef.set(null)
        restoredSessionLoaded = true
        true
    }

    private fun clearPersistedRestoredSessionOnly() {
        runCatching {
            runBlocking {
                context.dataStore.edit {
                    it.remove(KEY_RESTORED_SESSION_ENCRYPTED)
                }
            }
        }.onFailure { e ->
            Log.w(TAG, "Failed to clear restored session for previous backend", e)
        }
    }

    private fun clearPersistedAuthEntries(
        markPendingRestoreClear: Boolean,
        encryptedPendingRevocations: String?
    ): Boolean {
        return try {
            runBlocking {
                context.dataStore.edit {
                    if (markPendingRestoreClear) {
                        it[KEY_PENDING_RESTORE_CLEAR] = true
                    }
                    if (encryptedPendingRevocations != null) {
                        it[KEY_PENDING_BACKEND_REVOCATIONS_ENCRYPTED] = encryptedPendingRevocations
                    }
                    it.remove(KEY_STATE_ENCRYPTED)
                    it.remove(KEY_RESTORED_SESSION_ENCRYPTED)
                }
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to clear persisted auth entries in DataStore", e)
            false
        }
    }

    @AnyThread
    private fun readState(): AuthState {
        val primitive = aead ?: return AuthState()
        return try {
            val encryptedBase64 = runBlocking {
                context.dataStore.data.map { it[KEY_STATE_ENCRYPTED] }.first()
            }
            if (encryptedBase64 == null) {
                AuthState()
            } else {
                val encryptedBytes = Base64.decode(encryptedBase64, Base64.DEFAULT)
                val decryptedBytes = primitive.decrypt(encryptedBytes, null)
                val stateJson = String(decryptedBytes, Charsets.UTF_8)
                AuthState.jsonDeserialize(stateJson)
            }
        } catch (ex: Exception) {
            Log.w(TAG, "Failed to read stored AuthState; clearing corrupted entry", ex)
            AuthState()
        }
    }

    @AnyThread
    private fun writeState(state: AuthState?, clearRestoredSession: Boolean): Boolean {
        val primitive = aead
        if (primitive == null) {
            Log.e(TAG, "Cannot persist AuthState: Tink AEAD unavailable")
            return false
        }
        return try {
            runBlocking {
                context.dataStore.edit { prefs ->
                    if (state == null) {
                        prefs.remove(KEY_STATE_ENCRYPTED)
                    } else {
                        val stateJson = state.jsonSerializeString()
                        val encryptedBytes = primitive.encrypt(stateJson.toByteArray(Charsets.UTF_8), null)
                        val encryptedBase64 = Base64.encodeToString(encryptedBytes, Base64.NO_WRAP)
                        prefs[KEY_STATE_ENCRYPTED] = encryptedBase64
                    }
                    if (clearRestoredSession) {
                        prefs.remove(KEY_RESTORED_SESSION_ENCRYPTED)
                    }
                }
            }
            true
        } catch (ex: Exception) {
            Log.e(TAG, "Failed to persist AuthState", ex)
            false
        }
    }

    @AnyThread
    private fun readRestoredSession(): RestoredSession? {
        val primitive = aead ?: return null
        return try {
            val encryptedBase64 = runBlocking {
                context.dataStore.data.map { it[KEY_RESTORED_SESSION_ENCRYPTED] }.first()
            } ?: return null
            val encryptedBytes = Base64.decode(encryptedBase64, Base64.DEFAULT)
            val decryptedBytes = primitive.decrypt(encryptedBytes, null)
            json.decodeFromString<RestoredSession>(String(decryptedBytes, Charsets.UTF_8))
        } catch (ex: Exception) {
            Log.w(TAG, "Failed to read stored RestoredSession; ignoring corrupted entry", ex)
            null
        }
    }

    @AnyThread
    private fun writeRestoredSession(session: RestoredSession?): Boolean {
        val primitive = aead
        if (primitive == null) {
            Log.e(TAG, "Cannot persist RestoredSession: Tink AEAD unavailable")
            return false
        }
        return try {
            runBlocking {
                context.dataStore.edit { prefs ->
                    if (session == null) {
                        prefs.remove(KEY_RESTORED_SESSION_ENCRYPTED)
                    } else {
                        val serialized = json.encodeToString(session)
                        val encryptedBytes = primitive.encrypt(serialized.toByteArray(Charsets.UTF_8), null)
                        val encryptedBase64 = Base64.encodeToString(encryptedBytes, Base64.NO_WRAP)
                        prefs[KEY_RESTORED_SESSION_ENCRYPTED] = encryptedBase64
                        prefs.remove(KEY_STATE_ENCRYPTED)
                    }
                }
            }
            true
        } catch (ex: Exception) {
            Log.e(TAG, "Failed to persist RestoredSession", ex)
            false
        }
    }

    companion object {
        private const val TAG = "AuthStateManager"
        private const val KEYSET_NAME = "tink_keyset"
        private const val PREF_FILE_NAME = "tink_key"
        private const val MASTER_KEY_ALIAS = "tink_master_key"
        private const val MASTER_KEY_URI = "android-keystore://$MASTER_KEY_ALIAS"

        private val INSTANCE_REF = AtomicReference(WeakReference<AuthStateManager>(null))

        @AnyThread
        fun getInstance(context: Context): AuthStateManager {
            var instance = INSTANCE_REF.get().get()
            if (instance == null) {
                instance = AuthStateManager(context.applicationContext)
                INSTANCE_REF.set(WeakReference(instance))
            }
            return instance
        }

        private val KEY_STATE_ENCRYPTED = stringPreferencesKey("state_encrypted")
        private val KEY_RESTORED_SESSION_ENCRYPTED = stringPreferencesKey("restored_session_encrypted")
        private val KEY_PENDING_RESTORE_CLEAR = booleanPreferencesKey("pending_restore_clear")
        private val KEY_PENDING_BACKEND_REVOCATIONS_ENCRYPTED =
            stringPreferencesKey("pending_backend_revocations_encrypted")
    }
}
