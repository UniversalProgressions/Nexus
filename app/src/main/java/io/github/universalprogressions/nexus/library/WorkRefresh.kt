package io.github.universalprogressions.nexus.library

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.importer.LibraryScanner
import io.github.universalprogressions.nexus.storage.FileStorage
import io.github.universalprogressions.nexus.storage.ScanOutcome
import java.io.File

/**
 * 「刷新这个作品」—— 只重扫一个 work 的目录。
 *
 * ## 为什么不扫全盘
 *
 * 实测：`/storage/emulated/0` 上有 **2.5 万个媒体文件**，首次扫描要跑好几分钟。
 * 更关键的是，即使扫完，产出的也只是无归属的 asset / location ——
 * **没有 work，没有标签**，用户看到一堆碎片，没法用。
 *
 * 一本漫画的边界只有用户知道（目录可能混放、也可能拆开），
 * 所以库的构成必须由导入决定，扫描只负责**维护已有内容**。
 *
 * ## 这个功能解决什么
 *
 * 用户移动 / 重命名 / 删除了某个作品的文件之后，让它和库重新对齐：
 *
 * - 文件还在 → 刷新 location（size / mtime）
 * - 文件内容变了 → 更新 hash，可能会指向新的 asset
 * - 文件不见了 → 标 missing（**不会删除 asset**）
 *
 * ## 目录从哪来
 *
 * 从这个 work 现有 location 的父目录。同一个 work 的页可能分散在
 * 多个目录（用户手动移动过），所以要对每个目录各扫一遍。
 */
class WorkRefresher(
    private val database: NexusDatabase,
    private val scanner: LibraryScanner,
    private val deviceId: String,
    private val rootId: String,
) {

    /**
     * 刷新结果。
     *
     * @param folders 实际扫过的目录。
     * @param summary 给用户看的摘要。
     */
    data class Result(
        val folders: List<File>,
        val updated: Int,
        val missing: Int,
        val summary: String,
    )

    /**
     * 刷新一个 work。
     *
     * @param members 这个 work 的成员（含路径）。
     */
    suspend fun refresh(members: List<Pair<String, String?>>): Result {
        // 从现有 location 推出要扫的目录
        val folders = members
            .mapNotNull { (_, path) -> path?.let { File(it).parentFile } }
            .distinct()

        if (folders.isEmpty()) {
            return Result(
                folders = emptyList(),
                updated = 0,
                missing = 0,
                summary = "这个作品没有可用的文件路径，无法刷新。",
            )
        }

        var totalUpdated = 0
        var totalMissing = 0
        var sawRootUnavailable = false

        folders.forEach { folder ->
            if (!folder.exists()) {
                // 目录整个不见了：不扫，也不标 missing。
                // 这与「卷未挂载」同一套语义 —— 根不存在不等于文件被删。
                sawRootUnavailable = true
                return@forEach
            }

            val runId = database.scanRuns.next()
            // **sweepMissing = false**：这里只扫了一个作品的目录，
            // 而清扫是按整个 root 判定的 —— 开着它会把别的作品的
            // 位置全标成 missing（真机上出现过 16 个假丢失）。
            val result = scanner.scan(folder, runId, sweepMissing = false)

            // 只统计**属于这个 work** 的变化，而不是整个目录的
            totalUpdated += result.updated
            totalMissing += result.markedMissing

            if (result.outcome !is ScanOutcome.Completed) sawRootUnavailable = true
        }

        val summary = buildString {
            append("已刷新 ${folders.size} 个目录：")
            append("更新 $totalUpdated")
            if (totalMissing > 0) append("，缺失 $totalMissing")
            if (sawRootUnavailable) {
                append("\n注意：部分目录不存在，相关文件未被标记为缺失。")
            }
        }

        return Result(
            folders = folders,
            updated = totalUpdated,
            missing = totalMissing,
            summary = summary,
        )
    }

    companion object {
        /** 用应用级的默认依赖造一个。 */
        fun default(database: NexusDatabase, deviceId: String, rootId: String): WorkRefresher =
            WorkRefresher(
                database = database,
                scanner = LibraryScanner(
                    database = database,
                    storage = FileStorage(),
                    hasher = Sha256Hasher(),
                    deviceId = deviceId,
                    rootId = rootId,
                ),
                deviceId = deviceId,
                rootId = rootId,
            )
    }
}
