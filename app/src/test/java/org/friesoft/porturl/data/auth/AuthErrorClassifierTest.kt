package org.friesoft.porturl.data.auth

import net.openid.appauth.AuthorizationException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class AuthErrorClassifierTest {

    @Test
    fun `AppAuth OAuth token errors are treated as expired sessions`() {
        val invalidGrant = AuthorizationException.TokenRequestErrors.INVALID_GRANT
        val invalidClient = AuthorizationException.TokenRequestErrors.INVALID_CLIENT
        assertTrue(isSessionExpiredAuthError(invalidGrant))
        assertTrue(isSessionExpiredAuthError(invalidClient))
    }

    @Test
    fun `AppAuth general network and server errors do not kill the session`() {
        assertFalse(isSessionExpiredAuthError(AuthorizationException.GeneralErrors.NETWORK_ERROR))
        assertFalse(isSessionExpiredAuthError(AuthorizationException.GeneralErrors.SERVER_ERROR))
        assertFalse(isSessionExpiredAuthError(AuthorizationException.GeneralErrors.JSON_DESERIALIZATION_ERROR))
    }

    @Test
    fun `IOExceptions and wrapped connectivity exceptions do not kill the session`() {
        assertFalse(isSessionExpiredAuthError(SocketTimeoutException("timeout")))
        assertFalse(isSessionExpiredAuthError(UnknownHostException("host")))
        assertFalse(isSessionExpiredAuthError(ConnectException("refused")))
        assertFalse(isSessionExpiredAuthError(IOException("io")))

        val wrappedNetworkError = AuthorizationException.fromTemplate(
            AuthorizationException.GeneralErrors.NETWORK_ERROR,
            SocketTimeoutException("timed out")
        )
        assertFalse(isSessionExpiredAuthError(wrappedNetworkError))

        // Even if wrapped with an IOException cause, never expire session on IO failure
        val tokenErrorWithIoCause = AuthorizationException.fromTemplate(
            AuthorizationException.TokenRequestErrors.OTHER,
            ConnectException("unreachable")
        )
        assertFalse(isSessionExpiredAuthError(tokenErrorWithIoCause))
    }

    @Test
    fun `null and generic runtime errors do not kill the session`() {
        assertFalse(isSessionExpiredAuthError(null))
        assertFalse(isSessionExpiredAuthError(RuntimeException("unexpected")))
    }
}
