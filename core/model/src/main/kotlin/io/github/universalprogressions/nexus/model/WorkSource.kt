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

/**
 * 来源提供的一个原始标签。
 *
 * [rawName] 是来源自己的写法，不能与 canonical 标签名混用；[mappedTagId] 为空
 * 表示当前还没有可信的 canonical 映射，这条原始记录仍必须保留。
 * [translatedName]、[sourceTagId] 只在来源提供时保存。
 */
data class WorkSourceTag(
    val id: Id,
    val workSourceId: Id,
    val rawName: String,
    val rawCategory: String? = null,
    val translatedName: String? = null,
    val sourceTagId: String? = null,
    val mappedTagId: Id? = null,
)
