package io.github.universalprogressions.nexus.nhentai

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * nhentai 的**旁车 JSON** —— 这个功能唯一真正的产物。
 *
 * ## 用途
 *
 * 用户手上已经有一个 gallery 文件夹（来源不限：可能来自 nhentai 官方下载，
 * 也可能是别处拿到的去广告纯净版）。我们**不做下载**，只把元数据补全，
 * 写成这个 JSON 供后续导入使用。
 *
 * ## 为什么没有页数
 *
 * 常见情况是用户从别处拿到去广告的纯净版，图片数量比 nhentai 上显示的少。
 * 因此页数不属于有效信息，**不记录**，也不做任何数量校验。
 *
 * ## 格式稳定性
 *
 * 字段一旦发布就要兼容旧文件：新增字段必须有默认值。
 * 与 `core:gallerydl` 的 `SidecarJson` 结构接近，但**不共用** ——
 * 两者的来源语义不同，强行统一会让字段名变得含糊。
 */
@Serializable
data class NhentaiSidecar(
    /** 来源标识，固定 `"nhentai"`。用于导入器区分不同站点的旁车。 */
    @SerialName("site") val site: String = SITE,
    /** gallery id。 */
    @SerialName("id") val galleryId: Long,
    /** 规范页面 URL，溯源用。 */
    @SerialName("url") val url: String,
    @SerialName("titles") val titles: Titles,
    /** 封面 URL。可能为空串（API 没给封面类型时）。 */
    @SerialName("cover") val cover: String = "",
    @SerialName("tags") val tags: List<Tag> = emptyList(),
) {

    /** 展示用标题：优先 pretty，其次 english，最后 japanese。 */
    val displayTitle: String
        get() = titles.pretty.ifBlank { titles.english.ifBlank { titles.japanese } }

    @Serializable
    data class Titles(
        @SerialName("english") val english: String = "",
        @SerialName("japanese") val japanese: String = "",
        @SerialName("pretty") val pretty: String = "",
    )

    /**
     * 一个标签。
     *
     * @param category 使用我们自己的分类名（general/artist/copyright/character/meta），
     *   而不是 nhentai 的原始类型 —— 旁车是给我们的导入器看的。
     * @param sourceId nhentai 的 tag id，仅用于溯源；我们的词表用自己的确定性 ID。
     */
    @Serializable
    data class Tag(
        @SerialName("name") val name: String,
        @SerialName("category") val category: String,
        @SerialName("source_id") val sourceId: Long = 0L,
        /** nhentai 原始类型（`tag`/`parody`/`language`/…），便于以后重新映射。 */
        @SerialName("source_type") val sourceType: String = "",
    )

    companion object {
        const val SITE = "nhentai"

        /**
         * 旁车的固定文件名。
         *
         * ## 为什么是固定名而不是 `<galleryId>.json`
         *
         * 我们用**文件夹**划分 gallery：一个目录就是一个 gallery 的所有页面，
         * 不会把多本漫画混在同一目录里。因此目录内的旁车只有一个，固定名就够。
         *
         * 这也让导入器无需扫描文件名就能找到旁车。
         *
         * 注：与 `core:gallerydl` 的旁车语义**不同** —— 那边是
         * “一个媒体文件一个同名 JSON”（`abc.png` → `abc.json`），
         * 因为 Danbooru 的帖子是单张图。两者不能混用规则。
         */
        const val FILE_NAME = "nhentai.json"

        private val json = Json {
            prettyPrint = true
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

        fun encode(sidecar: NhentaiSidecar): String = json.encodeToString(sidecar)

        fun decode(text: String): NhentaiSidecar = json.decodeFromString(text)
    }
}

/**
 * 把 API 拿到的 gallery 转成旁车。
 *
 * 这是「网络数据」与「落盘格式」之间唯一的一次转换 ——
 * 以后 API 字段变了只需要改这里。
 */
fun NhentaiGallery.toSidecar(): NhentaiSidecar = NhentaiSidecar(
    galleryId = galleryId,
    url = canonicalUrl,
    titles = NhentaiSidecar.Titles(
        english = titles.english,
        japanese = titles.japanese,
        pretty = titles.pretty,
    ),
    cover = cover.url,
    tags = tags.map { tag ->
        NhentaiSidecar.Tag(
            name = tag.name,
            category = tag.category.wireName,
            sourceId = tag.id,
            sourceType = tag.rawType,
        )
    },
)
