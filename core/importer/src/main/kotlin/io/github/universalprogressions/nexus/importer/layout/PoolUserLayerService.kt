package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.Pool
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging

/**
 * 来源型 Pool 和用户 Pool 的用户层补充：用户标签、用户 artists。
 *
 * 只写 `tagging(target_kind=pool, source=manual)` 和 `pool_user_artist`；
 * 不修改 `pool_source`、来源 tags、来源 artists 或成员顺序。
 */
class PoolUserLayerService(private val database: NexusDatabase) {

    data class UserTagView(
        val tagId: Id,
        val name: String,
        val category: String,
    )

    data class ArtistView(
        val artistId: Long,
        val name: String,
        val origin: String,
        val confirmed: Boolean,
    )

    fun userTags(poolId: Id): List<UserTagView> =
        database.taggings.forTarget(TagTargetKind.Pool, poolId)
            .filter { it.source == TagSource.Manual && it.review == TagReview.Accepted }
            .mapNotNull { tagging ->
                database.tags.findById(tagging.tagId)?.let { tag ->
                    UserTagView(
                        tagId = tag.id,
                        name = tag.name,
                        category = tag.category.wireName,
                    )
                }
            }
            .sortedBy { it.name }

    fun addTag(
        poolId: Id,
        name: String,
        category: String = "general",
        now: Long = System.currentTimeMillis(),
    ) {
        requirePool(poolId)
        val normalized = name.trim()
        require(normalized.isNotEmpty()) { "标签不能为空" }
        val tag = database.tags.resolveOrCreate(normalized, category)
            ?: throw IllegalArgumentException("无法解析标签：$name")
        database.taggings.upsert(
            Tagging(
                targetKind = TagTargetKind.Pool,
                targetId = poolId,
                tagId = tag.id,
                source = TagSource.Manual,
                review = TagReview.Accepted,
                createdAt = now,
            ),
        )
    }

    fun removeTag(poolId: Id, tagId: Id) {
        requirePool(poolId)
        database.taggings.delete(
            TagTargetKind.Pool,
            poolId,
            tagId,
            TagSource.Manual,
        )
    }

    fun sourceArtists(poolId: Id): List<ArtistView> =
        database.pools.sourceArtistsOf(poolId)
            .map { artist ->
                ArtistView(
                    artistId = artist.artistId,
                    name = artistName(artist.artistId),
                    origin = artist.origin,
                    confirmed = artist.confirmed,
                )
            }
            .sortedBy { it.artistId }

    fun userArtists(poolId: Id): List<ArtistView> =
        database.pools.userArtistsOf(poolId)
            .map { artist ->
                ArtistView(
                    artistId = artist.artistId,
                    name = artistName(artist.artistId),
                    origin = "manual",
                    confirmed = artist.confirmed,
                )
            }
            .sortedBy { it.artistId }

    fun addUserArtist(
        poolId: Id,
        artistId: Long,
        confirmed: Boolean = true,
        now: Long = System.currentTimeMillis(),
    ) {
        requirePool(poolId)
        require(artistId > 0) { "artist id 必须为正数" }
        database.pools.bindUserArtist(
            poolId = poolId,
            artistId = artistId,
            confirmed = confirmed,
            createdAt = now,
        )
    }

    fun removeUserArtist(poolId: Id, artistId: Long) {
        requirePool(poolId)
        database.pools.unbindUserArtist(poolId, artistId)
    }

    private fun requirePool(poolId: Id): Pool =
        database.pools.findById(poolId)
            ?: throw IllegalArgumentException("Pool 不存在：${poolId.asUuidString()}")

    private fun artistName(artistId: Long): String =
        database.artists.find(artistId)?.name?.takeIf { it.isNotBlank() }
            ?: "作者 #$artistId"
}
