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
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import net.openid.appauth.AuthState
import org.friesoft.porturl.data.security.SecretStore
import java.io.File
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
    val backendUrl: String = "",
    val accountSubject: String = ""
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

/**
 * Result of atomically capturing and clearing local auth state during logout.
 */
data class LogoutClearResult(
    val newGeneration: Long,
    val clearedRestoredSession: RestoredSession?,
    val revocationPersisted: Boolean,
    val localAuthClearedDurably: Boolean
)

internal object PendingRevocationQueueLogic {
    fun normalize(revocation: PendingBackendRevocation): PendingBackendRevocation =
        revocation.copy(backendUrl = RestoredSession.normalizeBackendUrl(revocation.backendUrl))

    fun merge(
        existing: List<PendingBackendRevocation>,
        additions: Collection<PendingBackendRevocation>
    ): List<PendingBackendRevocation> {
        val result = ArrayList<PendingBackendRevocation>(existing.size + additions.size)
        for (item in existing) {
            addOrDeduplicate(result, normalize(item))
        }
        for (item in additions) {
            addOrDeduplicate(result, normalize(item))
        }
        return result
    }

    private fun addOrDeduplicate(
        target: MutableList<PendingBackendRevocation>,
        candidate: PendingBackendRevocation
    ) {
        // Deduplicate only exact matches; preserve distinct unconfirmed refresh tokens so an
        // out-of-order expiry with an obsolete token can never evict a newer rotated token.
        if (target.contains(candidate)) {
            return
        }
        target.add(candidate)
    }

    fun partitionForStorage(
        entries: List<PendingBackendRevocation>
    ): Pair<List<PendingBackendRevocation>, List<PendingBackendRevocation>> {
        val authEntries = entries.filter { it.requiresAuth }
        val secretEntries = entries.filter { !it.requiresAuth }
        return authEntries to secretEntries
    }

    fun extractRecoveryMetadata(secretEntries: List<PendingBackendRevocation>): List<PendingBackendRevocation> =
        secretEntries.mapNotNull { entry ->
            val credId = entry.credentialId?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val normalizedUrl = RestoredSession.normalizeBackendUrl(entry.backendUrl)
            if (normalizedUrl.isEmpty()) return@mapNotNull null
            PendingBackendRevocation(
                credentialId = credId,
                refreshToken = null,
                backendUrl = normalizedUrl,
                accountSubject = entry.accountSubject,
                requiresAuth = true
            )
        }.distinct()

    fun promoteLostEncryptedEntries(
        existingAuthEntries: List<PendingBackendRevocation>,
        recoveryMetadata: List<PendingBackendRevocation>
    ): List<PendingBackendRevocation> = merge(existingAuthEntries, recoveryMetadata)
}

class AuthStateManager private constructor(private val context: Context) {
    private val stateLock = Any()
    internal val appAuthRefreshLock = Any()
    internal val pendingUnsavedRefreshedAppAuth = AtomicReference<Pair<Long, AuthState>?>(null)
    private val sessionGeneration = AtomicLong(0L)
    private var lastObservedBackendUrl: String? = null
    private val currentAuthState: AtomicReference<AuthState?> = AtomicReference(null)
    @Volatile
    private var authStateBackendUrlCached: String? = null
    @Volatile
    private var authStateBackendUrlLoaded = false
    private val currentRestoredSessionRef: AtomicReference<RestoredSession?> = AtomicReference(null)
    @Volatile
    private var restoredSessionLoaded = false
    @Volatile
    private var pendingRestoreClearCached: Boolean? = null
    @Volatile
    private var pendingRevocationsCached: List<PendingBackendRevocation>? = null
    private val unpersistedRevocations = LinkedHashSet<PendingBackendRevocation>()
    internal val revocationEnqueueSequence = AtomicLong(0L)
    private val _revocationEnqueuedSignals = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val revocationEnqueuedSignals: SharedFlow<Unit> = _revocationEnqueuedSignals.asSharedFlow()
    private val aead: Aead?
    private val json = Json { ignoreUnknownKeys = true }

    val isSecureStorageAvailable: Boolean
        get() = aead != null

    init {
        aead = initializeAead()
    }

    private fun pendingAuthClearFile(): File = File(context.noBackupFilesDir, PENDING_AUTH_CLEAR_FILE_NAME)

    private fun writePendingLocalAuthClearMarker() {
        runCatching {
            val file = pendingAuthClearFile()
            file.parentFile?.mkdirs()
            if (!file.exists()) {
                file.createNewFile()
            }
        }.onFailure { e ->
            Log.w(TAG, "Failed to write pending local auth clear marker", e)
        }
    }

    private fun deletePendingLocalAuthClearMarker(): Boolean {
        return runCatching {
            val file = pendingAuthClearFile()
            if (!file.exists()) {
                true
            } else if (file.delete()) {
                true
            } else {
                Log.w(TAG, "Failed to delete pending local auth clear marker")
                false
            }
        }.getOrElse { e ->
            Log.w(TAG, "Failed to delete pending local auth clear marker", e)
            false
        }
    }

    @AnyThread
    fun hasPendingLocalAuthClear(): Boolean = synchronized(stateLock) {
        pendingAuthClearFile().exists()
    }

