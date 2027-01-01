package io.github.universalprogressions.nexus.gallerydl

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Danbooru `GET /pools/{id}.json` 响应中我们消费的字段。
 *
 * pool 是**有顺序的策展集合**；`post_ids` 的顺序就是 pool 的展示顺序。
 * 实际下载用 `posts.json?tags=ordpool:{id}`（见 [DanbooruClient.fetchPoolPosts]），
 * `post_ids` 只用来校验/展示数量。
 */
@Serializable
data class DanbooruPoolDto(
    val id: Long = 0L,
    val name: String = "",
    @SerialName("post_count") val postCount: Int = 0,
    @SerialName("post_ids") val postIds: List<Long> = emptyList(),
    @SerialName("is_deleted") val isDeleted: Boolean = false,
    val category: String = "",
    val description: String = "",
    @SerialName("tag_string") val tagString: String = "",
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
) {
    /** 给 UI 的短标签：`pool 32863（name）`。 */
    fun label(): String = if (name.isBlank()) "pool $id" else "pool $id（$name）"
}

/** 一个 pool 的元数据 + 按 pool 顺序排列的帖子。 */
data class DanbooruPoolContents(
    val pool: DanbooruPoolDto,
    val posts: List<DanbooruPostDto>,
)
