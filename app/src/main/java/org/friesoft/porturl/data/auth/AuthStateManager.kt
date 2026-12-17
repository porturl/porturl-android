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
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.friesoft.porturl.data.security.SecretStore
import java.io.File
import java.io.FileOutputStream
import java.lang.ref.WeakReference
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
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

    /**
     * Strictly verifies that [requestUrl] targets the exact scheme, host, port, and base path
     * prefix (on segment boundaries) bound to this restored session so a bearer token can never
     * be attached to a request rewritten for another backend.
     */
    fun matchesRequestUrl(requestUrl: HttpUrl): Boolean =
        matchesRequestUrl(backendUrl, requestUrl)

    companion object {
        /**
         * Strictly verifies that [requestUrl] targets the exact scheme, host, port, and base path
         * prefix (on segment boundaries) of [boundBackendUrl]. Treats a null or blank
         * [boundBackendUrl] as a mismatch (fail closed).
         */
        fun matchesRequestUrl(boundBackendUrl: String?, requestUrl: HttpUrl): Boolean {
            val normalizedBoundUrl = boundBackendUrl?.let { normalizeBackendUrl(it) }.orEmpty()
            if (normalizedBoundUrl.isEmpty()) {
                return false
            }
            val expectedBase = normalizedBoundUrl.toHttpUrlOrNull() ?: return false
            if (!requestUrl.scheme.equals(expectedBase.scheme, ignoreCase = true)
                || !requestUrl.host.equals(expectedBase.host, ignoreCase = true)
                || requestUrl.port != expectedBase.port
            ) {
                return false
            }
            val baseSegments = expectedBase.encodedPathSegments.filter { it.isNotEmpty() }
            val requestSegments = requestUrl.encodedPathSegments.filter { it.isNotEmpty() }
            if (requestSegments.size < baseSegments.size) {
                return false
            }
            return baseSegments.indices.all { idx -> requestSegments[idx] == baseSegments[idx] }
        }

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
    val clearedAppAuthState: AuthState? = null,
    val clearedAppAuthBackendUrl: String? = null,
    val revocationPersisted: Boolean,
    val localAuthClearedDurably: Boolean,
    val localClearDurablyRecorded: Boolean = localAuthClearedDurably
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
    private val appAuthSessionId = AtomicLong(0L)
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
    private val pendingRestoreClearToken = AtomicLong(0L)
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
        synchronized(stateLock) {
            if (pendingKeysetResetFile().exists()) {
                completePendingKeysetResetCleanupLocked()
            }
        }
    }

    @get:AnyThread
    val currentAppAuthSessionId: Long
        get() = appAuthSessionId.get()

    @get:AnyThread
    val currentPendingRestoreClearToken: Long
        get() = pendingRestoreClearToken.get()

    @AnyThread
    internal fun retainPendingRefreshedAppAuth(expectedAppAuthSessionId: Long, state: AuthState) =
        synchronized(stateLock) {
            if (appAuthSessionId.get() == expectedAppAuthSessionId) {
                pendingUnsavedRefreshedAppAuth.set(expectedAppAuthSessionId to state)
            }
        }

    @AnyThread
    internal fun clearPendingRefreshedAppAuthIfMatches(pair: Pair<Long, AuthState>) {
        pendingUnsavedRefreshedAppAuth.compareAndSet(pair, null)
    }

    private fun writeFileAtomically(target: File, bytes: ByteArray): Boolean {
        val parent = target.parentFile
        val tempFile = File(parent ?: context.noBackupFilesDir, "${target.name}.tmp")
        return try {
            parent?.mkdirs()
            FileOutputStream(tempFile).use { fos ->
                fos.write(bytes)
                fos.flush()
                fos.fd.sync()
            }
            try {
                Files.move(
                    tempFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tempFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            true
        } catch (e: Exception) {
            deleteFileQuietly(tempFile)
            Log.w(TAG, "Atomic file write failed for ${target.name}", e)
            false
        }
    }

    private fun deleteFileQuietly(file: File) {
        try {
            if (file.exists() && !file.delete()) {
                Log.d(TAG, "Best-effort delete did not remove ${file.name}")
            }
        } catch (_: Exception) {
            // Best-effort cleanup
        }
    }

    private fun pendingKeysetResetFile(): File = File(context.noBackupFilesDir, PENDING_KEYSET_RESET_FILE_NAME)

    private fun pendingAuthClearFile(): File = File(context.noBackupFilesDir, PENDING_AUTH_CLEAR_FILE_NAME)

    private fun writePendingLocalAuthClearMarker(): Boolean {
        return runCatching {
            val file = pendingAuthClearFile()
            file.parentFile?.mkdirs()
            file.exists() || file.createNewFile()
        }.getOrElse { e ->
            Log.w(TAG, "Failed to write pending local auth clear marker", e)
            false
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

    private sealed interface RestoredSessionLoadResult {
        data class Present(val session: RestoredSession) : RestoredSessionLoadResult
        data object Absent : RestoredSessionLoadResult
        data object Failed : RestoredSessionLoadResult
    }

    @Serializable
    private data class InvalidatedRestoredSessionMarker(
        val tokenFingerprint: String,
        val backendUrl: String
    )

    private sealed interface PendingInvalidationMarkerReadResult {
        data class Present(val marker: InvalidatedRestoredSessionMarker) : PendingInvalidationMarkerReadResult
        data object Absent : PendingInvalidationMarkerReadResult
        data object Unreadable : PendingInvalidationMarkerReadResult
    }

    private fun pendingRestoredInvalidationFile(): File =
        File(context.noBackupFilesDir, PENDING_RESTORED_INVALIDATION_FILE_NAME)

    private fun pendingSecretRevocationsFallbackFile(): File =
        File(context.noBackupFilesDir, PENDING_SECRET_REVOCATIONS_FALLBACK_FILE_NAME)

    private fun pendingAuthRevocationsFallbackFile(): File =
        File(context.noBackupFilesDir, PENDING_AUTH_REVOCATIONS_FALLBACK_FILE_NAME)

    private fun fingerprintToken(refreshToken: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(refreshToken.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(digest, Base64.NO_WRAP)
    }

    private fun writePendingRestoredInvalidationMarker(session: RestoredSession): Boolean {
        if (session.refreshToken.isBlank()) return true
        val marker = InvalidatedRestoredSessionMarker(
            tokenFingerprint = fingerprintToken(session.refreshToken),
            backendUrl = RestoredSession.normalizeBackendUrl(session.backendUrl)
        )
        val payloadBytes = runCatching {
            json.encodeToString(marker).toByteArray(Charsets.UTF_8)
        }.getOrElse { e ->
            Log.w(TAG, "Failed to serialize pending restored session invalidation marker", e)
            return false
        }
        return writeFileAtomically(pendingRestoredInvalidationFile(), payloadBytes)
    }

    private fun readPendingRestoredInvalidationMarker(): PendingInvalidationMarkerReadResult {
        val file = pendingRestoredInvalidationFile()
        if (!file.exists()) return PendingInvalidationMarkerReadResult.Absent
        return try {
            val parsed = json.decodeFromString<InvalidatedRestoredSessionMarker>(file.readText(Charsets.UTF_8))
            if (parsed.tokenFingerprint.isBlank()) {
                PendingInvalidationMarkerReadResult.Unreadable
            } else {
                PendingInvalidationMarkerReadResult.Present(parsed)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Pending restored session invalidation marker exists but is unreadable", e)
            PendingInvalidationMarkerReadResult.Unreadable
        }
    }

    private fun deletePendingRestoredInvalidationMarker(): Boolean {
        return runCatching {
            val file = pendingRestoredInvalidationFile()
            !file.exists() || file.delete()
        }.getOrDefault(false)
    }

    private fun readFallbackSecretRevocationsLocked(): Pair<Boolean, List<PendingBackendRevocation>> {
        val file = pendingSecretRevocationsFallbackFile()
        if (!file.exists()) return true to emptyList()
        val primitive = aead ?: return false to emptyList()
        return try {
            val decrypted = primitive.decrypt(file.readBytes(), null)
            true to json.decodeFromString<List<PendingBackendRevocation>>(String(decrypted, Charsets.UTF_8))
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read encrypted fallback pending revocations", e)
            false to emptyList()
        }
    }

    private fun writeFallbackSecretRevocationsLocked(entries: List<PendingBackendRevocation>): Boolean {
        val file = pendingSecretRevocationsFallbackFile()
        if (entries.isEmpty()) {
            return runCatching { !file.exists() || file.delete() }.getOrDefault(false)
        }
        val primitive = aead ?: return false
        return try {
            val serialized = json.encodeToString(entries).toByteArray(Charsets.UTF_8)
            val encrypted = primitive.encrypt(serialized, null)
            writeFileAtomically(file, encrypted)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to write encrypted fallback pending revocations", e)
            false
        }
    }

    private fun readFallbackAuthRevocationsLocked(): Pair<Boolean, List<PendingBackendRevocation>> {
        val file = pendingAuthRevocationsFallbackFile()
        if (!file.exists()) return true to emptyList()
        return try {
            val parsed = json.decodeFromString<List<PendingBackendRevocation>>(file.readText(Charsets.UTF_8))
            true to parsed.map { it.copy(refreshToken = null, requiresAuth = true) }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read fallback auth pending revocations", e)
            false to emptyList()
        }
    }

    private fun writeFallbackAuthRevocationsLocked(entries: List<PendingBackendRevocation>): Boolean {
        val file = pendingAuthRevocationsFallbackFile()
        val sanitized = entries
            .filter { !it.credentialId.isNullOrBlank() && RestoredSession.normalizeBackendUrl(it.backendUrl).isNotEmpty() }
            .map {
                PendingBackendRevocation(
                    credentialId = it.credentialId,
                    refreshToken = null,
                    backendUrl = RestoredSession.normalizeBackendUrl(it.backendUrl),
                    accountSubject = it.accountSubject,
                    requiresAuth = true
                )
            }
            .distinct()
        if (sanitized.isEmpty()) {
            return runCatching { !file.exists() || file.delete() }.getOrDefault(false)
        }
        return runCatching {
            writeFileAtomically(file, json.encodeToString(sanitized).toByteArray(Charsets.UTF_8))
        }.getOrDefault(false)
    }

    private fun pendingSecretRecoveryMetadataFallbackFile(): File =
        File(context.noBackupFilesDir, PENDING_SECRET_RECOVERY_METADATA_FALLBACK_FILE_NAME)

    private fun readFallbackSecretRecoveryMetadataLocked(): List<PendingBackendRevocation> {
        val file = pendingSecretRecoveryMetadataFallbackFile()
        if (!file.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<PendingBackendRevocation>>(file.readText(Charsets.UTF_8))
                .map { it.copy(refreshToken = null, requiresAuth = true) }
        }.getOrDefault(emptyList())
    }

    private fun writeFallbackSecretRecoveryMetadataLocked(entries: List<PendingBackendRevocation>): Boolean {
        val file = pendingSecretRecoveryMetadataFallbackFile()
        val sanitized = entries
            .filter { !it.credentialId.isNullOrBlank() && RestoredSession.normalizeBackendUrl(it.backendUrl).isNotEmpty() }
            .map {
                PendingBackendRevocation(
                    credentialId = it.credentialId,
                    refreshToken = null,
                    backendUrl = RestoredSession.normalizeBackendUrl(it.backendUrl),
                    accountSubject = it.accountSubject,
                    requiresAuth = true
                )
            }
            .distinct()
        if (sanitized.isEmpty()) {
            return runCatching { !file.exists() || file.delete() }.getOrDefault(false)
        }
        return runCatching {
            writeFileAtomically(file, json.encodeToString(sanitized).toByteArray(Charsets.UTF_8))
        }.getOrDefault(false)
    }

    private fun clearFallbackRevocationFilesLocked() {
        deleteFileQuietly(pendingSecretRevocationsFallbackFile())
        deleteFileQuietly(pendingSecretRecoveryMetadataFallbackFile())
        deleteFileQuietly(pendingAuthRevocationsFallbackFile())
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
        if (pendingKeysetResetFile().exists() && !completePendingKeysetResetCleanupLocked()) {
            return false
        }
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
        val updatedRevocations = if (hasRevocation) computeUpdatedPendingRevocations(listOf(pendingRevocation)) else null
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
        pendingRestoreClearToken.incrementAndGet()
        pendingRestoreClearCached = true
        if (hasRevocation && updatedRevocations != null && revocationPayload != null) {
            pendingRevocationsCached = updatedRevocations
            unpersistedRevocations.clear()
            clearFallbackRevocationFilesLocked()
            signalRevocationEnqueued()
        } else if (hasRevocation) {
            unpersistedRevocations.add(PendingRevocationQueueLogic.normalize(pendingRevocation))
            signalRevocationEnqueued()
        }
        appAuthSessionId.incrementAndGet()
        pendingUnsavedRefreshedAppAuth.set(null)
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
        pendingRestoreClearToken.incrementAndGet()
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
        if (pendingKeysetResetFile().exists() && !completePendingKeysetResetCleanupLocked()) {
            Log.w(TAG, "Pending keyset reset cleanup failed; deferring silent sign-in without clearing provider key")
            return PendingRestoreClearStatus.READ_FAILED
        }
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

    /**
     * Clears the durable pending restore-credential clear flag ONLY if no newer clear intent has
     * been recorded since [expectedToken] was captured. Prevents an in-flight enrollment or an
     * earlier clear from acknowledging a newer logout's pending-clear flag.
     */
    @AnyThread
    fun clearPendingRestoreCredentialClearIfTokenMatches(expectedToken: Long): Boolean = synchronized(stateLock) {
        if (pendingRestoreClearToken.get() != expectedToken) {
            Log.d(TAG, "Skipping pending restore credential clear acknowledgement: a newer clear request arrived")
            return false
        }
        var cleared = false
        runCatching {
            runBlocking {
                context.dataStore.edit { prefs ->
                    prefs.remove(KEY_PENDING_RESTORE_CLEAR)
                }
            }
            pendingRestoreClearCached = false
            cleared = true
        }.onFailure { e ->
            Log.w(TAG, "Failed to clear pending restore credential clear flag in DataStore", e)
        }
        cleared
    }

    @AnyThread
    fun hasPendingRevocationForBackend(backendUrl: String): Boolean = synchronized(stateLock) {
        val normalized = RestoredSession.normalizeBackendUrl(backendUrl)
        if (normalized.isEmpty()) return false
        val persisted = loadPendingBackendRevocationsLocked()
        if (persisted == null) {
            // Fail closed when the revocation queue cannot be read so silent restore never races
            // with an unreadable pending credential revocation for this backend.
            return true
        }
        val allEntries = PendingRevocationQueueLogic.merge(persisted, unpersistedRevocations)
        allEntries.any { it.backendUrl == normalized }
    }

    @AnyThread
    fun getPendingBackendRevocations(): List<PendingBackendRevocation> = synchronized(stateLock) {
        val persisted = loadPendingBackendRevocationsLocked()
        if (persisted == null) {
            // Persisted DataStore read failed: do NOT cache an empty list or discard unpersisted
            // entries; still surface any readable fallback file entries alongside in-memory ones.
            val fallbackSecrets = readFallbackSecretRevocationsLocked().second
            val fallbackAuth = readFallbackAuthRevocationsLocked().second
            return PendingRevocationQueueLogic.merge(fallbackAuth + fallbackSecrets, unpersistedRevocations)
        }
        val hasFallbackFiles = pendingSecretRevocationsFallbackFile().exists()
            || pendingAuthRevocationsFallbackFile().exists()
        if (unpersistedRevocations.isNotEmpty() || hasFallbackFiles) {
            val merged = PendingRevocationQueueLogic.merge(persisted, unpersistedRevocations)
            if (writePendingBackendRevocationsLocked(merged)) {
                pendingRevocationsCached = merged
                unpersistedRevocations.clear()
                clearFallbackRevocationFilesLocked()
                return merged
            }
            return merged
        }
        return persisted
    }

    /**
     * Persists a single revocation into the atomic no-backup fallback file when DataStore cannot
     * be read or written. Returns `true` only if the revocation payload (including any secret
     * refresh token, encrypted via Tink AEAD) was durably written to disk.
     */
    private fun persistToFallbackFileLocked(normalized: PendingBackendRevocation): Boolean {
        return if (normalized.requiresAuth) {
            val (readOk, existing) = readFallbackAuthRevocationsLocked()
            if (!readOk) return false
            val merged = PendingRevocationQueueLogic.merge(existing, listOf(normalized))
            writeFallbackAuthRevocationsLocked(merged)
        } else {
            val (readOk, existing) = readFallbackSecretRevocationsLocked()
            if (!readOk) return false
            val merged = PendingRevocationQueueLogic.merge(existing, listOf(normalized))
            val secretSaved = writeFallbackSecretRevocationsLocked(merged)
            if (secretSaved) {
                // Keep non-secret recovery metadata in a separate file promoted only on Keystore reset.
                val recoveryMeta = PendingRevocationQueueLogic.extractRecoveryMetadata(merged)
                writeFallbackSecretRecoveryMetadataLocked(recoveryMeta)
            }
            secretSaved
        }
    }

    /**
     * Keystore-independent durable fallback for credential-level recovery metadata (`credentialId`,
     * `backendUrl`, `accountSubject`, NO refresh token) when both DataStore and Tink AEAD fail.
     */
    @AnyThread
    fun enqueueRecoveryMetadataFallback(revocation: PendingBackendRevocation): Boolean = synchronized(stateLock) {
        val metadata = PendingRevocationQueueLogic.extractRecoveryMetadata(listOf(revocation))
        if (metadata.isEmpty()) return false
        val (readOk, existing) = readFallbackAuthRevocationsLocked()
        if (!readOk) return false
        val merged = PendingRevocationQueueLogic.merge(existing, metadata)
        val saved = writeFallbackAuthRevocationsLocked(merged)
        if (saved) {
            pendingRevocationsCached = null
            signalRevocationEnqueued()
        }
        saved
    }

    /**
     * Enqueues issuer-side revocation work and signals background drain. If DataStore read or
     * write fails, falls back to a Tink-encrypted atomic file in [Context.getNoBackupFilesDir].
     * Returns `false` ONLY when neither DataStore nor the atomic fallback file could durably
     * persist the revocation (retaining it in memory for in-process drain).
     */
    @AnyThread
    fun enqueuePendingBackendRevocation(revocation: PendingBackendRevocation): Boolean = synchronized(stateLock) {
        if (revocation.credentialId.isNullOrBlank() && revocation.refreshToken.isNullOrBlank()) {
            return true
        }
        val normalized = PendingRevocationQueueLogic.normalize(revocation)
        val persisted = loadPendingBackendRevocationsLocked()
        if (persisted != null) {
            val merged = PendingRevocationQueueLogic.merge(persisted, unpersistedRevocations + normalized)
            if (writePendingBackendRevocationsLocked(merged)) {
                pendingRevocationsCached = merged
                unpersistedRevocations.clear()
                clearFallbackRevocationFilesLocked()
                signalRevocationEnqueued()
                return true
            }
        }
        if (persistToFallbackFileLocked(normalized)) {
            pendingRevocationsCached = null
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
            // Also prune any matching entry from atomic fallback files if present.
            val (secretOk, fallbackSecrets) = readFallbackSecretRevocationsLocked()
            if (secretOk && fallbackSecrets.isNotEmpty()) {
                val prunedSecrets = fallbackSecrets.filterNot { it == revocation || it == normalized }
                if (prunedSecrets.size != fallbackSecrets.size) {
                    if (writeFallbackSecretRevocationsLocked(prunedSecrets)) {
                        writeFallbackSecretRecoveryMetadataLocked(
                            PendingRevocationQueueLogic.extractRecoveryMetadata(prunedSecrets)
                        )
                    }
                }
            }
            val (authOk, fallbackAuth) = readFallbackAuthRevocationsLocked()
            if (authOk && fallbackAuth.isNotEmpty()) {
                val prunedAuth = fallbackAuth.filterNot { it == revocation || it == normalized }
                if (prunedAuth.size != fallbackAuth.size) {
                    writeFallbackAuthRevocationsLocked(prunedAuth)
                }
            }
            val persisted = loadPendingBackendRevocationsLocked() ?: return
            val updated = persisted.filterNot { it == revocation || it == normalized }
            if (updated.size == persisted.size) {
                return
            }
            if (writePendingBackendRevocationsLocked(updated)) {
                pendingRevocationsCached = updated
                clearFallbackRevocationFilesLocked()
            }
        }
    }

    private data class SerializedRevocationPayload(
        val authEntriesJson: String?,
        val encryptedSecretEntries: String?,
        val recoveryMetadataJson: String?
    )

    /**
     * Loads persisted pending revocations from DataStore and any atomic fallback files (combining
     * keystore-independent authenticated revocations with Tink-encrypted anonymous refresh-token
     * revocations). Returns `null` if reading or decrypting existing entries failed so callers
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
            val (fallbackSecretOk, fallbackSecrets) = readFallbackSecretRevocationsLocked()
            if (!fallbackSecretOk) return null
            val (fallbackAuthOk, fallbackAuth) = readFallbackAuthRevocationsLocked()
            if (!fallbackAuthOk) return null
            PendingRevocationQueueLogic.merge(
                authEntries + fallbackAuth,
                secretEntries + fallbackSecrets
            )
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
            if (!resetCorruptedKeysetAndData()) {
                Log.e(TAG, "Aborting Tink keyset reset because reset marker could not be persisted; reporting secure storage unavailable")
                return null
            }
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

    private fun resetCorruptedKeysetAndData(): Boolean {
        // Persist a retryable keyset-reset marker BEFORE deleting the old keyset so that if the
        // DataStore edit below fails, a subsequent process/login can resume promoting metadata and
        // removing obsolete ciphertext instead of permanently rejecting replacement logins.
        if (!writeFileAtomically(pendingKeysetResetFile(), "1".toByteArray(Charsets.UTF_8))) {
            Log.e(TAG, "Failed to persist keyset reset marker; preserving existing key material for retry")
            return false
        }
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
        completePendingKeysetResetCleanupLocked()
        return true
    }

    private fun completePendingKeysetResetCleanupLocked(): Boolean {
        val fallbackRecoveryMeta = readFallbackSecretRecoveryMetadataLocked()
        deleteFileQuietly(pendingSecretRevocationsFallbackFile())
        return try {
            runBlocking {
                context.dataStore.edit { prefs ->
                    val hadEncryptedRevocations = prefs.contains(KEY_PENDING_BACKEND_REVOCATIONS_ENCRYPTED)
                    val hadEncryptedRestoredSession = prefs.contains(KEY_RESTORED_SESSION_ENCRYPTED)
                    val existingAuth = prefs[KEY_PENDING_AUTH_REVOCATIONS_JSON]?.let { raw ->
                        runCatching { json.decodeFromString<List<PendingBackendRevocation>>(raw) }.getOrNull()
                    } ?: emptyList()
                    val recoveryMeta = prefs[KEY_PENDING_RECOVERY_METADATA_JSON]?.let { raw ->
                        runCatching { json.decodeFromString<List<PendingBackendRevocation>>(raw) }.getOrNull()
                    } ?: emptyList()
                    val activeSessionMeta = prefs[KEY_ACTIVE_RESTORED_SESSION_METADATA_JSON]?.let { raw ->
                        runCatching { json.decodeFromString<PendingBackendRevocation>(raw) }.getOrNull()
                    }
                    val allRecoveryMeta = buildList {
                        addAll(recoveryMeta)
                        addAll(fallbackRecoveryMeta)
                        if (activeSessionMeta != null) add(activeSessionMeta)
                    }
                    if (allRecoveryMeta.isNotEmpty()) {
                        val promoted = PendingRevocationQueueLogic.promoteLostEncryptedEntries(
                            existingAuthEntries = existingAuth,
                            recoveryMetadata = allRecoveryMeta
                        )
                        if (promoted.isNotEmpty()) {
                            prefs[KEY_PENDING_AUTH_REVOCATIONS_JSON] = json.encodeToString(promoted)
                        }
                    }
                    if (hadEncryptedRevocations || hadEncryptedRestoredSession || allRecoveryMeta.isNotEmpty()) {
                        prefs.remove(KEY_PENDING_BACKEND_REVOCATIONS_ENCRYPTED)
                        prefs.remove(KEY_PENDING_RECOVERY_METADATA_JSON)
                        prefs[KEY_PENDING_RESTORE_CLEAR] = true
                        pendingRestoreClearToken.incrementAndGet()
                        pendingRestoreClearCached = true
                    }
                    prefs.remove(KEY_STATE_ENCRYPTED)
                    prefs.remove(KEY_STATE_BACKEND_URL)
                    prefs.remove(KEY_RESTORED_SESSION_ENCRYPTED)
                    prefs.remove(KEY_ACTIVE_RESTORED_SESSION_METADATA_JSON)
                }
            }
            deleteFileQuietly(pendingSecretRecoveryMetadataFallbackFile())
            deletePendingRestoredInvalidationMarker()
            appAuthSessionId.incrementAndGet()
            pendingUnsavedRefreshedAppAuth.set(null)
            pendingRevocationsCached = null
            currentAuthState.set(AuthState())
            authStateBackendUrlCached = null
            authStateBackendUrlLoaded = true
            currentRestoredSessionRef.set(null)
            restoredSessionLoaded = true
            val markerFile = pendingKeysetResetFile()
            !markerFile.exists() || markerFile.delete()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to clear stale encrypted auth DataStore during keyset reset; will retry", e)
            false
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
                    if (pendingKeysetResetFile().exists() && !completePendingKeysetResetCleanupLocked()) {
                        return null
                    }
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
                    when (val result = readRestoredSessionInternal()) {
                        is RestoredSessionLoadResult.Present -> {
                            currentRestoredSessionRef.set(result.session)
                            restoredSessionLoaded = true
                        }
                        RestoredSessionLoadResult.Absent -> {
                            currentRestoredSessionRef.set(null)
                            restoredSessionLoaded = true
                        }
                        RestoredSessionLoadResult.Failed -> {
                            // Do NOT cache null as signed-out on transient storage/read failure;
                            // subsequent accesses must retry storage.
                            return null
                        }
                    }
                }
                return currentRestoredSessionRef.get()
            }
        }

    internal data class AppAuthSnapshot(
        val sessionId: Long,
        val state: AuthState,
        val boundBackendUrl: String?
    )

    /**
     * Atomically reads the installed AppAuth [AuthState], its [appAuthSessionId], and its bound
     * backend URL under [stateLock] so callers validate destination binding against the exact
     * session that supplied the bearer token.
     */
    @AnyThread
    internal fun currentAppAuthSnapshot(): AppAuthSnapshot = synchronized(stateLock) {
        val state = current
        val boundBackendUrl = if (state.isAuthorized) currentAuthStateBackendUrl else null
        AppAuthSnapshot(
            sessionId = appAuthSessionId.get(),
            state = state,
            boundBackendUrl = boundBackendUrl
        )
    }

    /**
     * Returns true ONLY if an authorized AppAuth session is installed AND has a trusted backend
     * binding matching [backendUrl]. Never infers a legacy session's binding from Settings.
     */
    @AnyThread
    fun isAppAuthBoundToBackend(backendUrl: String?): Boolean = synchronized(stateLock) {
        val normalizedTarget = backendUrl?.let { RestoredSession.normalizeBackendUrl(it) }.orEmpty()
        if (normalizedTarget.isEmpty()) return false
        val snapshot = currentAppAuthSnapshot()
        val normalizedBound = snapshot.boundBackendUrl?.let { RestoredSession.normalizeBackendUrl(it) }.orEmpty()
        snapshot.state.isAuthorized && normalizedBound.isNotEmpty() && normalizedBound == normalizedTarget
    }

    @get:AnyThread
    val isAuthenticated: Boolean
        get() = current.isAuthorized || currentRestoredSession != null

    /**
     * Ensures any prior incomplete keyset reset or local sign-out has fully finished (both
     * DataStore cleanup/deletion and marker removal) before accepting a replacement session.
     */
    private fun ensurePendingLocalClearFinishedLocked(): Boolean {
        if (pendingKeysetResetFile().exists() && !completePendingKeysetResetCleanupLocked()) {
            return false
        }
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

        var displacedUpdatedRevocations: List<PendingBackendRevocation>? = null
        var displacedRevocationPayload: SerializedRevocationPayload? = null
        var markPendingRestoreClear = false

        if (state.isAuthorized) {
            if (pendingRestoredInvalidationFile().exists() && !reconcilePendingRestoredInvalidationLocked()) {
                throw IllegalStateException("Cannot overwrite invalidated RestoredSession until its revocation handoff completes")
            }
            when (val existingRestored = readPersistedRestoredSessionDirect()) {
                is PersistedSessionReadResult.Present -> {
                    val displacedRevocation = buildRestoredSessionRevocation(existingRestored.session)
                    if (displacedRevocation != null) {
                        val updated = computeUpdatedPendingRevocations(listOf(displacedRevocation))
                        val payload = updated?.let { serializeRevocationPayload(it) }
                            ?: throw IllegalStateException("Cannot replace RestoredSession without persisting its revocation")
                        displacedUpdatedRevocations = updated
                        displacedRevocationPayload = payload
                        markPendingRestoreClear = true
                    }
                }
                PersistedSessionReadResult.Failed -> {
                    throw IllegalStateException("Cannot replace unreadable RestoredSession without preserving its revocation")
                }
                PersistedSessionReadResult.Absent -> Unit
            }
        }

        if (!writeState(
                state = state,
                backendUrl = normalizedBackendUrl,
                clearRestoredSession = state.isAuthorized,
                revocationPayload = displacedRevocationPayload,
                markPendingRestoreClear = markPendingRestoreClear
            )
        ) {
            throw IllegalStateException("Failed to persist AuthState securely")
        }

        if (displacedUpdatedRevocations != null && displacedRevocationPayload != null) {
            pendingRevocationsCached = displacedUpdatedRevocations
            unpersistedRevocations.clear()
            clearFallbackRevocationFilesLocked()
            signalRevocationEnqueued()
        }
        if (markPendingRestoreClear) {
            pendingRestoreClearToken.incrementAndGet()
            pendingRestoreClearCached = true
        }
        appAuthSessionId.incrementAndGet()
        pendingUnsavedRefreshedAppAuth.set(null)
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
     * the same installed AppAuth session identified by [expectedAppAuthSessionId] is still active
     * (surviving backend URL changes that did not log out or replace the AppAuth session).
     * Returns the committed [AppAuthSnapshot] (containing the preserved backend binding) or `null`
     * if the session was replaced or logged out.
     */
    @AnyThread
    internal fun replaceIfAppAuthSessionMatchesSnapshot(
        expectedAppAuthSessionId: Long,
        state: AuthState
    ): AppAuthSnapshot? = synchronized(stateLock) {
        if (appAuthSessionId.get() != expectedAppAuthSessionId) {
            Log.d(TAG, "Discarding stale AppAuth state update due to AppAuth session replacement or logout")
            return null
        }
        if (!ensurePendingLocalClearFinishedLocked()) {
            throw IllegalStateException("Cannot persist AuthState while pending local auth clear is incomplete")
        }
        val boundBackendUrl = if (state.isAuthorized) currentAuthStateBackendUrl else null
        if (!writeState(state, backendUrl = boundBackendUrl, clearRestoredSession = false)) {
            throw IllegalStateException("Failed to persist AuthState securely")
        }
        currentAuthState.set(state)
        authStateBackendUrlCached = boundBackendUrl
        authStateBackendUrlLoaded = true
        AppAuthSnapshot(
            sessionId = expectedAppAuthSessionId,
            state = state,
            boundBackendUrl = boundBackendUrl
        )
    }

    @AnyThread
    fun replaceIfAppAuthSessionMatches(expectedAppAuthSessionId: Long, state: AuthState): Boolean =
        replaceIfAppAuthSessionMatchesSnapshot(expectedAppAuthSessionId, state) != null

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
        appAuthSessionId.incrementAndGet()
        pendingUnsavedRefreshedAppAuth.set(null)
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
            appAuthSessionId.incrementAndGet()
            pendingUnsavedRefreshedAppAuth.set(null)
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
     * Atomically captures the active [RestoredSession] and/or AppAuth [AuthState] under
     * [stateLock], queues issuer-side revocation (from either the active restored session or local
     * sync marker), clears persisted & in-memory auth tokens, marks pending provider clear, and
     * advances [sessionGeneration] so an in-flight refresh or process kill cannot resume the session.
     */
    @AnyThread
    fun clearAuthStateForLogout(markPendingRestoreClear: Boolean = true): LogoutClearResult = synchronized(stateLock) {
        val activeRestored = currentRestoredSession
        val pendingRevocation = activeRestored?.let { buildRestoredSessionRevocation(it) }
            ?: readLocalSyncMarkerForExpiryRevocation()
        clearAuthStateLocked(
            markPendingRestoreClear = markPendingRestoreClear,
            pendingRevocation = pendingRevocation,
            capturedRestoredSession = activeRestored,
            preserveInMemoryOnDurableFailure = true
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

    /**
     * Clears local authentication state for an expired AppAuth session only if [appAuthSessionId]
     * still equals [expectedAppAuthSessionId].
     */
    @AnyThread
    fun clearAuthStateIfAppAuthSessionMatches(expectedAppAuthSessionId: Long): Long? = synchronized(stateLock) {
        if (appAuthSessionId.get() != expectedAppAuthSessionId) {
            Log.d(TAG, "Ignoring stale AppAuth session expiration due to session change")
            return null
        }
        val expiredRevocation = readLocalSyncMarkerForExpiryRevocation()
        clearAuthStateLocked(
            markPendingRestoreClear = true,
            pendingRevocation = expiredRevocation,
            capturedRestoredSession = null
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

    private fun buildActiveRestoredSessionRecoveryMetadata(session: RestoredSession): PendingBackendRevocation? {
        val credId = session.credentialId?.takeIf { it.isNotBlank() } ?: return null
        val normalizedUrl = RestoredSession.normalizeBackendUrl(session.backendUrl)
        if (normalizedUrl.isEmpty()) return null
        val subject = session.accountSubject.ifBlank {
            RestoreCredentialManager.extractSubjectFromJwt(session.accessToken).orEmpty()
        }
        return PendingBackendRevocation(
            credentialId = credId,
            refreshToken = null,
            backendUrl = normalizedUrl,
            accountSubject = subject,
            requiresAuth = true
        )
    }

    private fun clearAuthStateLocked(
        markPendingRestoreClear: Boolean,
        pendingRevocation: PendingBackendRevocation?,
        capturedRestoredSession: RestoredSession? = null,
        preserveInMemoryOnDurableFailure: Boolean = false
    ): LogoutClearResult {
        val capturedAppAuthSnapshot = currentAppAuthSnapshot()
        val retainedAppAuthState = pendingUnsavedRefreshedAppAuth.get()
            ?.takeIf { it.first == capturedAppAuthSnapshot.sessionId }
            ?.second
        val clearedAppAuthState = (retainedAppAuthState ?: capturedAppAuthSnapshot.state).takeIf { it.isAuthorized }
        val clearedAppAuthBackendUrl = capturedAppAuthSnapshot.boundBackendUrl.takeIf { clearedAppAuthState != null }

        // 1. Reconcile any pending backend-switch invalidation marker BEFORE computing the
        //    revocation payload so we never overwrite a revocation that reconciliation just queued.
        val invalidationReconciled = if (pendingRestoredInvalidationFile().exists()) {
            reconcilePendingRestoredInvalidationLocked()
        } else {
            true
        }

        // 2. If no restored session was captured in memory (for example because a prior read
        //    failed or logout took the non-restored branch), inspect persisted ciphertext directly
        //    so sign-out can NEVER delete an unreadable RestoredSession without its revocation.
        var effectiveRestoredSession = capturedRestoredSession
        var directRestoredRevocation: PendingBackendRevocation? = null
        var unreadablePersistedRestored = false
        if (effectiveRestoredSession == null && invalidationReconciled) {
            when (val directRead = readPersistedRestoredSessionDirect()) {
                is PersistedSessionReadResult.Present -> {
                    effectiveRestoredSession = directRead.session
                    directRestoredRevocation = buildRestoredSessionRevocation(directRead.session)
                }
                PersistedSessionReadResult.Failed -> {
                    unreadablePersistedRestored = true
                }
                PersistedSessionReadResult.Absent -> Unit
            }
        }

        val revocationsToAdd = listOfNotNull(pendingRevocation, directRestoredRevocation)
            .filter { !it.credentialId.isNullOrBlank() || !it.refreshToken.isNullOrBlank() }
            .map { PendingRevocationQueueLogic.normalize(it) }
            .distinct()
        val hasRevocation = revocationsToAdd.isNotEmpty()
        val updatedRevocations = if (hasRevocation) computeUpdatedPendingRevocations(revocationsToAdd) else null
        val revocationPayload = updatedRevocations?.let { serializeRevocationPayload(it) }

        // Never erase the last durable copy of an adopted or unreadable RestoredSession if
        // reading/serializing the revocation queue failed or reconciliation hasn't completed.
        val deferRestoredSessionDeletion = !invalidationReconciled
            || unreadablePersistedRestored
            || (effectiveRestoredSession != null && hasRevocation && revocationPayload == null)
        val persisted = clearPersistedAuthEntries(
            markPendingRestoreClear = markPendingRestoreClear || deferRestoredSessionDeletion,
            revocationPayload = revocationPayload,
            removeRestoredSession = !deferRestoredSessionDeletion
        )
        val localAuthClearedDurably: Boolean
        val localClearDurablyRecorded: Boolean
        if (!persisted || deferRestoredSessionDeletion) {
            val markerWritten = writePendingLocalAuthClearMarker()
            localAuthClearedDurably = false
            localClearDurablyRecorded = markerWritten
        } else {
            deletePendingRestoredInvalidationMarker()
            localAuthClearedDurably = deletePendingLocalAuthClearMarker()
            localClearDurablyRecorded = true
        }
        if (!localClearDurablyRecorded && preserveInMemoryOnDurableFailure) {
            // Neither DataStore clear nor the durable pending-clear marker succeeded; aborting
            // before mutating in-memory session state keeps local auth consistent so logout can
            // be retried without splitting local persistence from remote/provider cleanup.
            return LogoutClearResult(
                newGeneration = sessionGeneration.get(),
                clearedRestoredSession = effectiveRestoredSession,
                clearedAppAuthState = clearedAppAuthState,
                clearedAppAuthBackendUrl = clearedAppAuthBackendUrl,
                revocationPersisted = false,
                localAuthClearedDurably = false,
                localClearDurablyRecorded = false
            )
        }
        if (markPendingRestoreClear || !localAuthClearedDurably) {
            pendingRestoreClearToken.incrementAndGet()
            pendingRestoreClearCached = true
        }
        val revocationPersisted = if (!hasRevocation) {
            true
        } else if (persisted && updatedRevocations != null && revocationPayload != null) {
            pendingRevocationsCached = updatedRevocations
            unpersistedRevocations.clear()
            clearFallbackRevocationFilesLocked()
            signalRevocationEnqueued()
            true
        } else {
            var allFallbackSaved = true
            for (rev in revocationsToAdd) {
                if (persistToFallbackFileLocked(rev)) {
                    pendingRevocationsCached = null
                } else {
                    unpersistedRevocations.add(rev)
                    allFallbackSaved = false
                }
            }
            signalRevocationEnqueued()
            allFallbackSaved
        }
        val newGeneration = sessionGeneration.incrementAndGet()
        appAuthSessionId.incrementAndGet()
        pendingUnsavedRefreshedAppAuth.set(null)
        currentAuthState.set(AuthState())
        authStateBackendUrlCached = null
        authStateBackendUrlLoaded = true
        currentRestoredSessionRef.set(null)
        restoredSessionLoaded = !deferRestoredSessionDeletion
        return LogoutClearResult(
            newGeneration = newGeneration,
            clearedRestoredSession = effectiveRestoredSession,
            clearedAppAuthState = clearedAppAuthState,
            clearedAppAuthBackendUrl = clearedAppAuthBackendUrl,
            revocationPersisted = revocationPersisted,
            localAuthClearedDurably = localAuthClearedDurably,
            localClearDurablyRecorded = localClearDurablyRecorded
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
        additions: Collection<PendingBackendRevocation>
    ): List<PendingBackendRevocation>? {
        val validAdditions = additions.filter {
            !it.credentialId.isNullOrBlank() || !it.refreshToken.isNullOrBlank()
        }
        if (validAdditions.isEmpty()) {
            return null
        }
        val persisted = loadPendingBackendRevocationsLocked() ?: return null
        return PendingRevocationQueueLogic.merge(persisted, unpersistedRevocations + validAdditions)
    }

    /**
     * Invalidates any in-flight restoration tied to the previous backend (even when no session is
     * currently stored) and clears any active restored session bound to a different backend URL,
     * atomically handing its refresh token to the issuer-bound revocation queue.
     * Deduplicates repeated notifications for the same normalized backend URL so multiple observers
     * reacting to the same backend switch only advance [sessionGeneration] once.
     *
     * Throws [IllegalStateException] if a mismatched persisted restored session cannot be durably
     * invalidated (neither DataStore deletion nor atomic invalidation marker persistence succeeded).
     *
     * @return true if an active restored session was cleared.
     */
    @AnyThread
    fun onBackendUrlChanged(newBackendUrl: String): Boolean = synchronized(stateLock) {
        val normalized = RestoredSession.normalizeBackendUrl(newBackendUrl)
        val isDuplicate = normalized.isNotEmpty() && lastObservedBackendUrl == normalized
        val session = resolveRestoredSessionForBackendSwitchLocked()
        val mismatchedSession = session?.takeUnless { it.matchesBackendUrl(newBackendUrl) }
        if (mismatchedSession != null) {
            // Perform durable invalidation BEFORE committing lastObservedBackendUrl so callers
            // that abort saving the new backend URL on failure do not observe a broken state.
            discardMismatchedRestoredSessionLocked(mismatchedSession)
        }
        if (!isDuplicate) {
            if (normalized.isNotEmpty()) {
                lastObservedBackendUrl = normalized
            }
            sessionGeneration.incrementAndGet()
        } else if (mismatchedSession != null) {
            sessionGeneration.incrementAndGet()
        }
        mismatchedSession != null
    }

    @AnyThread
    fun clearRestoredSessionIfDifferentBackend(newBackendUrl: String): Boolean = synchronized(stateLock) {
        val normalized = RestoredSession.normalizeBackendUrl(newBackendUrl)
        val session = resolveRestoredSessionForBackendSwitchLocked()
        val mismatchedSession = session?.takeUnless { it.matchesBackendUrl(newBackendUrl) }
        if (mismatchedSession != null) {
            discardMismatchedRestoredSessionLocked(mismatchedSession)
            sessionGeneration.incrementAndGet()
        }
        if (lastObservedBackendUrl == null && normalized.isNotEmpty()) {
            lastObservedBackendUrl = normalized
        }
        mismatchedSession != null
    }

    private fun resolveRestoredSessionForBackendSwitchLocked(): RestoredSession? {
        if (restoredSessionLoaded) {
            return currentRestoredSessionRef.get()
        }
        return when (val result = readRestoredSessionInternal()) {
            is RestoredSessionLoadResult.Present -> {
                currentRestoredSessionRef.set(result.session)
                restoredSessionLoaded = true
                result.session
            }
            RestoredSessionLoadResult.Absent -> {
                currentRestoredSessionRef.set(null)
                restoredSessionLoaded = true
                null
            }
            RestoredSessionLoadResult.Failed -> {
                throw IllegalStateException("Cannot switch backend while persisted RestoredSession is unreadable")
            }
        }
    }

    private fun discardMismatchedRestoredSessionLocked(session: RestoredSession) {
        val revocation = buildRestoredSessionRevocation(session)
        val updatedRevocations = revocation?.let { computeUpdatedPendingRevocations(listOf(it)) }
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
            // Retain persisted ciphertext so its refresh token is not lost, while atomically
            // marking ONLY this specific session as invalidated so switching back to the previous
            // backend or restarting cannot resurrect it. Propagate failure if the marker itself
            // cannot be written durably.
            if (!writePendingRestoredInvalidationMarker(session)) {
                throw IllegalStateException("Failed to durably persist restored session invalidation marker")
            }
        }
        if (revocation != null) {
            if (persisted && updatedRevocations != null && revocationPayload != null) {
                pendingRevocationsCached = updatedRevocations
                unpersistedRevocations.clear()
                clearFallbackRevocationFilesLocked()
            } else {
                val normalizedRev = PendingRevocationQueueLogic.normalize(revocation)
                if (persistToFallbackFileLocked(normalizedRev)) {
                    pendingRevocationsCached = null
                } else {
                    unpersistedRevocations.add(normalizedRev)
                }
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
     * Treats an unreadable marker file conservatively: suppresses the persisted session and
     * defers overwrite until the persisted ciphertext can be read, its refresh token queued for
     * revocation, the ciphertext deleted, and the corrupted marker removed.
     *
     * @return `true` if no unresolved invalidated session remains blocking a write.
     */
    private fun reconcilePendingRestoredInvalidationLocked(): Boolean {
        val markerResult = readPendingRestoredInvalidationMarker()
        val expectedFingerprint: String? = when (markerResult) {
            PendingInvalidationMarkerReadResult.Absent -> return true
            is PendingInvalidationMarkerReadResult.Present -> markerResult.marker.tokenFingerprint
            PendingInvalidationMarkerReadResult.Unreadable -> null
        }
        return when (val readResult = readPersistedRestoredSessionDirect()) {
            is PersistedSessionReadResult.Absent -> {
                deletePendingRestoredInvalidationMarker()
            }
            is PersistedSessionReadResult.Failed -> false
            is PersistedSessionReadResult.Present -> {
                val persistedSession = readResult.session
                if (expectedFingerprint != null
                    && fingerprintToken(persistedSession.refreshToken) != expectedFingerprint
                ) {
                    // Persisted session is a newer sign-in, not the discarded session.
                    deletePendingRestoredInvalidationMarker()
                } else {
                    val revocation = buildRestoredSessionRevocation(persistedSession)
                    val updatedRevocations = revocation?.let { computeUpdatedPendingRevocations(listOf(it)) }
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
                        clearFallbackRevocationFilesLocked()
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
                    prefs.remove(KEY_ACTIVE_RESTORED_SESSION_METADATA_JSON)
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
                        prefs.remove(KEY_ACTIVE_RESTORED_SESSION_METADATA_JSON)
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
        return try {
            val encryptedBase64 = synchronized(stateLock) {
                if (pendingKeysetResetFile().exists()) {
                    completePendingKeysetResetCleanupLocked()
                    return AuthState()
                }
                if (pendingAuthClearFile().exists()) {
                    retryPendingLocalAuthClearIfNeeded()
                    return AuthState()
                }
                val alreadyLoaded = currentAuthState.get()
                if (alreadyLoaded != null) {
                    return alreadyLoaded
                }
                if (aead == null) {
                    return AuthState()
                }
                val prefs = runBlocking { context.dataStore.data.first() }
                authStateBackendUrlCached = prefs[KEY_STATE_BACKEND_URL]?.takeIf { it.isNotBlank() }
                authStateBackendUrlLoaded = true
                prefs[KEY_STATE_ENCRYPTED]
            }
            val primitive = aead ?: return AuthState()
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
    private fun writeState(
        state: AuthState?,
        backendUrl: String?,
        clearRestoredSession: Boolean,
        revocationPayload: SerializedRevocationPayload? = null,
        markPendingRestoreClear: Boolean = false
    ): Boolean {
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
                    if (revocationPayload != null) {
                        applyRevocationPayload(prefs, revocationPayload)
                    }
                    if (markPendingRestoreClear) {
                        prefs[KEY_PENDING_RESTORE_CLEAR] = true
                    }
                    if (clearRestoredSession) {
                        prefs.remove(KEY_RESTORED_SESSION_ENCRYPTED)
                        prefs.remove(KEY_ACTIVE_RESTORED_SESSION_METADATA_JSON)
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
    private fun readRestoredSessionInternal(): RestoredSessionLoadResult {
        if (pendingKeysetResetFile().exists()) {
            val cleaned = completePendingKeysetResetCleanupLocked()
            return if (cleaned) RestoredSessionLoadResult.Absent else RestoredSessionLoadResult.Failed
        }
        if (pendingAuthClearFile().exists()) {
            val cleared = retryPendingLocalAuthClearIfNeeded()
            return if (cleared) RestoredSessionLoadResult.Absent else RestoredSessionLoadResult.Failed
        }
        val invalidationResult = readPendingRestoredInvalidationMarker()
        if (invalidationResult is PendingInvalidationMarkerReadResult.Unreadable) {
            // Never treat an unreadable invalidation marker as absent: suppress the session and
            // attempt conservative reconciliation, retrying on subsequent accesses if incomplete.
            val reconciled = reconcilePendingRestoredInvalidationLocked()
            return if (reconciled) RestoredSessionLoadResult.Absent else RestoredSessionLoadResult.Failed
        }
        val invalidationMarker = (invalidationResult as? PendingInvalidationMarkerReadResult.Present)?.marker
        return when (val readResult = readPersistedRestoredSessionDirect()) {
            is PersistedSessionReadResult.Absent -> {
                if (invalidationMarker != null) {
                    deletePendingRestoredInvalidationMarker()
                }
                RestoredSessionLoadResult.Absent
            }
            is PersistedSessionReadResult.Failed -> RestoredSessionLoadResult.Failed
            is PersistedSessionReadResult.Present -> {
                val session = readResult.session
                if (invalidationMarker != null
                    && fingerprintToken(session.refreshToken) == invalidationMarker.tokenFingerprint
                ) {
                    val reconciled = reconcilePendingRestoredInvalidationLocked()
                    if (reconciled) RestoredSessionLoadResult.Absent else RestoredSessionLoadResult.Failed
                } else {
                    if (invalidationMarker != null) {
                        deletePendingRestoredInvalidationMarker()
                    }
                    RestoredSessionLoadResult.Present(session)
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
                        prefs.remove(KEY_ACTIVE_RESTORED_SESSION_METADATA_JSON)
                    } else {
                        val serialized = json.encodeToString(session)
                        val encryptedBytes = primitive.encrypt(serialized.toByteArray(Charsets.UTF_8), null)
                        val encryptedBase64 = Base64.encodeToString(encryptedBytes, Base64.NO_WRAP)
                        prefs[KEY_RESTORED_SESSION_ENCRYPTED] = encryptedBase64
                        val activeMeta = buildActiveRestoredSessionRecoveryMetadata(session)
                        if (activeMeta != null) {
                            prefs[KEY_ACTIVE_RESTORED_SESSION_METADATA_JSON] = json.encodeToString(activeMeta)
                        } else {
                            prefs.remove(KEY_ACTIVE_RESTORED_SESSION_METADATA_JSON)
                        }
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
        private const val PENDING_KEYSET_RESET_FILE_NAME = "pending_keyset_reset.flag"
        private const val PENDING_AUTH_CLEAR_FILE_NAME = "pending_auth_clear.flag"
        private const val PENDING_RESTORED_INVALIDATION_FILE_NAME = "pending_restored_invalidation.json"
        private const val PENDING_SECRET_REVOCATIONS_FALLBACK_FILE_NAME = "pending_revocations_fallback.enc"
        private const val PENDING_SECRET_RECOVERY_METADATA_FALLBACK_FILE_NAME =
            "pending_secret_recovery_metadata_fallback.json"
        private const val PENDING_AUTH_REVOCATIONS_FALLBACK_FILE_NAME = "pending_auth_revocations_fallback.json"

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
        private val KEY_ACTIVE_RESTORED_SESSION_METADATA_JSON =
            stringPreferencesKey("active_restored_session_metadata_json")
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
