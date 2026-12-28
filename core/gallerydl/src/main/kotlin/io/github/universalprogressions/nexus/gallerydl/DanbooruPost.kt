package io.github.universalprogressions.nexus.gallerydl

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonObject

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
    /** 最近一次编辑/补标签时间；同步增量按它做游标。 */
    @SerialName("updated_at") val updatedAt: String = "",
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

    /**
     * 站点返回的**原始 post JSON**（完整对象，所有字段原样保留）。
     *
     * 由 [DanbooruClient] 解码时挂上，**不参与序列化**；写 sidecar 时把它
     * 原样存进 `raw` 字段，避免以后发现某个字段有用时数据已经丢了。
     */
    @Transient val raw: JsonObject? = null,
) {
    /** 是否应当被导入（删除/隐藏的帖跳过）。 */
    val isUsable: Boolean
        get() = status == "active" && fileUrl != null && fileExt.isNotBlank()

    /**
     * 挑出要下载的文件地址。
     *
     * - 普通图片：`file_url`（原图），缺失时退回 `large_file_url`；
     * - `file_ext == "zip"` 是 **ugoira 动图**：同样取 `file_url` —— 那是**原 zip**，
     *   里面是逐帧图片 + `animation.json`（带每帧延时）。下载原 zip 才能按原分辨率、
     *   按原始帧延时播放；退回 `large_file_url` 只能拿到 850px 的 sample webm，
     *   帧延时也埋进了视频时间轴。
     *
     * 拆帧与播放不在这里做 —— 这里只决定下什么，解包在查看器侧（`Ugoira`）。
     *
     * 返回值**不保证是绝对 URL**：API 可能给相对路径，调用方应走 [resolveUrl]。
     *
     * 行为依据：repos/gallery-dl/gallery_dl/extractor/danbooru.py 的 ugoira 分支
     * （`post["extension"] == "zip"` 时用原 zip 或显式降级为 webm）——我们选择前者。
     */
    fun downloadUrl(): String? = fileUrl ?: largeFileUrl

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
