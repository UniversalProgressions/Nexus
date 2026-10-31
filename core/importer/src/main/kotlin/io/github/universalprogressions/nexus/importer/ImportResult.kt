package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.model.Id
import java.io.File

/**
 * 一次导入的结果。
 *
 * @param workId 新建或被复用的 work。
 * @param folder 被导入的目录。
 * @param assets 成功入库的图片。
 * @param skipped 被跳过的文件及原因。**不静默丢弃。**
 * @param tagsApplied 实际写入的标签断言数。
 * @param elapsedMillis 总耗时。
 */
data class ImportResult(
    val workId: Id,
    val folder: File,
    val assets: List<ImportedAsset>,
    val skipped: List<SkippedFile>,
    val tagsApplied: Int,
    val elapsedMillis: Long,
) {
    val importedCount: Int get() = assets.size
    val skippedCount: Int get() = skipped.size
}

/**
 * 一个已入库的文件。
 *
 * @param reused true 表示这个内容之前就存在（hash 命中），本次只新增了 location。
 *   这是**正常情况**：同一张图可能已经在别的目录里。
 */
data class ImportedAsset(
    val assetId: Id,
    val file: File,
    val reused: Boolean,
)

/**
 * 被跳过的文件。
 */
data class SkippedFile(
    val file: File,
    val reason: Reason,
    val message: String = "",
) {
    enum class Reason {
        /** 读取失败（权限、IO）。 */
        Unreadable,

        /** 计算哈希失败。 */
        HashFailed,

        /** 入库失败。 */
        DatabaseFailed,
    }
}
