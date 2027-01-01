package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.Pool
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging

/**
 * 把 [UserDataBackupV1] 合并回数据库用户层。
 *
 * 只写用户数据：不创建来源 Work/Pool，不移动媒体，不改 sidecar。调用前必须通过
 * [UserDataBackupV1.decodeOrNull] 完成格式/schema 校验；本服务内部再包一层事务，
 * 意外异常会整体回滚。缺失的引用是可报告结果，不是异常。
 */
class UserDataRestoreService(private val database: NexusDatabase) {

    data class Report(
        val restoredWorks: Int = 0,
        val restoredWorkTags: Int = 0,
        val restoredWorkArtists: Int = 0,
        val restoredSourcePools: Int = 0,
        val restoredSourcePoolTags: Int = 0,
        val restoredPoolArtists: Int = 0,
        val restoredUserPools: Int = 0,
        val restoredUserPoolTags: Int = 0,
        val restoredWorkEdges: Int = 0,
        val skippedPoolMembers: Int = 0,
        val unresolvedWorkIds: List<String> = emptyList(),
        val unresolvedSourcePoolIds: List<String> = emptyList(),
        val skippedUserPoolIds: List<String> = emptyList(),
        val unresolvedWorkEdgeEndpoints: List<String> = emptyList(),
        val unresolvedAssets: List<String> = emptyList(),
    )

