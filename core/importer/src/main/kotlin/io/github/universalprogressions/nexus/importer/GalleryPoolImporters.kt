package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.ehentai.EhentaiGallery
import io.github.universalprogressions.nexus.ehentai.canonicalCategory
import io.github.universalprogressions.nexus.hashing.BatchResult
import io.github.universalprogressions.nexus.hashing.HashError
import io.github.universalprogressions.nexus.hashing.Hasher
import io.github.universalprogressions.nexus.importer.layout.GallerySidecarV3Migration
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.MediaKind
import io.github.universalprogressions.nexus.model.Pool
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.PoolSourceRecord
import io.github.universalprogressions.nexus.model.PoolSourceTag
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.nhentai.NhentaiSidecar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** 画廊式来源 Pool 导入的结果；与旧 Work 导入结果分开，UI 通过 poolId 定位。 */
data class PoolImportResult(
    val poolId: Id,
    val folder: File,
    val assets: List<ImportedAsset>,
    val skipped: List<SkippedFile>,
    val tagsApplied: Int,
    val elapsedMillis: Long,
) {
    val importedCount: Int get() = assets.size
    val skippedCount: Int get() = skipped.size
}

/**
 * nhentai 文件夹 → 来源 Gallery Pool。
 *
 * 1 页和多页都建 Pool，不创建 Work；来源 metadata/tags 写 Pool 来源层，
 * 成员只引用 Asset。文件整理与 `.nexus-pool.json` 由 PoolGalleryOrganizer 完成。
 */