    /**
     * Persists the normalized backend URL bound to a specific OIDC authorization request [state]
     * so activity or process recreation cannot lose or substitute the originating backend.
     */
    @AnyThread
    fun savePendingAuthorizationBackend(state: String, backendUrl: String): Boolean = synchronized(stateLock) {
        val normalizedUrl = RestoredSession.normalizeBackendUrl(backendUrl)
        if (state.isBlank() || normalizedUrl.isEmpty()) {
            return false
        }
        runCatching {
            runBlocking {
                context.dataStore.edit { prefs ->
                    prefs[KEY_PENDING_AUTH_TX_STATE] = state
                    prefs[KEY_PENDING_AUTH_TX_BACKEND_URL] = normalizedUrl
                }
            }
            true
        }.getOrElse { e ->
            Log.w(TAG, "Failed to persist pending authorization backend binding", e)
            false
        }
    }

    /**
     * Atomically retrieves and clears the backend URL bound to the given OIDC authorization [state].
     * Returns `null` if no matching transaction binding was recorded.
     */
    @AnyThread
    fun consumePendingAuthorizationBackend(state: String?): String? = synchronized(stateLock) {
        if (state.isNullOrBlank()) {
            return null
        }
        runCatching {
            var matchedBackend: String? = null
            runBlocking {
                context.dataStore.edit { prefs ->
                    val storedState = prefs[KEY_PENDING_AUTH_TX_STATE]
                    val storedBackend = prefs[KEY_PENDING_AUTH_TX_BACKEND_URL]
                    if (storedState == state && !storedBackend.isNullOrBlank()) {
                        matchedBackend = RestoredSession.normalizeBackendUrl(storedBackend).ifBlank { null }
                        prefs.remove(KEY_PENDING_AUTH_TX_STATE)
                        prefs.remove(KEY_PENDING_AUTH_TX_BACKEND_URL)
                    }
                }
            }
            matchedBackend
        }.getOrElse { e ->
            Log.w(TAG, "Failed to read pending authorization backend binding", e)
            null
        }
    }

    enum class PendingRestoreClearStatus {
        CONFIRMED_PENDING,
        NOT_PENDING,
        READ_FAILED
    }

    private sealed interface PersistedSessionReadResult {
        data class Present(val session: RestoredSession) : PersistedSessionReadResult
        data object Absent : PersistedSessionReadResult
        data object Failed : PersistedSessionReadResult
    }

    @Serializable
    private data class InvalidatedRestoredSessionMarker(
        val tokenFingerprint: String,
        val backendUrl: String
    )

    private fun pendingRestoredInvalidationFile(): File =
        File(context.noBackupFilesDir, PENDING_RESTORED_INVALIDATION_FILE_NAME)

