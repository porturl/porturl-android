package org.friesoft.porturl.data.security

import android.content.Context
import android.util.Base64
import android.util.Log
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyStore
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Encrypts and decrypts small sensitive strings (such as the WG Tunnel remote control key)
 * using Tink AES256-GCM backed by Android Keystore.
 *
 * Initialized lazily so there is no keystore overhead when no encrypted secrets are stored.
 * Automatically recovers from corrupted or restored-from-another-device Tink keysets by
 * resetting the keyset SharedPreferences and generating a fresh device-bound key.
 */
@Singleton
class SecretStore @Inject constructor(
    @param:ApplicationContext private val context: Context
) {
    private val aead: Aead? by lazy {
        initializeAead()
    }

    private fun initializeAead(): Aead? {
        try {
            AeadConfig.register()
            return buildAead()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to initialize Tink AEAD for SecretStore; resetting stale keyset", e)
            resetCorruptedKeyset()
            return try {
                buildAead()
            } catch (retryEx: Exception) {
                Log.e(TAG, "Failed to initialize Tink AEAD for SecretStore after reset", retryEx)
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

    private fun resetCorruptedKeyset() {
        try {
            context.getSharedPreferences(PREF_FILE_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to clear stale SecretStore SharedPreferences", e)
        }
        try {
            val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            if (keyStore.containsAlias(MASTER_KEY_ALIAS)) {
                keyStore.deleteEntry(MASTER_KEY_ALIAS)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to delete stale SecretStore Keystore alias", e)
        }
    }

    fun encrypt(plaintext: String): String? {
        if (plaintext.isEmpty()) return ""
        val primitive = aead ?: return null
        return try {
            val ciphertext = primitive.encrypt(plaintext.toByteArray(Charsets.UTF_8), null)
            Base64.encodeToString(ciphertext, Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to encrypt secret", e)
            null
        }
    }

    fun decrypt(encodedCiphertext: String?): String {
        if (encodedCiphertext.isNullOrEmpty()) return ""
        val primitive = aead ?: return ""
        return try {
            val ciphertext = Base64.decode(encodedCiphertext, Base64.DEFAULT)
            String(primitive.decrypt(ciphertext, null), Charsets.UTF_8)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decrypt secret", e)
            ""
        }
    }

    companion object {
        private const val TAG = "SecretStore"
        private const val KEYSET_NAME = "porturl_secret_keyset"
        private const val PREF_FILE_NAME = "porturl_secret_prefs"
        private const val MASTER_KEY_ALIAS = "porturl_secret_master_key"
        private const val MASTER_KEY_URI = "android-keystore://$MASTER_KEY_ALIAS"
    }
}
