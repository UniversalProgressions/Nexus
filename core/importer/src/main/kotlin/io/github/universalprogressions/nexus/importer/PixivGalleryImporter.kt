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
import io.github.universalprogressions.nexus.model.Tag
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.TaggingOrigin
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkAssetRole
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkLayout
import io.github.universalprogressions.nexus.model.WorkSourceRecord
import io.github.universalprogressions.nexus.pixiv.PixivIllust
import java.io.File

data class PixivImportOutcome(
    val workId: Id,
    val createdWork: Boolean,
    val newFiles: List<File>,
    val uniqueContentCount: Int,
    val duplicatePageCount: Int,
)

/**
 * Pixiv illust 的数据库入库。文件系统提交由调用方在成功后通过 Organizer / 更新服务
 * 完成；这里只做事务内的 Work、Asset、Location、来源、来源标签和 canonical 投影。
 *
 * 同一 illust 重复调用不会建第二个 Work；已存在的 Asset hash 不会重复成为成员。
 * `mappedTags` 的键是本次尝试解析的原始标签（value=null 表示多候选/无匹配），
 * 不存在该键时保留旧的 mapped_tag_id（例如本次映射服务网络失败）。
 */
class PixivGalleryImporter(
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
    ): PixivImportOutcome? {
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
            val existingSource = database.works.findSource("pixiv", "illust", illust.id.toString())
            val workId = existingSource?.workId ?: IdFactory.random()
            val created = existingSource == null
            if (created) {
                database.works.insert(
                    Work(
                        id = workId,
                        title = illust.title.ifBlank { "Pixiv ${illust.id}" },
                        kind = WorkKind.Sequence,
                        createdAt = now,
                        source = null,
                        layout = WorkLayout.Folder,
                        folderPath = files.first().parentFile?.absolutePath,
                        sidecarPath = null,
                    ),
                )
            }

            upsertSourceAndTags(workId, illust, mappedTags, now)

            val existingAssetIds = database.works.members(workId)
                .mapTo(mutableSetOf()) { it.assetId }
            var nextPosition = (database.works.members(workId)
                .filter { it.role == WorkAssetRole.Page }
                .maxOfOrNull { it.position } ?: -1) + 1
            val newFiles = mutableListOf<File>()

            for ((file, hash) in uniqueFiles) {
                val asset = database.assets.findByHash("pixiv", hash) ?: run {
                    val createdAsset = Asset(
                        id = IdFactory.random(),
                        contentHash = hash,
                        indexedAt = now,
                        byteSize = file.length(),
                        mediaKind = MediaKind.Image,
                        fileSourceSite = "pixiv",
                    )
                    database.assets.insert(createdAsset)
                    createdAsset
                }
                if (asset.id in existingAssetIds) continue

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
                database.works.addAsset(
                    workId = workId,
                    assetId = asset.id,
                    role = WorkAssetRole.Page,
                    position = nextPosition++,
                )
                existingAssetIds += asset.id
                newFiles += file
            }

            PixivImportOutcome(
                workId = workId,
                createdWork = created,
                newFiles = newFiles,
                uniqueContentCount = uniqueFiles.size,
                duplicatePageCount = duplicates,
            )
        }
    }

    /**
     * 只刷新 metadata 与来源标签，不下载、不新增或删除图片；用于更新锚点未变化
     * 的“检查更新”。Work 不存在时返回 null。
     */
    suspend fun updateMetadata(
        illust: PixivIllust,
        mappedTags: Map<String, Tag?> = emptyMap(),
    ): Id? {
        val now = clock()
        return database.inTransaction {
            val existing = database.works.findSource("pixiv", "illust", illust.id.toString())
                ?: return@inTransaction null
            upsertSourceAndTags(existing.workId, illust, mappedTags, now)
            existing.workId
        }
    }

    private fun upsertSourceAndTags(
        workId: Id,
        illust: PixivIllust,
        mappedTags: Map<String, Tag?>,
        now: Long,
    ): WorkSourceRecord {
        val metadataJson = illust.toMetadataJson().toString()
        val url = "https://www.pixiv.net/artworks/${illust.id}"
        val source = database.works.addSource(
            workId = workId,
            site = "pixiv",
            sourceKind = "illust",
            sourceId = illust.id.toString(),
            url = url,
            metadataJson = metadataJson,
            fetchedAt = now,
            createdAt = now,
        )
        database.works.updateSourceMetadata(source.id, url, metadataJson, now)

        val previousTags = database.works.sourceTags(source.id).associateBy { it.rawName }
        illust.tags.forEach { tag ->
            val mapped = if (tag.name in mappedTags) {
                mappedTags[tag.name]
            } else {
                previousTags[tag.name]?.mappedTagId?.let(database.tags::findById)
            }
            database.works.addSourceTag(
                workSourceId = source.id,
                tagId = mapped?.id,
                rawName = tag.name,
                rawCategory = null,
                translatedName = tag.translatedName,
            )
            if (mapped != null) {
                database.taggings.upsert(
                    Tagging(
                        TagTargetKind.Work,
                        workId,
                        mapped.id,
                        TagSource.Import,
                        TagReview.Accepted,
                        now,
                    ),
                )
                database.taggings.addOrigin(
                    TaggingOrigin(
                        TagTargetKind.Work,
                        workId,
                        mapped.id,
                        TagSource.Import,
                        source.id,
                    ),
                )
            }
        }
        return source
    }
}
