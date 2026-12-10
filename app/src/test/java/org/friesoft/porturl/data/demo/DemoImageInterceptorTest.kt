package org.friesoft.porturl.data.demo

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoImageInterceptorTest {

    private fun buildClient(
        interceptor: DemoImageInterceptor,
        onNetworkProceed: (Request) -> Unit = {}
    ): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(interceptor)
        .addInterceptor { chain ->
            onNetworkProceed(chain.request())
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("real".toResponseBody("text/plain".toMediaType()))
                .build()
        }
        .build()

    @Test
    fun `passes through non-demo host requests`() {
        var proceeded = false
        val client = buildClient(DemoImageInterceptor(DemoImageStore()) { null }) {
            proceeded = true
        }
        val request = Request.Builder().url("https://real.example.com/api/images/logo.png").build()

        client.newCall(request).execute().use { response ->
            assertTrue(proceeded)
            assertEquals(200, response.code)
            assertEquals("real", response.body.string())
        }
    }

    @Test
    fun `serves uploaded image from DemoImageStore`() {
        var proceeded = false
        val store = DemoImageStore()
        val bytes = byteArrayOf(10, 20, 30)
        val filename = store.put(bytes, "image/png", "png")
        val client = buildClient(DemoImageInterceptor(store) { null }) {
            proceeded = true
        }
        val request = Request.Builder()
            .url("${DemoModeManager.DEMO_BACKEND_URL}/api/images/$filename")
            .build()

        client.newCall(request).execute().use { response ->
            assertFalse(proceeded)
            assertEquals(200, response.code)
            assertEquals("image/png", response.body.contentType()?.toString())
            assertArrayEquals(bytes, response.body.bytes())
        }
    }

    @Test
    fun `serves bundled svg asset when not in uploaded store`() {
        var proceeded = false
        val svgBytes = "<svg></svg>".toByteArray()
        val interceptor = DemoImageInterceptor(DemoImageStore()) { path ->
            if (path == "${DemoImageInterceptor.DEMO_ICONS_ASSET_DIR}/grafana.svg") svgBytes else null
        }
        val client = buildClient(interceptor) { proceeded = true }
        val request = Request.Builder()
            .url("${DemoModeManager.DEMO_BACKEND_URL}/api/images/grafana.svg")
            .build()

        client.newCall(request).execute().use { response ->
            assertFalse(proceeded)
            assertEquals(200, response.code)
            assertEquals("image/svg+xml", response.body.contentType()?.toString())
            assertArrayEquals(svgBytes, response.body.bytes())
        }
    }

    @Test
    fun `returns 404 for unknown path or path traversal`() {
        val client = buildClient(DemoImageInterceptor(DemoImageStore()) { null })
        val urls = listOf(
            "${DemoModeManager.DEMO_BACKEND_URL}/api/images/..%2Fsecret.txt",
            "${DemoModeManager.DEMO_BACKEND_URL}/api/images/missing.png",
            "${DemoModeManager.DEMO_BACKEND_URL}/api/images/",
            "${DemoModeManager.DEMO_BACKEND_URL}/other/path"
        )
        urls.forEach { url ->
            val request = Request.Builder().url(url).build()
            client.newCall(request).execute().use { response ->
                assertEquals("Expected 404 for $url", 404, response.code)
            }
        }
    }

    @Test
    fun `guesses content types across image extensions`() {
        val expected = mapOf(
            "a.png" to "image/png",
            "b.jpg" to "image/jpeg",
            "c.jpeg" to "image/jpeg",
            "d.webp" to "image/webp",
            "e.gif" to "image/gif",
            "f.bin" to "application/octet-stream"
        )
        val interceptor = DemoImageInterceptor(DemoImageStore()) { byteArrayOf(1, 2) }
        val client = buildClient(interceptor)

        expected.forEach { (name, mime) ->
            val request = Request.Builder().url("${DemoModeManager.DEMO_BACKEND_URL}/api/images/$name").build()
            client.newCall(request).execute().use { response ->
                assertEquals(200, response.code)
                assertEquals(mime, response.body.contentType()?.toString())
            }
        }
    }
}
