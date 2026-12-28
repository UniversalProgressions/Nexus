package io.github.universalprogressions.nexus.model

/**
 * 一个 Work 的一条来源元数据记录（ADR-AND-038）。
 *
 * 与旧 [WorkSource]（单来源的 site/post 展示模型）不同：这个对应 `work_source` 表，
 * 一个 Work 可以有多条；`sourceKind` 把 post / pool / gallery 的 ID 命名空间分开。
 */
data class WorkSourceRecord(
    val id: Id,
    val workId: Id,
    val site: String,
    val sourceKind: String,
    val sourceId: String,
    val url: String? = null,
    val metadataJson: String? = null,
    val fetchedAt: Long? = null,
    val createdAt: Long = 0L,
)
