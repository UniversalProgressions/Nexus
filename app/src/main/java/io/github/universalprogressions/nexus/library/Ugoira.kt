package io.github.universalprogressions.nexus.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import io.github.universalprogressions.nexus.gallerydl.UgoiraAnimation
import io.github.universalprogressions.nexus.gallerydl.UgoiraFrame
import java.io.Closeable
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/**
 * ugoira（Danbooru 的动图）：**原 zip 里的帧序列**。
 *
 * ## 为什么不再用 sample webm
 *
 * 以前 `downloadUrl()` 对 `file_ext == "zip"` 退回 `large_file_url`，
 * 拿到的是 Danbooru 转好的 850×850 webm。能看，但：
 *
 * - 分辨率被砍到 850（原图可能是 1772×1772）；
 * - 原 zip 没留下，以后想要原画还得重下。
 *
 * 现在下载的是**原 zip**，里面是逐帧图片 + `animation.json`：
 *
 * ```
 * 000000.jpg 000001.jpg … animation.json
 * ```
 *
 * `animation.json` 给了每帧的延时（毫秒），这正是 webm 里拿不到的信息。
 *
 * ## 解码策略
 *
 * 不把帧解压到磁盘（**没必要**：`ZipFile` 能直接读 entry 流），
 * 也不把整个动画解到内存（一部 ugoira 可能有几十帧，每帧几 MB）。
 *
 * - 按需解**当前帧**，按 2 的幂采样降到 [FRAME_MAX_DIMENSION] 附近
 *   （采样率只能是 2 的幂，所以实际可能是目标的 1–2 倍）；
 * - 解好的帧进 [FrameCache]（按字节计的 LRU），循环播放时不再重复解码；
 * - 用 `RGB_565`：帧是 JPEG，alpha 本来就没用，内存直接减半。
 *
 * ## 不是所有 zip 都是 ugoira
 *
 * 没有 `animation.json` 时退回「按文件名排序、固定延时」——
 * 至少不会黑屏。一帧都读不出来才返回 `null`。
 */
internal object Ugoira {

    /** 兜底延时：manifest 缺失或某帧没给延时时用。 */
    private const val FALLBACK_DELAY_MILLIS = UgoiraAnimation.DEFAULT_DELAY_MILLIS

    /** 播放时一帧的最大边长。再大对手机屏幕没有意义，只是多占内存。 */
    const val FRAME_MAX_DIMENSION = 1600

    /** 帧延时下限/上限：防止 manifest 里的异常值把播放循环卡死或转成幻灯片。 */
    private const val MIN_DELAY_MILLIS = 20
    private const val MAX_DELAY_MILLIS = 10_000

    /** 这个路径是不是 ugoira（按扩展名判断；真正的判定见 [Frames.open]）。 */
    fun isUgoiraPath(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        return path.substringAfterLast('.', "").lowercase() == "zip"
    }

    /**
     * 只取第一帧，给封面 / 相邻页预取用。
     *
     * @param maxDimension 长边上限；失败（文件损坏、不是 zip）返回 null，
     *   调用方按「没有封面」处理。
     */
    fun firstFrame(file: File, maxDimension: Int = 1024): Bitmap? =
        runCatching { Frames.open(file) }.getOrNull()?.use { frames ->
            frames.decode(0, maxDimension)
        }

    /**
     * 打开一个 ugoira zip。
     *
     * @return null 表示不是可播放的 ugoira（不是 zip、读不出帧）。
     *   调用方负责 [close]。
     */
    fun open(file: File): Frames? = Frames.open(file)

