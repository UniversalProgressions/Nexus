package io.github.universalprogressions.nexus.nhentai

import io.github.universalprogressions.nexus.common.tag.TagCategory
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `GET /api/gallery/{id}` 的响应。
 *
 * 字段对应 repos/nhentai/src/apitypes.ts 的 `APIDoujin`；
 * 这里的 Kotlin 版本只声明我们实际消费的字段。
 */
@Serializable
internal data class NhentaiGalleryDto(
    val id: Long,
    @SerialName("media_id") val mediaId: String,
    val title: NhentaiTitleDto = NhentaiTitleDto(),
    val images: NhentaiImagesDto = NhentaiImagesDto(),
    val scanlator: String = "",
    @SerialName("upload_date") val uploadDate: Long = 0L,
    val tags: List<NhentaiTagDto> = emptyList(),
    @SerialName("num_pages") val numPages: Int = 0,
    @SerialName("num_favorites") val numFavorites: Long = 0L,
)

@Serializable
internal data class NhentaiTitleDto(
    val english: String = "",
    val japanese: String = "",
    val pretty: String = "",
)

@Serializable
internal data class NhentaiImagesDto(
    val pages: List<NhentaiImageDto> = emptyList(),
    val cover: NhentaiImageDto = NhentaiImageDto(),
    val thumbnail: NhentaiImageDto = NhentaiImageDto(),
)

/**
 * 一张图的类型与尺寸。
 *
 * `t` 是单字符类型码，映射规则见参考实现的 `image.ts/extensionConvert`：
 * `p`→png、`j`→jpg、`g`→gif、`w`→webp。
 */
@Serializable
internal data class NhentaiImageDto(
    val t: String = "",
    val w: Int = 0,
    val h: Int = 0,
)

/**
 * 一个标签。
 *
 * `type` 对应参考实现的 `APITagType`，映射到我们的 [TagCategory]。
 */
@Serializable
internal data class NhentaiTagDto(
    val id: Long = 0L,
    val type: String = "",
    val name: String = "",
    val count: Long = 0L,
)

// ------------------------------------------------------------------ 领域模型

/**
 * 一个 nhentai gallery 的元数据。
 *
 * 这是**来源数据**，不是我们的 asset —— 入库时由导入器转换成
 * `Asset` / `Work` / `Tagging`。
 *
 * @param mediaId **不是** gallery id！图片 URL 用的是这个。
 * @param pages 每一页的图片信息，按页序排列（0-based，与参考实现一致）。
 * @param tags 全部标签，已按 [TagCategory] 分类。
 */
data class NhentaiGallery(
    val galleryId: Long,
    val mediaId: String,
    val titles: NhentaiTitles,
    val pages: List<NhentaiPage>,
    val cover: NhentaiImage,
    val thumbnail: NhentaiImage,
    val scanlator: String?,
    val uploadDateEpochSeconds: Long,
    val numPages: Int,
    val numFavorites: Long,
    val tags: List<NhentaiTag>,
) {
    /** 规范页面地址。 */
    val canonicalUrl: String get() = "https://nhentai.net/g/$galleryId"

    /** 展示用标题：优先 pretty，其次 english，最后 japanese。 */
    val displayTitle: String
        get() = titles.pretty.ifBlank {
            titles.english.ifBlank { titles.japanese }
        }
}

/** 三种标题。参考实现 `doujin.ts` 的 `titles`。 */
data class NhentaiTitles(
    val english: String = "",
    val japanese: String = "",
    val pretty: String = "",
)

/**
 * 一页。
 *
 * @param pageNumber **1-based**，与 nhentai 的图片文件名一致
 *   （`{mediaId}/1.jpg`）。参考实现里 `pages` 数组是 0-based，
 *   构造 [NhentaiImage.url] 时用 `index + 1`；这里直接存 1-based，避免歧义。
 */
data class NhentaiPage(
    val pageNumber: Int,
    val image: NhentaiImage,
)

/** 一张图的位置与尺寸。 */
data class NhentaiImage(
    val url: String,
    val extension: String,
    val width: Int,
    val height: Int,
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
 * 依据参考实现 `apitypes.ts` 的 `APITagType`：
 * `tag` | `group` | `language` | `artist` | `character` | `parody` | `category`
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

/**
 * 图片类型码 → 扩展名。
 *
 * 行为依据：repos/nhentai/src/image.ts 的 `extensionConvert`。
 * 未知类型抛出 —— 因为拼出来的 URL 一定是错的，静默返回更糟。
 */
internal fun extensionFor(typeCode: String): String = when (typeCode) {
    "p" -> "png"
    "j" -> "jpg"
    "g" -> "gif"
    "w" -> "webp"
    else -> throw IllegalArgumentException("unknown image type code: \"$typeCode\"")
}
