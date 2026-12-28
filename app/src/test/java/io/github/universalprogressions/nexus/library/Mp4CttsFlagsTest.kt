package io.github.universalprogressions.nexus.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer

/**
 * 回归：Twitter-vork muxer 写出的 MP4 有 version 0、flags 1 的 ctts，
 * Android 的 MPEG4Extractor 会拒绝整份文件。恢复工具只需清零 flags 的三个字节。
 */
class Mp4CttsFlagsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `finds the flag bytes of a nested ctts box`() {
        val cttsPayload = versionFlags(version = 0, flags = 1) + byteArrayOf(
            0, 0, 0, 1, // entry_count
            0, 0, 0, 1, 0, 0, 0, 10, // one entry
        )
        val file = write(
            box("moov", box("trak", box("mdia", box("minf", box("stbl", box("ctts", cttsPayload)))))),
        )

        val offsets = Mp4CttsFlags.flagOffsets(file)

        assertEquals(3, offsets.size)
        val original = file.readBytes()
        assertEquals(listOf(0, 0, 1), offsets.map { original[it.toInt()].toInt() and 0xff })
        val patched = original.copyOf()
        offsets.forEach { patched[it.toInt()] = 0 }
        val start = offsets[0].toInt() - 1
        assertEquals(0, ByteBuffer.wrap(patched, start, 4).int)
    }

    @Test
    fun `does not report a ctts whose flags are already zero`() {
        val cttsPayload = versionFlags(version = 0, flags = 0) + ByteArray(12)
        val file = write(
            box("moov", box("trak", box("mdia", box("minf", box("stbl", box("ctts", cttsPayload)))))),
        )

        assertTrue(Mp4CttsFlags.flagOffsets(file).isEmpty())
    }

    @Test
    fun `does not mistake ctts bytes inside mdat for a real box`() {
        val fake = box("ctts", versionFlags(0, 1) + ByteArray(12))
        val file = write(
            box("moov", box("trak", box("mdia", box("minf", box("stbl", ByteArray(8)))))) +
                box("mdat", fake),
        )

        assertTrue(Mp4CttsFlags.flagOffsets(file).isEmpty())
    }

    private fun write(bytes: ByteArray): File =
        File(tmp.root, "sample.mp4").apply { writeBytes(bytes) }

    private fun versionFlags(version: Int, flags: Int): ByteArray =
        ByteBuffer.allocate(4).putInt((version shl 24) or flags).array()

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { data ->
            data.writeInt(8 + payload.size)
            data.write(type.toByteArray(Charsets.ISO_8859_1))
            data.write(payload)
        }
        return out.toByteArray()
    }
}
