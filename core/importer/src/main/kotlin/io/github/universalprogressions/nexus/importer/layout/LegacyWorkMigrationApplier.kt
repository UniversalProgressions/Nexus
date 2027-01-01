package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Pool
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.PoolSourceRecord
import io.github.universalprogressions.nexus.model.PoolSourceTag
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging

/**
 * 把已通过规划的旧 Work 写入 v10+ 的 Pool 表（影子迁移）。
 *
 * **不会删除旧 Work**、旧 work_source、旧 work_artist 或旧 Work 标签；这些仍由当前 UI
 * 使用，直到新读写路径切换完成。重复应用会跳过已经存在的 Pool，因此可安全重试。
 *
 * 旧 Work → Pool 的完整搬运：
 * - Pool id 复用旧 Work id；
 * - 成员的 Asset 顺序来自规划器；
 * - 来源 metadata/tags 和来源 artists 迁到 Pool 来源层；
 * - 旧 Work 的 tagging 原样复制到 target_kind=pool（含 import / manual）；
 * - manual artists 移到 Pool 用户层，非 manual 来源 artists 移到来源层。
 */
class LegacyWorkMigrationApplier(private val database: NexusDatabase) {

    data class Report(
        val appliedPools: Int = 0,
        val skippedExistingPools: Int = 0,
        val missingLegacyWorks: List<String> = emptyList(),
        val poolMembers: Int = 0,
        val poolSources: Int = 0,
        val poolSourceTags: Int = 0,
        val poolSourceArtists: Int = 0,
        val poolUserArtists: Int = 0,
        val copiedTaggings: Int = 0,
    )

    fun apply(plan: LegacyWorkMigrationPlanner.Plan): Report {
        require(plan.applicable) {
            "migration plan has ${plan.blockers.size} blocking issue(s); refusing to apply"
        }
        return database.inTransaction {
            var applied = 0
            var skipped = 0
            var members = 0
            var sources = 0
            var sourceTags = 0
            var sourceArtists = 0
            var userArtists = 0
            var taggings = 0
            val missing = mutableListOf<String>()

            plan.pools.forEach { planned ->
                if (database.pools.findById(planned.id) != null) {
                    skipped += 1
                    return@forEach
                }
                val oldWork = database.works.findById(planned.id)
                if (oldWork == null) {
                    missing += planned.id.asUuidString()
                    return@forEach
                }

                database.pools.insert(
                    Pool(
                        id = planned.id,
                        title = planned.title,
                        kind = planned.kind,
                        authority = if (planned.kind == PoolKind.LocalCollection) {
                            PoolAuthority.User
                        } else {
                            PoolAuthority.Source
                        },
                        createdAt = oldWork.createdAt,
                        sidecarPath = null,
                    ),
                )
                database.pools.replaceMembers(planned.id, planned.assetIds)
                applied += 1
                members += planned.assetIds.size

                database.works.sources(planned.id).forEach { source ->
                    database.pools.addSource(
                        PoolSourceRecord(
                            id = source.id,
                            poolId = planned.id,
                            site = source.site,
                            sourceKind = source.sourceKind,
                            sourceId = source.sourceId,
                            url = source.url,
                            metadataJson = source.metadataJson,
                            fetchedAt = source.fetchedAt,
                            createdAt = source.createdAt,
                        ),
                    )
                    sources += 1
                    database.works.sourceTags(source.id).forEach { tag ->
                        database.pools.addSourceTag(
                            PoolSourceTag(
                                id = tag.id,
                                poolSourceId = tag.workSourceId,
                                rawName = tag.rawName,
                                rawCategory = tag.rawCategory,
                                translatedName = tag.translatedName,
                                sourceTagId = tag.sourceTagId,
                                mappedTagId = tag.mappedTagId,
                            ),
                        )
                        sourceTags += 1
                    }
                }

                database.artists.workArtists(planned.id).forEach { artist ->
                    if (artist.origin.equals("manual", ignoreCase = true)) {
                        database.pools.bindUserArtist(
                            poolId = planned.id,
                            artistId = artist.artistId,
                            confirmed = artist.confirmed,
                            createdAt = artist.createdAt,
                        )
                        userArtists += 1
                    } else {
                        database.pools.bindSourceArtist(
                            poolId = planned.id,
                            artistId = artist.artistId,
                            origin = artist.origin,
                            confirmed = artist.confirmed,
                            createdAt = artist.createdAt,
                        )
                        sourceArtists += 1
                    }
                }

                database.taggings.forTarget(TagTargetKind.Work, planned.id).forEach { tagging ->
                    database.taggings.upsert(
                        Tagging(
                            targetKind = TagTargetKind.Pool,
                            targetId = planned.id,
                            tagId = tagging.tagId,
                            source = TagSource.fromWireName(tagging.source.wireName),
                            review = tagging.review,
                            createdAt = tagging.createdAt,
                        ),
                    )
                    taggings += 1
                }
            }

            Report(
                appliedPools = applied,
                skippedExistingPools = skipped,
                missingLegacyWorks = missing,
                poolMembers = members,
                poolSources = sources,
                poolSourceTags = sourceTags,
                poolSourceArtists = sourceArtists,
                poolUserArtists = userArtists,
                copiedTaggings = taggings,
            )
        }
    }
}
