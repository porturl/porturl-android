package org.friesoft.porturl.data.demo

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DemoImageStoreTest {

    @Test
    fun `put and get round trips bytes and content type`() {
        val store = DemoImageStore(maxTotalBytes = 1024)
        val payload = byteArrayOf(1, 2, 3, 4)

        val filename = store.put(payload, "image/png", "PNG")
        assertTrue(filename.startsWith("demo-upload-"))
        assertTrue(filename.endsWith(".png"))

        val stored = store.get(filename)
        assertNotNull(stored)
        assertArrayEquals(payload, stored!!.bytes)
        assertEquals("image/png", stored.contentType)
        assertEquals(4L, store.totalBytes())
        assertEquals(1, store.size())
    }

    @Test
    fun `put evicts least recently used entries when exceeding max bytes`() {
        val store = DemoImageStore(maxTotalBytes = 10)

        val first = store.put(ByteArray(4) { 1 }, "image/png", "png")
        val second = store.put(ByteArray(4) { 2 }, "image/png", "png")
        // Touch first so second becomes LRU
        assertNotNull(store.get(first))

        val third = store.put(ByteArray(5) { 3 }, "image/jpeg", "jpg")

        assertNotNull(store.get(first))
        assertNull(store.get(second))
        assertNotNull(store.get(third))
        assertEquals(9L, store.totalBytes())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `put rejects single image larger than cap`() {
        val store = DemoImageStore(maxTotalBytes = 8)
        store.put(ByteArray(16), "image/png", "png")
    }

    @Test
    fun `clear removes all entries and resets total bytes`() {
        val store = DemoImageStore(maxTotalBytes = 1024)
        val filename = store.put(ByteArray(32), "image/webp", "")
        assertTrue(filename.endsWith(".png"))

        store.clear()

        assertNull(store.get(filename))
        assertEquals(0, store.size())
        assertEquals(0L, store.totalBytes())
    }

    @Test(expected = IllegalArgumentException::class)
    fun `constructor rejects non-positive maxTotalBytes`() {
        DemoImageStore(maxTotalBytes = 0L)
    }

    @Test
    fun `StoredDemoImage equality and hashCode compare content and mime type`() {
        val a = StoredDemoImage(byteArrayOf(1, 2), "image/png")
        val b = StoredDemoImage(byteArrayOf(1, 2), "image/png")
        val diffBytes = StoredDemoImage(byteArrayOf(1, 3), "image/png")
        val diffType = StoredDemoImage(byteArrayOf(1, 2), "image/jpeg")

        assertEquals(a, a)
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertTrue(a != diffBytes)
        assertTrue(a != diffType)
        assertTrue(!a.equals("not-an-image"))
    }
}
