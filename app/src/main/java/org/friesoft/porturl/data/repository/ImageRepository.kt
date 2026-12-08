package org.friesoft.porturl.data.repository

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.friesoft.porturl.client.api.ImageApi
import org.friesoft.porturl.client.model.FaviconFetchRequest
import org.friesoft.porturl.client.model.IconCatalogEntry
import org.friesoft.porturl.client.model.IconFetchRequest
import org.friesoft.porturl.client.model.ImageUploadResponse
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ImageRepository @Inject constructor(
    private val imageApi: ImageApi,
    @param:ApplicationContext private val context: Context
) {
    /**
     * Uploads an image from a given URI to the backend.
     * @param imageUri The content URI of the image to upload.
     * @return The unique filename returned by the backend upon successful upload, or null on failure.
     */
    suspend fun uploadImage(imageUri: Uri): String? {
        val contentResolver = context.contentResolver
        val mimeType = contentResolver.getType(imageUri)
        val bytes = contentResolver.openInputStream(imageUri)?.use { it.readBytes() } ?: return null

        val extension = when (mimeType?.lowercase()) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/svg+xml" -> "svg"
            else -> "png"
        }

        val requestBody = bytes.toRequestBody(mimeType?.toMediaTypeOrNull())
        val filePart = MultipartBody.Part.createFormData(
            "file",
            "upload.$extension",
            requestBody
        )

        val response = imageApi.uploadImage(filePart)
        if (!response.isSuccessful) {
            throw Exception("Failed to upload image (${response.code()})")
        }
        return response.body()?.filename
    }

    suspend fun searchIcons(query: String?, limit: Int = 24): List<IconCatalogEntry> {
        val response = imageApi.searchIcons(q = query, limit = limit)
        return if (response.isSuccessful) response.body().orEmpty() else emptyList()
    }

    suspend fun fetchIconFromCatalog(reference: String, format: String? = "png"): ImageUploadResponse? {
        val response = imageApi.fetchIconFromCatalog(IconFetchRequest(reference = reference, format = format))
        return if (response.isSuccessful) response.body() else null
    }

    suspend fun fetchFaviconFromUrl(url: String): ImageUploadResponse? {
        val response = imageApi.fetchFaviconFromUrl(FaviconFetchRequest(url = url))
        return if (response.isSuccessful) response.body() else null
    }
}
