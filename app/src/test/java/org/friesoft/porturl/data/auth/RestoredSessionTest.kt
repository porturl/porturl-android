package org.friesoft.porturl.data.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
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
    fun `matchesBackendUrl normalizes scheme host and trailing slash while preserving path case`() {
        val session = RestoredSession(
            accessToken = "tok",
            refreshToken = "ref",
            expiresAtEpochSeconds = 2_000L,
            credentialId = "cred-1",
            backendUrl = "https://Portal.Example.com/TeamA/"
        )

        assertTrue(session.matchesBackendUrl("https://portal.example.com/TeamA"))
        assertTrue(session.matchesBackendUrl("  HTTPS://PORTAL.EXAMPLE.COM:443/TeamA/  "))
        assertFalse(session.matchesBackendUrl("https://portal.example.com/teama"))
        assertFalse(session.matchesBackendUrl("https://other.example.com/TeamA"))

        assertEquals(
            "https://portal.example.com/TeamA",
            RestoredSession.normalizeBackendUrl("HTTPS://Portal.Example.COM/TeamA/")
        )
        assertEquals(
            "https://portal.example.com/teama",
            RestoredSession.normalizeBackendUrl("https://portal.example.com/teama/")
        )

        // Legacy sessions without backendUrl metadata remain compatible
        val legacySession = session.copy(backendUrl = "")
        assertTrue(legacySession.matchesBackendUrl("https://portal.example.com"))
    }

    @Test
    fun `LocalSyncMarker matches requires both normalized backendUrl and accountSubject`() {
        val markerForA = RestoreCredentialManager.LocalSyncMarker(
            credentialId = "cred-a",
            backendUrl = "https://Portal.Example.com/TeamA/",
            accountSubject = "kc-user-a"
        )

        assertTrue(markerForA.matches("https://portal.example.com/TeamA", "kc-user-a"))
        assertFalse(markerForA.matches("https://portal.example.com/TeamA", "kc-user-b"))
        assertFalse(markerForA.matches("https://portal.example.com/teama", "kc-user-a"))
        assertFalse(markerForA.matches("https://portal.example.com/TeamA", ""))

        // Legacy marker without accountSubject must trigger re-enrollment instead of reusing another account's marker
        val legacyMarker = markerForA.copy(accountSubject = "")
        assertFalse(legacyMarker.matches("https://portal.example.com/TeamA", "kc-user-a"))
    }

    @Test
    fun `extractSubjectFromJwt parses sub claim and safely rejects invalid tokens`() {
        val header = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"alg":"ES256"}""".toByteArray(Charsets.UTF_8))
        val payload = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString("""{"sub":"kc-alice-42","iss":"porturl:restore-session"}""".toByteArray(Charsets.UTF_8))
        val jwt = "$header.$payload.signature"

        assertEquals("kc-alice-42", RestoreCredentialManager.extractSubjectFromJwt(jwt))
        assertEquals(null, RestoreCredentialManager.extractSubjectFromJwt(null))
        assertEquals(null, RestoreCredentialManager.extractSubjectFromJwt("not-a-jwt"))
        assertEquals(null, RestoreCredentialManager.extractSubjectFromJwt("a.%%%invalid%%%.c"))
    }

    @Test
    fun `SessionExpiredNotifier emits exact expired session generation`() = runBlocking {
        val notifier = SessionExpiredNotifier()
        val received = mutableListOf<SessionExpiredEvent>()
        val collector = launch(Dispatchers.Unconfined) {
            notifier.sessionExpiredEvents.collect { received.add(it) }
        }
        notifier.notifySessionExpired(expiredGeneration = 7L)
        collector.cancel()
        assertEquals(listOf(SessionExpiredEvent(7L)), received)
    }

    @Test
    fun `canUseAuthenticatedRevoke blocks sending backend B bearer token to surviving backend A marker`() {
        val markerForA = RestoreCredentialManager.LocalSyncMarker(
            credentialId = "cred-a",
            backendUrl = "https://backend-a.example.com/TeamA",
            accountSubject = "kc-user-a"
        )

        // Matching backend and account subject -> allowed
        assertTrue(
            RestoreCredentialManager.canUseAuthenticatedRevoke(
                issuingBackendUrl = "https://backend-a.example.com/TeamA/",
                currentBackendUrl = "https://backend-a.example.com/TeamA",
                marker = markerForA,
                credentialIdOverride = null,
                currentAccountSubject = "kc-user-a"
            )
        )

        // Stale marker from backend A while signed into backend B -> blocked
        assertFalse(
            RestoreCredentialManager.canUseAuthenticatedRevoke(
                issuingBackendUrl = markerForA.backendUrl,
                currentBackendUrl = "https://backend-b.example.com",
                marker = markerForA,
                credentialIdOverride = null,
                currentAccountSubject = "kc-user-b"
            )
        )

        // Same backend but different signed-in account subject -> blocked
        assertFalse(
            RestoreCredentialManager.canUseAuthenticatedRevoke(
                issuingBackendUrl = markerForA.backendUrl,
                currentBackendUrl = "https://backend-a.example.com/TeamA",
                marker = markerForA,
                credentialIdOverride = null,
                currentAccountSubject = "kc-user-b"
            )
        )
    }

    @Test
    fun `PendingBackendRevocation round-trips and classifyRevokeResponse distinguishes terminal vs retryable statuses`() {
        val pending = PendingBackendRevocation(
            credentialId = "cred-a",
            refreshToken = "rt-a",
            backendUrl = "https://backend-a.example.com/TeamA",
            accountSubject = "kc-user-a",
            requiresAuth = false
        )
        val encoded = json.encodeToString(pending)
        assertEquals(pending, json.decodeFromString<PendingBackendRevocation>(encoded))

        assertEquals(
            RestoreCredentialManager.RevokeOutcome.CONFIRMED,
            RestoreCredentialManager.classifyRevokeResponse(204, useAuthenticatedApi = false)
        )
        assertEquals(
            RestoreCredentialManager.RevokeOutcome.CONFIRMED,
            RestoreCredentialManager.classifyRevokeResponse(404, useAuthenticatedApi = true)
        )
        assertEquals(
            RestoreCredentialManager.RevokeOutcome.CONFIRMED,
            RestoreCredentialManager.classifyRevokeResponse(403, useAuthenticatedApi = false)
        )
        assertEquals(
            RestoreCredentialManager.RevokeOutcome.RETRY_LATER,
            RestoreCredentialManager.classifyRevokeResponse(401, useAuthenticatedApi = true)
        )
        assertEquals(
            RestoreCredentialManager.RevokeOutcome.RETRY_LATER,
            RestoreCredentialManager.classifyRevokeResponse(503, useAuthenticatedApi = false)
        )
    }

    @Test
    fun `PendingRevocationQueueLogic preserves distinct unconfirmed tokens and deduplicates exact matches`() {
        val initial = (1..25).map { i ->
            PendingBackendRevocation(
                credentialId = "cred-$i",
                refreshToken = null,
                backendUrl = "https://backend-$i.example.com/",
                accountSubject = "sub-$i",
                requiresAuth = true
            )
        }
        val rotatedNew = PendingBackendRevocation(
            credentialId = "cred-rot",
            refreshToken = "rt-new",
            backendUrl = "https://Backend-Rot.example.com/TeamA/",
            accountSubject = "sub-rot",
            requiresAuth = false
        )
        val obsoleteOld = rotatedNew.copy(refreshToken = "rt-old")

        val merged1 = PendingRevocationQueueLogic.merge(initial, listOf(rotatedNew, rotatedNew))
        assertEquals(26, merged1.size)

        // Adding an obsolete token later (e.g. from expiry after failed rotated save) must NOT evict rt-new
        val merged2 = PendingRevocationQueueLogic.merge(merged1, listOf(obsoleteOld))
        assertEquals(27, merged2.size)
        assertTrue(merged2.any { it.credentialId == "cred-1" })
        assertTrue(merged2.any { it.credentialId == "cred-rot" && it.refreshToken == "rt-new" })
        assertTrue(merged2.any { it.credentialId == "cred-rot" && it.refreshToken == "rt-old" })
    }

    @Test
    fun `PendingRevocationQueueLogic partitions secret vs auth entries and promotes recovery metadata on Keystore reset`() {
        val authEntry = PendingBackendRevocation(
            credentialId = "cred-auth",
            refreshToken = null,
            backendUrl = "https://backend-a.example.com",
            accountSubject = "sub-a",
            requiresAuth = true
        )
        val secretEntry = PendingBackendRevocation(
            credentialId = "cred-secret",
            refreshToken = "super-secret-refresh-token",
            backendUrl = "https://backend-b.example.com/TeamB/",
            accountSubject = "sub-b",
            requiresAuth = false
        )

        val (authList, secretList) = PendingRevocationQueueLogic.partitionForStorage(listOf(authEntry, secretEntry))
        assertEquals(listOf(authEntry), authList)
        assertEquals(listOf(secretEntry), secretList)

        val recoveryMeta = PendingRevocationQueueLogic.extractRecoveryMetadata(secretList)
        assertEquals(1, recoveryMeta.size)
        assertEquals("cred-secret", recoveryMeta.single().credentialId)
        assertEquals(null, recoveryMeta.single().refreshToken)
        assertEquals("https://backend-b.example.com/TeamB", recoveryMeta.single().backendUrl)
        assertTrue(recoveryMeta.single().requiresAuth)

        val promoted = PendingRevocationQueueLogic.promoteLostEncryptedEntries(authList, recoveryMeta)
        assertEquals(2, promoted.size)
        assertTrue(promoted.any { it.credentialId == "cred-auth" && it.requiresAuth })
        assertTrue(promoted.any { it.credentialId == "cred-secret" && it.requiresAuth && it.refreshToken == null })
    }

    @Test
    fun `matchesRequestUrl binds restored bearer strictly to matching scheme host port and base path segments`() {
        val session = RestoredSession(
            accessToken = "tok",
            refreshToken = "ref",
            expiresAtEpochSeconds = 2_000L,
            credentialId = "cred-1",
            backendUrl = "https://Portal.Example.com/TeamA/"
        )

        assertTrue(session.matchesRequestUrl("https://portal.example.com/TeamA/api/applications".toHttpUrl()))
        assertTrue(session.matchesRequestUrl("https://PORTAL.EXAMPLE.COM:443/TeamA".toHttpUrl()))
        // Segment-boundary mismatch (TeamA2 != TeamA) and path case mismatch (teama != TeamA)
        assertFalse(session.matchesRequestUrl("https://portal.example.com/TeamA2/api/applications".toHttpUrl()))
        assertFalse(session.matchesRequestUrl("https://portal.example.com/teama/api/applications".toHttpUrl()))
        // Different scheme, port, or host
        assertFalse(session.matchesRequestUrl("http://portal.example.com/TeamA/api/applications".toHttpUrl()))
        assertFalse(session.matchesRequestUrl("https://portal.example.com:8443/TeamA/api/applications".toHttpUrl()))
        assertFalse(session.matchesRequestUrl("https://other.example.com/TeamA/api/applications".toHttpUrl()))
        // Unbound session or null/blank bound backend URL must fail closed for request URL attachment
        assertFalse(session.copy(backendUrl = "").matchesRequestUrl("https://portal.example.com/TeamA/api/applications".toHttpUrl()))
        assertFalse(RestoredSession.matchesRequestUrl(null, "https://portal.example.com/TeamA/api/applications".toHttpUrl()))
        assertFalse(RestoredSession.matchesRequestUrl("   ", "https://portal.example.com/TeamA/api/applications".toHttpUrl()))
        assertTrue(RestoredSession.matchesRequestUrl("https://portal.example.com/TeamA", "https://portal.example.com/TeamA/api/applications".toHttpUrl()))
    }
}
