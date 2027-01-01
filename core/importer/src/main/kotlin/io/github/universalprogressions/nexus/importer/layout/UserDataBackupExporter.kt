package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import java.io.File

/**
 * 从数据库导出用户可变层，生成 [UserDataBackupV1]。
 *
 * 不导出媒体、来源 metadata、来源标签、来源 artists、来源 Pool 成员顺序。用户 Pool 的
 * 成员顺序和用户 Work 边会导出；siblings 不导出，恢复时由共同 parent 推导。
 */
class UserDataBackupExporter(private val database: NexusDatabase) {

    fun export(now: Long = System.currentTimeMillis()): UserDataBackupV1 {
        val workEntries = database.works.all().mapNotNull { work ->
            val tags = manualTags(TagTargetKind.Work, work.id)
            val note = database.userLayer.workNoteOf(work.id)
            val artists = database.artists.workArtists(work.id)
                .filter { it.origin.equals("manual", ignoreCase = true) }
                .map {
                    UserDataBackupV1.UserArtist(artistId = it.artistId, confirmed = it.confirmed)
                }
                .distinctBy { it.artistId }
            if (tags.isEmpty() && artists.isEmpty() &&
                note?.note.isNullOrEmpty() && note?.displayTitle == null
            ) {
                null
            } else {
                UserDataBackupV1.WorkUserData(
                    id = work.id.asUuidString(),
                    userTags = tags,
                    note = note?.note.orEmpty(),
                    displayTitle = note?.displayTitle,
                    userArtists = artists,
                )
            }
        }

        val sourcePoolEntries = database.pools.byAuthority(PoolAuthority.Source).mapNotNull { pool ->
            val tags = manualTags(TagTargetKind.Pool, pool.id)
            val note = database.pools.userNoteOf(pool.id)
            val artists = database.pools.userArtistsOf(pool.id).map {
                UserDataBackupV1.UserArtist(artistId = it.artistId, confirmed = it.confirmed)
            }
            if (tags.isEmpty() && artists.isEmpty() &&
                note?.note.isNullOrEmpty() && note?.displayTitle == null
            ) {
                null
            } else {
                UserDataBackupV1.SourcePoolUserData(
                    id = pool.id.asUuidString(),
                    userTags = tags,
                    note = note?.note.orEmpty(),
                    displayTitle = note?.displayTitle,
                    userArtists = artists,
                )
            }
        }

        val userPoolEntries = database.pools.byAuthority(PoolAuthority.User).map { pool ->
            val note = database.pools.userNoteOf(pool.id)
            UserDataBackupV1.UserPoolData(
                id = pool.id.asUuidString(),
                kind = pool.kind.wireName,
                title = pool.title,
                createdAt = pool.createdAt,
                userTags = manualTags(TagTargetKind.Pool, pool.id),
                note = note?.note.orEmpty(),
                members = database.pools.membersOf(pool.id).mapNotNull { member ->
                    assetRef(member.assetId)
                },
            )
        }

        val edges = database.userLayer.workEdges().map {
            UserDataBackupV1.UserWorkEdge(
                parentId = it.parentId.asUuidString(),
                childId = it.childId.asUuidString(),
                positionHint = it.positionHint,
            )
        }

        return UserDataBackupV1(
            exportedAt = now,
            works = workEntries,
            sourcePools = sourcePoolEntries,
            userPools = userPoolEntries,
            workEdges = edges,
        )
    }

    private fun manualTags(kind: TagTargetKind, targetId: Id): List<UserDataBackupV1.UserTag> =
        database.taggings.forTarget(kind, targetId)
            .filter { it.source == TagSource.Manual && it.review == TagReview.Accepted }
            .mapNotNull { tagging ->
                database.tags.findById(tagging.tagId)?.let { tag ->
                    UserDataBackupV1.UserTag(tag.name, tag.category.wireName)
                }
            }
            .distinctBy { it.name to it.category }

    private fun assetRef(assetId: Id): SidecarAssetRefV4? {
        val asset = database.assets.findById(assetId) ?: return null
        val location = database.assets.locationsOf(assetId)
            .let { locations -> locations.firstOrNull { it.isPrimary } ?: locations.firstOrNull() }
        return asset.toRef(location?.path)
    }

    private fun Asset.toRef(path: String?): SidecarAssetRefV4 = SidecarAssetRefV4(
        fileSourceSite = fileSourceSite,
        sha256 = contentHash.toHex(),
        name = path?.let { File(it).name },
    )
}
