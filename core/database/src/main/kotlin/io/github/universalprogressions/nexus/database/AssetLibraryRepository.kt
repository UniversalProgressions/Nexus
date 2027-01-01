package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.MediaKind
import io.github.universalprogressions.nexus.sqlite.NexusDb

/** Asset 管理页的投影；不包含 Work/Pool 标签。 */
data class AssetLibrarySummary(
    val id: Id,
    val contentHashHex: String,
    val indexedAt: Long,
    val byteSize: Long,
    val mediaKind: MediaKind,
    val fileSourceSite: String,
    val path: String?,
    val workCount: Long,
    val poolCount: Long,
) {
    val hasWork: Boolean get() = workCount > 0L
    val isUnassigned: Boolean get() = workCount == 0L && poolCount == 0L
}

data class AssetLibraryStats(
    val total: Long,
    val withoutWork: Long,
    val unassigned: Long,
)

/**
 * Asset 展示/管理页的只读查询。
 *
 * 这不是标签搜索域：这里只按 Asset 库存字段统计，不把裸 Asset 混进 Work/Pool 搜索。
 */
class AssetLibraryRepository(private val db: NexusDb) {

    fun all(): List<AssetLibrarySummary> =
        db.assetQueries.selectAssetLibraryRows {
            id, contentHash, indexedAt, byteSize, mediaKind, fileSourceSite,
            primaryPath, fallbackPath, workCount, poolCount ->
            AssetLibrarySummary(
                id = id.toId(),
                contentHashHex = contentHash.joinToString("") { "%02x".format(it) },
                indexedAt = indexedAt,
                byteSize = byteSize,
                mediaKind = MediaKind.fromWireName(mediaKind),
                fileSourceSite = fileSourceSite,
                path = primaryPath.ifBlank { fallbackPath }.ifBlank { null },
                workCount = workCount,
                poolCount = poolCount,
            )
        }.executeAsList()

    fun stats(): AssetLibraryStats {
        val rows = all()
        return AssetLibraryStats(
            total = rows.size.toLong(),
            withoutWork = rows.count { !it.hasWork }.toLong(),
            unassigned = rows.count { it.isUnassigned }.toLong(),
        )
    }

    fun withoutWork(): List<AssetLibrarySummary> = all().filter { !it.hasWork }

    fun unassigned(): List<AssetLibrarySummary> = all().filter { it.isUnassigned }
}
