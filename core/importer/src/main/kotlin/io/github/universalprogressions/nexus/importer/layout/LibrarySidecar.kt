package io.github.universalprogressions.nexus.importer.layout

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * managed work 的**权威 sidecar**。
 *
 * ## 为什么它比 DB 重要
 *
 * `docs/spec/storage-layout.md` §0：**路径 + sidecar 是权威，DB 是缓存**。
 * DB 损坏、App 重装、用户用别的工具挪了文件 —— 只要 sidecar 还在，库就能重建。
 *
 * 因此这个格式一旦发布就要兼容旧文件：新增字段必须有默认值。
 *
 * ## 粒度 = work 粒度
 *
 * 一个 work 恰好一份 sidecar，无论它是 1 个文件还是 100 个文件。
 * 单文件 work 的 sidecar 命名为 `{work_id}.json`，多文件 work 是 `.nexus.json`。
 *
 * ## 为什么不存顺序
 *
 * 顺序由**文件名**表达（storage-layout.md §4.4）。再存一份 `order`
 * 就是需要与磁盘同步的冗余数据，多一个损坏源，且 sidecar 就不再轻量可手改。
 *
 * 唯一例外的是 Danbooru pool —— 它的原始文件名不含顺序（`__artist_danbooru_123.jpg`），
 * 所以**写入时**在文件名前加 `{num:04}_` 前缀（§4.4.1）。顺序仍然是文件名的一部分。
 */
@Serializable
data class LibrarySidecar(
    /** 格式版本，独立于 DB schema。不认识就报给人看，不要猜。 */
    @SerialName("schema") val schema: Int = CURRENT_SCHEMA,

    /** `nhentai` / `danbooru` / `pixiv`。与 [workId] 一起构成 work 的唯一身份。 */
    @SerialName("site") val site: String,

    /** gallery_id / pool_id / illust_id / post_id。 */
    @SerialName("work_id") val workId: String,

    /** `gallery` / `pool` / `artist_post` / `illust`。提示性的，不影响解析。 */
    @SerialName("kind") val kind: String,

    @SerialName("title") val title: String = "",

    /** 规范页面 URL，溯源用。 */
    @SerialName("url") val url: String = "",

    /** 元数据抓取时刻（epoch ms）。 */
    @SerialName("fetched_at") val fetchedAt: Long = 0L,

    @SerialName("artist") val artist: Artist? = null,

    /**
     * 成员清单 —— **恢复以它为准**。
     *
     * 数组顺序只是写入顺序；真正的顺序看文件名。
     */
    @SerialName("files") val files: List<FileRef> = emptyList(),

    /** 站点原始标签，已规范化。DB 重建时用它恢复 tagging。 */
    @SerialName("tags") val tags: List<Tag> = emptyList(),
) {

    /**
     * 作者信息。
     *
     * @param id **稳定身份**，目录名的来源。改名时只更新 [name]，磁盘零操作。
     * @param aliasedTo 站点侧改名/合并后的新 ID。磁盘上不搬文件，
     *   归并由展示层按这个字段做（§4.6）。
     */
    @Serializable
    data class Artist(
        @SerialName("id") val id: String,
        @SerialName("name") val name: String = "",
        @SerialName("url") val url: String = "",
        @SerialName("aliased_to") val aliasedTo: String? = null,
    )

    /**
     * 一个成员文件。
     *
     * @param name **相对本 sidecar 的文件名**。禁止 `..` 或绝对路径。
     * @param sha256 内容身份。缺失时按 size 校验并标记「未验证」。
     */
    @Serializable
    data class FileRef(
        @SerialName("name") val name: String,
        @SerialName("size") val size: Long = 0L,
        @SerialName("sha256") val sha256: String = "",
        /** 站点侧页号/序号，仅用于溯源；**不用于排序**。 */
        @SerialName("page") val page: Int? = null,
    )

    @Serializable
    data class Tag(
        @SerialName("name") val name: String,
        @SerialName("category") val category: String = "general",
    )

    companion object {
        const val CURRENT_SCHEMA = 1

        const val SITE_NHENTAI = LibraryPath.SITE_NHENTAI
        const val SITE_DANBOORU = LibraryPath.SITE_DANBOORU
        const val SITE_PIXIV = LibraryPath.SITE_PIXIV

        /** 与 `NhentaiSidecar.FILE_NAME` 区分：那是**导入时**的输入，这是**托管后**的权威记录。 */
        const val FILE_NAME = LibraryPath.SIDECAR_FOLDER_NAME

        val json: Json = Json {
            prettyPrint = true
            encodeDefaults = true
            // 手改过的 sidecar 可能带我们不认识的字段；不能因此整个解析失败
            ignoreUnknownKeys = true
        }

        fun encode(sidecar: LibrarySidecar): String = json.encodeToString(sidecar)

        /**
         * 解析。返回 null 表示「这不是一份我们能懂的 sidecar」。
         *
         * 不抛异常：扫描一个陌生目录时会遇到各种 json，
         * 抛异常会让整次恢复中断。
         */
        fun decodeOrNull(text: String): LibrarySidecar? = runCatching {
            json.decodeFromString<LibrarySidecar>(text)
        }.getOrNull()?.takeIf { it.schema <= CURRENT_SCHEMA }
    }
}
