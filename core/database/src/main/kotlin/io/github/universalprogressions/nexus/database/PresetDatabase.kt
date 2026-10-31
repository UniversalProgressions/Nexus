package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.common.Progress
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * 预编译词表库的安装。
 *
 * ## 背景
 *
 * 启动时往 SQLite 导入 12.7 万 tag 在真机上要 44 秒（SQL 24s + 解析 14s +
 * fsync 6s），完全不可接受。改为**构建期**把 schema + 词表预编译成
 * `nexus-preset.db`，运行时只需从 assets 拷到私有目录。
 *
 * ## 为什么要拷而不是直接用 assets
 *
 * APK 里的 assets 是**只读**的，SQLite 需要在同目录生成 `-wal` / `-shm`，
 * 且用户数据要追加进去。所以必须落到 app 私有目录的可写位置。
 */
object PresetDatabase {

    /** assets 里的预编译库文件名。 */
    const val ASSET_NAME = "nexus-preset.db"

    /** app 私有目录里正式库的文件名。 */
    const val TARGET_NAME = "nexus.db"

    /**
     * 安装结果。
     *
     * @param copied true = 这次真的拷贝了；false = 已有库，未动。
     */
    data class Result(
        val copied: Boolean,
        val elapsedMillis: Long,
        val bytes: Long,
    )

    /**
     * 首次启动时把预编译库拷到私有目录。
     *
     * ## 策略
     *
     * - 目标**不存在** → 拷贝；
     * - 目标**已存在** → 什么都不做。
     *
     * 第二条是关键：用户库里已经有自己的 asset / tagging 数据，
     * **绝不能因为 APK 升级就覆盖它**。
     *
     * 词表更新是另一件事，由 [TagVocabularyImporter] 做增量 upsert，
     * 而不是整库替换。
     *
     * @param assetOpener 打开 assets 里的文件的流。由调用方注入
     *   （`context.assets.open(ASSET_NAME)`），本模块因此不依赖 Android。
     * @param assetSize 预编译库的字节数，用于进度与完整性校验。
     */
    fun installIfNeeded(
        assetOpener: () -> InputStream,
        assetSize: Long,
        targetDir: File,
        onProgress: Progress = Progress.None,
    ): Result {
        val started = System.currentTimeMillis()
        val target = File(targetDir, TARGET_NAME)

        if (target.exists() && target.length() > 0) {
            return Result(copied = false, elapsedMillis = 0, bytes = target.length())
        }

        targetDir.mkdirs()

        // 先写 .part，成功后再改名 —— 避免拷贝中途被杀留下半个库
        val part = File(targetDir, "$TARGET_NAME.part")
        if (part.exists()) part.delete()

        var copied = 0L
        try {
            assetOpener().use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    onProgress.onProgress(0L, assetSize)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        copied += n
                        onProgress.onProgress(copied, assetSize)
                    }
                    output.flush()
                }
            }

            // 完整性校验：大小对不上说明拷贝被截断
            if (assetSize > 0 && part.length() != assetSize) {
                part.delete()
                throw IOException(
                    "preset db size mismatch: expected $assetSize, got ${part.length()}",
                )
            }

            // rename 在目标已存在时会失败（Windows 与部分 Android 实现上都如此）。
            //
            // 走到这里说明目标要么不存在，要么是 0 字节的失败残留（上面的
            // `target.length() > 0` 已经挡掉了真库）。所以这里删掉它不会伤到用户数据。
            if (target.exists() && !target.delete()) {
                part.delete()
                throw IOException("cannot remove stale preset db at ${target.absolutePath}")
            }

            if (!part.renameTo(target)) {
                part.delete()
                throw IOException("failed to move preset db into place")
            }
        } catch (e: IOException) {
            part.delete()
            throw e
        }

        return Result(
            copied = true,
            elapsedMillis = System.currentTimeMillis() - started,
            bytes = copied,
        )
    }

    /**
     * 删除已安装的库（用于「重建」与测试）。
     *
     * **会丢失全部用户数据** —— 只应在用户明确要求重建时调用。
     */
    fun delete(targetDir: File) {
        File(targetDir, TARGET_NAME).delete()
        File(targetDir, "$TARGET_NAME-wal").delete()
        File(targetDir, "$TARGET_NAME-shm").delete()
        File(targetDir, "$TARGET_NAME.part").delete()
    }

    private const val BUFFER_SIZE = 1 shl 16
}
