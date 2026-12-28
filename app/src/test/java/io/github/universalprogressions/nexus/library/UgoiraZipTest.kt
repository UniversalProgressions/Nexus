package io.github.universalprogressions.nexus.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * ugoira zip 的**打开与帧表解析**。
 *
 * 只测 `Frames.open`（纯 zip + JSON），不碰位图解码 —— 后者需要 Android 运行时，
 * 用真机验证（封面 / 查看器）。这里钉住的是三个容易错的地方：
 *
 * 1. `delay` 是毫秒，且逐帧不同；
 * 2. manifest 在子目录时，帧名要相对它解析；
 * 3. manifest 缺失 / 帧对不上 entry 时的退路。
 */
class UgoiraZipTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `reads per-frame delays from animation json`() {
        val file = zip(
            "000000.jpg" to byteArrayOf(1),
            "000001.jpg" to byteArrayOf(2),
            "animation.json" to MANIFEST.toByteArray(),
        )

        Ugoira.open(file)!!.use { frames ->
            assertEquals(2, frames.size)
            assertEquals("000000.jpg", frames.frames[0].entryName)
            assertEquals(400, frames.delayOf(0))
            assertEquals(110, frames.delayOf(1))
        }
    }

    @Test
    fun `skips manifest frames that are not in the zip`() {
        val file = zip(
            "000000.jpg" to byteArrayOf(1),
            "animation.json" to """
                {"frames": [
                  {"file": "000000.jpg", "delay": 170},
                  {"file": "000001.jpg", "delay": 170}
                ]}
            """.trimIndent().toByteArray(),
        )

        Ugoira.open(file)!!.use { frames ->
            // 000001.jpg 不在 zip 里：跳过它，而不是整份 manifest 作废。
            assertEquals(1, frames.size)
            assertEquals("000000.jpg", frames.frames[0].entryName)
        }
    }

    @Test
    fun `resolves frame names relative to a nested manifest`() {
        val file = zip(
            "frames/000000.png" to byteArrayOf(1),
            "frames/animation.json" to
                """{"frames": [{"file": "000000.png", "delay": 50}]}""".toByteArray(),
        )

        Ugoira.open(file)!!.use { frames ->
            assertEquals("frames/000000.png", frames.frames[0].entryName)
            assertEquals(50, frames.delayOf(0))
        }
    }

    @Test
    fun `falls back to sorted image entries without a manifest`() {
        val file = zip(
            "000010.jpg" to byteArrayOf(1),
            "000002.jpg" to byteArrayOf(2),
        )

        Ugoira.open(file)!!.use { frames ->
            assertEquals(2, frames.size)
            // 零填充的帧名字典序就是播放序
            assertEquals("000002.jpg", frames.frames[0].entryName)
            assertEquals("000010.jpg", frames.frames[1].entryName)
            // 没有 manifest 时用默认 100ms
            assertEquals(100, frames.delayOf(0))
        }
    }

    @Test
    fun `zip without images is not a ugoira`() {
        val file = zip("readme.txt" to byteArrayOf(1))
        assertNull(Ugoira.open(file))
    }

    @Test
    fun `missing or corrupt file is not a ugoira`() {
        assertNull(Ugoira.open(File(tmp.root, "nope.zip")))

        val fake = File(tmp.root, "fake.zip").apply { writeText("not a zip") }
        assertNull(Ugoira.open(fake))
    }

    // ------------------------------------------------------------ helper

    private fun zip(vararg entries: Pair<String, ByteArray>): File {
        val file = File(tmp.root, "ugoira-${System.nanoTime()}.zip")
        ZipOutputStream(file.outputStream()).use { out ->
            entries.forEach { (name, bytes) ->
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return file
    }

    private companion object {
        val MANIFEST = """
        {
          "illustId": 123,
          "frames": [
            { "file": "000000.jpg", "delay": 400, "md5": "aa" },
            { "file": "000001.jpg", "delay": 110, "md5": "bb" }
          ]
        }
        """.trimIndent()
    }
}
