package io.github.universalprogressions.nexus.common

/**
 * 处理单个路径时发生的非致命错误。
 *
 * 这类错误**不应该终止整体操作**（扫描、导入、校验）：一个不可读的目录
 * 不能杀死整次扫描。调用方应累积它们，操作结束后一并汇报。
 *
 * 住在 `core:common` 而不是 `core:storage`，是因为 `core:storage`、`core:hashing`、
 * `core:audit` 都会产出它，放任何一个具体模块都会造成反向依赖。
 *
 * @param path 出错的路径。尽量给规范化路径；连规范化都失败时给原始绝对路径。
 * @param reason 机器可判定的原因。
 * @param message 人类可读的补充信息，用于日志与 UI 提示，允许为空。
 */
data class PathError(
    val path: String,
    val reason: ErrorReason,
    val message: String = "",
) {
    enum class ErrorReason {
        /** 无权限读取该路径（SecurityException / EACCES）。 */
        PermissionDenied,

        /** 底层 IO 错误（IOException）。 */
        Io,

        /** 路径无法规范化（软链断裂、路径过长等）。 */
        Unresolvable,
    }
}
