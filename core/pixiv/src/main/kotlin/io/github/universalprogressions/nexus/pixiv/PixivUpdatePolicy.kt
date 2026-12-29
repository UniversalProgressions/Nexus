package io.github.universalprogressions.nexus.pixiv

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Pixiv 图片内容的更新判断。
 *
 * 锚点 = 保存的 `upload_date` + `reupload_date` + `page_count`。锚点相同只刷新
 * metadata；锚点变化、缺失、无法信任或用户选择“强制完整核对”时，调用方必须
 * 下载当前全部页面并按 SHA-256 比较，不能只凭 `page_count == 本地文件数` 判断。
 */
object PixivUpdatePolicy {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 从保存的 `pixiv.illust.v1` metadata 读取锚点；字段缺失/不可信时返回 null。 */
    fun parseAnchor(metadataJson: String?): PixivContentAnchor? {
        if (metadataJson.isNullOrBlank()) return null
        val obj = runCatching { json.parseToJsonElement(metadataJson) as? JsonObject }
            .getOrNull() ?: return null
        val uploadDate = obj.string("upload_date")?.takeIf { it.isNotBlank() } ?: return null
        val pageCount = (obj["page_count"] as? JsonPrimitive)?.intOrNull
            ?.takeIf { it > 0 } ?: return null
        return PixivContentAnchor(
            uploadDate = uploadDate,
            reuploadDate = obj.string("reupload_date")?.takeIf { it.isNotBlank() },
            pageCount = pageCount,
        )
    }

    /** true 表示必须下载全部当前页；false 表示只刷新 metadata。 */
    fun needsFullCheck(
        previous: PixivContentAnchor?,
        current: PixivIllust,
        force: Boolean = false,
    ): Boolean {
        if (force) return true
        val currentAnchor = current.contentAnchor()
        if (currentAnchor.uploadDate.isBlank() || currentAnchor.pageCount <= 0) return true
        if (previous == null) return true
        return previous != currentAnchor
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull
}
