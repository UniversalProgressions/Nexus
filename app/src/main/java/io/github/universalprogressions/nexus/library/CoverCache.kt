package io.github.universalprogressions.nexus.library

import android.graphics.Bitmap
import android.util.LruCache

/**
 * 封面缩略图的**内存**缓存。
 *
 * ## 为什么需要它
 *
 * 磁盘缓存只解决"不用重新解码原图"，但每次滚回来还是要：
 * `decodeFile(缓存 PNG)` → 分配 bitmap → 交给 Compose。
 *
 * 有 200 个作品时，这一层开销会随滚动反复发生 —— 用户看到的
 * 就是"快速滑动时一卡一卡"。放一层 LRU 之后，回头滚动是纯内存命中。
 *
 * ## 为什么按字节而不是按条目数
 *
 * 条目大小差别很大：256px 缩略图约 260KB，某些异常尺寸可能几 MB。
 * 按条目数算很容易在个别大图上把内存吃穿。
 *
 * ## 容量取堆的 1/8
 *
 * 和 Android 上常见的图片缓存比例一致。再大就和 Compose 自己的
 * 图形缓存抢内存了，反而更容易 OOM。
 *
 * ## 不进 Bitmap 池、不手动 recycle
 *
 * bitmap 被 Compose 以 `asImageBitmap()` 包着用，生命周期由 GC 管。
 * 手动 recycle 会让正在显示的那一帧直接崩。
 */
internal object CoverCache {

    private val cache: LruCache<String, Bitmap> by lazy {
        // KB 为单位，取最大堆的 1/8
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L / 8L)
            .coerceAtMost(Int.MAX_VALUE.toLong())
            .toInt()

        object : LruCache<String, Bitmap>(maxKb) {
            override fun sizeOf(key: String, value: Bitmap): Int =
                // 向上取整，别让一堆极小的图把计数抹成 0
                (value.byteCount / 1024) + 1
        }
    }

    fun get(key: String): Bitmap? = cache.get(key)

    fun put(key: String, bitmap: Bitmap) {
        cache.put(key, bitmap)
    }

    /** 测试用：清空。 */
    fun clear() {
        cache.evictAll()
    }
}
