package org.friesoft.porturl.data.auth

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.friesoft.porturl.client.api.RestoreCredentialApi
import org.friesoft.porturl.client.model.RestoreCredentialRevokeRequest
import org.friesoft.porturl.client.model.RestoredSessionRefreshRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.atomic.AtomicReference

class RestoredSessionRefresherPinnedBackendTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `pinned refresh request is never redirected to backend B when backend changes before dispatch`() = runBlocking {
        val activeBackendUrl = AtomicReference("https://backend-a.example.com/TeamA")
        val dispatchedUrls = mutableListOf<String>()

        val dynamicBaseUrlInterceptor = DynamicBaseUrlInterceptor { activeBackendUrl.get() }
        val okHttpClient = OkHttpClient.Builder()
            .addInterceptor(dynamicBaseUrlInterceptor)
            .addInterceptor { chain ->
                val req = chain.request()
                dispatchedUrls.add(req.url.toString())
                val responseJson = """
                    {
                      "accessToken": "new-access-a",
                      "refreshToken": "new-refresh-a",
                      "tokenType": "Bearer",
                      "expiresIn": 900,
                      "credentialId": "cred-a"
                    }
                """.trimIndent()
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(responseJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

        val retrofit = Retrofit.Builder()
            .baseUrl(DynamicBaseUrlInterceptor.PLACEHOLDER_BASE_URL)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()

        val pinnedApi = retrofit.create(PinnedRestoreRefreshApi::class.java)
        val unpinnedApi = retrofit.create(RestoreCredentialApi::class.java)

        // 1. Session matches backend A; refresher builds pinned refresh URL for backend A
        val pinnedUrlForA = RestoredSessionRefresher.buildPinnedRefreshUrl("https://backend-a.example.com/TeamA")!!

        // 2. Race condition: user switches settings to backend B AFTER match check and BEFORE dispatch
        activeBackendUrl.set("https://backend-b.example.com/Other")

        // 3. Dispatching the pinned refresh request must still target backend A and NEVER backend B
        val pinnedResponse = pinnedApi.refreshRestoredSession(
            fullUrl = pinnedUrlForA,
            request = RestoredSessionRefreshRequest(refreshToken = "secret-refresh-token-from-A")
        )
        assertTrue(pinnedResponse.isSuccessful)
        assertEquals(
            "https://backend-a.example.com/TeamA/api/auth/restore-credential/refresh",
            dispatchedUrls.single()
        )
        assertNotEquals("backend-b.example.com", dispatchedUrls.single())

        // 4. Control check: an unpinned placeholder call on the same client IS rewritten to backend B,
        // proving DynamicBaseUrlInterceptor is active and pinning is what prevents the cross-backend leak.
        unpinnedApi.refreshRestoredSession(RestoredSessionRefreshRequest(refreshToken = "control"))
        assertEquals(
            "https://backend-b.example.com/Other/api/auth/restore-credential/refresh",
            dispatchedUrls.last()
        )
    }

    @Test
    fun `pinned revoke request is never redirected to backend B when backend changes before dispatch`() = runBlocking {
        val activeBackendUrl = AtomicReference("https://backend-a.example.com/TeamA")
        val dispatchedUrls = mutableListOf<String>()
        val dispatchedAuthHeaders = mutableListOf<String?>()

        val dynamicBaseUrlInterceptor = DynamicBaseUrlInterceptor { activeBackendUrl.get() }
        val okHttpClient = OkHttpClient.Builder()
            .addInterceptor(dynamicBaseUrlInterceptor)
            .addInterceptor { chain ->
                val req = chain.request()
                dispatchedUrls.add(req.url.toString())
                dispatchedAuthHeaders.add(req.header("Authorization"))
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(204)
                    .message("No Content")
                    .body("".toResponseBody(null))
                    .build()
            }
            .build()

        val retrofit = Retrofit.Builder()
            .baseUrl(DynamicBaseUrlInterceptor.PLACEHOLDER_BASE_URL)
            .client(okHttpClient)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()

        val pinnedRevokeApi = retrofit.create(PinnedRestoreRevokeApi::class.java)
        val unpinnedApi = retrofit.create(RestoreCredentialApi::class.java)

        val pinnedUrlForA = RestoreCredentialManager.buildPinnedRevokeUrl("https://backend-a.example.com/TeamA")!!
        activeBackendUrl.set("https://backend-b.example.com/Other")

        val pinnedAnonymousResponse = pinnedRevokeApi.revokeRestoreCredential(
            fullUrl = pinnedUrlForA,
            request = RestoreCredentialRevokeRequest(credentialId = "cred-a", refreshToken = "secret-rt-a")
        )
        assertTrue(pinnedAnonymousResponse.isSuccessful)
        assertEquals(
            "https://backend-a.example.com/TeamA/api/auth/restore-credential/revoke",
            dispatchedUrls.last()
        )
        assertNull(dispatchedAuthHeaders.last())

        val pinnedAuthResponse = pinnedRevokeApi.revokeRestoreCredential(
            fullUrl = pinnedUrlForA,
            request = RestoreCredentialRevokeRequest(credentialId = "cred-a"),
            authorization = "Bearer bound-token-for-A"
        )
        assertTrue(pinnedAuthResponse.isSuccessful)
        assertEquals(
            "https://backend-a.example.com/TeamA/api/auth/restore-credential/revoke",
            dispatchedUrls.last()
        )
        assertEquals("Bearer bound-token-for-A", dispatchedAuthHeaders.last())

        unpinnedApi.revokeRestoreCredential(RestoreCredentialRevokeRequest(credentialId = "cred-b"))
        assertEquals(
            "https://backend-b.example.com/Other/api/auth/restore-credential/revoke",
            dispatchedUrls.last()
        )
        assertNull(dispatchedAuthHeaders.last())
    }

    @Test
    fun `buildPinnedRefreshUrl and buildPinnedRevokeUrl reject blank, invalid, or placeholder URLs`() {
        assertNull(RestoredSessionRefresher.buildPinnedRefreshUrl(""))
        assertNull(RestoredSessionRefresher.buildPinnedRefreshUrl("not-a-valid-url"))
        assertNull(RestoredSessionRefresher.buildPinnedRefreshUrl(DynamicBaseUrlInterceptor.PLACEHOLDER_BASE_URL))
        assertEquals(
            "https://portal.example.com/TeamA/api/auth/restore-credential/refresh",
            RestoredSessionRefresher.buildPinnedRefreshUrl("https://portal.example.com/TeamA/")
        )

        assertNull(RestoreCredentialManager.buildPinnedRevokeUrl(""))
        assertNull(RestoreCredentialManager.buildPinnedRevokeUrl("not-a-valid-url"))
        assertNull(RestoreCredentialManager.buildPinnedRevokeUrl(DynamicBaseUrlInterceptor.PLACEHOLDER_BASE_URL))
        assertEquals(
            "https://portal.example.com/TeamA/api/auth/restore-credential/revoke",
            RestoreCredentialManager.buildPinnedRevokeUrl("https://portal.example.com/TeamA/")
        )
    }
}
