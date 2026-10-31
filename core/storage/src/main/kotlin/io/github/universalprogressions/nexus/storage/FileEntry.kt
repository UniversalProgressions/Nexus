package io.github.universalprogressions.nexus.storage

import java.io.File

/**
 * 一次扫描请求。
 *
 * @param root 扫描的根目录。
 * @param runId 本次扫描的标识。**`core:storage` 只搬运、不消费**；
 *   它的用途是让编排层给 `asset_location.last_seen_run` 打标，
 *   以及最后清扫没被本次扫描看到的旧 location。
 */
data class ScanRequest(
    val root: File,
    val runId: Long,
)

/**
 * 单个条目 —— 纯文件系统事实，不含任何业务字段。
 *
 * 刻意**不包含**：hash、是否算媒体、是否旁车、有没有入库。
 * 那些都属于编排层。
 *
 * @param path 规范化路径（`canonicalPath`），已用于去重。
 * @param size 字节数。
 * @param mtimeSeconds 修改时间，**已截断到秒**。
 *   这里不做任何容差比较 —— FAT32 只有 2 秒精度、FUSE 可能有转换，
 *   但那是编排层的判定策略，不是文件系统事实。
 * @param isDirectory 是否目录。目录也会被上报（编排层可能想统计或忽略）。
 */
data class FileEntry(
    val path: String,
    val size: Long,
    val mtimeSeconds: Long,
    val isDirectory: Boolean,
)