    fun restore(
        backup: UserDataBackupV1,
        now: Long = System.currentTimeMillis(),
    ): Report = database.inTransaction {
        val unresolvedWorkIds = mutableListOf<String>()
        val unresolvedSourcePoolIds = mutableListOf<String>()
        val skippedUserPoolIds = mutableListOf<String>()
        val unresolvedEdgeEndpoints = mutableListOf<String>()
        val unresolvedAssets = linkedSetOf<String>()
        var restoredWorks = 0
        var restoredWorkTags = 0
        var restoredWorkArtists = 0
        var restoredSourcePools = 0
        var restoredSourcePoolTags = 0
        var restoredPoolArtists = 0
        var restoredUserPools = 0
        var restoredUserPoolTags = 0
        var restoredWorkEdges = 0
        var skippedPoolMembers = 0

        // Work 用户层：Work 不存在就报告，不创建来源对象。
        backup.works.forEach { data ->
            val workId = Id.fromUuidString(data.id)
            if (workId == null || database.works.findById(workId) == null) {
                unresolvedWorkIds += data.id
                return@forEach
            }
            database.userLayer.setWorkNote(workId, data.note, data.displayTitle)
            restoredWorks += 1
            data.userTags.forEach { tag ->
                val resolved = database.tags.resolveOrCreate(tag.name, tag.category) ?: return@forEach
                database.taggings.upsert(
                    Tagging(
                        targetKind = TagTargetKind.Work,
                        targetId = workId,
                        tagId = resolved.id,
                        source = TagSource.Manual,
                        review = TagReview.Accepted,
                        createdAt = now,
                    ),
                )
                restoredWorkTags += 1
            }
            data.userArtists.forEach { artist ->
                // 已有来源关联时保留来源 origin，只更新用户的确认状态；无关联时才建立
                // manual 关系。
                val existing = database.artists.findWorkArtist(workId, artist.artistId)
                database.artists.bindWorkArtist(
                    workId = workId,
                    artistId = artist.artistId,
                    origin = existing?.origin ?: "manual",
                    confirmed = artist.confirmed,
                    createdAt = now,
                )
                restoredWorkArtists += 1
            }
        }

        // 来源 Pool 的用户补充：只修改用户层，不碰来源层。
        backup.sourcePools.forEach { data ->
            val poolId = Id.fromUuidString(data.id)
            val pool = poolId?.let { database.pools.findById(it) }
            if (pool == null || pool.authority != PoolAuthority.Source) {
                unresolvedSourcePoolIds += data.id
                return@forEach
            }
            database.pools.setUserNote(pool.id, data.note, data.displayTitle)
            restoredSourcePools += 1
            data.userTags.forEach { tag ->
                val resolved = database.tags.resolveOrCreate(tag.name, tag.category) ?: return@forEach
                database.taggings.upsert(
                    Tagging(
                        targetKind = TagTargetKind.Pool,
                        targetId = pool.id,
                        tagId = resolved.id,
                        source = TagSource.Manual,
                        review = TagReview.Accepted,
                        createdAt = now,
                    ),
                )
                restoredSourcePoolTags += 1
            }
            data.userArtists.forEach { artist ->
                database.pools.bindUserArtist(
                    poolId = pool.id,
                    artistId = artist.artistId,
                    confirmed = artist.confirmed,
                    createdAt = now,
                )
                restoredPoolArtists += 1
            }
        }

        // 用户 Pool：数据库是主存储，缺失时可以从备份创建。
        backup.userPools.forEach { data ->
            val poolId = Id.fromUuidString(data.id)
            val kind = runCatching { PoolKind.fromWireName(data.kind) }.getOrNull()
            if (poolId == null || kind == null || kind == PoolKind.PixivIllust ||
                kind == PoolKind.Gallery || kind == PoolKind.DanbooruPool
            ) {
                skippedUserPoolIds += data.id
                return@forEach
            }
            val existing = database.pools.findById(poolId)
            if (existing?.authority == PoolAuthority.Source) {
                skippedUserPoolIds += data.id
                return@forEach
            }
            val resolvedAssetIds = data.members.mapNotNull { ref ->
                val id = resolveAsset(ref)
                if (id == null) {
                    skippedPoolMembers += 1
                    unresolvedAssets += "${ref.fileSourceSite}:${ref.sha256}"
                }
                id
            }.distinct()
            if (existing == null) {
                database.pools.insert(
                    Pool(
                        id = poolId,
                        title = data.title,
                        kind = kind,
                        authority = PoolAuthority.User,
                        createdAt = data.createdAt.takeIf { it > 0L } ?: now,
                    ),
                )
                database.pools.replaceMembers(poolId, resolvedAssetIds)
            } else {
                database.pools.update(
                    existing.copy(
                        title = data.title,
                        kind = kind,
                        authority = PoolAuthority.User,
                    ),
                )
                // 合并式恢复：备份定义的有序成员在前，保留当前数据库里备份没有的成员，
                // 不因恢复而删除较新的成员。
                val existingMembers = database.pools.membersOf(poolId).map { it.assetId }
                val backupMembers = resolvedAssetIds.toSet()
                val merged = resolvedAssetIds + existingMembers.filterNot { it in backupMembers }
                database.pools.replaceMembers(poolId, merged.distinct())
            }
            database.pools.setUserNote(poolId, data.note, null)
            data.userTags.forEach { tag ->
                val resolved = database.tags.resolveOrCreate(tag.name, tag.category) ?: return@forEach
                database.taggings.upsert(
                    Tagging(
                        targetKind = TagTargetKind.Pool,
                        targetId = poolId,
                        tagId = resolved.id,
                        source = TagSource.Manual,
                        review = TagReview.Accepted,
                        createdAt = now,
                    ),
                )
                restoredUserPoolTags += 1
            }
            restoredUserPools += 1
        }

        // 用户 Work parent/child 边。来源边在 work_edge，不在这里修改。
        backup.workEdges.forEach { data ->
            val parent = Id.fromUuidString(data.parentId)
            val child = Id.fromUuidString(data.childId)
            if (parent == null || child == null ||
                database.works.findById(parent) == null ||
                database.works.findById(child) == null
            ) {
                unresolvedEdgeEndpoints += "${data.parentId}->${data.childId}"
                return@forEach
            }
            database.userLayer.setWorkEdge(
                parentId = parent,
                childId = child,
                positionHint = data.positionHint,
                createdAt = now,
            )
            restoredWorkEdges += 1
        }

        Report(
            restoredWorks = restoredWorks,
            restoredWorkTags = restoredWorkTags,
            restoredWorkArtists = restoredWorkArtists,
            restoredSourcePools = restoredSourcePools,
            restoredSourcePoolTags = restoredSourcePoolTags,
            restoredPoolArtists = restoredPoolArtists,
            restoredUserPools = restoredUserPools,
            restoredUserPoolTags = restoredUserPoolTags,
            restoredWorkEdges = restoredWorkEdges,
            skippedPoolMembers = skippedPoolMembers,
            unresolvedWorkIds = unresolvedWorkIds,
            unresolvedSourcePoolIds = unresolvedSourcePoolIds,
            skippedUserPoolIds = skippedUserPoolIds,
            unresolvedWorkEdgeEndpoints = unresolvedEdgeEndpoints,
            unresolvedAssets = unresolvedAssets.toList(),
        )
    }

    private fun resolveAsset(ref: SidecarAssetRefV4): Id? {
        val bytes = decodeHex(ref.sha256) ?: return null
        return runCatching {
            database.assets.findByHash(ref.fileSourceSite, ContentHash(bytes))?.id
        }.getOrNull()
    }

    private fun decodeHex(input: String): ByteArray? {
        val normalized = input.trim()
        if (normalized.length != 64 || normalized.length % 2 != 0) return null
        if (normalized.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
        return normalized.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }
}
