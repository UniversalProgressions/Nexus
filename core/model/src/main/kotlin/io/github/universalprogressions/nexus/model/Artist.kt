package io.github.universalprogressions.nexus.model

/**
 * Danbooru 作者记录（可重新联网获取的缓存）。
 *
 * 作者身份是 [id]，不是显示名；`other_names` 只用于展示和弱匹配。
 * 与 `category=artist` 的 tag 区分开：作品与作者的关联走 [WorkArtist]。
 */
data class DanbooruArtist(
    val id: Long,
    val name: String,
    val otherNames: List<String> = emptyList(),
    val groupName: String? = null,
    val isDeleted: Boolean = false,
    val isBanned: Boolean = false,
    val fetchedAt: Long = 0L,
)

/** 作者的一条平台账号链接；[accountKey] 用于账号级匹配。 */
data class DanbooruArtistUrl(
    val id: Long,
    val artistId: Long,
    val url: String,
    val platform: String,
    val accountKey: String,
    val isActive: Boolean = true,
)

/** Work 与 Danbooru 作者的显式关联。 */
data class WorkArtist(
    val workId: Id,
    val artistId: Long,
    /** `pixiv_user_id` / `danbooru_tag` / `manual` 等。 */
    val origin: String,
    val confirmed: Boolean = true,
    val createdAt: Long = 0L,
)
