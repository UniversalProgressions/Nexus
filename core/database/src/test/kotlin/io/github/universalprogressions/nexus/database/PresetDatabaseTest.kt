package io.github.universalprogressions.nexus.database

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException

class PresetDatabaseTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val payload = ByteArray(50_000) { (it * 13 % 256).toByte() }

    private fun install(dir: File, size: Long = payload.size.toLong()) =
        PresetDatabase.installIfNeeded(
            assetOpener = { ByteArrayInputStream(payload) },
            assetSize = size,
            targetDir = dir,
        )

    @Test
    fun `copies the preset into an empty directory`() {
        val dir = tempFolder.newFolder("fresh")

        val result = install(dir)

        assertTrue(result.copied)
        assertEquals(payload.size.toLong(), result.bytes)

        val target = File(dir, PresetDatabase.TARGET_NAME)
        assertTrue(target.exists())
        assertArrayEquals(payload, target.readBytes())
    }

    @Test
    fun `does not overwrite an existing database`() {
        val dir = tempFolder.newFolder("existing")
        val target = File(dir, PresetDatabase.TARGET_NAME)
        target.writeText("user data that must survive")

        val result = install(dir)

        assertFalse("must not copy over user data", result.copied)
        assertEquals("user data that must survive", target.readText())
    }

    @Test
    fun `treats an empty existing file as missing`() {
        val dir = tempFolder.newFolder("empty-existing")
        File(dir, PresetDatabase.TARGET_NAME).writeBytes(ByteArray(0))

        val result = install(dir)

        assertTrue("zero-byte file is a failed previous install", result.copied)
        assertEquals(payload.size.toLong(), File(dir, PresetDatabase.TARGET_NAME).length())
    }

    @Test
    fun `no part file is left behind on success`() {
        val dir = tempFolder.newFolder("no-part")

        install(dir)

        assertFalse(File(dir, "${PresetDatabase.TARGET_NAME}.part").exists())
    }

    @Test(expected = IOException::class)
    fun `rejects a truncated copy`() {
        val dir = tempFolder.newFolder("truncated")

        // 声称有 10 万字节，实际只给了 5 万
        PresetDatabase.installIfNeeded(
            assetOpener = { ByteArrayInputStream(payload) },
            assetSize = 100_000,
            targetDir = dir,
        )
    }

    @Test
    fun `truncated copy leaves no database behind`() {
        val dir = tempFolder.newFolder("truncated-cleanup")

        runCatching {
            PresetDatabase.installIfNeeded(
                assetOpener = { ByteArrayInputStream(payload) },
                assetSize = 100_000,
                targetDir = dir,
            )
        }

        assertFalse(File(dir, PresetDatabase.TARGET_NAME).exists())
        assertFalse(File(dir, "${PresetDatabase.TARGET_NAME}.part").exists())
    }

    @Test
    fun `reports progress up to the asset size`() {
        val dir = tempFolder.newFolder("progress")
        val events = mutableListOf<Pair<Long, Long>>()

        PresetDatabase.installIfNeeded(
            assetOpener = { ByteArrayInputStream(payload) },
            assetSize = payload.size.toLong(),
            targetDir = dir,
        ) { read, total -> events += read to total }

        assertTrue(events.isNotEmpty())
        assertEquals(0L, events.first().first)
        assertEquals(payload.size.toLong(), events.last().first)
        assertEquals(payload.size.toLong(), events.last().second)
    }

    @Test
    fun `creates the target directory if missing`() {
        val dir = File(tempFolder.root, "nested/deeper")

        val result = install(dir)

        assertTrue(result.copied)
        assertTrue(File(dir, PresetDatabase.TARGET_NAME).exists())
    }

    @Test
    fun `delete removes the database and its sidecars`() {
        val dir = tempFolder.newFolder("delete")
        File(dir, PresetDatabase.TARGET_NAME).writeText("db")
        File(dir, "${PresetDatabase.TARGET_NAME}-wal").writeText("wal")
        File(dir, "${PresetDatabase.TARGET_NAME}-shm").writeText("shm")

        PresetDatabase.delete(dir)

        assertFalse(File(dir, PresetDatabase.TARGET_NAME).exists())
        assertFalse(File(dir, "${PresetDatabase.TARGET_NAME}-wal").exists())
        assertFalse(File(dir, "${PresetDatabase.TARGET_NAME}-shm").exists())
    }
}
