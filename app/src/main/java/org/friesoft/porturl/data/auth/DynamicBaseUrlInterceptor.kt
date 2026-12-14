package org.friesoft.porturl.data.auth

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.Response
import org.friesoft.porturl.data.repository.SettingsRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Dynamically rewrites Retrofit requests targeting [PLACEHOLDER_HOST] to the currently saved
 * backend base URL from [SettingsRepository], so changing the server URL in Settings takes effect
 * immediately without requiring an app restart.
 *
 * Requests to other hosts (for example external icon URLs loaded via Coil) are left untouched.
 */
@Singleton
class DynamicBaseUrlInterceptor internal constructor(
    private val backendUrlProvider: () -> String
) : Interceptor {

    @Inject
    constructor(settingsRepository: SettingsRepository) : this(settingsRepository::getBackendUrlBlocking)

    companion object {
        const val PLACEHOLDER_HOST = "porturl-backend.invalid"
        const val PLACEHOLDER_BASE_URL = "http://$PLACEHOLDER_HOST/"

        internal fun rewriteUrl(originalUrl: HttpUrl, configuredBaseUrl: String): HttpUrl {
            if (originalUrl.host != PLACEHOLDER_HOST) {
                return originalUrl
            }
            val targetBase = configuredBaseUrl.trim().toHttpUrlOrNull() ?: return originalUrl

            val builder = originalUrl.newBuilder()
                .scheme(targetBase.scheme)
                .host(targetBase.host)
                .port(targetBase.port)

            // Replace path segments so any base path configured on targetBase is prepended cleanly.
            val baseSegments = targetBase.encodedPathSegments.filter { it.isNotEmpty() }
            val requestSegments = originalUrl.encodedPathSegments

            // Clear existing path segments
            repeat(originalUrl.pathSize) {
                builder.removePathSegment(0)
            }
            baseSegments.forEach { builder.addEncodedPathSegment(it) }
            requestSegments.forEachIndexed { index, segment ->
                if (segment.isNotEmpty() || index == requestSegments.lastIndex) {
                    builder.addEncodedPathSegment(segment)
                }
            }

            return builder.build()
        }
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val rewrittenUrl = rewriteUrl(request.url, backendUrlProvider())
        if (rewrittenUrl == request.url) {
            return chain.proceed(request)
        }
        val updatedRequest = request.newBuilder()
            .url(rewrittenUrl)
            .build()
        return chain.proceed(updatedRequest)
    }
}
