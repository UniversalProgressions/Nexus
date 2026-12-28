package io.github.universalprogressions.nexus.nhentai

import io.github.universalprogressions.nexus.common.tag.TagCategory
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `GET /api/v2/galleries/{id}` 的响应。
 *
 * ## 与 v1 的差异
 *
 * v1（repo 里参考的那版，已下线）把封面放在 `images.cover`，且只给类型码
 * `t`（`j`/`p`/`w`/`g`），要自己拼扩展名。v2 直接给**相对路径**
 * `cover.path`，不需要再拼。
 *
 * 见 docs/spec/nhentai.md §3。
 */
@Serializable
internal data class NhentaiGalleryDto(
    val id: Long,
    @SerialName("media_id") val mediaId: String = "",
    val title: NhentaiTitleDto = NhentaiTitleDto(),
    val cover: NhentaiImageDto = NhentaiImageDto(),
    val thumbnail: NhentaiImageDto = NhentaiImageDto(),
    val scanlator: String = "",
    @SerialName("upload_date") val uploadDate: Long = 0L,
    val tags: List<NhentaiTagDto> = emptyList(),
    @SerialName("num_pages") val numPages: Int = 0,
    @SerialName("num_favorites") val numFavorites: Long = 0L,
    val pages: List<NhentaiPageDto> = emptyList(),
)

@Serializable
internal data class NhentaiTitleDto(
    val english: String = "",
    val japanese: String = "",
    val pretty: String = "",
)

/**
 * 一张图的位置与尺寸。
 *
 * v2 给的是**相对路径**（`galleries/{media_id}/xxx.webp`），
 * 与 v1 的「类型码 + 自己拼」不同。
 *
 * 注意 nhentai 自己的路径可能带重复扩展名（`cover.webp.webp`），
 * 原样使用即可 —— 不要试图“修正”它。
 */
@Serializable
internal data class NhentaiImageDto(
    val path: String = "",
    val width: Int = 0,
    val height: Int = 0,
)

@Serializable
internal data class NhentaiPageDto(
    val number: Int = 0,
    val path: String = "",
    val width: Int = 0,
    val height: Int = 0,
)

/**
 * 一个标签。
 *
 * v2 比 v1 多了 `slug` 与 `description`，我们**不用** —— 只取需要溯源的部分。
 */
@Serializable
internal data class NhentaiTagDto(
    val id: Long = 0L,
    val type: String = "",
    val name: String = "",
    val slug: String = "",
    val count: Long = 0L,
)

// ------------------------------------------------------------------ 领域模型

/**
 * 一个 nhentai gallery 的元数据。
 *
 * 这是**来源数据**，不是我们的 asset —— 入库时由导入器转换成
 * `Asset` / `Work` / `Tagging`。
 *
 * ## pages 只用于直接下载
 *
 * 用户手上的 gallery 文件夹不一定是从这里下载的。常见情况是从别处拿到
 * **去广告的纯净版**，图片数量比 nhentai 上显示的少。
 * 因此手动导入**不能**用 pages/num_pages 校验本地文件数量；pages 只用于
 * nhentai 直接下载（按 API 顺序逐页下载）。
 *
 * @param mediaId 图片服务器上的目录名。**不是 gallery id**。
 * @param cover 封面 URL（已拼好完整地址），可能为空串。
 * @param tags 全部标签，已按 [TagCategory] 分类。
 * @param pages v2 API 的逐页信息（已按 number 排序）；旧测试/纯元数据场景可空。
 */
data class NhentaiGallery(
    val galleryId: Long,
    val mediaId: String,
    val titles: NhentaiTitles,
    val cover: NhentaiImage,
    val tags: List<NhentaiTag>,
    val pages: List<NhentaiPage> = emptyList(),
) {
    /** 规范页面地址。 */
    val canonicalUrl: String get() = "https://nhentai.net/g/$galleryId"

    /** 展示用标题：优先 pretty，其次 english，最后 japanese。 */
    val displayTitle: String
        get() = titles.pretty.ifBlank {
            titles.english.ifBlank { titles.japanese }
        }
}

/** 三种标题。 */
data class NhentaiTitles(
    val english: String = "",
    val japanese: String = "",
    val pretty: String = "",
)

/** 一张图的完整 URL 与尺寸。 */
data class NhentaiImage(
    val url: String,
    val width: Int,
    val height: Int,
) {
    val isEmpty: Boolean get() = url.isBlank()
}

/** 一页可下载图片：站内页号、完整 URL、尺寸。 */
data class NhentaiPage(
    val number: Int,
    val url: String,
    val width: Int = 0,
    val height: Int = 0,
)

/** 一个标签，已映射到我们的分类体系。 */
data class NhentaiTag(
    val id: Long,
    val name: String,
    val category: TagCategory,
    /** 该标签在 nhentai 全站的引用数。 */
    val count: Long,
    /** 原始的 nhentai 类型字符串（`tag`/`artist`/`parody`/…），用于溯源。 */
    val rawType: String,
)

/**
 * nhentai 的类型 → 我们的 [TagCategory]。
 *
 * v2 的 `type` 取值：`tag` | `group` | `language` | `artist` |
 * `character` | `parody` | `category`。
 */
internal fun mapTagCategory(rawType: String): TagCategory = when (rawType) {
    "artist" -> TagCategory.Artist
    "parody" -> TagCategory.Copyright
    "character" -> TagCategory.Character
    "tag" -> TagCategory.General
    // group / language / category 在我们的体系里没有专门分类，
    // 归到 general；原始类型保留在 NhentaiTag.rawType 里。
    else -> TagCategory.General
}
