package io.github.universalprogressions.nexus.importer.layout

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * 来源中立 gallery Work 的 **sidecar v3 目标格式**。
 *
 * 这是 Phase 1 的冻结结构，但还没有接入运行时写入/恢复路径：当前代码仍读写
 * [LibrarySidecar]（v2）。等一次性迁移和破坏性 DB 重设完成后，再切换到本格式。
 *
 * ## 与 v2 的关键区别
 *
 * - 顶层保存内部 `work.id`，不把站点 ID 当 Work 身份；
 * - 文件只留 `name + sha256`，不存字节大小和页号；数组顺序就是页序；
 * - 每条来源的 identity/url/fetched_at/metadata/tags 都收在 `sources[]`；
 * - `file_source_site` 是实际文件字节来源，`sources[].site` 是 metadata 来源；
 * - 标签只放在来源级 `tags[]`；canonical 映射不落 sidecar；
 * - 新加入 `artists[]`（Danbooru 作者关联）和 `user_tags[]`（手工标签）。
 *
 * 字段理由与边界见 docs/spec/artist-supplement.md。
 */
@Serializable
data class GallerySidecarV3(
    @SerialName("schema") val schema: Int = CURRENT_SCHEMA,
    @SerialName("work") val work: WorkRef,
    @SerialName("file_source_site") val fileSourceSite: String,
    @SerialName("files") val files: List<FileRef> = emptyList(),
    @SerialName("sources") val sources: List<Source> = emptyList(),
    @SerialName("artists") val artists: List<ArtistRef> = emptyList(),
    @SerialName("user_tags") val userTags: List<UserTag> = emptyList(),
) {

    @Serializable
    data class WorkRef(
        @SerialName("id") val id: String,
        @SerialName("title") val title: String = "",
        @SerialName("kind") val kind: String = "sequence",
    )

    @Serializable
    data class FileRef(
        @SerialName("name") val name: String,
        @SerialName("sha256") val sha256: String,
    )

    @Serializable
    data class Source(
        @SerialName("site") val site: String,
        @SerialName("source_kind") val sourceKind: String,
        @SerialName("source_id") val sourceId: String,
        @SerialName("url") val url: String = "",
        /** 元数据抓取时刻，epoch ms。 */
        @SerialName("fetched_at") val fetchedAt: Long = 0L,
        /** 来源规范化 payload；共享层把它当作不透明 JSON。 */
        @SerialName("metadata") val metadata: JsonObject? = null,
        @SerialName("tags") val tags: List<SourceTag> = emptyList(),
    )

    /**
     * 来源原始标签。
     *
     * @param rawName 来源原始名。
     * @param rawCategory 来源自己的分类/namespace/type；Pixiv 通常为空。
     * @param translatedName 来源提供的翻译（可选，不当作 canonical）。
     * @param sourceTagId 来源自己的 tag id（可选）；不是本地 tag id。
     */
    @Serializable
    data class SourceTag(
        @SerialName("raw_name") val rawName: String,
        @SerialName("raw_category") val rawCategory: String? = null,
        @SerialName("translated_name") val translatedName: String? = null,
        @SerialName("source_tag_id") val sourceTagId: String? = null,
    )

    @Serializable
    data class ArtistRef(
        @SerialName("artist_id") val artistId: Long,
        @SerialName("origin") val origin: String,
    )

    @Serializable
    data class UserTag(
        @SerialName("name") val name: String,
        @SerialName("category") val category: String = "general",
    )

    companion object {
        const val CURRENT_SCHEMA = 3

        private val json = Json {
            prettyPrint = true
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

        fun encode(sidecar: GallerySidecarV3): String = json.encodeToString(sidecar)

        /**
         * 解析 gallery Work sidecar v3。
         *
         * v2 由 [LibrarySidecar] 负责；本类只接受当前版本，未知版本返回 null。
         */
        fun decodeOrNull(text: String): GallerySidecarV3? = runCatching {
            json.decodeFromString<GallerySidecarV3>(text)
        }.getOrNull()?.takeIf { it.schema == CURRENT_SCHEMA }
    }
}
