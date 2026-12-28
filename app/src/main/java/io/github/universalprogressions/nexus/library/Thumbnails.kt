package io.github.universalprogressions.nexus.library

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.File

/**
 * 缩略图解码。
 *
 * ## 为什么不直接 `BitmapFactory.decodeFile`
 *
 * 漫画页动辄 1280×1800 或更大。列表里几十个格子各解一张原尺寸，
 * 内存会直接爆 —— 一张 RGBA_8888 的 1280×1800 就是 9 MB。
 *
 * 所以走**两遍解码**：先只读尺寸（`inJustDecodeBounds`），
 * 按目标大小算采样率，再解码。这样内存占用与目标尺寸成正比，
 * 与源图尺寸无关。
 *
 * ## 为什么不用系统 API（`ThumbnailUtils` / `ContentResolver.loadThumbnail`）
 *
 * 那两条路都是面向 `Uri` / MediaStore 的，而我们的图全是**真实路径**；
 * 更关键的是库根有 `.nomedia`（storage-layout.md §2.3），
 * 这些图**根本不在 MediaStore 里**，`loadThumbnail` 无条目可用。
 *
 * 直接读文件还少一趟 `ContentProvider` 的 IPC，对本机文件更快。
 * 见 ADR-AND-018。
 *
 * ## 缓存格式
 *
 * v2 起使用 **WebP lossy q80**（`Bitmap.CompressFormat.WEBP_LOSSY`）。缩略图不是源文件：
 * 256–512px 下 q80 的画质足够，体积约为 PNG 的 1/4–1/6，而 `BitmapFactory` 解码 WebP 很快。
 * AVIF 自 API 31 起可解码，但平台仍没有 AVIF 编码 API，所以不用于缓存。
 */
object Thumbnails {

    /** 缓存目录前缀。改解码策略时改这个版本号即可整体失效。 */
    private const val CACHE_VERSION = "v2"

    /** 缩略图缓存编码质量（WebP lossy）。 */
    const val CACHE_QUALITY = 80

    private const val CACHE_EXTENSION = "webp"

    /**
     * 解码一个文件为缩略图。
     *
     * @param targetSize 目标边长（像素）。实际结果不超过这个尺寸的 2 倍。
     * @return null 表示无法解码（文件不存在、格式不支持、损坏）。
     */
    fun decode(file: File, targetSize: Int): Bitmap? {
        if (!file.exists() || !file.canRead()) return null

        // 第一遍：只读尺寸
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        // 第二遍：按采样率解码
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, targetSize)
            inPreferredConfig = Bitmap.Config.RGB_565 // 缩略图不需要 alpha
        }

        return runCatching { BitmapFactory.decodeFile(file.absolutePath, options) }.getOrNull()
    }

    /**
     * 算采样率：让解码后的尺寸不小于目标，但不超过目标的 2 倍。
     *
     * 采样率必须是 2 的幂（`BitmapFactory` 的要求）。
     */
    fun sampleSizeFor(width: Int, height: Int, targetSize: Int): Int {
        if (targetSize <= 0) return 1

        var sample = 1
        var w = width
        var h = height
        while (w / 2 >= targetSize && h / 2 >= targetSize) {
            w /= 2
            h /= 2
            sample *= 2
        }
        return sample
    }

    /**
     * 缩略图缓存目录。
     *
     * 放 `cacheDir` 而不是 `filesDir` —— 系统可以在空间紧张时清掉，
     * 这正是缓存的正确语义。
     */
    fun cacheDir(baseCacheDir: File): File {
        val dir = File(baseCacheDir, "thumbs-$CACHE_VERSION").apply { mkdirs() }
        // v1 是 PNG，与 v2 的 WebP 编码不兼容。缓存可随时重建，顺手清掉避免继续占空间。
        File(baseCacheDir, "thumbs-v1").takeIf { it.exists() }?.deleteRecursively()
        return dir
    }

    /**
     * 缓存的缩略图文件。
     *
     * 按「路径 + mtime + 目标尺寸」命名 —— 源文件变了或目标尺寸变了，
     * 自然就 miss，不需要手动失效。
     */
    fun cacheFile(cacheDir: File, source: File, targetSize: Int): File {
        val key = "${source.absolutePath}|${source.lastModified()}|$targetSize"
        return File(cacheDir, "${key.hashCode().toUInt().toString(16)}.$CACHE_EXTENSION")
    }
}
