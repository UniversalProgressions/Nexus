package io.github.universalprogressions.nexus.storage

import io.github.universalprogressions.nexus.common.PathError
import java.io.File

/**
 * 扫描结束的原因。
 *
 * 注意这里的三态划分是**有语义的**，调用方不能一视同仁：
 * 只有 [Completed] 才允许清扫「本次没看到」的旧 location。
 */
sealed interface ScanOutcome {

    /**
     * 整棵树走完。**此时编排层才允许**把 `last_seen_run < 本次` 的 location 标 missing。
     *
     * @param emitted 成功读取并上报的条目数（含目录）。
     * @param errors 读取失败的单条目。单个失败**不会**让扫描变成 [Failed]。
     */
    data class Completed(
        val emitted: Long,
        val errors: List<PathError> = emptyList(),
    ) : ScanOutcome

    /**
     * 根不存在。
     *
     * 这不代表文件被删了 —— 卷未挂载（SD/OTG 拔出）或库根被删都会走到这里。
     * **绝不能**因此把任何 location 标 missing，一条都不要动。
     * 见 docs/spec/core-storage.md §5。
     */
    data class RootUnavailable(val root: String) : ScanOutcome

    /**
     * 整次扫描无法开始或无法继续（例如根存在但列不出目录）。
     * 与 [RootUnavailable] 的区别：这是真的出错了，应该重试或告知用户。
     */
    data class Failed(
        val reason: String,
        val cause: Throwable? = null,
    ) : ScanOutcome

    companion object {
        /** 便捷构造：根不存在。 */
        fun rootUnavailable(root: File): ScanOutcome = RootUnavailable(root.absolutePath)
    }
}
