package io.github.universalprogressions.nexus.database

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * 检测图片文件是否属于动图格式/动画图片。
 *
 * 不依赖扩展名判断 PNG/WebP：
 * - APNG：PNG 在第一个 IDAT 之前含 acTL chunk；
 * - 动画 WebP：VP8X 的 animation 标志位（0x02）或存在 ANIM chunk；
 * - GIF：GIF 格式（按用户固定规则，GIF 整类过滤）。
 *
 * 返回 "gif" / "apng" / "webp"；静态图片或无法识别返回 null。
 * 本类只读文件头，检测结果由调用方缓存（asset 内容不可变）。
 */
object ImageAnimationDetector {
    fun detect(path: String?): String? {
        if (path.isNullOrBlank()) return null
        val file = File(path)
        if (file.extension.equals("gif", ignoreCase = true)) return "gif"
        if (!file.isFile) return null
        return try {
            RandomAccessFile(file, "r").use { raf ->
                val header = ByteArray(12)
                val read = raf.read(header)
                if (read < 6) return null
                when {
                    isGif(header) -> "gif"
                    read >= 12 && isPng(header) -> detectPng(raf)
                    read >= 12 && isWebP(header) -> detectWebP(raf)
                    else -> null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun readFully(raf: RandomAccessFile, buffer: ByteArray): Boolean {
        var offset = 0
        while (offset < buffer.size) {
            val read = raf.read(buffer, offset, buffer.size - offset)
            if (read < 0) return false
            offset += read
        }
        return true
    }

    private fun isGif(header: ByteArray): Boolean {
        val text = String(header, 0, 6, StandardCharsets.US_ASCII)
        return text == "GIF87a" || text == "GIF89a"
    }

    private fun isPng(header: ByteArray): Boolean {
        val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        return header.copyOfRange(0, 8).contentEquals(signature)
    }

    private fun isWebP(header: ByteArray): Boolean {
        val riff = String(header, 0, 4, StandardCharsets.US_ASCII)
        val webp = String(header, 8, 4, StandardCharsets.US_ASCII)
        return riff == "RIFF" && webp == "WEBP"
    }

    private fun detectPng(raf: RandomAccessFile): String? {
        raf.seek(8)
        repeat(MAX_CHUNKS) {
            val head = ByteArray(8)
            if (!readFully(raf, head)) return null
            val length = ByteBuffer.wrap(head, 0, 4).order(ByteOrder.BIG_ENDIAN).int.toLong() and 0xFFFFFFFFL
            val type = String(head, 4, 4, StandardCharsets.US_ASCII)
            if (type == "acTL") return "apng"
            if (type == "IDAT" || type == "IEND") return null
            val next = raf.filePointer + length + 4L
            if (next > raf.length() || next <= raf.filePointer) return null
            raf.seek(next)
        }
        return null
    }

    private fun detectWebP(raf: RandomAccessFile): String? {
        raf.seek(12)
        repeat(MAX_CHUNKS) {
            val head = ByteArray(8)
            if (!readFully(raf, head)) return null
            val fourcc = String(head, 0, 4, StandardCharsets.US_ASCII)
            val length = ByteBuffer.wrap(head, 4, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
            if (fourcc == "ANIM") return "webp"
            if (fourcc == "VP8X") {
                if (length < 1) return null
                val flags = raf.read()
                if (flags < 0) return null
                if (flags and 0x02 != 0) return "webp"
                val next = raf.filePointer + (length - 1) + (length and 1L)
                if (next > raf.length() || next <= raf.filePointer) return null
                raf.seek(next)
            } else {
                val next = raf.filePointer + length + (length and 1L)
                if (next > raf.length() || next <= raf.filePointer) return null
                raf.seek(next)
            }
        }
        return null
    }

    private const val MAX_CHUNKS = 10000
}
