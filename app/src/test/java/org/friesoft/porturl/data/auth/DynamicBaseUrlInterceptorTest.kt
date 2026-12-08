package org.friesoft.porturl.data.auth

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Test

class DynamicBaseUrlInterceptorTest {

    @Test
    fun `rewrites placeholder host to configured backend url without trailing slash`() {
        val original = "${DynamicBaseUrlInterceptor.PLACEHOLDER_BASE_URL}actuator/info".toHttpUrl()
        val rewritten = DynamicBaseUrlInterceptor.rewriteUrl(original, "https://testbackend.friehome.net")

        assertEquals("https://testbackend.friehome.net/actuator/info", rewritten.toString())
    }

    @Test
    fun `rewrites placeholder host preserving query parameters and trailing slash`() {
        val original = "${DynamicBaseUrlInterceptor.PLACEHOLDER_BASE_URL}api/categories?page=0&size=20".toHttpUrl()
        val rewritten = DynamicBaseUrlInterceptor.rewriteUrl(original, "https://testbackend.friehome.net/")

        assertEquals("https://testbackend.friehome.net/api/categories?page=0&size=20", rewritten.toString())
    }

    @Test
    fun `rewrites placeholder host preserving custom port and base path`() {
        val original = "${DynamicBaseUrlInterceptor.PLACEHOLDER_BASE_URL}api/applications".toHttpUrl()
        val rewritten = DynamicBaseUrlInterceptor.rewriteUrl(original, "https://example.com:8443/porturl/")

        assertEquals("https://example.com:8443/porturl/api/applications", rewritten.toString())
    }

    @Test
    fun `leaves non-placeholder external urls untouched`() {
        val external = "https://cdn.jsdelivr.net/gh/selfhst/icons/png/jellyfin.png".toHttpUrl()
        val rewritten = DynamicBaseUrlInterceptor.rewriteUrl(external, "https://testbackend.friehome.net")

        assertEquals(external.toString(), rewritten.toString())
    }
}
