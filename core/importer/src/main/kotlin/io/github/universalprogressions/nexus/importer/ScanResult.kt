package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.common.PathError
import io.github.universalprogressions.nexus.storage.ScanOutcome
import java.io.File

/**
 * 一次库扫描的结果。
 *
 * @param outcome 遍历结束的原因。**只有 [ScanOutcome.Completed] 时才做过 missing 清扫**。
 * @param discovered 本次看到的媒体文件总数。
 * @param added 新增的 asset 数（内容之前没见过）。
 * @param updated 已有 asset 的新位置（同一内容、新路径，或旧位置刷新）。
 * @param touched 属性未变、只刷新 `last_seen_run` 的文件数。
 * @param hashed 实际算了 hash 的文件数 —— 与 [discovered] 的差就是「跳过重算」的量。
 * @param markedMissing 被标为 missing 的旧位置数。
 * @param skipped 被跳过的文件（非媒体、读不了、算 hash 失败）。
 * @param elapsedMillis 总耗时。
 */
data class ScanResult(
    val root: File,
    val outcome: ScanOutcome,
    val discovered: Int,
    val added: Int,
    val updated: Int,
    val touched: Int,
    val hashed: Int,
    val markedMissing: Int,
    val skipped: List<SkippedFile>,
    val elapsedMillis: Long,
) {
    /** 遍历完整走完了 —— 此时 missing 清扫才是可信的。 */
    val isComplete: Boolean get() = outcome is ScanOutcome.Completed

    /** 全部错误（遍历层的 + 单文件的）。 */
    val errors: List<PathError>
        get() = (outcome as? ScanOutcome.Completed)?.errors ?: emptyList()

    /** 有实际变化（新增或新位置）。用来决定要不要提示用户刷新界面。 */
    val hasChanges: Boolean get() = added > 0 || updated > 0 || markedMissing > 0
}
