package io.github.universalprogressions.nexus.library

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import java.io.File

/**
 * 动图（GIF / WebP）与 AVIF 的解码与播放。
 *
 * ## 为什么不用 `BitmapFactory`
 *
 * `BitmapFactory` 只解**第一帧** —— 动图在查看器里就是一张静止图，
 * 用户看到的「不能播放」就是这个。`ImageDecoder.decodeDrawable()` 对动图返回
 * [AnimatedImageDrawable]（按文件里的帧延时自己推进，能 start / stop），
 * 对静态图返回 [BitmapDrawable]。AVIF（Android 12 / API 31+）也统一走
 * 平台 `ImageDecoder`：`BitmapFactory` 对 AVIF 的支持不可靠。
 *
 * ## 为什么按扩展名判断而不是按内容
 *
 * 需要在校验前就知道走哪条解码路径。候选格式是 **GIF、WebP 和 AVIF** ——
 * 它们既可能是静态图也可能是动图。解码后再按实际类型分流：
 *
 * - 动图 → `AnimatedImageDrawable`，交给查看器的 `ImageView` 播；
 * - 静态 → `BitmapDrawable`，直接复用它的位图，走普通图片的显示路径
 *   （不再用 `BitmapFactory` 重解一遍）。
 *
 * 其他格式（jpg / png…）不进这里，继续走更快的 `BitmapFactory`。
 *
 * ## 尺寸与内存
 *
 * 动图是按需解帧的，1080×1500 一帧就要 6.5 MB。长边超过 [MAX_DIMENSION]
 * 时让解码器**直接缩放**（`setTargetSize`，不是解完再缩），并把内存策略降到
 * `LOW_RAM`。
 */
internal object AnimatedImages {

    /**
     * 可能是动图、或需要平台 ImageDecoder 的扩展名。
     *
     * 同格式的静态文件也走这里 —— 解出来不是 `AnimatedImageDrawable` 就按静态图处理，
     * 成本只是换了个解码器。
     */
    private val CANDIDATE_EXTENSIONS = setOf("gif", "webp", "avif")

    /** 播放时的长边上限。再大对手机屏幕没意义，只会让逐帧解码更慢。 */
    private const val MAX_DIMENSION = 1600

    /** 这个路径是不是走 ImageDecoder 的格式（GIF / WebP / AVIF）。 */
    fun isCandidatePath(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        return path.substringAfterLast('.', "").lowercase() in CANDIDATE_EXTENSIONS
    }

    /**
     * 解成 Drawable。
     *
     * @return null 表示文件不存在 / 读不出来。静态图会得到 [BitmapDrawable]，
     *   动图会得到 [AnimatedImageDrawable]。
     */
    fun decode(file: File): Drawable? {
        if (!file.isFile || !file.canRead()) return null

        val drawable = runCatching {
            ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) { decoder, info, _ ->
                // 软件位图：绘制发生在 Compose/View 的画布上，避免硬件位图
                // 在非硬件画布（截图、软件渲染）下画不出来。
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM

                val width = info.size.width
                val height = info.size.height
                if (width > 0 && height > 0) {
                    val scale = MAX_DIMENSION.toFloat() / maxOf(width, height)
                    if (scale < 1f) {
                        decoder.setTargetSize(
                            (width * scale).toInt().coerceAtLeast(1),
                            (height * scale).toInt().coerceAtLeast(1),
                        )
                    }
                }
            }
        }.getOrNull() ?: return null

        // 查看器里让动图一直循环。GIF / WebP 的 loop 扩展常常写成「只播一次」，
        // 但用户点开动图就是想看它动下去。
        (drawable as? AnimatedImageDrawable)?.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
        return drawable
    }

    /**
     * 只解**第一帧**，给封面 / 网格缩略图用。
     *
     * 走 `decodeBitmap` 而不是 `BitmapFactory`：动图（尤其是动 WebP）用
     * `BitmapFactory` 不一定能解出首帧，`ImageDecoder` 则对所有支持的格式统一
     * 取第一帧。
     *
     * @param maxDimension 长边上限；失败返回 null，调用方按「没有封面」处理。
     */
    fun firstFrame(file: File, maxDimension: Int): Bitmap? {
        if (!file.isFile || !file.canRead()) return null

        return runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE

                val width = info.size.width
                val height = info.size.height
                if (width > 0 && height > 0) {
                    val scale = maxDimension.toFloat() / maxOf(width, height)
                    if (scale < 1f) {
                        decoder.setTargetSize(
                            (width * scale).toInt().coerceAtLeast(1),
                            (height * scale).toInt().coerceAtLeast(1),
                        )
                    }
                }
            }
        }.getOrNull()
    }
}
