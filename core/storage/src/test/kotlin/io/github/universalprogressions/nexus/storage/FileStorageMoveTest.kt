package io.github.universalprogressions.nexus.storage

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FileStorageMoveTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val storage = FileStorage()

    private fun File.write(content: String): File = apply {
        parentFile.mkdirs()
        writeText(content)
    }

    @Test
    fun `same volume move renames`() = runTest {
        val dir = tempFolder.newFolder("same-volume")
        val src = File(dir, "src.png").write("payload")
        val dst = File(dir, "dst.png")

        val result = storage.move(src, dst)

        assertEquals(MoveResult.Renamed, result)
        assertFalse("source should be gone", src.exists())
        assertEquals("payload", dst.readText())
    }

    @Test
    fun `move to existing target fails without touching anything`() = runTest {
        val dir = tempFolder.newFolder("target-exists")
        val src = File(dir, "src.png").write("src")
        val dst = File(dir, "dst.png").write("dst")

        val result = storage.move(src, dst)

        assertTrue(result is MoveResult.Failed)
        assertEquals(
            MoveResult.FailureReason.TargetExists,
            (result as MoveResult.Failed).reason,
        )
        assertTrue("source must survive", src.exists())
        assertEquals("dst", dst.readText())
    }

    @Test
    fun `move of missing source fails`() = runTest {
        val dir = tempFolder.newFolder("missing-src")
        val src = File(dir, "nope.png")
        val dst = File(dir, "dst.png")

        val result = storage.move(src, dst)

        assertTrue(result is MoveResult.Failed)
        assertFalse(dst.exists())
    }

    @Test
    fun `nested destination directories are created`() = runTest {
        val dir = tempFolder.newFolder("mkdirs")
        val src = File(dir, "src.png").write("payload")
        val dst = File(dir, "a/b/c/dst.png")

        val result = storage.move(src, dst)

        assertEquals(MoveResult.Renamed, result)
        assertEquals("payload", dst.readText())
    }

    @Test
    fun `content is preserved byte for byte`() = runTest {
        val dir = tempFolder.newFolder("binary")
        val bytes = ByteArray(256) { it.toByte() }
        val src = File(dir, "src.bin").apply { writeBytes(bytes) }
        val dst = File(dir, "dst.bin")

        storage.move(src, dst)

        assertArrayEquals(bytes, dst.readBytes())
    }

    private fun assertArrayEquals(expected: ByteArray, actual: ByteArray) =
        org.junit.Assert.assertArrayEquals(expected, actual)
}
