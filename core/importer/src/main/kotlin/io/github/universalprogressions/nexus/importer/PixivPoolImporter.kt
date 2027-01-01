package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Hasher
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.MediaKind
import io.github.universalprogressions.nexus.model.Pool
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.PoolSourceRecord
import io.github.universalprogressions.nexus.model.PoolSourceTag
import io.github.universalprogressions.nexus.model.Tag
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.pixiv.PixivIllust
import java.io.File

data class PixivPoolImportOutcome(
    val poolId: Id,
    val createdPool: Boolean,
    val newFiles: List<File>,
    val uniqueContentCount: Int,
    val duplicatePageCount: Int,
    val newAssetIds: List<Id>,
)

/**
 * 多页 Pixiv illust 的新模型入库：直接写来源 Pool，不创建多成员 Work。
 *
 * 文件整理由 `PoolGalleryOrganizer` 完成后写 `.nexus-pool.json`；这里只做事务内的
 * Pool、来源 metadata/tags、Asset、Location（Original 暂存位置）和成员顺序。
 * Asset 身份仍是 `(file_source_site="pixiv", sha256)`，不跨来源域复用。
 */
class PixivPoolImporter(
    private val database: NexusDatabase,
    private val hasher: Hasher,
    private val deviceId: String,
    private val rootId: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    suspend fun import(
        illust: PixivIllust,
        files: List<File>,
        mappedTags: Map<String, Tag?> = emptyMap(),
    ): PixivPoolImportOutcome? {
        if (files.isEmpty() || files.any { !it.isFile || it.length() == 0L }) return null
        val hashes = hasher.hashAll(files)
        if (hashes.errors.isNotEmpty() || hashes.hashes.size != files.size) return null
        val now = clock()
        val uniqueFiles = mutableListOf<Pair<File, ContentHash>>()
        val seen = hashSetOf<ContentHash>()
        var duplicates = 0
        files.forEach { file ->
            val hash = hashes.hashes.getValue(file)
            if (seen.add(hash)) uniqueFiles += file to hash else duplicates++
        }

        return database.inTransaction {
            val sourceIdText = illust.id.toString()
            val existing = database.pools.findBySource(SITE, "illust", sourceIdText)
            val poolId = existing?.id ?: IdFactory.random()
            val title = illust.title.ifBlank { "Pixiv ${illust.id}" }
            if (existing == null) {
                database.pools.insert(
                    Pool(
                        id = poolId,
                        title = title,
                        kind = PoolKind.PixivIllust,
                        authority = PoolAuthority.Source,
                        createdAt = now,
                        sidecarPath = null,
                    ),
                )
            } else if (existing.title != title) {
                database.pools.update(existing.copy(title = title))
            }
            upsertPoolSourceAndTags(poolId, illust, mappedTags, now)

            val existingMembers = database.pools.membersOf(poolId)
                .mapTo(mutableSetOf()) { it.assetId }
            val newFiles = mutableListOf<File>()
            val newAssetIds = mutableListOf<Id>()
            uniqueFiles.forEach { (file, hash) ->
                val asset = database.assets.findByHash(SITE, hash) ?: Asset(
                    id = IdFactory.random(),
                    contentHash = hash,
                    indexedAt = now,
                    byteSize = file.length(),
                    mediaKind = MediaKind.Image,
                    fileSourceSite = SITE,
                ).also { database.assets.insert(it) }
                if (database.assets.findLocation(deviceId, file.absolutePath) == null) {
                    val hasPrimary = database.assets.locationsOf(asset.id).any { it.isPrimary }
                    database.assets.insertLocation(
                        AssetLocation(
                            id = IdFactory.random(),
                            assetId = asset.id,
                            deviceId = deviceId,
                            path = file.absolutePath,
                            rootId = rootId,
                            size = file.length(),
                            mtimeSeconds = file.lastModified() / 1000L,
                            kind = LocationKind.Original,
                            isPrimary = !hasPrimary,
                            isMissing = false,
                        ),
                    )
                }
                if (asset.id !in existingMembers) {
                    database.pools.addMember(poolId, asset.id)
                    existingMembers += asset.id
                    newFiles += file
                    newAssetIds += asset.id
                }
            }

            PixivPoolImportOutcome(
                poolId = poolId,
                createdPool = existing == null,
                newFiles = newFiles,
                uniqueContentCount = uniqueFiles.size,
                duplicatePageCount = duplicates,
                newAssetIds = newAssetIds,
            )
        }
    }

    /** 只刷新 Pool 来源 metadata/tags；Pool 不存在时返回 null。 */
    suspend fun updateMetadata(
        illust: PixivIllust,
        mappedTags: Map<String, Tag?> = emptyMap(),
    ): Id? {
        val existing = database.pools.findBySource(SITE, "illust", illust.id.toString())
            ?: return null
        val now = clock()
        database.inTransaction {
            val title = illust.title.ifBlank { "Pixiv ${illust.id}" }
            if (existing.title != title) database.pools.update(existing.copy(title = title))
            upsertPoolSourceAndTags(existing.id, illust, mappedTags, now)
        }
        return existing.id
    }

    private fun upsertPoolSourceAndTags(
        poolId: Id,
        illust: PixivIllust,
        mappedTags: Map<String, Tag?>,
        now: Long,
    ) {
        val metadataJson = illust.toMetadataJson().toString()
        val url = "https://www.pixiv.net/artworks/${illust.id}"
        val sourceIdText = illust.id.toString()
        val existingSource = database.pools.sourcesOf(poolId).firstOrNull {
            it.site == SITE && it.sourceKind == "illust" && it.sourceId == sourceIdText
        }
        val sourceId = existingSource?.id ?: IdFactory.random()
        if (existingSource == null) {
            database.pools.addSource(
                PoolSourceRecord(
                    id = sourceId,
                    poolId = poolId,
                    site = SITE,
                    sourceKind = "illust",
                    sourceId = sourceIdText,
                    url = url,
                    metadataJson = metadataJson,
                    fetchedAt = now,
                    createdAt = now,
                ),
            )
        } else {
            database.pools.updateSource(existingSource.id, url, metadataJson, now)
        }

        val previousMappings = database.pools.tagsOfSource(sourceId)
            .associate { it.rawName to it.mappedTagId }
        val sourceTags = illust.tags.distinctBy { it.name }.map { tag ->
            val mapped = if (tag.name in mappedTags) {
                mappedTags[tag.name]
            } else {
                previousMappings[tag.name]?.let(database.tags::findById)
            }
            PoolSourceTag(
                id = IdFactory.random(),
                poolSourceId = sourceId,
                rawName = tag.name,
                rawCategory = null,
                translatedName = tag.translatedName,
                sourceTagId = null,
                mappedTagId = mapped?.id,
            )
        }
        database.pools.replaceSourceTags(sourceId, sourceTags)

        // 来源 tag 的搜索投影。只替换 Import 来源，保留 Pool 上用户手动标签。
        database.taggings.deleteBySource(TagTargetKind.Pool, poolId, TagSource.Import)
        sourceTags.mapNotNull { it.mappedTagId }.forEach { tagId ->
            database.taggings.upsert(
                Tagging(
                    targetKind = TagTargetKind.Pool,
                    targetId = poolId,
                    tagId = tagId,
                    source = TagSource.Import,
                    review = TagReview.Accepted,
                    createdAt = now,
                ),
            )
        }
    }

    private companion object {
        const val SITE = "pixiv"
    }
}
