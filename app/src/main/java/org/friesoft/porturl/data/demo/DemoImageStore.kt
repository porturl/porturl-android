package org.friesoft.porturl.data.demo

import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class StoredDemoImage(
    val bytes: ByteArray,
    val contentType: String
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StoredDemoImage) return false
        return contentType == other.contentType && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + contentType.hashCode()
        return result
    }
}

/**
 * Bounded in-memory LRU store for images uploaded during Demo Mode (profile avatars,
 * app icons, branding logos). Evicts oldest entries once [maxTotalBytes] is exceeded
 * so repeated gallery uploads cannot cause out-of-memory errors.
 */
@Singleton
class DemoImageStore @Inject constructor() {

    private var maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES
    private val entries = LinkedHashMap<String, StoredDemoImage>(16, 0.75f, true)
    private var currentTotalBytes: Long = 0L

    internal constructor(maxTotalBytes: Long) : this() {
        require(maxTotalBytes > 0L) { "maxTotalBytes must be positive" }
        this.maxTotalBytes = maxTotalBytes
    }

    @Synchronized
    fun put(bytes: ByteArray, contentType: String, extension: String): String {
        require(bytes.size <= maxTotalBytes) {
            "Image exceeds demo upload limit of ${maxTotalBytes / (1024 * 1024)} MB"
        }
        val cleanExt = extension.trimStart('.').lowercase().ifBlank { "png" }
        val filename = "demo-upload-${UUID.randomUUID()}.$cleanExt"
        val copy = bytes.copyOf()

        while (currentTotalBytes + copy.size > maxTotalBytes && entries.isNotEmpty()) {
            val eldest = entries.entries.iterator().next()
            currentTotalBytes -= eldest.value.bytes.size
            entries.remove(eldest.key)
        }

        entries[filename] = StoredDemoImage(copy, contentType)
        currentTotalBytes += copy.size
        return filename
    }

    @Synchronized
    fun get(filename: String): StoredDemoImage? = entries[filename]

    @Synchronized
    fun totalBytes(): Long = currentTotalBytes

    @Synchronized
    fun size(): Int = entries.size

    @Synchronized
    fun clear() {
        entries.clear()
        currentTotalBytes = 0L
    }

    companion object {
        const val DEFAULT_MAX_TOTAL_BYTES: Long = 8L * 1024L * 1024L // 8 MB
    }
}