class NhentaiPoolImporter(
    private val database: NexusDatabase,
    private val hasher: Hasher,
    private val deviceId: String,
    private val rootId: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    suspend fun import(
        folder: File,
        sidecar: NhentaiSidecar,
        sidecarFile: File,
        runId: Long = 0L,
    ): PoolImportResult = withContext(Dispatchers.IO) {
        val started = clock()
        val files = listFilesInPageOrder(folder)
        val skipped = mutableListOf<SkippedFile>()
        files.filterNot { it.canRead() }.forEach {
            skipped += SkippedFile(it, SkippedFile.Reason.Unreadable, "cannot read")
        }
        val hashable = files.filter { it.canRead() }
        val batch = if (hashable.isEmpty()) BatchResult(emptyMap(), emptyList()) else hasher.hashAll(hashable)
        batch.errors.forEach { error ->
            skipped += SkippedFile(
                error.file,
                when (error.reason) {
                    HashError.Reason.NotFound -> SkippedFile.Reason.Unreadable
                    else -> SkippedFile.Reason.HashFailed
                },
                error.message,
            )
        }

        val now = clock()
        val result = database.inTransaction {
            val site = NhentaiSidecar.SITE
            val sourceIdText = sidecar.galleryId.toString()
            val existing = database.pools.findBySource(site, "gallery", sourceIdText)
            val poolId = existing?.id ?: IdFactory.random()
            val title = sidecar.displayTitle.ifBlank { "nhentai $sourceIdText" }
            if (existing == null) {
                database.pools.insert(
                    Pool(
                        id = poolId,
                        title = title,
                        kind = PoolKind.Gallery,
                        authority = PoolAuthority.Source,
                        createdAt = now,
                        sidecarPath = null,
                    ),
                )
            } else if (existing.title != title) {
                database.pools.update(existing.copy(title = title))
            }
            val metadataJson = GallerySidecarV3Migration.normalizeMetadata(
                site,
                NhentaiSidecar.encode(sidecar),
                "gallery",
            )?.toString()
            val existingSource = database.pools.sourcesOf(poolId).firstOrNull {
                it.site == site && it.sourceKind == "gallery" && it.sourceId == sourceIdText
            }
            val poolSourceId = existingSource?.id ?: IdFactory.random()
            if (existingSource == null) {
                database.pools.addSource(
                    PoolSourceRecord(
                        id = poolSourceId,
                        poolId = poolId,
                        site = site,
                        sourceKind = "gallery",
                        sourceId = sourceIdText,
                        url = sidecar.url.ifBlank { null },
                        metadataJson = metadataJson,
                        fetchedAt = now,
                        createdAt = now,
                    ),
                )
            } else {
                database.pools.updateSource(
                    existingSource.id,
                    sidecar.url.ifBlank { null },
                    metadataJson,
                    now,
                )
            }

            val tags = sidecar.tags.distinctBy { it.name }.map { tag ->
                val entity = database.tags.resolveOrCreate(tag.name, tag.category)
                PoolSourceTag(
                    id = IdFactory.random(),
                    poolSourceId = poolSourceId,
                    rawName = tag.name,
                    rawCategory = tag.sourceType.ifBlank { tag.category },
                    translatedName = null,
                    sourceTagId = tag.sourceId.takeIf { it > 0L }?.toString(),
                    mappedTagId = entity?.id,
                )
            }
            database.pools.replaceSourceTags(poolSourceId, tags)
            database.taggings.deleteBySource(TagTargetKind.Pool, poolId, TagSource.Import)
            var applied = 0
            tags.mapNotNull { it.mappedTagId }.distinct().forEach { tagId ->
                val inserted = database.taggings.upsert(
                    Tagging(
                        targetKind = TagTargetKind.Pool,
                        targetId = poolId,
                        tagId = tagId,
                        source = TagSource.Import,
                        review = TagReview.Accepted,
                        createdAt = now,
                    ),
                )
                if (inserted) applied++
            }

            val existingAssetIds = database.pools.membersOf(poolId)
                .mapTo(mutableSetOf()) { it.assetId }
            val imported = mutableListOf<ImportedAsset>()
            hashable.forEach { file ->
                val hash = batch.hashes[file] ?: return@forEach
                val existingAsset = database.assets.findByHash(site, hash)
                val asset = existingAsset ?: Asset(
                    id = IdFactory.random(),
                    contentHash = hash,
                    indexedAt = now,
                    byteSize = file.length(),
                    mediaKind = MediaKind.Image,
                    fileSourceSite = site,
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
                            lastSeenRun = runId,
                        ),
                    )
                }
                if (asset.id !in existingAssetIds) {
                    database.pools.addMember(poolId, asset.id)
                    existingAssetIds += asset.id
                }
                imported += ImportedAsset(assetId = asset.id, file = file, reused = existingAsset != null)
            }

            PoolImportResult(
                poolId = poolId,
                folder = folder,
                assets = imported,
                skipped = skipped,
                tagsApplied = applied,
                elapsedMillis = 0L,
            )
        }
        result.copy(elapsedMillis = clock() - started)
    }

    private fun listFilesInPageOrder(folder: File): List<File> {
        val children = folder.listFiles() ?: return emptyList()
        return children
            .filter { it.isFile && it.extension.lowercase() in GalleryImporter.IMAGE_EXTENSIONS }
            .sortedWith(NATURAL_ORDER)
    }
}

/**
 * e-hentai / exhentai 下载目录 → 来源 Gallery Pool。始终建 Pool，不创建 Work。
 */
