package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind

/**
 * 从数据库当前状态构造 gallery Work 的 v3 sidecar 骨架。
 *
 * `files[]` 留给写入器按实际落盘顺序填；这里负责身份、来源元数据、来源标签、
 * 手工标签和 Danbooru artist 关系。不要把可重算的 canonical 映射写进 sidecar。
 */
object GallerySidecarV3Builder {

    fun build(
        database: NexusDatabase,
        workId: Id,
        fallbackFileSourceSite: String = "unknown",
        fallbackUrl: String? = null,
        fallbackSourceTags: List<GallerySidecarV3.SourceTag> = emptyList(),
    ): GallerySidecarV3? {
        val work = database.works.findById(workId) ?: return null
        val sourceRecords = database.works.sources(workId)
        val sources = sourceRecords.map { source ->
            val storedTags = database.works.sourceTags(source.id)
            val tags = if (storedTags.isNotEmpty()) {
                storedTags.map { tag ->
                    GallerySidecarV3.SourceTag(
                        rawName = tag.rawName,
                        rawCategory = tag.rawCategory,
                        translatedName = tag.translatedName,
                        sourceTagId = tag.sourceTagId,
                    )
                }
            } else if (sourceRecords.size == 1) {
                fallbackSourceTags
            } else {
                emptyList()
            }
            GallerySidecarV3.Source(
                site = source.site,
                sourceKind = source.sourceKind,
                sourceId = source.sourceId,
                url = source.url ?: if (sourceRecords.size == 1) fallbackUrl.orEmpty() else "",
                fetchedAt = source.fetchedAt ?: 0L,
                metadata = GallerySidecarV3Migration.normalizeMetadata(source.site, source.metadataJson),
                tags = tags.distinctBy { it.rawName },
            )
        }

        val fileSourceSite = database.works.members(workId)
            .asSequence()
            .mapNotNull { database.assets.findById(it.assetId)?.fileSourceSite }
            .firstOrNull { it.isNotBlank() }
            ?: fallbackFileSourceSite

        val userTags = database.taggings.forTarget(TagTargetKind.Work, workId)
            .filter { it.source == TagSource.Manual && it.review == TagReview.Accepted }
            .mapNotNull { tagging ->
                database.tags.findById(tagging.tagId)?.let { tag ->
                    GallerySidecarV3.UserTag(name = tag.name, category = tag.category.wireName)
                }
            }
        val artists = database.artists.workArtists(workId).map { relation ->
            GallerySidecarV3.ArtistRef(artistId = relation.artistId, origin = relation.origin)
        }

        return GallerySidecarV3(
            work = GallerySidecarV3.WorkRef(
                id = work.id.asUuidString(),
                title = work.title,
                kind = work.kind.wireName,
            ),
            fileSourceSite = fileSourceSite.ifBlank { "unknown" },
            files = emptyList(),
            sources = sources,
            artists = artists.distinctBy { it.artistId to it.origin },
            userTags = userTags.distinctBy { it.name to it.category },
        )
    }
}
