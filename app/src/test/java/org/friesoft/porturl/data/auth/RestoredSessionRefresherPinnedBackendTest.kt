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
        val dispatchedRequests = mutableListOf<Pair<String, String?>>()

        val dynamicBaseUrlInterceptor = DynamicBaseUrlInterceptor { activeBackendUrl.get() }
        val okHttpClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(dynamicBaseUrlInterceptor)
            .addInterceptor { chain ->
                val req = chain.request()
                dispatchedRequests.add(req.url.toString() to req.header("Authorization"))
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

        val pinnedAuthResponse = pinnedRevokeApi.revokeRestoreCredential(
            fullUrl = pinnedUrlForA,
            request = RestoreCredentialRevokeRequest(credentialId = "cred-a"),
            authorization = "Bearer bound-token-for-A"
        )
        assertTrue(pinnedAuthResponse.isSuccessful)

        unpinnedApi.revokeRestoreCredential(RestoreCredentialRevokeRequest(credentialId = "cred-b"))

        assertEquals(
            listOf(
                "https://backend-a.example.com/TeamA/api/auth/restore-credential/revoke" to null,
                "https://backend-a.example.com/TeamA/api/auth/restore-credential/revoke" to "Bearer bound-token-for-A",
                "https://backend-b.example.com/Other/api/auth/restore-credential/revoke" to null
            ),
            dispatchedRequests
        )
    }

    @Test
    fun `production pinned no-redirect client does not follow 307 redirects to another loopback origin`() = runBlocking {
        val targetHits = java.util.concurrent.atomic.AtomicInteger(0)
        val targetServer = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val redirectServer = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))

        fun drainHttpRequest(socket: java.net.Socket) {
            val reader = socket.getInputStream().bufferedReader(Charsets.UTF_8)
            var contentLength = 0
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Content-Length:", ignoreCase = true)) {
                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                }
            }
            if (contentLength > 0) {
                val buf = CharArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = reader.read(buf, read, contentLength - read)
                    if (n <= 0) break
                    read += n
                }
            }
        }

        val targetThread = Thread {
            while (!targetServer.isClosed) {
                try {
                    targetServer.accept().use { socket ->
                        drainHttpRequest(socket)
                        targetHits.incrementAndGet()
                        val resp = "HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        socket.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                        socket.getOutputStream().flush()
                    }
                } catch (_: Exception) {
                    break
                }
            }
        }.apply { isDaemon = true; start() }

        val redirectThread = Thread {
            while (!redirectServer.isClosed) {
                try {
                    redirectServer.accept().use { socket ->
                        drainHttpRequest(socket)
                        val resp = buildString {
                            append("HTTP/1.1 307 Temporary Redirect\r\n")
                            append("Location: http://127.0.0.1:${targetServer.localPort}/steal\r\n")
                            append("Content-Length: 0\r\n")
                            append("Connection: close\r\n\r\n")
                        }
                        socket.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                        socket.getOutputStream().flush()
                    }
                } catch (_: Exception) {
                    break
                }
            }
        }.apply { isDaemon = true; start() }

        try {
            val baseRedirectingClient = OkHttpClient.Builder().build()
            val productionNoRedirectClient = org.friesoft.porturl.di.AppModule
                .providePinnedNoRedirectOkHttpClient(baseRedirectingClient)

            val prodRetrofit = Retrofit.Builder()
                .baseUrl(DynamicBaseUrlInterceptor.PLACEHOLDER_BASE_URL)
                .client(productionNoRedirectClient)
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()

            val pinnedRevokeApi = prodRetrofit.create(PinnedRestoreRevokeApi::class.java)
            val pinnedRefreshApi = prodRetrofit.create(PinnedRestoreRefreshApi::class.java)
            val origin1 = "http://127.0.0.1:${redirectServer.localPort}"

            val revokeResp = pinnedRevokeApi.revokeRestoreCredential(
                fullUrl = RestoreCredentialManager.buildPinnedRevokeUrl(origin1)!!,
                request = RestoreCredentialRevokeRequest(credentialId = "cred-a", refreshToken = "secret-rt"),
                authorization = "Bearer secret-jwt"
            )
            assertEquals(307, revokeResp.code())

            val refreshResp = pinnedRefreshApi.refreshRestoredSession(
                fullUrl = RestoredSessionRefresher.buildPinnedRefreshUrl(origin1)!!,
                request = RestoredSessionRefreshRequest(refreshToken = "secret-rt")
            )
            assertEquals(307, refreshResp.code())
            assertEquals("Production no-redirect client must never follow 307 to origin 2", 0, targetHits.get())

            // Control check: base client with redirects enabled DOES follow 307 to origin 2
            val controlRetrofit = Retrofit.Builder()
                .baseUrl(DynamicBaseUrlInterceptor.PLACEHOLDER_BASE_URL)
                .client(baseRedirectingClient)
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
            val controlRevokeApi = controlRetrofit.create(PinnedRestoreRevokeApi::class.java)
            val controlResp = controlRevokeApi.revokeRestoreCredential(
                fullUrl = RestoreCredentialManager.buildPinnedRevokeUrl(origin1)!!,
                request = RestoreCredentialRevokeRequest(credentialId = "cred-a", refreshToken = "control-rt")
            )
            assertEquals(204, controlResp.code())
            assertEquals("Control client with redirects enabled should reach origin 2", 1, targetHits.get())
        } finally {
            redirectServer.close()
            targetServer.close()
            redirectThread.join(1000)
            targetThread.join(1000)
        }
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
