package io.github.universalprogressions.nexus.phoneapi

import io.github.universalprogressions.nexus.common.tag.TagCategory
import io.github.universalprogressions.nexus.model.WorkAssetRole
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class PhoneTagCategory(val wireName: String) {
    @SerialName("general")
    General("general"),

    @SerialName("artist")
    Artist("artist"),

    @SerialName("copyright")
    Copyright("copyright"),

    @SerialName("character")
    Character("character"),

    @SerialName("meta")
    Meta("meta"),

    @SerialName("unknown")
    Unknown("unknown"),
    ;

    companion object {
        fun fromWireName(name: String): PhoneTagCategory =
            entries.firstOrNull { it.wireName == name } ?: Unknown
    }
}

internal fun TagCategory.toPhoneTagCategory(): PhoneTagCategory = when (this) {
    TagCategory.General -> PhoneTagCategory.General
    TagCategory.Artist -> PhoneTagCategory.Artist
    TagCategory.Copyright -> PhoneTagCategory.Copyright
    TagCategory.Character -> PhoneTagCategory.Character
    TagCategory.Meta -> PhoneTagCategory.Meta
    TagCategory.Unknown -> PhoneTagCategory.Unknown
}

internal fun PhoneTagCategory.toDomainTagCategory(): TagCategory = when (this) {
    PhoneTagCategory.General -> TagCategory.General
    PhoneTagCategory.Artist -> TagCategory.Artist
    PhoneTagCategory.Copyright -> TagCategory.Copyright
    PhoneTagCategory.Character -> TagCategory.Character
    PhoneTagCategory.Meta -> TagCategory.Meta
    PhoneTagCategory.Unknown -> TagCategory.Unknown
}

@Serializable
enum class PhoneWorkAssetRole(val wireName: String) {
    @SerialName("page")
    Page("page"),

    @SerialName("cover")
    Cover("cover"),

    @SerialName("thumbnail")
    Thumbnail("thumbnail"),

    @SerialName("variant")
    Variant("variant"),

    @SerialName("attachment")
    Attachment("attachment"),

    @SerialName("other")
    Other("other"),
    ;

    companion object {
        fun fromWireName(name: String): PhoneWorkAssetRole =
            entries.firstOrNull { it.wireName == name } ?: Other
    }
}

internal fun WorkAssetRole.toPhoneWorkAssetRole(): PhoneWorkAssetRole = when (this) {
    WorkAssetRole.Page -> PhoneWorkAssetRole.Page
    WorkAssetRole.Cover -> PhoneWorkAssetRole.Cover
    WorkAssetRole.Thumbnail -> PhoneWorkAssetRole.Thumbnail
    WorkAssetRole.Variant -> PhoneWorkAssetRole.Variant
    WorkAssetRole.Attachment -> PhoneWorkAssetRole.Attachment
}

@Serializable
data class PhoneTagSelector(
    val name: String,
    val category: PhoneTagCategory? = null,
)

@Serializable
data class PhoneTagSuggestion(
    val name: String,
    val category: PhoneTagCategory,
    val workCount: Int,
)

@Serializable
data class PhoneTagSuggestResponse(
    val items: List<PhoneTagSuggestion>,
)

@Serializable
data class PhoneLibraryQueryRequest(
    val include: List<PhoneTagSelector> = emptyList(),
    val exclude: List<PhoneTagSelector> = emptyList(),
    val limit: Int = 50,
    val cursor: String? = null,
    val excludeOtherCharacters: Boolean = false,
    val onlyOtherCharacters: Boolean = false,
    val requireAvailableImage: Boolean = false,
    val onlyStaticImages: Boolean = false,
)

@Serializable
data class PhoneLibraryAsset(
    val id: String,
    val contentHash: String,
    val byteSize: Long,
    val roles: List<PhoneWorkAssetRole>,
    /** 至少一个位置未被标记 missing；不代表文件此刻一定可读。 */
    val available: Boolean,
)

@Serializable
data class PhoneLibraryWork(
    val id: String,
    val title: String,
    val sourceSite: String? = null,
    val sourcePost: String? = null,
    val imageCount: Int,
    val availableImageCount: Int,
    val nonImageMediaKinds: List<String> = emptyList(),
    val assets: List<PhoneLibraryAsset>,
    val captionTags: List<PhoneCaptionTag> = emptyList(),
)

@Serializable
data class PhoneCaptionTag(
    val name: String,
    val category: PhoneTagCategory,
)

@Serializable
data class PhoneFilteredMediaCounts(
    val video: Int = 0,
    val gif: Int = 0,
    val ugoira: Int = 0,
    val apng: Int = 0,
    val animatedWebp: Int = 0,
    val other: Int = 0,
)

@Serializable
data class PhoneLibraryQueryResponse(
    val workCount: Int,
    val imageCount: Int,
    val availableImageCount: Int,
    val works: List<PhoneLibraryWork>,
    val nextCursor: String? = null,
    val filteredMediaCounts: PhoneFilteredMediaCounts = PhoneFilteredMediaCounts(),
)

@Serializable
data class PhoneApiErrorResponse(
    val message: String,
)
