package io.github.universalprogressions.nexus.importer.layout

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * Sidecar v4 的来源层结构（Work 和 Pool 共用）。
 *
 * 只描述来源事实；用户标签、用户注释、用户 artists、用户 Work 边不在这里。
 * 与 v3 的字段语义保持一致，迁移时可以原样映射。
 */
@Serializable
data class SidecarSourceV4(
    @SerialName("site") val site: String,
    @SerialName("source_kind") val sourceKind: String,
    @SerialName("source_id") val sourceId: String,
    @SerialName("url") val url: String = "",
    @SerialName("fetched_at") val fetchedAt: Long = 0L,
    @SerialName("metadata") val metadata: JsonObject? = null,
    @SerialName("tags") val tags: List<SidecarSourceTagV4> = emptyList(),
)

@Serializable
data class SidecarSourceTagV4(
    @SerialName("raw_name") val rawName: String,
    @SerialName("raw_category") val rawCategory: String? = null,
    @SerialName("translated_name") val translatedName: String? = null,
    @SerialName("source_tag_id") val sourceTagId: String? = null,
)

@Serializable
data class SidecarArtistV4(
    @SerialName("artist_id") val artistId: Long,
    /** 来源派生的关联来源；`manual` 用户关系必须放到用户数据备份。 */
    @SerialName("origin") val origin: String,
)

/** Pool 成员或用户 Pool 成员引用的 Asset 身份。 */
@Serializable
data class SidecarAssetRefV4(
    @SerialName("file_source_site") val fileSourceSite: String,
    @SerialName("sha256") val sha256: String,
    /** 仅作定位提示；身份仍由 file_source_site + sha256 决定。 */
    @SerialName("name") val name: String? = null,
)

/** 来源 Work 之间的父引用；用户边不进 sidecar。 */
@Serializable
data class SidecarSourceParentV4(
    @SerialName("site") val site: String,
    @SerialName("source_kind") val sourceKind: String,
    @SerialName("source_id") val sourceId: String,
)
