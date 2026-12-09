package org.friesoft.porturl.data.auth

import net.openid.appauth.AuthorizationException
import java.io.IOException

/**
 * Determines whether a token refresh failure indicates that the user's OIDC session
 * has actually expired or been revoked, as opposed to a transient network/connectivity failure.
 *
 * Only explicit OAuth token errors returned by the identity provider (e.g. `invalid_grant`)
 * should invalidate the local session; unreachable hosts, DNS failures, timeouts, and general
 * AppAuth network/server errors must preserve the existing session.
 */
fun isSessionExpiredAuthError(error: Throwable?): Boolean {
    if (error == null) return false

    // If any cause in the chain is an IOException (timeout, unknown host, connect error, TLS),
    // treat it as a connectivity issue rather than an expired session.
    var current: Throwable? = error
    var depth = 0
    while (current != null && depth < 10) {
        if (current is IOException) return false
        current = current.cause
        depth++
    }

    if (error is AuthorizationException) {
        return error.type == AuthorizationException.TYPE_OAUTH_TOKEN_ERROR
    }

    return false
}
