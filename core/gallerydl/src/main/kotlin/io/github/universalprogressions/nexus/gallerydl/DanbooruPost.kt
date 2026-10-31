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
) {
    /**
     * 挑出要下载的文件地址。
     *
     * - `file_url` 为 null 表示没有可见文件（可能是受限帖，需要登录）；
     * - `file_ext == "zip"` 是 ugoira 动图，上游要拆帧，我们**不拆**，退回 `large_file_url`（webm）。
     *
     * 行为依据：repos/gallery-dl/gallery_dl/extractor/danbooru.py 的 ugoira 处理。
     */
    fun downloadUrl(): String? =
        if (fileExt == "zip") largeFileUrl ?: fileUrl
        else fileUrl ?: largeFileUrl

    /** 下载后落盘用的文件名：CDN basename。 */
    fun fileName(): String? =
        downloadUrl()?.substringAfterLast('/')?.substringBefore('?')?.ifEmpty { null }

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
