package io.github.universalprogressions.nexus.pixiv

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

data class PixivTag(
    val name: String,
    val translatedName: String? = null,
)

/** 规范化后的网页 Ajax 元数据；不包含完整原始响应，也不包含 tags（tags 属于来源外层）。 */
data class PixivIllust(
    val id: Long,
    val illustType: Int,
    val title: String,
    val descriptionHtml: String,
    val descriptionText: String,
    val tags: List<PixivTag>,
    val userId: String,
    val userName: String,
    val userAccount: String,
    val createDate: String,
    val uploadDate: String,
    val reuploadDate: String?,
    val width: Int,
    val height: Int,
    val pageCount: Int,
    val xRestrict: Int,
    val aiType: Int?,
    val bookmarkCount: Int? = null,
    val viewCount: Int? = null,
    val likeCount: Int? = null,
) {
    /** 来源 payload 的版本化 JSON；tags 单独走 `work_source_tag` / sidecar `tags[]`。 */
    fun toMetadataJson(): JsonObject = buildJsonObject {
        put("payload_schema", PIXIV_ILLUST_PAYLOAD_SCHEMA)
        put("illust_type", illustType)
        put("title", title)
        put("description_html", descriptionHtml)
        put("description_text", descriptionText)
        put("user_id", userId)
        put("user_name", userName)
        put("user_account", userAccount)
        put("create_date", createDate)
        put("upload_date", uploadDate)
        if (reuploadDate != null) put("reupload_date", reuploadDate)
        put("width", width)
        put("height", height)
        put("page_count", pageCount)
        put("x_restrict", xRestrict)
        aiType?.let { put("ai_type", it) }
        bookmarkCount?.let { put("bookmark_count", it) }
        viewCount?.let { put("view_count", it) }
        likeCount?.let { put("like_count", it) }
    }

    companion object {
        const val PIXIV_ILLUST_PAYLOAD_SCHEMA = "pixiv.illust.v1"
    }
}

data class PixivIllustPage(
    val pageIndex: Int,
    val originalUrl: String,
    val width: Int,
    val height: Int,
)

data class PixivIllustWithPages(
    val illust: PixivIllust,
    val pages: List<PixivIllustPage>,
)

/**
 * 图片内容修订的快速锚点。Pixiv 顶层没有 updateDate；uploadDate/reuploadDate
 * 和当前 pageCount 变化时，调用方必须下载全部当前页并按 SHA-256 比较。
 */
data class PixivContentAnchor(
    val uploadDate: String,
    val reuploadDate: String?,
    val pageCount: Int,
)

fun PixivIllust.contentAnchor(): PixivContentAnchor =
    PixivContentAnchor(uploadDate, reuploadDate, pageCount)
