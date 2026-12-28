package io.github.universalprogressions.nexus.library

import android.graphics.Bitmap
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer

/**
 * 视频的**静态封面**：取第一帧。
 *
 * ## 为什么需要它
 *
 * 封面和缩略图那条路走的是 `BitmapFactory`，对 mp4/webm 只会返回 null。
 * 结果是视频作品在库里显示「无法显示」、查看器里一片黑 —— 用户会以为坏了。
 *
 * 抽一帧当作封面，列表和详情就都正常了；真正的播放交给查看器里的播放层。
 *
 * ## 为什么用 `getScaledFrameAtTime`
 *
 * `getFrameAtTime` 解出来是**原始分辨率**的一整帧，4K 视频一次就是几十 MB。
 * 带缩放的版本（API 27+）由系统在解码时降采样，省内存也更快。
 */
object VideoFrames {

    /** 视频扩展名 —— 与 `MediaKind` 的判定保持一致。 */
    private val VIDEO_EXTENSIONS = setOf("mp4", "webm", "mkv", "avi", "mov", "m4v")

    fun isVideoPath(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        return path.substringAfterLast('.', "").lowercase() in VIDEO_EXTENSIONS
    }

    /**
     * 取第一帧，长边不超过 [maxDimension]。
     *
     * 失败返回 null（文件损坏、编解码器不支持等）—— 调用方按"没有封面"处理。
     */
    fun firstFrame(file: File, maxDimension: Int = 1024): Bitmap? {
        // 正常文件直接交给系统解码器。只有解析失败时才检查 ctts flags；
        // 这种异常很少见，不值得让每个视频都先读一遍 box。
        val direct = runCatching { extract(file, maxDimension, null) }.getOrNull()
        if (direct != null) return direct

        val patches = Mp4CttsFlags.flagOffsets(file)
        if (patches.isEmpty()) return null
        return runCatching { extract(file, maxDimension, patches) }.getOrNull()
    }

    private fun extract(
        file: File,
        maxDimension: Int,
        cttsFlagPatches: LongArray?,
    ): Bitmap? {
        val patchedSource = cttsFlagPatches?.let { PatchedMediaDataSource(file, it) }
        val retriever = MediaMetadataRetriever()
        return try {
            if (patchedSource == null) {
                retriever.setDataSource(file.absolutePath)
            } else {
                retriever.setDataSource(patchedSource)
            }

            val width = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                ?.toIntOrNull() ?: 0
            val height = retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                ?.toIntOrNull() ?: 0

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && width > 0 && height > 0) {
                val scale = maxDimension.toFloat() / maxOf(width, height)
                val targetWidth = (width * scale).toInt().coerceAtLeast(1)
                val targetHeight = (height * scale).toInt().coerceAtLeast(1)
                retriever.getScaledFrameAtTime(
                    0L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    targetWidth,
                    targetHeight,
                )
            } else {
                retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            }
        } finally {
            runCatching { retriever.release() }
            runCatching { patchedSource?.close() }
        }
    }

    /**
     * 读取原文件的字节，只在内存里把几个 ctts flags 字节改成 0。
     * 不改库里的文件（改文件会破坏它的 sha256），也不复制整份视频。
     */
    private class PatchedMediaDataSource(
        file: File,
        private val zeroOffsets: LongArray,
    ) : MediaDataSource() {
        private val channel = FileInputStream(file).channel

        override fun getSize(): Long = channel.size()

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (size == 0) return 0
            val n = channel.read(ByteBuffer.wrap(buffer, offset, size), position)
            if (n > 0) {
                zeroOffsets.forEach { patch ->
                    val relative = patch - position
                    if (relative in 0 until n) buffer[offset + relative.toInt()] = 0
                }
            }
            return n
        }

        override fun close() {
            channel.close()
        }
    }
}