    /**
     * 一个打开的 ugoira。
     *
     * `ZipFile` 在整个生命周期里保持打开（每次解码都重新解析中央目录太浪费），
     * 所以**必须**在离开组合时 [close]。
     */
    class Frames internal constructor(
        private val archive: File,
        private val zip: ZipFile,
        /** 帧列表，顺序即播放顺序。 */
        val frames: List<Frame>,
    ) : Closeable {

        /** 一帧：zip 内的 entry 名 + 显示时长。 */
        data class Frame(
            val entryName: String,
            val delayMillis: Int,
        )

        /** 帧数。至少 1（否则构造就不成立）。 */
        val size: Int get() = frames.size

        /**
         * 解第 [index] 帧。
         *
         * @param maxDimension 长边上限（像素）。实际结果按 2 的幂采样，
         *   可能比这个值大，但不会超过它的两倍。
         * @return null 表示这一帧读不出来。
         */
        fun decode(index: Int, maxDimension: Int = FRAME_MAX_DIMENSION): Bitmap? {
            val frame = frames.getOrNull(index) ?: return null
            val key = keyOf(frame, maxDimension)
            FrameCache.get(key)?.let { return it }

            val entry = zip.getEntry(frame.entryName) ?: return null

            // 第一遍只读尺寸，算采样率
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching {
                zip.getInputStream(entry).use { BitmapFactory.decodeStream(it, null, bounds) }
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

            val options = BitmapFactory.Options().apply {
                inSampleSize = Thumbnails.sampleSizeFor(
                    bounds.outWidth,
                    bounds.outHeight,
                    maxDimension,
                )
                inPreferredConfig = Bitmap.Config.RGB_565
            }

            val bitmap = runCatching {
                zip.getInputStream(entry).use { BitmapFactory.decodeStream(it, null, options) }
            }.getOrNull() ?: return null

            FrameCache.put(key, bitmap)
            return bitmap
        }

        /** 这一帧要显示多久（毫秒），已夹到合理区间。 */
        fun delayOf(index: Int): Int {
            val declared = frames.getOrNull(index)?.delayMillis ?: 0
            val effective = if (declared <= 0) FALLBACK_DELAY_MILLIS else declared
            return effective.coerceIn(MIN_DELAY_MILLIS, MAX_DELAY_MILLIS)
        }

        private fun keyOf(frame: Frame, maxDimension: Int): String =
            "${archive.absolutePath}#${frame.entryName}@$maxDimension"

        override fun close() {
            runCatching { zip.close() }
        }

        companion object {
            /** zip 根下的 manifest 名。 */
            private const val MANIFEST = "animation.json"

            /**
             * 打开并解析。
             *
             * 顺序：
             * 1. 读 `animation.json`（可能不在根目录，按它所在的目录解析帧名）；
             * 2. 逐个校验 entry 存在，不存在的帧跳过；
             * 3. manifest 不可用 / 校验后一帧不剩 → 退回按文件名排序的图片帧。
             */
            fun open(file: File): Frames? {
                if (!file.isFile || !file.canRead()) return null

                val zip = runCatching { ZipFile(file) }.getOrNull() ?: return null

                return try {
                    val entries = zip.entries().asSequence().toList()

                    val manifest = entries.firstOrNull {
                        !it.isDirectory && it.name.substringAfterLast('/') == MANIFEST
                    }
                    // manifest 所在目录（`""` 或 `"sub/"`）——帧名相对它解析
                    val baseDir = manifest?.name
                        ?.substringBeforeLast('/', missingDelimiterValue = "")
                        ?.let { if (it.isEmpty()) "" else "$it/" }
                        .orEmpty()

                    val declared = manifest?.let { readManifest(zip, it) }
                        .orEmpty()
                        .map { frame -> Frame(baseDir + frame.file, frame.delayMillis) }
                        .filter { zip.getEntry(it.entryName) != null }

                    val frames = declared.ifEmpty { fallbackFrames(entries) }

                    if (frames.isEmpty()) {
                        runCatching { zip.close() }
                        null
                    } else {
                        Frames(file, zip, frames)
                    }
                } catch (e: Exception) {
                    // zip 损坏、entry 读失败等：当作「不是 ugoira」
                    runCatching { zip.close() }
                    null
                }
            }

            private fun readManifest(zip: ZipFile, entry: ZipEntry): List<UgoiraFrame> {
                val text = runCatching {
                    zip.getInputStream(entry).use { it.bufferedReader().readText() }
                }.getOrNull() ?: return emptyList()

                return UgoiraAnimation.parse(text) ?: emptyList()
            }

            /**
             * manifest 缺失时的兜底：zip 里所有图片按文件名排序，固定延时。
             *
             * Danbooru 的帧名是零填充的（`000000.jpg`），字典序就是播放序。
             */
            private fun fallbackFrames(entries: List<ZipEntry>): List<Frame> =
                entries.asSequence()
                    .filter { !it.isDirectory }
                    .filter { it.name.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS }
                    .sortedBy { it.name }
                    .map { Frame(it.name, FALLBACK_DELAY_MILLIS) }
                    .toList()

            private val IMAGE_EXTENSIONS =
                setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif")
        }
    }
}

/**
 * 已解码帧的内存缓存。
 *
 * ## 为什么单独一层（不复用 `CoverCache`）
 *
 * 封面是 256px 的小图，帧是 1600px 的大图。混在一个 LRU 里，
 * 几帧动图就能把整屏封面挤出去 —— 滚动时又得重解码。
 *
 * ## 容量取堆的 1/16
 *
 * 1600px 的 RGB_565 帧约 5 MB，1/16 在 512 MB 堆上约 32 MB ≈ 6 帧。
 * 短循环（8 帧的 ugoira 很常见）基本能整轮命中；长循环也只留最近几帧。
 */
private object FrameCache {

    private val cache: LruCache<String, Bitmap> by lazy {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L / 16L)
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()

        object : LruCache<String, Bitmap>(maxKb) {
            override fun sizeOf(key: String, value: Bitmap): Int =
                (value.byteCount / 1024) + 1
        }
    }

    fun get(key: String): Bitmap? = cache.get(key)

    fun put(key: String, bitmap: Bitmap) {
        cache.put(key, bitmap)
    }
}
