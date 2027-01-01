package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.PoolAuthority
import java.io.File

/**
 * 从 Pool 来源层构造 v4 sidecar。
 *
 * 不读用户标签/注释/用户 artists；用户层只存在数据库和用户数据备份。
 */
object PoolSidecarV4Builder {

    fun build(database: NexusDatabase, poolId: Id): PoolSidecarV4? {
        val pool = database.pools.findById(poolId) ?: return null
        if (pool.authority != PoolAuthority.Source) return null
        val sources = database.pools.sourcesOf(poolId).map { source ->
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
                tags = database.pools.tagsOfSource(source.id).map { tag ->
                    SidecarSourceTagV4(
                        rawName = tag.rawName,
                        rawCategory = tag.rawCategory,
                        translatedName = tag.translatedName,
                        sourceTagId = tag.sourceTagId,
                    )
                },
            )
        }
        val members = database.pools.membersOf(poolId).mapNotNull { member ->
            val asset = database.assets.findById(member.assetId) ?: return@mapNotNull null
            val locations = database.assets.locationsOf(asset.id)
            val path = (locations.firstOrNull { it.isPrimary } ?: locations.firstOrNull())?.path
            SidecarAssetRefV4(
                fileSourceSite = asset.fileSourceSite,
                sha256 = asset.contentHash.toHex(),
                name = path?.let { File(it).name },
            )
        }
        return PoolSidecarV4(
            pool = PoolSidecarV4.PoolRef(
                id = pool.id.asUuidString(),
                kind = pool.kind.wireName,
                title = pool.title,
                createdAt = pool.createdAt,
            ),
            sources = sources,
            artists = database.pools.sourceArtistsOf(poolId).map {
                SidecarArtistV4(it.artistId, it.origin)
            },
            members = members,
        )
    }
}
