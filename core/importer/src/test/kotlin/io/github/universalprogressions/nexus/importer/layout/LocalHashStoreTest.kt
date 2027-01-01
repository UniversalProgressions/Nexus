package io.github.universalprogressions.nexus.importer.layout

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalHashStoreTest {

    private val hash = "ab".repeat(32)

    @Test
    fun `local path mirrors danbooru two-level hash buckets`() {
        val relative = LocalHashStore.relativePath(hash, ".JPG")
        assertEquals("local/ab/ab/$hash.jpg", relative)
        val root = File("root")
        assertEquals(
            File(root, "local/ab/ab/$hash.jpg").absoluteFile,
            LocalHashStore.targetFile(root, hash, "jpg").absoluteFile,
        )
        assertTrue(LocalHashStore.relativePath(hash, "png").endsWith("/$hash.png"))
    }

    @Test
    fun `find existing only looks inside local and ignores work sidecar`() {
        val root = Files.createTempDirectory("nexus-local-store-").toFile()
        try {
            val target = LocalHashStore.targetFile(root, hash, "jpg")
            target.parentFile.mkdirs()
            target.writeBytes(byteArrayOf(1, 2, 3))
            LocalHashStore.workSidecarFile(target).writeText("{}")
            val otherSource = File(root, "danbooru/ab/ab/$hash.jpg")
            otherSource.parentFile.mkdirs()
            otherSource.writeBytes(byteArrayOf(1, 2, 3))

            assertEquals(target.canonicalFile, LocalHashStore.findExisting(root, hash)!!.canonicalFile)
            assertNotNull(LocalHashStore.findExisting(root, hash))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `find existing matches same hash with a different extension and does not cross source domains`() {
        val root = Files.createTempDirectory("nexus-local-store-").toFile()
        try {
            val png = LocalHashStore.targetFile(root, hash, "png")
            png.parentFile.mkdirs()
            png.writeBytes(byteArrayOf(4, 5, 6))
            assertEquals(png, LocalHashStore.findExisting(root, hash))
            assertNull(LocalHashStore.findExisting(root, "cd".repeat(32)))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test(expected = IllegalArgumentException::class)
    fun `rejects non sha256 input`() {
        LocalHashStore.relativePath("abc", "jpg")
    }
}
