package io.github.universalprogressions.nexus.gallerydl

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Danbooru `GET /posts/{id}.json` 响应中我们实际消费的字段。
 *
 * 上游返回的字段远多于此；这里只声明需要的，其余忽略（`ignoreUnknownKeys = true`）。
 * 行为依据：repos/gallery-dl/gallery_dl/extractor/danbooru.py 的 `metadata()`。
 */
@Serializable
data class DanbooruPostDto(
    val id: Long,
    val rating: String = "",
    val source: String = "",
    @SerialName("created_at") val createdAt: String = "",
    val md5: String? = null,
    @SerialName("file_url") val fileUrl: String? = null,
    @SerialName("large_file_url") val largeFileUrl: String? = null,
    @SerialName("file_ext") val fileExt: String = "",
    @SerialName("file_size") val fileSize: Long = 0L,
    @SerialName("tag_string_general") val tagStringGeneral: String = "",
    @SerialName("tag_string_artist") val tagStringArtist: String = "",
    @SerialName("tag_string_copyright") val tagStringCopyright: String = "",
    @SerialName("tag_string_character") val tagStringCharacter: String = "",
    @SerialName("tag_string_meta") val tagStringMeta: String = "",

    // ── 关系树（docs/spec/gallerydl.md §13）─────────────────────────

    /**
     * 父帖 id。`null` 表示这个 post 是树的根。
     *
     * 用于两种遍历：向上走到根、以及判断 siblings（同一 parent 下的其他 post）。
     */
    @SerialName("parent_id") val parentId: Long? = null,

    /**
     * 是否有子帖。
     *
     * **这个字段省很多 API 调用**：只有 `true` 时才需要发
     * `GET /posts.json?tags=parent:{id}`。叶子节点占大多数，
     * 没有它就得每个节点都请求一次。
     */
    @SerialName("has_children") val hasChildren: Boolean = false,

    /** `active` / `deleted` / `banned` / `moderated` 等。删除的帖不应进树。 */
    val status: String = "active",
) {
    /** 是否应当被导入（删除/隐藏的帖跳过）。 */
    val isUsable: Boolean
        get() = status == "active" && fileUrl != null && fileExt.isNotBlank()

    /**
     * 挑出要下载的文件地址。
     *
     * - `file_url` 为 null 表示没有可见文件（可能是受限帖，需要登录）；
     * - `file_ext == "zip"` 是 ugoira 动图，上游要拆帧，我们**不拆**，退回 `large_file_url`（webm）。
     *
     * 返回值**不保证是绝对 URL**：API 可能给相对路径，调用方应走 [resolveUrl] 或直接用
     * [downloadUrlFor]。
     *
     * 行为依据：repos/gallery-dl/gallery_dl/extractor/danbooru.py 的 ugoira 处理（`items_posts`）。
     */
    fun downloadUrl(): String? =
        if (fileExt == "zip") largeFileUrl ?: fileUrl
        else fileUrl ?: largeFileUrl

    /**
     * 把 [downloadUrl] 解析成可直接请求的绝对 URL。
     *
     * 上游 `danbooru.py` 的三条分支：
     *  - `//cdn.donmai.us/...`（协议相对）→ 补 `https:`
     *  - `/data/original/...`（站内相对）→ 拼站点根 `https://{host}`
     *  - 已是绝对 URL → 原样返回
     *
     * @param siteRoot 站点根，形如 `https://danbooru.donmai.us`（由 [DanbooruPostRef.canonicalUrl] 同源推导）。
     *
     * 行为依据：repos/gallery-dl/gallery_dl/extractor/danbooru.py 的 `items_posts()`（url[0] == "/" 分支）。
     */
    fun resolveUrl(siteRoot: String): String? {
        val raw = downloadUrl() ?: return null
        return when {
            raw.startsWith("//") -> "https:$raw"
            raw.startsWith("/") -> siteRoot.trimEnd('/') + raw
            else -> raw
        }
    }

    /** 下载后落盘用的文件名：CDN basename（query/fragment 已剔除）。 */
    fun fileName(): String? =
        downloadUrl()
            ?.substringAfterLast('/')
            ?.substringBefore('?')
            ?.substringBefore('#')
            ?.ifEmpty { null }

    /** 按分类拆好的标签，去重保序。`tag_string`（并集）不用，靠分类字段拆。 */
    fun tags(): List<SourceTag> = buildList {
        addAll(splitToTags(tagStringGeneral, "general"))
        addAll(splitToTags(tagStringArtist, "artist"))
        addAll(splitToTags(tagStringCopyright, "copyright"))
        addAll(splitToTags(tagStringCharacter, "character"))
        addAll(splitToTags(tagStringMeta, "meta"))
    }.distinctBy { it.name }

    private fun splitToTags(raw: String, category: String): List<SourceTag> =
        raw.split(' ')
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { SourceTag(it, category) }
            .toList()
}

/** 一条打标结果。`category` 对应 Danbooru 的标签分类。 */
@Serializable
data class SourceTag(
    val name: String,
    val category: String,
)
