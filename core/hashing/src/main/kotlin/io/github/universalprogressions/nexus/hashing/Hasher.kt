package io.github.universalprogressions.nexus.hashing

import io.github.universalprogressions.nexus.common.Progress
import io.github.universalprogressions.nexus.model.ContentHash
import java.io.File

/**
 * 内容哈希。
 *
 * ADR-AND-014：SHA-256，不引入 BLAKE3 native。
 *
 * ## 为什么直接返回 [ContentHash] 而不是 `Result`
 *
 * 单个文件哈希失败是**常见分支**（文件被删、权限不足、读取中断），
 * 批量场景下调用方需要「继续处理其他文件」。所以单文件接口抛异常、
 * 批量接口收集错误并继续，两者分工明确。
 */
interface Hasher {

    /**
     * 计算一个文件的 SHA-256。
     *
     * @param onProgress 读取进度，在后台线程调用。默认不回调。
     * @throws java.io.IOException 文件不存在、无权限、读取中断。
     */
    suspend fun hash(
        file: File,
        onProgress: Progress = Progress.None,
    ): ContentHash

    /**
     * 并发批量哈希。
     *
     * **单个文件失败不会终止整批** —— 失败项收集在返回值里，
     * 成功的照常返回。这与扫描的语义一致（一个坏文件不能杀死整次操作）。
     *
     * @param concurrency 同时打开的文件数。默认值与 `core:storage` 的
     *   `statConcurrency` 对齐；FUSE 上开太多会互相拖慢。
     */
    suspend fun hashAll(
        files: List<File>,
        concurrency: Int = DEFAULT_CONCURRENCY,
    ): BatchResult
}

/**
 * 批量哈希结果。
 *
 * @param hashes 成功的文件 → 哈希。
 * @param errors 失败的文件 → 原因。**不静默丢弃**。
 */
data class BatchResult(
    val hashes: Map<File, ContentHash>,
    val errors: List<HashError>,
) {
    val succeeded: Int get() = hashes.size
    val failed: Int get() = errors.size
}

/** 单个文件的哈希失败。 */
data class HashError(
    val file: File,
    val reason: Reason,
    val message: String = "",
) {
    enum class Reason {
        /** 文件不存在（扫描后、哈希前被删）。 */
        NotFound,

        /** 无权限。 */
        PermissionDenied,

        /** 读取过程中的 IO 错误。 */
        Io,
    }
}

/** 默认并发数，与 `core:storage` 的 stat 并发保持一致。 */
const val DEFAULT_CONCURRENCY = 8
