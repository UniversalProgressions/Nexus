package io.github.universalprogressions.nexus.ehentai

import io.github.universalprogressions.nexus.common.tag.TagCategory
import kotlinx.serialization.Serializable

/**
 * e-hentai / exhentai 的 gallery 元数据。
 *
 * tags 的 `namespace` 是站点原始分类（female / male / artist / ...），
 * 不能直接丢失；统一词表分类只是展示/搜索用的投影。
 */
@Serializable
data class EhentaiGallery(
    val gid: Long,
    val token: String,
    val url: String,
    val title: String,
    val titleJapanese: String? = null,
    val pageCount: Int,
    val pages: List<EhentaiPage> = emptyList(),
    val tags: List<EhentaiTag> = emptyList(),
    val fileSize: String? = null,
    val category: String? = null,
    val uploader: String? = null,
    val fetchedAt: Long = 0L,
)

@Serializable
data class EhentaiPage(
    /** 站内 1-based 页号（来自 `/s/<token>/<gid>-<index>`）。 */
    val index: Int,
    val pageToken: String,
    val url: String,
)

/** 单页 HTML 中实际可下载的图片（页面显示图；原始 fullimg 需要登录，另行处理）。 */
data class EhentaiPageImage(
    val pageIndex: Int,
    val url: String,
    val originalUrl: String? = null,
    val width: Int = 0,
    val height: Int = 0,
)

@Serializable
data class EhentaiTag(
    /** 站点原始 namespace（不含冒号，如 `female` / `artist`）。 */
    val namespace: String,
    /** 站点原始名字（不含 namespace 前缀）。 */
    val name: String,
) {
    val rawTag: String get() = if (namespace.isBlank()) name else "$namespace:$name"
}

/** e-hentai namespace → 我们统一词表分类的保守映射。 */
fun EhentaiTag.canonicalCategory(): TagCategory = when (namespace.lowercase()) {
    "artist" -> TagCategory.Artist
    "parody", "series" -> TagCategory.Copyright
    "character" -> TagCategory.Character
    else -> TagCategory.General
}
