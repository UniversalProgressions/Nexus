package io.github.universalprogressions.nexus.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ThumbnailsCacheTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `v2 cache dir is created and legacy v1 dir is removed`() {
        val base = tmp.newFolder("cache")
        val old = File(base, "thumbs-v1").apply { mkdirs() }
        File(old, "old.png").writeBytes(byteArrayOf(1, 2, 3))

        val current = Thumbnails.cacheDir(base)

        assertEquals("thumbs-v2", current.name)
        assertTrue(current.isDirectory)
        assertFalse(old.exists())
        assertEquals(80, Thumbnails.CACHE_QUALITY)
    }

    @Test
    fun `cache key is deterministic uses webp and distinguishes target size`() {
        val base = tmp.newFolder("cache")
        val dir = Thumbnails.cacheDir(base)
        val source = File(base, "source.jpg").apply {
            writeBytes(byteArrayOf(1, 2, 3))
            setLastModified(1_700_000_000_000L)
        }

        val a = Thumbnails.cacheFile(dir, source, 256)
        val b = Thumbnails.cacheFile(dir, source, 256)
        val c = Thumbnails.cacheFile(dir, source, 200)

        assertEquals(a, b)
        assertEquals("webp", a.extension)
        assertNotEquals(a.name, c.name)
    }
}
