package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.database.ExternalRef
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.database.WorkSourceMetadataService
import io.github.universalprogressions.nexus.ehentai.EhentaiGallery
import io.github.universalprogressions.nexus.hashing.Hasher
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.MediaKind
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkAssetRole
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkLayout
import io.github.universalprogressions.nexus.model.WorkSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * e-hentai 页面直链下载的入库器（第 5 步）。
 *
 * 输入已经按页序下载好的 staging 文件与 [EhentaiGallery]。资产按
 * `(file_source_site="e-hentai", sha256)` 只在来源内复用；Work 绑定
 * e-hentai/gallery/gid，tags 通过 WorkSourceMetadataService 写 work_source_tag + tagging。
 * 不负责移动到最终 gallery —— 那是 EhentaiGalleryDownloader 调 Organizer 的事。
 */
class EhentaiGalleryImporter(
    private val database: NexusDatabase,
    private val hasher: Hasher,
    private val deviceId: String,
    private val rootId: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** 失败（文件数量不符/哈希失败）返回 null；调用方负责报告并清理 staging。 */
    suspend fun import(
        folder: File,
        gallery: EhentaiGallery,
        files: List<File>,
    ): Id? = withContext(Dispatchers.IO) {
        if (files.isEmpty() || files.size != gallery.pages.size) return@withContext null
        val batch = hasher.hashAll(files)
        if (batch.errors.isNotEmpty() || batch.hashes.size != files.size) return@withContext null
        val now = clock()
        val workId = IdFactory.random()
        database.inTransaction {
            database.works.insert(
                Work(
                    id = workId,
                    title = gallery.title,
                    kind = WorkKind.Sequence,
                    createdAt = gallery.fetchedAt.takeIf { it > 0 } ?: now,
                    source = WorkSource(site = "e-hentai", post = gallery.gid.toString()),
                    layout = WorkLayout.Folder,
                    folderPath = folder.absolutePath,
                    sidecarPath = null,
                ),
            )
            var firstAssetId: Id? = null
            files.forEachIndexed { index, file ->
                val hash = batch.hashes.getValue(file)
                val existing = database.assets.findByHash("e-hentai", hash)
                val assetId = existing?.id ?: run {
                    val asset = Asset(
                        id = IdFactory.random(),
                        contentHash = hash,
                        indexedAt = now,
                        byteSize = file.length(),
                        mediaKind = MediaKind.Image,
                        fileSourceSite = "e-hentai",
                    )
                    database.assets.insert(asset)
                    asset.id
                }
                if (firstAssetId == null) firstAssetId = assetId
                if (database.assets.findLocation(deviceId, file.absolutePath) == null) {
                    val hasPrimary = existing != null &&
                        database.assets.locationsOf(assetId).any { it.isPrimary }
                    database.assets.insertLocation(
                        AssetLocation(
                            id = IdFactory.random(),
                            assetId = assetId,
                            deviceId = deviceId,
                            path = file.absolutePath,
                            rootId = rootId,
                            size = file.length(),
                            mtimeSeconds = file.lastModified() / 1000L,
                            kind = LocationKind.Original,
                            isPrimary = !hasPrimary,
                            isMissing = false,
                            lastSeenRun = 0L,
                        ),
                    )
                }
                database.works.addAsset(workId, assetId, WorkAssetRole.Page, position = index)
            }
            firstAssetId?.let { assetId ->
                database.externalRefs.upsert(
                    ExternalRef(
                        site = "e-hentai",
                        post = gallery.gid.toString(),
                        page = 0,
                        assetId = assetId,
                        url = gallery.url,
                        payload = EhentaiMetadata.metadataJson(gallery),
                        createdAt = now,
                    ),
                )
            }
        }
        // WorkRepository.insert 已按 legacy source 自动生成 work_source(gallery/gid)；
        // attach 更新 metadata 并写每来源标签与 tagging 投影。
        WorkSourceMetadataService(database).attach(
            workId = workId,
            source = EhentaiMetadata.sourceInput(gallery),
            tags = EhentaiMetadata.tagInputs(gallery),
            now = now,
        )
        workId
    }
}
