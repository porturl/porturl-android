package org.friesoft.porturl.data.security

import com.google.crypto.tink.shaded.protobuf.InvalidProtocolBufferException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.CharConversionException
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.InvalidKeyException
import java.security.KeyStoreException
import java.security.ProviderException
import java.security.UnrecoverableKeyException
import javax.crypto.AEADBadTagException
import javax.crypto.BadPaddingException

class SecretStoreRecoveryTest {

    @Test
    fun `isUnrecoverableKeysetError returns true for permanent keyset corruption errors`() {
        assertTrue(SecretStore.isUnrecoverableKeysetError(AEADBadTagException("tag mismatch")))
        assertTrue(SecretStore.isUnrecoverableKeysetError(BadPaddingException("bad padding")))
        assertTrue(SecretStore.isUnrecoverableKeysetError(UnrecoverableKeyException("unrecoverable")))
        assertTrue(SecretStore.isUnrecoverableKeysetError(InvalidKeyException("invalid key")))
        assertTrue(SecretStore.isUnrecoverableKeysetError(InvalidProtocolBufferException("corrupt proto")))
        // Malformed hex in porturl_secret_keyset (e.g. "zz") throws CharConversionException without a cause in Tink 1.24.0
        assertTrue(SecretStore.isUnrecoverableKeysetError(CharConversionException("can't read keyset; the pref value porturl_secret_keyset is not a valid hex string")))

        // Wrapped cause chain (e.g. GeneralSecurityException wrapping AEADBadTagException)
        val wrapped = GeneralSecurityException("decryption failed", AEADBadTagException("bad tag"))
        assertTrue(SecretStore.isUnrecoverableKeysetError(wrapped))
    }

    @Test
    fun `isUnrecoverableKeysetError returns false for transient Keystore or IO failures`() {
        assertFalse(SecretStore.isUnrecoverableKeysetError(null))
        assertFalse(SecretStore.isUnrecoverableKeysetError(ProviderException("Keystore daemon busy")))
        assertFalse(SecretStore.isUnrecoverableKeysetError(KeyStoreException("Transient keystore error")))
        assertFalse(SecretStore.isUnrecoverableKeysetError(IOException("I/O failure")))
        assertFalse(SecretStore.isUnrecoverableKeysetError(GeneralSecurityException("Generic error")))
    }
}
