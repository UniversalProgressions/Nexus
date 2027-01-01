package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Id
import java.io.File

/** 从数据库构造单图 Work 的来源 sidecar v4；不包含任何用户层数据。 */
object WorkSidecarV4Builder {

    fun build(database: NexusDatabase, workId: Id): WorkSidecarV4? {
        val work = database.works.findById(workId) ?: return null
        val assetIds = database.works.members(workId).map { it.assetId }.distinct()
        if (assetIds.size != 1) return null
        val asset = database.assets.findById(assetIds.single()) ?: return null
        val locations = database.assets.locationsOf(asset.id)
        val imagePath = (locations.firstOrNull { it.isPrimary } ?: locations.firstOrNull())?.path
        val sources = database.works.sources(workId).map { source ->
            SidecarSourceV4(
                site = source.site,
                sourceKind = source.sourceKind,
                sourceId = source.sourceId,
                url = source.url.orEmpty(),
                fetchedAt = source.fetchedAt ?: 0L,
                metadata = GallerySidecarV3Migration.normalizeMetadata(
                    source.site,
                    source.metadataJson,
                    source.sourceKind,
                ),
                tags = database.works.sourceTags(source.id).map { tag ->
                    SidecarSourceTagV4(
                        rawName = tag.rawName,
                        rawCategory = tag.rawCategory,
                        translatedName = tag.translatedName,
                        sourceTagId = tag.sourceTagId,
                    )
                },
            )
        }
        val sourceParents = database.works.parentsOf(workId)
            .flatMap { parentId ->
                database.works.sources(parentId).map {
                    SidecarSourceParentV4(
                        site = it.site,
                        sourceKind = it.sourceKind,
                        sourceId = it.sourceId,
                    )
                }
            }
            .distinct()
        return WorkSidecarV4(
            work = WorkSidecarV4.WorkRef(
                id = work.id.asUuidString(),
                title = work.title,
                createdAt = work.createdAt,
            ),
            asset = WorkSidecarV4.AssetRef(
                fileSourceSite = asset.fileSourceSite,
                sha256 = asset.contentHash.toHex(),
                name = imagePath?.let { File(it).name },
            ),
            sources = sources,
            artists = database.artists.workArtists(workId)
                .filterNot { it.origin.equals("manual", ignoreCase = true) }
                .map { SidecarArtistV4(it.artistId, it.origin) },
            sourceParents = sourceParents,
        )
    }
}
