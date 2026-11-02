package io.github.universalprogressions.nexus.importer.layout

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Danbooru 的 **post 级 sidecar** —— 一个 post 一份，与图片同名。
 *
 * 见 `docs/spec/storage-layout.md` §4.1：sidecar 粒度跟着数据源走。
 * nhentai 是「一个 gallery 一份」，danbooru 是「一个 post 一份」。
 *
 * ## 为什么不能复用 [LibrarySidecar]
 *
 * [LibrarySidecar] 是 work 级的：它有 `workId`（gallery_id / pool_id）和
 * `files[]`（一个 work 的多个成员）。Danbooru 一张图就是一个独立实体，
 * 没有「成员」概念，强行套用会让字段变得含糊。
 *
 * ## 恢复靠什么
 *
 * `parent_id` 是**关系的唯一来源**。DB 丢了之后：
 *
 * ```
 * 扫所有 .json → 按 post_id 建 work → 按 parent_id 连 work_edge
 * ```
 *
 * 详见 storage-layout.md §7.1.2。
 */
@Serializable
data class DanbooruPostSidecar(
    @SerialName("schema") val schema: Int = CURRENT_SCHEMA,

    /** 固定 `"danbooru"`。用于和 nhentai 的 sidecar 区分。 */
    @SerialName("site") val site: String = SITE,

    /** 这个 post 的 id。**它就是 work 的身份**（§13.2）。 */
    @SerialName("post_id") val postId: Long,

    /**
     * 父帖 id。`null` 表示这是树的根。
     *
     * ★ **关系的唯一来源**：DB 丢失后靠它重建 `work_edge`。
     */
    @SerialName("parent_id") val parentId: Long? = null,

    /** 有子帖。仅作提示，恢复时不用它（靠 `parent_id` 反推）。 */
    @SerialName("has_children") val hasChildren: Boolean = false,

    @SerialName("title") val title: String = "",

    /** 规范页面 URL。 */
    @SerialName("url") val url: String = "",

    @SerialName("rating") val rating: String = "",

    /** 元数据抓取时刻（epoch ms）。 */
    @SerialName("fetched_at") val fetchedAt: Long = 0L,

    /** 图片文件的 sha256（小写十六进制）。用于校验与去重。 */
    @SerialName("sha256") val sha256: String = "",

    /** 字节数。 */
    @SerialName("size") val size: Long = 0L,

    /** 图片文件名（与本 sidecar 同名，不同扩展）。 */
    @SerialName("file") val file: String = "",

    /** 原始文件 URL，重新下载时用。 */
    @SerialName("source_url") val sourceUrl: String = "",

    /** 站点原始标签。DB 重建时用它恢复 tagging。 */
    @SerialName("tags") val tags: List<Tag> = emptyList(),
) {
    @Serializable
    data class Tag(
        @SerialName("name") val name: String,
        @SerialName("category") val category: String = "general",
    )

    companion object {
        const val CURRENT_SCHEMA = 1
        const val SITE = "danbooru"

        val json: Json = Json {
            prettyPrint = true
            encodeDefaults = true
            // 手上可能有旧版或手改过的 sidecar，不能因此整个解析失败
            ignoreUnknownKeys = true
        }

        fun encode(sidecar: DanbooruPostSidecar): String = json.encodeToString(sidecar)

        /**
         * 解析。返回 null 表示「这不是一份我们能懂的 danbooru sidecar」。
         *
         * **不抛异常**：扫描一个陌生目录会遇到各种 json，
         * 一个坏文件不能中断整次恢复。
         */
        fun decodeOrNull(text: String): DanbooruPostSidecar? = runCatching {
            json.decodeFromString<DanbooruPostSidecar>(text)
        }.getOrNull()?.takeIf { it.schema <= CURRENT_SCHEMA && it.site == SITE }
    }
}
