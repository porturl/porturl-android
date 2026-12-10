package org.friesoft.porturl.data.demo

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Intercepts Coil image requests targeting the synthetic demo host (`demo.porturl.local`)
 * and serves either user-uploaded bytes from [DemoImageStore] or bundled SVG assets from
 * `assets/demo-icons/`, allowing all app icons, avatars, and branding logos to render offline.
 */
@Singleton
class DemoImageInterceptor internal constructor(
    private val imageStore: DemoImageStore,
    private val assetLoader: (String) -> ByteArray?
) : Interceptor {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        imageStore: DemoImageStore
    ) : this(
        imageStore = imageStore,
        assetLoader = { assetPath ->
            runCatching {
                context.assets.open(assetPath).use { it.readBytes() }
            }.getOrNull()
        }
    )

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!request.url.host.equals(DemoModeManager.DEMO_BACKEND_HOST, ignoreCase = true)) {
            return chain.proceed(request)
        }

        val path = request.url.encodedPath
        val prefix = "/api/images/"
        if (!path.startsWith(prefix)) {
            return notFound(request)
        }

        val rawFilename = path.removePrefix(prefix).trimStart('/')
        if (rawFilename.isBlank() || rawFilename.contains("..") || rawFilename.contains('/')) {
            return notFound(request)
        }

        imageStore.get(rawFilename)?.let { stored ->
            return okResponse(request, stored.bytes, stored.contentType)
        }

        val assetBytes = assetLoader("$DEMO_ICONS_ASSET_DIR/$rawFilename")
        if (assetBytes != null) {
            return okResponse(request, assetBytes, guessContentType(rawFilename))
        }

        return notFound(request)
    }

    private fun okResponse(
        request: okhttp3.Request,
        bytes: ByteArray,
        contentType: String
    ): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(200)
        .message("OK")
        .body(bytes.toResponseBody(contentType.toMediaType()))
        .build()

    private fun notFound(request: okhttp3.Request): Response = Response.Builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(404)
        .message("Not Found")
        .body("Image not found".toResponseBody("text/plain".toMediaType()))
        .build()

    private fun guessContentType(filename: String): String = when (filename.substringAfterLast('.', "").lowercase()) {
        "svg" -> "image/svg+xml"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        else -> "application/octet-stream"
    }

    companion object {
        const val DEMO_ICONS_ASSET_DIR = "demo-icons"
    }
}
