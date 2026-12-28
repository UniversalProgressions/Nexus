package io.github.universalprogressions.nexus.library

import java.io.File
import java.io.RandomAccessFile

/**
 * 找出 MP4 里非零的 `ctts`（composition time to sample）flags。
 *
 * 少数下载站导出的 MP4（例如 Twitter-vork muxer）会把 `ctts` 的
 * flags 写成 1，而 ISO BMFF 要求它是 0。FFmpeg 会忽略这个字段，
 * 但 Android 的 `MPEG4Extractor` 会因此无法发布任何 metadata：
 * 宽高、时长、帧数全是 null，`MediaMetadataRetriever` 的取帧也全部
 * 返回 null。只把 flags 的三个字节清零，码流和原文件都不需要改。
 *
 * 返回的是 flags 字节在文件里的绝对偏移（每个 ctts 三个字节）。
 * 不解析 H.264 码流，也不读取 `mdat` 内容。
 */
internal object Mp4CttsFlags {

    private val CONTAINERS = setOf("moov", "trak", "mdia", "minf", "stbl")

    /** 返回所有非零 ctts flags 字节的偏移；不是 MP4 或没有这种 box 时为空。 */
    fun flagOffsets(file: File): LongArray = runCatching {
        RandomAccessFile(file, "r").use { raf ->
            val offsets = ArrayList<Long>()
            scan(raf, 0L, raf.length(), offsets, depth = 0)
            offsets.toLongArray()
        }
    }.getOrDefault(LongArray(0))

    private fun scan(
        raf: RandomAccessFile,
        start: Long,
        end: Long,
        offsets: MutableList<Long>,
        depth: Int,
    ) {
        if (depth > 8) return
        var pos = start
        while (pos + 8 <= end) {
            raf.seek(pos)
            val size32 = raf.readInt().toLong() and 0xffffffffL
            val typeBytes = ByteArray(4)
            raf.readFully(typeBytes)
            val type = String(typeBytes, Charsets.ISO_8859_1)

            var header = 8L
            var size = size32
            if (size32 == 1L) {
                if (pos + 16 > end) return
                size = raf.readLong()
                header = 16L
            } else if (size32 == 0L) {
                size = end - pos
            }
            if (size < header || pos + size > end) return

            if (type == "ctts") {
                if (size >= header + 4) {
                    raf.seek(pos + header)
                    val versionFlags = raf.readInt()
                    if ((versionFlags and 0x00ffffff) != 0) {
                        // version 在最高 8 位，flags 在低 24 位。只清零后三个字节。
                        val payload = pos + header
                        offsets += payload + 1
                        offsets += payload + 2
                        offsets += payload + 3
                    }
                }
            } else if (type in CONTAINERS) {
                scan(raf, pos + header, pos + size, offsets, depth + 1)
            }
            pos += size
        }
    }
}
