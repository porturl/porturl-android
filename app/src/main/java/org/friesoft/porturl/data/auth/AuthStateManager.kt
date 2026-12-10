package org.friesoft.porturl.data.auth

import android.content.Context
import android.util.Base64
import android.util.Log
import androidx.annotation.AnyThread
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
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
import java.lang.ref.WeakReference
import java.security.KeyStore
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
    val credentialId: String? = null
) {
    fun isAccessTokenExpired(nowEpochSeconds: Long = System.currentTimeMillis() / 1000L, skewSeconds: Long = 60L): Boolean =
        nowEpochSeconds + skewSeconds >= expiresAtEpochSeconds
}

class AuthStateManager private constructor(private val context: Context) {
    private val currentAuthState: AtomicReference<AuthState?> = AtomicReference(null)
    private val currentRestoredSessionRef: AtomicReference<RestoredSession?> = AtomicReference(null)
    @Volatile
    private var restoredSessionLoaded = false
    private val aead: Aead?
    private val json = Json { ignoreUnknownKeys = true }

    init {
        aead = initializeAead()
    }

    private fun initializeAead(): Aead? {
        return try {
            AeadConfig.register()
            buildAead()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to initialize Tink AEAD for AuthStateManager; resetting stale keyset", e)
            resetCorruptedKeysetAndData()
            try {
                buildAead()
            } catch (retryEx: Exception) {
                Log.e(TAG, "Failed to initialize Tink AEAD for AuthStateManager after reset", retryEx)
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
            context.getSharedPreferences(PREF_FILE_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to clear stale Tink SharedPreferences", e)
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
                    it.remove(KEY_STATE_ENCRYPTED)
                    it.remove(KEY_RESTORED_SESSION_ENCRYPTED)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to clear stale encrypted auth DataStore", e)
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
            synchronized(this) {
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
    fun replace(state: AuthState): AuthState {
        writeState(state, clearRestoredSession = state.isAuthorized)
        currentAuthState.set(state)
        if (state.isAuthorized) {
            currentRestoredSessionRef.set(null)
            restoredSessionLoaded = true
        }
        return state
    }

    @AnyThread
    fun update(state: AuthState): AuthState {
        return replace(state)
    }

    @AnyThread
    fun saveRestoredSession(session: RestoredSession) {
        writeRestoredSession(session)
        currentRestoredSessionRef.set(session)
        restoredSessionLoaded = true
        currentAuthState.set(AuthState())
    }

    @AnyThread
    fun clearAuthState() {
        val clearedState = AuthState()
        runBlocking {
            context.dataStore.edit {
                it.remove(KEY_STATE_ENCRYPTED)
                it.remove(KEY_RESTORED_SESSION_ENCRYPTED)
            }
        }
        currentAuthState.set(clearedState)
        currentRestoredSessionRef.set(null)
        restoredSessionLoaded = true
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
    private fun writeState(state: AuthState?, clearRestoredSession: Boolean) {
        val primitive = aead ?: return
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
    private fun writeRestoredSession(session: RestoredSession?) {
        val primitive = aead ?: return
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
    }
}
