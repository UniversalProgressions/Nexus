package io.github.universalprogressions.nexus.database

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

class ImageAnimationDetectorTest {
    private fun withFile(bytes: ByteArray, test: (String) -> Unit) {
        val file = File.createTempFile("nexus-animation-", ".img")
        try {
            file.writeBytes(bytes)
            test(file.absolutePath)
        } finally {
            file.delete()
        }
    }

    private fun pngChunk(type: String, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(data.size).array())
        out.write(type.toByteArray(StandardCharsets.US_ASCII))
        out.write(data)
        out.write(ByteArray(4)) // detector only needs chunk length/type; CRC not validated
        return out.toByteArray()
    }

    private fun png(apng: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        out.write(pngChunk("IHDR", ByteArray(13)))
        if (apng) out.write(pngChunk("acTL", ByteArray(8)))
        out.write(pngChunk("IDAT", ByteArray(4)))
        out.write(pngChunk("IEND", ByteArray(0)))
        return out.toByteArray()
    }

    private fun webpChunk(fourcc: String, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(fourcc.toByteArray(StandardCharsets.US_ASCII))
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(data.size).array())
        out.write(data)
        if (data.size % 2 == 1) out.write(0)
        return out.toByteArray()
    }

    private fun webp(animatedFlag: Boolean, animChunk: Boolean): ByteArray {
        val body = ByteArrayOutputStream()
        val flags = if (animatedFlag) 0x02.toByte() else 0
        body.write(webpChunk("VP8X", byteArrayOf(flags) + ByteArray(9)))
        if (animChunk) body.write(webpChunk("ANIM", ByteArray(6)))
        val payload = body.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(StandardCharsets.US_ASCII))
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(4 + payload.size).array())
        out.write("WEBP".toByteArray(StandardCharsets.US_ASCII))
        out.write(payload)
        return out.toByteArray()
    }

    @Test
    fun `detects apng and animated webp but not static png or webp`() {
        withFile(png(apng = false)) { assertNull(ImageAnimationDetector.detect(it)) }
        withFile(png(apng = true)) { assertEquals("apng", ImageAnimationDetector.detect(it)) }
        withFile(webp(animatedFlag = false, animChunk = false)) {
            assertNull(ImageAnimationDetector.detect(it))
        }
        withFile(webp(animatedFlag = true, animChunk = false)) {
            assertEquals("webp", ImageAnimationDetector.detect(it))
        }
        withFile(webp(animatedFlag = false, animChunk = true)) {
            assertEquals("webp", ImageAnimationDetector.detect(it))
        }
    }

    @Test
    fun `detects gif and ignores missing or non image files`() {
        withFile("GIF89a".toByteArray(StandardCharsets.US_ASCII)) {
            assertEquals("gif", ImageAnimationDetector.detect(it))
        }
        withFile("not an image".toByteArray()) { assertNull(ImageAnimationDetector.detect(it)) }
        assertNull(ImageAnimationDetector.detect("C:/no/such/file.png"))
    }
}
