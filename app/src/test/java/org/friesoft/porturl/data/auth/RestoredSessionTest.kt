package org.friesoft.porturl.data.auth

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoredSessionTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `isAccessTokenExpired respects expiry timestamp and skew`() {
        val session = RestoredSession(
            accessToken = "access-123",
            refreshToken = "refresh-456",
            expiresAtEpochSeconds = 1_000L,
            credentialId = "cred-789"
        )

        assertFalse(session.isAccessTokenExpired(nowEpochSeconds = 900L, skewSeconds = 60L))
        assertTrue(session.isAccessTokenExpired(nowEpochSeconds = 940L, skewSeconds = 60L))
        assertTrue(session.isAccessTokenExpired(nowEpochSeconds = 1_005L, skewSeconds = 60L))
    }

    @Test
    fun `RestoredSession and LocalSyncMarker round-trip through JSON serialization`() {
        val session = RestoredSession(
            accessToken = "eyJ.abc.def",
            refreshToken = "opaque-refresh",
            expiresAtEpochSeconds = 1_750_000_000L,
            credentialId = "cred-id-1",
            backendUrl = "https://portal.example.com"
        )
        val encoded = json.encodeToString(session)
        assertEquals(session, json.decodeFromString<RestoredSession>(encoded))

        val marker = RestoreCredentialManager.LocalSyncMarker(
            credentialId = "cred-id-1",
            backendUrl = "https://portal.example.com"
        )
        val encodedMarker = json.encodeToString(marker)
        assertEquals(marker, json.decodeFromString<RestoreCredentialManager.LocalSyncMarker>(encodedMarker))
    }

    @Test
    fun `matchesBackendUrl normalizes trailing slash and case and rejects different backends`() {
        val session = RestoredSession(
            accessToken = "tok",
            refreshToken = "ref",
            expiresAtEpochSeconds = 2_000L,
            credentialId = "cred-1",
            backendUrl = "https://Portal.Example.com/"
        )

        assertTrue(session.matchesBackendUrl("https://portal.example.com"))
        assertTrue(session.matchesBackendUrl("  https://portal.example.com/  "))
        assertFalse(session.matchesBackendUrl("https://other.example.com"))

        // Legacy sessions without backendUrl metadata remain compatible
        val legacySession = session.copy(backendUrl = "")
        assertTrue(legacySession.matchesBackendUrl("https://portal.example.com"))
    }
}
