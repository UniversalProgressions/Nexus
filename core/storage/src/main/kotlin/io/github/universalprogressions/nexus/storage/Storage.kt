package io.github.universalprogressions.nexus.storage

import io.github.universalprogressions.nexus.common.Progress
import kotlinx.coroutines.flow.Flow
import java.io.File

/**
 * 文件系统层。
 *
 * 设计见 `docs/spec/core-storage.md`。核心约束：
 *
 * - **不知道** asset / location / missing、扩展名是否算媒体、旁车 JSON、hash；
 * - 只回答「磁盘上有什么」和「把一个文件挪走」；
 * - 因此可以纯 JVM 单测，不需要 Android 设备或 SQLite。
 *
 * 当前只有一个实现 [FileStorage]（真实路径）。不保留 SAF backend，
 * 见 spec §2 的说明与代价。
 */
interface Storage {

    /**
     * 流式遍历 [ScanRequest.root]，按 [batchSize] 攒批 emit。
     *
     * 调用方负责每批落库 —— 崩溃最多丢一批（`docs/spec/ingest.md` §3）。
     *
     * **单条目读取失败不终止扫描**：错误被累积，最后随
     * [ScanOutcome.Completed.errors] 一并返回。元素类型保持纯粹的
     * `List<FileEntry>`，不混入事件类型 —— 扫描不需要对单个错误实时反应。
     *
     * 注意本方法**不返回** [ScanOutcome]：`Flow` 只负责产出批次，
     * 结束原因是通过 [scanWithOutcome] 或实现的内部状态获得的。
     * 通常调用方只用这个 overload，见 [scanWithOutcome]。
     */
    fun scan(
        request: ScanRequest,
        batchSize: Int = DEFAULT_BATCH_SIZE,
    ): Flow<List<FileEntry>>

    /**
     * 与 [scan] 相同，但额外返回扫描的结束原因。
     *
     * 判定「能否清扫 missing」**必须**用这个：只有
     * [ScanOutcome.Completed] 才允许把本次没看到的旧 location 标 missing。
     */
    fun scanWithOutcome(
        request: ScanRequest,
        batchSize: Int = DEFAULT_BATCH_SIZE,
    ): Flow<ScanEvent>

    /**
     * 移动一个文件。
     *
     * 同卷 → `rename`（原子）。跨卷 → 复制 + fsync + 校验 + rename + 可选删源。
     *
     * @param deleteSource 跨卷复制校验通过后是否删源。默认 true。
     *   调用方在「用户尚未确认删除」等场景显式传 false。
     *   同卷 `rename` 时此参数无意义（源必然消失）。
     * @param onProgress 复制进度，仅在跨卷路径触发。
     */
    suspend fun move(
        src: File,
        dst: File,
        deleteSource: Boolean = true,
        onProgress: Progress = Progress.None,
    ): MoveResult

    companion object {
        const val DEFAULT_BATCH_SIZE = 500
    }
}

/**
 * [Storage.scanWithOutcome] 的事件流。
 *
 * 只在需要结束原因时用；一般扫描用 [Storage.scan] 更简洁。
 */
sealed interface ScanEvent {
    /** 一批成功读取的条目。 */
    data class Batch(val entries: List<FileEntry>) : ScanEvent

    /** 扫描结束。 */
    data class Done(val outcome: ScanOutcome) : ScanEvent
}