    private fun fingerprintToken(refreshToken: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(refreshToken.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(digest, Base64.NO_WRAP)
    }

    private fun writePendingRestoredInvalidationMarker(session: RestoredSession) {
        if (session.refreshToken.isBlank()) return
        runCatching {
            val file = pendingRestoredInvalidationFile()
            file.parentFile?.mkdirs()
            val marker = InvalidatedRestoredSessionMarker(
                tokenFingerprint = fingerprintToken(session.refreshToken),
                backendUrl = RestoredSession.normalizeBackendUrl(session.backendUrl)
            )
            file.writeText(json.encodeToString(marker), Charsets.UTF_8)
        }.onFailure { e ->
            Log.w(TAG, "Failed to write pending restored session invalidation marker", e)
        }
    }

    private fun readPendingRestoredInvalidationMarker(): InvalidatedRestoredSessionMarker? {
        val file = pendingRestoredInvalidationFile()
        if (!file.exists()) return null
        return runCatching {
            json.decodeFromString<InvalidatedRestoredSessionMarker>(file.readText(Charsets.UTF_8))
        }.getOrNull()
    }

    private fun deletePendingRestoredInvalidationMarker(): Boolean {
        return runCatching {
            val file = pendingRestoredInvalidationFile()
            !file.exists() || file.delete()
        }.getOrDefault(false)
    }

    /**
     * Retries durable deletion of persisted auth tokens if a previous logout/expiry could not
     * update DataStore. Before removing persisted tokens, reads any surviving persisted
     * [RestoredSession] (or local sync marker) so its issuer-side revocation is atomically
     * preserved in the same DataStore transaction.
     *
     * Distinguishes a read failure from a confirmed absent session: if persisted ciphertext
     * cannot be read/decrypted, retains the pending-clear marker and refuses to delete the
     * ciphertext without its revocation payload.
     *
     * Returns `true` ONLY when DataStore deletion succeeded AND the pending clear marker file
     * has been removed from disk.
     */
    @AnyThread
    fun retryPendingLocalAuthClearIfNeeded(): Boolean = synchronized(stateLock) {
        if (!pendingAuthClearFile().exists()) {
            return true
        }
        val survivingRestored = when (val readResult = readPersistedRestoredSessionDirect()) {
            is PersistedSessionReadResult.Present -> readResult.session
            PersistedSessionReadResult.Absent -> null
            PersistedSessionReadResult.Failed -> {
                Log.w(TAG, "Deferring pending local auth clear deletion because persisted RestoredSession could not be read")
                return false
            }
        }
        val pendingRevocation = if (survivingRestored != null) {
            buildRestoredSessionRevocation(survivingRestored)
        } else {
            readLocalSyncMarkerForExpiryRevocation()
        }
        val hasRevocation = pendingRevocation != null
            && (!pendingRevocation.credentialId.isNullOrBlank() || !pendingRevocation.refreshToken.isNullOrBlank())
        val updatedRevocations = if (hasRevocation) computeUpdatedPendingRevocations(pendingRevocation) else null
        val revocationPayload = updatedRevocations?.let { serializeRevocationPayload(it) }
        // Do not erase the last durable copy of an adopted RestoredSession if we couldn't
        // serialize its issuer-side revocation payload into the same transaction.
        if (survivingRestored != null && hasRevocation && revocationPayload == null) {
            Log.w(TAG, "Deferring pending local auth clear deletion until revocation payload can be persisted")
            return false
        }
        val persisted = clearPersistedAuthEntries(
            markPendingRestoreClear = true,
            revocationPayload = revocationPayload,
            removeRestoredSession = true
        )
        if (!persisted) {
            return false
        }
        pendingRestoreClearCached = true
        if (hasRevocation && updatedRevocations != null && revocationPayload != null) {
            pendingRevocationsCached = updatedRevocations
            unpersistedRevocations.clear()
            signalRevocationEnqueued()
        } else if (hasRevocation) {
            unpersistedRevocations.add(PendingRevocationQueueLogic.normalize(pendingRevocation))
            signalRevocationEnqueued()
        }
        currentAuthState.set(AuthState())
        authStateBackendUrlCached = null
        authStateBackendUrlLoaded = true
        currentRestoredSessionRef.set(null)
        restoredSessionLoaded = true
        deletePendingRestoredInvalidationMarker()
        deletePendingLocalAuthClearMarker()
    }

    @AnyThread
    fun hasUnpersistedRevocations(): Boolean = synchronized(stateLock) {
        unpersistedRevocations.isNotEmpty()
    }

    private fun signalRevocationEnqueued() {
        revocationEnqueueSequence.incrementAndGet()
        _revocationEnqueuedSignals.tryEmit(Unit)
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
    fun getPendingRestoreCredentialClearStatus(): PendingRestoreClearStatus = synchronized(stateLock) {
        if (pendingAuthClearFile().exists()) {
            return PendingRestoreClearStatus.CONFIRMED_PENDING
        }
        pendingRestoreClearCached?.let { cached ->
            return if (cached) {
                PendingRestoreClearStatus.CONFIRMED_PENDING
            } else {
                PendingRestoreClearStatus.NOT_PENDING
            }
        }
        val stored = try {
            runBlocking {
                context.dataStore.data.map { it[KEY_PENDING_RESTORE_CLEAR] ?: false }.first()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read pending restore credential clear flag; deferring silent restore without clearing key", e)
            return PendingRestoreClearStatus.READ_FAILED
        }
        pendingRestoreClearCached = stored
        if (stored) PendingRestoreClearStatus.CONFIRMED_PENDING else PendingRestoreClearStatus.NOT_PENDING
    }

    @AnyThread
    fun hasPendingRestoreCredentialClear(): Boolean =
        getPendingRestoreCredentialClearStatus() != PendingRestoreClearStatus.NOT_PENDING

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
            val merged = PendingRevocationQueueLogic.merge(persisted, unpersistedRevocations)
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
     * Enqueues issuer-side revocation work and signals background drain. If DataStore read or
     * encryption/write fails, retains the entry in memory (without overwriting unread persisted
     * storage) and returns `false` so callers know durable persistence has not yet succeeded.
     */
    @AnyThread
    fun enqueuePendingBackendRevocation(revocation: PendingBackendRevocation): Boolean = synchronized(stateLock) {
        if (revocation.credentialId.isNullOrBlank() && revocation.refreshToken.isNullOrBlank()) {
            return true
        }
        val normalized = PendingRevocationQueueLogic.normalize(revocation)
        val persisted = loadPendingBackendRevocationsLocked()
        if (persisted == null) {
            unpersistedRevocations.add(normalized)
            signalRevocationEnqueued()
            return false
        }
        val merged = PendingRevocationQueueLogic.merge(persisted, unpersistedRevocations + normalized)
        if (writePendingBackendRevocationsLocked(merged)) {
            pendingRevocationsCached = merged
            unpersistedRevocations.clear()
            signalRevocationEnqueued()
            return true
        }
        unpersistedRevocations.add(normalized)
        signalRevocationEnqueued()
        false
    }

    @AnyThread
    fun removePendingBackendRevocation(revocation: PendingBackendRevocation) {
        synchronized(stateLock) {
            val normalized = PendingRevocationQueueLogic.normalize(revocation)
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

    private data class SerializedRevocationPayload(
        val authEntriesJson: String?,
        val encryptedSecretEntries: String?,
        val recoveryMetadataJson: String?
    )

    /**
     * Loads persisted pending revocations from DataStore (combining keystore-independent
     * authenticated revocations with Tink-encrypted anonymous refresh-token revocations).
     * Returns `null` if reading or decrypting existing encrypted entries failed so callers
     * never mistake a failed read for an empty queue.
     */
    private fun loadPendingBackendRevocationsLocked(): List<PendingBackendRevocation>? {
        pendingRevocationsCached?.let { return it }
        val loaded = try {
            val prefs = runBlocking { context.dataStore.data.first() }
            val authJson = prefs[KEY_PENDING_AUTH_REVOCATIONS_JSON]
            val authEntries = if (authJson.isNullOrBlank()) {
                emptyList()
            } else {
                json.decodeFromString<List<PendingBackendRevocation>>(authJson)
            }
            val encryptedBase64 = prefs[KEY_PENDING_BACKEND_REVOCATIONS_ENCRYPTED]
            val secretEntries = if (encryptedBase64.isNullOrBlank()) {
                emptyList()
            } else {
                val primitive = aead ?: return null
                val decrypted = primitive.decrypt(Base64.decode(encryptedBase64, Base64.DEFAULT), null)
                json.decodeFromString<List<PendingBackendRevocation>>(String(decrypted, Charsets.UTF_8))
            }
            PendingRevocationQueueLogic.merge(authEntries, secretEntries)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read pending backend revocations; keeping cache unset for retry", e)
            return null
        }
        pendingRevocationsCached = loaded
        return loaded
    }

    private fun serializeRevocationPayload(list: List<PendingBackendRevocation>): SerializedRevocationPayload? {
        val (authEntries, secretEntries) = PendingRevocationQueueLogic.partitionForStorage(list)
        val authJson = if (authEntries.isEmpty()) null else json.encodeToString(authEntries)
        val encryptedSecrets = if (secretEntries.isEmpty()) {
            null
        } else {
            val encrypted = encryptPendingBackendRevocations(secretEntries) ?: return null
            encrypted
        }
        val recoveryMetadata = PendingRevocationQueueLogic.extractRecoveryMetadata(secretEntries)
        val recoveryJson = if (recoveryMetadata.isEmpty()) null else json.encodeToString(recoveryMetadata)
        return SerializedRevocationPayload(
            authEntriesJson = authJson,
            encryptedSecretEntries = encryptedSecrets,
            recoveryMetadataJson = recoveryJson
        )
    }

    private fun encryptPendingBackendRevocations(list: List<PendingBackendRevocation>): String? {
        if (list.isEmpty()) return null
        val primitive = aead ?: return null
        return try {
            val serialized = json.encodeToString(list)
            val encrypted = primitive.encrypt(serialized.toByteArray(Charsets.UTF_8), null)
            Base64.encodeToString(encrypted, Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to encrypt pending backend revocations", e)
            null
        }
    }

    private fun writePendingBackendRevocationsLocked(list: List<PendingBackendRevocation>): Boolean {
        return try {
            val payload = serializeRevocationPayload(list) ?: run {
                Log.w(TAG, "Cannot persist secret pending backend revocations: Tink AEAD encryption unavailable")
                return false
            }
            runBlocking {
                context.dataStore.edit { prefs ->
                    applyRevocationPayload(prefs, payload)
                }
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to persist pending backend revocations", e)
            false
        }
    }

    private fun applyRevocationPayload(
        prefs: androidx.datastore.preferences.core.MutablePreferences,
        payload: SerializedRevocationPayload
    ) {
        if (payload.authEntriesJson == null) {
            prefs.remove(KEY_PENDING_AUTH_REVOCATIONS_JSON)
        } else {
            prefs[KEY_PENDING_AUTH_REVOCATIONS_JSON] = payload.authEntriesJson
        }
        if (payload.encryptedSecretEntries == null) {
            prefs.remove(KEY_PENDING_BACKEND_REVOCATIONS_ENCRYPTED)
        } else {
            prefs[KEY_PENDING_BACKEND_REVOCATIONS_ENCRYPTED] = payload.encryptedSecretEntries
        }
        if (payload.recoveryMetadataJson == null) {
            prefs.remove(KEY_PENDING_RECOVERY_METADATA_JSON)
        } else {
            prefs[KEY_PENDING_RECOVERY_METADATA_JSON] = payload.recoveryMetadataJson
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
                context.dataStore.edit { prefs ->
                    val hadEncryptedRevocations = prefs.contains(KEY_PENDING_BACKEND_REVOCATIONS_ENCRYPTED)
                    val existingAuth = prefs[KEY_PENDING_AUTH_REVOCATIONS_JSON]?.let { raw ->
                        runCatching { json.decodeFromString<List<PendingBackendRevocation>>(raw) }.getOrNull()
                    } ?: emptyList()
                    val recoveryMeta = prefs[KEY_PENDING_RECOVERY_METADATA_JSON]?.let { raw ->
                        runCatching { json.decodeFromString<List<PendingBackendRevocation>>(raw) }.getOrNull()
                    } ?: emptyList()
                    if (recoveryMeta.isNotEmpty()) {
                        val promoted = PendingRevocationQueueLogic.promoteLostEncryptedEntries(
                            existingAuthEntries = existingAuth,
                            recoveryMetadata = recoveryMeta
                        )
                        if (promoted.isNotEmpty()) {
                            prefs[KEY_PENDING_AUTH_REVOCATIONS_JSON] = json.encodeToString(promoted)
                        }
                    }
                    if (hadEncryptedRevocations || recoveryMeta.isNotEmpty()) {
                        prefs.remove(KEY_PENDING_BACKEND_REVOCATIONS_ENCRYPTED)
                        prefs.remove(KEY_PENDING_RECOVERY_METADATA_JSON)
                        prefs[KEY_PENDING_RESTORE_CLEAR] = true
                        pendingRestoreClearCached = true
                    }
                    prefs.remove(KEY_STATE_ENCRYPTED)
                    prefs.remove(KEY_STATE_BACKEND_URL)
                    prefs.remove(KEY_RESTORED_SESSION_ENCRYPTED)
                }
            }
            pendingRevocationsCached = null
            authStateBackendUrlCached = null
            authStateBackendUrlLoaded = true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to clear stale encrypted auth DataStore", e)
        }
    }

    @get:AnyThread
    val currentSessionGeneration: Long
        get() = sessionGeneration.get()

    @get:AnyThread
    val currentAuthStateBackendUrl: String?
        get() {
            if (authStateBackendUrlLoaded) {
                return authStateBackendUrlCached
            }
            synchronized(stateLock) {
                if (!authStateBackendUrlLoaded) {
                    if (pendingAuthClearFile().exists() && !retryPendingLocalAuthClearIfNeeded()) {
                        return null
                    }
                    authStateBackendUrlCached = runCatching {
                        runBlocking {
                            context.dataStore.data.map { it[KEY_STATE_BACKEND_URL] }.first()
                        }
                    }.getOrNull()?.takeIf { it.isNotBlank() }
                    authStateBackendUrlLoaded = true
                }
                return authStateBackendUrlCached
            }
        }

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

    /**
     * Ensures any prior incomplete local sign-out has fully finished (both DataStore deletion and
     * marker removal) before accepting a replacement session, so an old logout marker can never
     * later delete a newly persisted sign-in.
     */
    private fun ensurePendingLocalClearFinishedLocked(): Boolean {
        if (!pendingAuthClearFile().exists()) {
            return true
        }
        return retryPendingLocalAuthClearIfNeeded()
    }

    @AnyThread
    fun replace(state: AuthState, backendUrl: String? = null): AuthState = synchronized(stateLock) {
        if (!ensurePendingLocalClearFinishedLocked()) {
            throw IllegalStateException("Cannot persist AuthState while pending local auth clear is incomplete")
        }
        val normalizedBackendUrl = backendUrl?.let { RestoredSession.normalizeBackendUrl(it) }?.ifBlank { null }
            ?: if (state.isAuthorized) currentAuthStateBackendUrl else null
        if (!writeState(state, backendUrl = normalizedBackendUrl, clearRestoredSession = state.isAuthorized)) {
            throw IllegalStateException("Failed to persist AuthState securely")
        }
        currentAuthState.set(state)
        authStateBackendUrlCached = if (state.isAuthorized) normalizedBackendUrl else null
        authStateBackendUrlLoaded = true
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
     * since [expectedGeneration] was captured. Preserves the session's original backend binding.
     */
    @AnyThread
    fun replaceIfGenerationMatches(expectedGeneration: Long, state: AuthState): Boolean = synchronized(stateLock) {
        if (sessionGeneration.get() != expectedGeneration) {
            Log.d(TAG, "Discarding stale AppAuth state update due to generation change")
            return false
        }
        if (!ensurePendingLocalClearFinishedLocked()) {
            throw IllegalStateException("Cannot persist AuthState while pending local auth clear is incomplete")
        }
        val boundBackendUrl = if (state.isAuthorized) currentAuthStateBackendUrl else null
        if (!writeState(state, backendUrl = boundBackendUrl, clearRestoredSession = state.isAuthorized)) {
            throw IllegalStateException("Failed to persist AuthState securely")
        }
        currentAuthState.set(state)
        authStateBackendUrlCached = boundBackendUrl
        authStateBackendUrlLoaded = true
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
        if (!ensurePendingLocalClearFinishedLocked()) {
            return false
        }
        if (!writeRestoredSession(session)) {
            return false
        }
        sessionGeneration.incrementAndGet()
        currentRestoredSessionRef.set(session)
        restoredSessionLoaded = true
        currentAuthState.set(AuthState())
        authStateBackendUrlCached = null
        authStateBackendUrlLoaded = true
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
            if (!ensurePendingLocalClearFinishedLocked()) {
                return false
            }
            if (!writeRestoredSession(session)) {
                return false
            }
            sessionGeneration.incrementAndGet()
            currentRestoredSessionRef.set(session)
            restoredSessionLoaded = true
            currentAuthState.set(AuthState())
            authStateBackendUrlCached = null
            authStateBackendUrlLoaded = true
            true
        }

    @AnyThread
    fun saveRestoredSessionIfGenerationMatches(expectedGeneration: Long, session: RestoredSession): Boolean =
        synchronized(stateLock) {
            if (sessionGeneration.get() != expectedGeneration) {
                Log.d(TAG, "Discarding stale restored session refresh due to generation change")
                return false
            }
            if (!ensurePendingLocalClearFinishedLocked()) {
                return false
            }
            if (!writeRestoredSession(session)) {
                return false
            }
            currentRestoredSessionRef.set(session)
            restoredSessionLoaded = true
            currentAuthState.set(AuthState())
            authStateBackendUrlCached = null
            authStateBackendUrlLoaded = true
            true
        }

    @AnyThread
    fun clearAuthState(
        markPendingRestoreClear: Boolean = true,
        pendingRevocation: PendingBackendRevocation? = null
    ): Long = synchronized(stateLock) {
        clearAuthStateLocked(
            markPendingRestoreClear = markPendingRestoreClear,
            pendingRevocation = pendingRevocation
        ).newGeneration
    }

    /**
     * Atomically captures the active [RestoredSession] (if any) under [stateLock], queues its
     * issuer-side revocation, clears persisted & in-memory auth tokens, and advances
     * [sessionGeneration] so an in-flight refresh cannot rotate the token between capture and clear.
     */
    @AnyThread
    fun clearAuthStateForLogout(markPendingRestoreClear: Boolean = true): LogoutClearResult = synchronized(stateLock) {
        val activeRestored = currentRestoredSession
        val pendingRevocation = activeRestored?.let { buildRestoredSessionRevocation(it) }
        clearAuthStateLocked(
            markPendingRestoreClear = markPendingRestoreClear,
            pendingRevocation = pendingRevocation,
            capturedRestoredSession = activeRestored
        )
    }

    /**
     * Clears local authentication state only if [sessionGeneration] still equals [expectedGeneration].
     * Atomically persists both the durable pending-restore-clear flag and an issuer-side revocation
     * entry (from either an active [RestoredSession] or a backfilled AppAuth local sync marker) in
     * the same DataStore transaction that removes local auth tokens.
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
            buildRestoredSessionRevocation(expiredSession)
        } else {
            readLocalSyncMarkerForExpiryRevocation()
        }
        clearAuthStateLocked(
            markPendingRestoreClear = true,
            pendingRevocation = expiredRevocation,
            capturedRestoredSession = expiredSession
        ).newGeneration
    }

    private fun buildRestoredSessionRevocation(session: RestoredSession): PendingBackendRevocation? {
        if (session.credentialId.isNullOrBlank() && session.refreshToken.isBlank()) {
            return null
        }
        val subject = session.accountSubject.ifBlank {
            RestoreCredentialManager.extractSubjectFromJwt(session.accessToken).orEmpty()
        }
        return PendingBackendRevocation(
            credentialId = session.credentialId,
            refreshToken = session.refreshToken,
            backendUrl = RestoredSession.normalizeBackendUrl(session.backendUrl),
            accountSubject = subject,
            requiresAuth = false
        )
    }

    private fun clearAuthStateLocked(
        markPendingRestoreClear: Boolean,
        pendingRevocation: PendingBackendRevocation?,
        capturedRestoredSession: RestoredSession? = null
    ): LogoutClearResult {
        val hasRevocation = pendingRevocation != null
            && (!pendingRevocation.credentialId.isNullOrBlank() || !pendingRevocation.refreshToken.isNullOrBlank())
        val updatedRevocations = if (hasRevocation) computeUpdatedPendingRevocations(pendingRevocation) else null
        val revocationPayload = updatedRevocations?.let { serializeRevocationPayload(it) }
        // Never erase the last durable copy of an adopted RestoredSession if reading or
        // serializing the revocation queue failed; also preserve any previously backend-switched
        // restored session ciphertext if its invalidation handoff has not yet completed.
        val invalidationReconciled = if (capturedRestoredSession == null && pendingRestoredInvalidationFile().exists()) {
            reconcilePendingRestoredInvalidationLocked()
        } else {
            true
        }
        val deferRestoredSessionDeletion = !invalidationReconciled || (capturedRestoredSession != null
            && hasRevocation
            && revocationPayload == null)
        val persisted = clearPersistedAuthEntries(
            markPendingRestoreClear = markPendingRestoreClear || deferRestoredSessionDeletion,
            revocationPayload = revocationPayload,
            removeRestoredSession = !deferRestoredSessionDeletion
        )
        val localAuthClearedDurably = if (!persisted || deferRestoredSessionDeletion) {
            writePendingLocalAuthClearMarker()
            false
        } else {
            deletePendingRestoredInvalidationMarker()
            deletePendingLocalAuthClearMarker()
        }
        if (markPendingRestoreClear || !localAuthClearedDurably) {
            pendingRestoreClearCached = true
        }
        val revocationPersisted = if (!hasRevocation) {
            true
        } else if (persisted && updatedRevocations != null && revocationPayload != null) {
            pendingRevocationsCached = updatedRevocations
            unpersistedRevocations.clear()
            signalRevocationEnqueued()
            true
        } else {
            unpersistedRevocations.add(PendingRevocationQueueLogic.normalize(pendingRevocation))
            signalRevocationEnqueued()
            false
        }
        val newGeneration = sessionGeneration.incrementAndGet()
        pendingUnsavedRefreshedAppAuth.set(null)
        currentAuthState.set(AuthState())
        authStateBackendUrlCached = null
        authStateBackendUrlLoaded = true
        currentRestoredSessionRef.set(null)
        restoredSessionLoaded = true
        return LogoutClearResult(
            newGeneration = newGeneration,
            clearedRestoredSession = capturedRestoredSession,
            revocationPersisted = revocationPersisted,
            localAuthClearedDurably = localAuthClearedDurably
        )
    }

    private fun readLocalSyncMarkerForExpiryRevocation(): PendingBackendRevocation? {
        return runCatching {
            val markerFile = File(context.noBackupFilesDir, RestoreCredentialManager.MARKER_FILE_NAME)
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
        return PendingRevocationQueueLogic.merge(persisted, unpersistedRevocations + addition)
    }

    /**
     * Invalidates any in-flight restoration tied to the previous backend (even when no session is
     * currently stored) and clears any active restored session bound to a different backend URL,
     * atomically handing its refresh token to the issuer-bound revocation queue.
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
        discardMismatchedRestoredSessionLocked(session)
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
        discardMismatchedRestoredSessionLocked(session)
        true
    }

    private fun discardMismatchedRestoredSessionLocked(session: RestoredSession) {
        val revocation = buildRestoredSessionRevocation(session)
        val updatedRevocations = revocation?.let { computeUpdatedPendingRevocations(it) }
        val revocationPayload = updatedRevocations?.let { serializeRevocationPayload(it) }
        val canDeleteDurably = revocation == null || revocationPayload != null
        val persisted = if (canDeleteDurably) {
            clearPersistedRestoredSessionOnly(revocationPayload)
        } else {
            false
        }
        if (persisted) {
            deletePendingRestoredInvalidationMarker()
        } else {
            // Retain persisted ciphertext so its refresh token is not lost, while durably marking
            // ONLY this specific session as invalidated so switching back to the previous backend
            // or restarting cannot resurrect it (without affecting any later sign-in).
            writePendingRestoredInvalidationMarker(session)
        }
        if (revocation != null) {
            if (persisted && updatedRevocations != null && revocationPayload != null) {
                pendingRevocationsCached = updatedRevocations
                unpersistedRevocations.clear()
            } else {
                unpersistedRevocations.add(PendingRevocationQueueLogic.normalize(revocation))
            }
            signalRevocationEnqueued()
        }
        currentRestoredSessionRef.set(null)
        restoredSessionLoaded = true
    }

    /**
     * If a prior backend switch left a session-specific invalidation marker because DataStore or
     * queue serialization failed, retries handing off that discarded session's revocation before
     * loading or overwriting `KEY_RESTORED_SESSION_ENCRYPTED`.
     *
     * @return `true` if no unresolved matching invalidated session remains blocking a write.
     */
    private fun reconcilePendingRestoredInvalidationLocked(): Boolean {
        val marker = readPendingRestoredInvalidationMarker() ?: return true
        return when (val readResult = readPersistedRestoredSessionDirect()) {
            is PersistedSessionReadResult.Absent -> {
                deletePendingRestoredInvalidationMarker()
                true
            }
            is PersistedSessionReadResult.Failed -> false
            is PersistedSessionReadResult.Present -> {
                val persistedSession = readResult.session
                if (fingerprintToken(persistedSession.refreshToken) != marker.tokenFingerprint) {
                    // Persisted session is a newer sign-in, not the discarded session.
                    deletePendingRestoredInvalidationMarker()
                    true
                } else {
                    val revocation = buildRestoredSessionRevocation(persistedSession)
                    val updatedRevocations = revocation?.let { computeUpdatedPendingRevocations(it) }
                    val revocationPayload = updatedRevocations?.let { serializeRevocationPayload(it) }
                    if (revocation != null && revocationPayload == null) {
                        return false
                    }
                    val cleared = clearPersistedRestoredSessionOnly(revocationPayload)
                    if (!cleared) {
                        return false
                    }
                    if (revocation != null && updatedRevocations != null && revocationPayload != null) {
                        pendingRevocationsCached = updatedRevocations
                        unpersistedRevocations.clear()
                        signalRevocationEnqueued()
                    }
                    deletePendingRestoredInvalidationMarker()
                }
            }
        }
    }

    private fun clearPersistedRestoredSessionOnly(revocationPayload: SerializedRevocationPayload?): Boolean {
        return try {
            runBlocking {
                context.dataStore.edit { prefs ->
                    if (revocationPayload != null) {
                        applyRevocationPayload(prefs, revocationPayload)
                    }
                    prefs.remove(KEY_RESTORED_SESSION_ENCRYPTED)
                }
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to clear restored session for previous backend", e)
            false
        }
    }

    private fun clearPersistedAuthEntries(
        markPendingRestoreClear: Boolean,
        revocationPayload: SerializedRevocationPayload?,
        removeRestoredSession: Boolean = true
    ): Boolean {
        return try {
            runBlocking {
                context.dataStore.edit { prefs ->
                    if (markPendingRestoreClear) {
                        prefs[KEY_PENDING_RESTORE_CLEAR] = true
                    }
                    if (revocationPayload != null) {
                        applyRevocationPayload(prefs, revocationPayload)
                    }
                    prefs.remove(KEY_STATE_ENCRYPTED)
                    prefs.remove(KEY_STATE_BACKEND_URL)
                    if (removeRestoredSession) {
                        prefs.remove(KEY_RESTORED_SESSION_ENCRYPTED)
                    }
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
        if (pendingAuthClearFile().exists()) {
            retryPendingLocalAuthClearIfNeeded()
            return AuthState()
        }
        val primitive = aead ?: return AuthState()
        return try {
            val prefs = runBlocking { context.dataStore.data.first() }
            val encryptedBase64 = prefs[KEY_STATE_ENCRYPTED]
            authStateBackendUrlCached = prefs[KEY_STATE_BACKEND_URL]?.takeIf { it.isNotBlank() }
            authStateBackendUrlLoaded = true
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
    private fun writeState(state: AuthState?, backendUrl: String?, clearRestoredSession: Boolean): Boolean {
        val primitive = aead
        if (primitive == null) {
            Log.e(TAG, "Cannot persist AuthState: Tink AEAD unavailable")
            return false
        }
        if (clearRestoredSession && pendingRestoredInvalidationFile().exists()) {
            if (!reconcilePendingRestoredInvalidationLocked()) {
                Log.w(TAG, "Cannot overwrite invalidated RestoredSession until its revocation handoff completes")
                return false
            }
        }
        return try {
            runBlocking {
                context.dataStore.edit { prefs ->
                    if (state == null) {
                        prefs.remove(KEY_STATE_ENCRYPTED)
                        prefs.remove(KEY_STATE_BACKEND_URL)
                    } else {
                        val stateJson = state.jsonSerializeString()
                        val encryptedBytes = primitive.encrypt(stateJson.toByteArray(Charsets.UTF_8), null)
                        val encryptedBase64 = Base64.encodeToString(encryptedBytes, Base64.NO_WRAP)
                        prefs[KEY_STATE_ENCRYPTED] = encryptedBase64
                        if (!backendUrl.isNullOrBlank()) {
                            prefs[KEY_STATE_BACKEND_URL] = backendUrl
                        } else if (!state.isAuthorized) {
                            prefs.remove(KEY_STATE_BACKEND_URL)
                        }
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
    private fun readPersistedRestoredSessionDirect(): PersistedSessionReadResult {
        return try {
            val encryptedBase64 = runBlocking {
                context.dataStore.data.map { it[KEY_RESTORED_SESSION_ENCRYPTED] }.first()
            } ?: return PersistedSessionReadResult.Absent
            val primitive = aead ?: return PersistedSessionReadResult.Failed
            val encryptedBytes = Base64.decode(encryptedBase64, Base64.DEFAULT)
            val decryptedBytes = primitive.decrypt(encryptedBytes, null)
            PersistedSessionReadResult.Present(
                json.decodeFromString<RestoredSession>(String(decryptedBytes, Charsets.UTF_8))
            )
        } catch (ex: Exception) {
            Log.w(TAG, "Failed to read stored RestoredSession; distinguishing read failure from absence", ex)
            PersistedSessionReadResult.Failed
        }
    }

    @AnyThread
    private fun readRestoredSession(): RestoredSession? {
        if (pendingAuthClearFile().exists()) {
            retryPendingLocalAuthClearIfNeeded()
            return null
        }
        val invalidationMarker = readPendingRestoredInvalidationMarker()
        return when (val readResult = readPersistedRestoredSessionDirect()) {
            is PersistedSessionReadResult.Absent -> {
                if (invalidationMarker != null) {
                    deletePendingRestoredInvalidationMarker()
                }
                null
            }
            is PersistedSessionReadResult.Failed -> null
            is PersistedSessionReadResult.Present -> {
                val session = readResult.session
                if (invalidationMarker != null
                    && fingerprintToken(session.refreshToken) == invalidationMarker.tokenFingerprint
                ) {
                    reconcilePendingRestoredInvalidationLocked()
                    null
                } else {
                    if (invalidationMarker != null) {
                        deletePendingRestoredInvalidationMarker()
                    }
                    session
                }
            }
        }
    }

    @AnyThread
    private fun writeRestoredSession(session: RestoredSession?): Boolean {
        val primitive = aead
        if (primitive == null) {
            Log.e(TAG, "Cannot persist RestoredSession: Tink AEAD unavailable")
            return false
        }
        if (pendingRestoredInvalidationFile().exists() && !reconcilePendingRestoredInvalidationLocked()) {
            Log.w(TAG, "Cannot overwrite invalidated RestoredSession until its revocation handoff completes")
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
                        prefs.remove(KEY_STATE_BACKEND_URL)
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
        private const val PENDING_AUTH_CLEAR_FILE_NAME = "pending_auth_clear.flag"
        private const val PENDING_RESTORED_INVALIDATION_FILE_NAME = "pending_restored_invalidation.json"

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
        private val KEY_STATE_BACKEND_URL = stringPreferencesKey("state_backend_url")
        private val KEY_RESTORED_SESSION_ENCRYPTED = stringPreferencesKey("restored_session_encrypted")
        private val KEY_PENDING_RESTORE_CLEAR = booleanPreferencesKey("pending_restore_clear")
        private val KEY_PENDING_AUTH_TX_STATE = stringPreferencesKey("pending_auth_tx_state")
        private val KEY_PENDING_AUTH_TX_BACKEND_URL = stringPreferencesKey("pending_auth_tx_backend_url")
        private val KEY_PENDING_AUTH_REVOCATIONS_JSON =
            stringPreferencesKey("pending_auth_revocations_json")
        private val KEY_PENDING_RECOVERY_METADATA_JSON =
            stringPreferencesKey("pending_recovery_metadata_json")
        private val KEY_PENDING_BACKEND_REVOCATIONS_ENCRYPTED =
            stringPreferencesKey("pending_backend_revocations_encrypted")
    }
}
