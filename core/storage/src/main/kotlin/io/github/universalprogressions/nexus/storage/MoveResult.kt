package io.github.universalprogressions.nexus.storage

/**
 * [Storage.move] 的结果。
 *
 * 用返回值而不是异常表达失败，是因为**失败是常见分支**（目标已存在、空间不足），
 * 而且调用方需要区分「源已被删除」和「源还在」来决定能否重试。
 *
 * 之所以还要把 [Renamed] 和 [CopiedAndDeleted] 分开：
 * 跨卷移动**不是原子的**。如果复制完成、删源之前崩溃，磁盘上会同时存在
 * 源和目标两份 —— 下次扫描会发现同 hash 的两个 location，这是必须被设计成
 * **可恢复状态**，而不是错误。
 */
sealed interface MoveResult {

    /** 同卷，`rename` 直接成功。原子完成，源已消失。 */
    data object Renamed : MoveResult

    /**
     * 跨卷：复制 + fsync + 校验通过。
     *
     * @param sourceRemoved 源是否已被删除。调用方传 `deleteSource = false` 时为 false。
     */
    data class CopiedAndDeleted(val sourceRemoved: Boolean) : MoveResult

    /**
     * 失败。
     *
     * 保证：**源文件未被删除**；目标侧的临时文件已清理。
     * 调用方可以安全重试。
     */
    data class Failed(
        val reason: FailureReason,
        val cause: Throwable? = null,
    ) : MoveResult

    enum class FailureReason {
        /** 目标卷剩余空间不足（复制前预检发现）。 */
        InsufficientSpace,

        /** 复制后大小（或调用方提供的校验）不通过。 */
        VerificationFailed,

        /** 目标路径已存在。调用方应显式决定覆盖还是改名。 */
        TargetExists,

        /** 其他 IO 错误。 */
        Io,
    }
}
