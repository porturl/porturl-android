package org.friesoft.porturl.data.security

import android.content.Context
import android.util.Base64
import android.util.Log
import android.security.keystore.KeyPermanentlyInvalidatedException
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.RegistryConfiguration
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import com.google.crypto.tink.shaded.protobuf.InvalidProtocolBufferException
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.InvalidKeyException
import java.security.KeyStore
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Encrypts and decrypts small sensitive strings (such as the WG Tunnel remote control key)
 * using Tink AES256-GCM backed by Android Keystore.
 *
 * Initialized lazily so there is no keystore overhead when no encrypted secrets are stored.
 * Automatically recovers from confirmed corrupted or restored-from-another-device Tink keysets by
 * resetting the keyset SharedPreferences and generating a fresh device-bound key, while avoiding
 * destructive resets on transient Android Keystore errors.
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
        } catch (firstError: Exception) {
            Log.w(TAG, "Initial Tink AEAD setup failed for SecretStore; retrying once before recovery", firstError)
            val secondError = try {
                return buildAead()
            } catch (retryError: Exception) {
                retryError
            }
            if (!isUnrecoverableKeysetError(firstError) && !isUnrecoverableKeysetError(secondError)) {
                Log.e(TAG, "Transient Tink/Keystore error in SecretStore; preserving existing keyset", secondError)
                return null
            }
            Log.w(TAG, "Unrecoverable Tink keyset in SecretStore; resetting stale keyset", secondError)
            resetCorruptedKeyset()
            return try {
                buildAead()
            } catch (postResetError: Exception) {
                Log.e(TAG, "Failed to initialize Tink AEAD for SecretStore after reset", postResetError)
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
            if (!context.deleteSharedPreferences(PREF_FILE_NAME)) {
                Log.d(TAG, "SecretStore SharedPreferences $PREF_FILE_NAME did not exist during reset")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to delete stale SecretStore SharedPreferences", e)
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
        private const val MAX_CAUSE_DEPTH = 10

        internal fun isUnrecoverableKeysetError(throwable: Throwable?): Boolean {
            var current = throwable
            var depth = 0
            while (current != null && depth < MAX_CAUSE_DEPTH) {
                if (current is AEADBadTagException
                    || current is BadPaddingException
                    || current is KeyPermanentlyInvalidatedException
                    || current is UnrecoverableKeyException
                    || current is InvalidKeyException
                    || current is InvalidProtocolBufferException
                    || current is java.io.CharConversionException
                ) {
                    return true
                }
                current = current.cause
                depth++
            }
            return false
        }
    }
}