class EhentaiPoolImporter(
    private val database: NexusDatabase,
    private val hasher: Hasher,
    private val deviceId: String,
    private val rootId: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    suspend fun import(
        folder: File,
        gallery: EhentaiGallery,
        files: List<File>,
    ): PoolImportResult? = withContext(Dispatchers.IO) {
        if (files.isEmpty() || files.size != gallery.pages.size) return@withContext null
        val batch = hasher.hashAll(files)
        if (batch.errors.isNotEmpty() || batch.hashes.size != files.size) return@withContext null
        val started = clock()
        val now = clock()
        database.inTransaction {
            val site = SITE
            val sourceIdText = gallery.gid.toString()
            val existing = database.pools.findBySource(site, "gallery", sourceIdText)
            val poolId = existing?.id ?: IdFactory.random()
            val title = gallery.title.ifBlank { "e-hentai $sourceIdText" }
            if (existing == null) {
                database.pools.insert(
                    Pool(
                        id = poolId,
                        title = title,
                        kind = PoolKind.Gallery,
                        authority = PoolAuthority.Source,
                        createdAt = gallery.fetchedAt.takeIf { it > 0 } ?: now,
                        sidecarPath = null,
                    ),
                )
            } else if (existing.title != title) {
                database.pools.update(existing.copy(title = title))
            }
            val metadataJson = GallerySidecarV3Migration.normalizeMetadata(
                site,
                EhentaiMetadata.metadataJson(gallery),
                "gallery",
            )?.toString()
            val existingSource = database.pools.sourcesOf(poolId).firstOrNull {
                it.site == site && it.sourceKind == "gallery" && it.sourceId == sourceIdText
            }
            val poolSourceId = existingSource?.id ?: IdFactory.random()
            if (existingSource == null) {
                database.pools.addSource(
                    PoolSourceRecord(
                        id = poolSourceId,
                        poolId = poolId,
                        site = site,
                        sourceKind = "gallery",
                        sourceId = sourceIdText,
                        url = gallery.url,
                        metadataJson = metadataJson,
                        fetchedAt = gallery.fetchedAt.takeIf { it > 0 },
                        createdAt = now,
                    ),
                )
            } else {
                database.pools.updateSource(
                    existingSource.id,
                    gallery.url,
                    metadataJson,
                    gallery.fetchedAt.takeIf { it > 0 } ?: now,
                )
            }
            val tags = gallery.tags
                .distinctBy { it.rawTag }
                .map { tag ->
                    val category = tag.canonicalCategory().wireName
                    val entity = database.tags.resolveOrCreate(tag.rawTag, category)
                    PoolSourceTag(
                        id = IdFactory.random(),
                        poolSourceId = poolSourceId,
                        rawName = tag.rawTag,
                        rawCategory = tag.namespace,
                        translatedName = null,
                        sourceTagId = null,
                        mappedTagId = entity?.id,
                    )
                }
            database.pools.replaceSourceTags(poolSourceId, tags)
            database.taggings.deleteBySource(TagTargetKind.Pool, poolId, TagSource.Import)
            var applied = 0
            tags.mapNotNull { it.mappedTagId }.distinct().forEach { tagId ->
                val inserted = database.taggings.upsert(
                    Tagging(
                        targetKind = TagTargetKind.Pool,
                        targetId = poolId,
                        tagId = tagId,
                        source = TagSource.Import,
                        review = TagReview.Accepted,
                        createdAt = now,
                    ),
                )
                if (inserted) applied++
            }

            val existingAssetIds = database.pools.membersOf(poolId)
                .mapTo(mutableSetOf()) { it.assetId }
            val imported = mutableListOf<ImportedAsset>()
            files.forEach { file ->
                val hash = batch.hashes[file] ?: return@forEach
                val existingAsset = database.assets.findByHash(site, hash)
                val asset = existingAsset ?: Asset(
                    id = IdFactory.random(),
                    contentHash = hash,
                    indexedAt = now,
                    byteSize = file.length(),
                    mediaKind = MediaKind.Image,
                    fileSourceSite = site,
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
                if (asset.id !in existingAssetIds) {
                    database.pools.addMember(poolId, asset.id)
                    existingAssetIds += asset.id
                }
                imported += ImportedAsset(assetId = asset.id, file = file, reused = existingAsset != null)
            }

            PoolImportResult(
                poolId = poolId,
                folder = folder,
                assets = imported,
                skipped = emptyList(),
                tagsApplied = applied,
                elapsedMillis = 0L,
            )
        }.copy(elapsedMillis = clock() - started)
    }

    private companion object {
        const val SITE = "e-hentai"
    }
}
