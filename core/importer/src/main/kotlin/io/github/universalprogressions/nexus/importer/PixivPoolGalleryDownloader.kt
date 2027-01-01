package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.importer.layout.PoolGalleryOrganizer
import io.github.universalprogressions.nexus.importer.layout.PoolSidecarV4Writer
import io.github.universalprogressions.nexus.pixiv.PixivDownloadResult
import io.github.universalprogressions.nexus.pixiv.PixivIllust
import io.github.universalprogressions.nexus.pixiv.PixivIllustPage
import io.github.universalprogressions.nexus.pixiv.PixivPageDownloader
import io.github.universalprogressions.nexus.pixiv.PixivUpdatePolicy
import io.github.universalprogressions.nexus.model.Tag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * 多页 Pixiv 新导入：下载全部页面到 staging → 写 Pool/Asset → 整理进 gallery 目录。
 */
class PixivPoolGalleryDownloader(
    private val importer: PixivPoolImporter,
    private val organizer: PoolGalleryOrganizer,
    private val pageDownloader: PixivPageDownloader,
    private val root: File,
    private val stagingRoot: File = File(root, ".nexus-staging"),
    private val newStageId: () -> String = { UUID.randomUUID().toString() },
) {

    suspend fun download(
        illust: PixivIllust,
        pages: List<PixivIllustPage>,
        mappedTags: Map<String, Tag?> = emptyMap(),
        stagingDir: File? = null,
        onProgress: (downloaded: Int, total: Int) -> Unit = { _, _ -> },
        onStage: (String) -> Unit = {},
    ): PixivGalleryResult = withContext(Dispatchers.IO) {
        if (pages.isEmpty()) {
            return@withContext PixivGalleryResult.Failure("Pixiv 没有可下载的页面")
        }
        val stage = stagingDir ?: File(stagingRoot, "pixiv-${illust.id}-${newStageId()}")
        val download = pageDownloader.download(
            illust = illust,
            pages = pages,
            stagingDir = stage,
            stagingRoot = stagingRoot,
            onProgress = onProgress,
        )
        val downloaded = when (download) {
            is PixivDownloadResult.Failure -> return@withContext PixivGalleryResult.Failure(download.message)
            is PixivDownloadResult.Success -> download.pages
        }
        val files = downloaded.map { it.file }
        onStage("正在导入 ${files.size} 页…")
        val imported = try {
            importer.import(illust, files, mappedTags)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            return@withContext PixivGalleryResult.Failure(
                "导入失败：${error.message ?: error.javaClass.simpleName}",
            )
        } ?: return@withContext PixivGalleryResult.Failure("导入失败：文件为空或哈希校验不符")

        onStage("正在整理到 gallery…")
        try {
            organizer.organize(imported.poolId, root)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            return@withContext PixivGalleryResult.Failure(
                "已导入但整理失败：${error.message ?: error.javaClass.simpleName}",
            )
        }
        cleanupStage(stage)
        PixivGalleryResult.Downloaded(
            workId = imported.poolId,
            newFiles = imported.newFiles.size,
            uniqueContentCount = imported.uniqueContentCount,
            duplicatePageCount = imported.duplicatePageCount,
            metadataOnly = false,
        )
    }

    private fun cleanupStage(stage: File) {
        val stageCanonical = runCatching { stage.canonicalFile }.getOrNull() ?: return
        val rootCanonical = runCatching { stagingRoot.canonicalFile }.getOrNull() ?: return
        if (stageCanonical.parentFile == rootCanonical) {
            runCatching { stageCanonical.deleteRecursively() }
        }
    }
}

/**
 * 多页 Pixiv Pool 的检查更新：锚点不变只刷新 Pool 来源层和 `.nexus-pool.json`；
 * 锚点变化时下载全部当前页，按 SHA-256 只追加尚未成为 Pool 成员的 Asset。
 */
class PixivPoolWorkUpdater(
    private val database: NexusDatabase,
    private val importer: PixivPoolImporter,
    private val pageDownloader: PixivPageDownloader,
    private val organizer: PoolGalleryOrganizer,
    private val root: File,
    private val stagingRoot: File = File(root, ".nexus-staging"),
    private val newStageId: () -> String = { UUID.randomUUID().toString() },
) {

    suspend fun update(
        illust: PixivIllust,
        pages: List<PixivIllustPage>,
        mappedTags: Map<String, Tag?> = emptyMap(),
        forceFullCheck: Boolean = false,
        stagingDir: File? = null,
        onProgress: (downloaded: Int, total: Int) -> Unit = { _, _ -> },
        onStage: (String) -> Unit = {},
    ): PixivGalleryResult = withContext(Dispatchers.IO) {
        val pool = database.pools.findBySource("pixiv", "illust", illust.id.toString())
            ?: return@withContext PixivGalleryResult.Failure("本地没有这个 Pixiv 作品，无法检查更新")
        val source = database.pools.sourcesOf(pool.id).firstOrNull {
            it.site == "pixiv" && it.sourceKind == "illust" && it.sourceId == illust.id.toString()
        }
        val previousAnchor = PixivUpdatePolicy.parseAnchor(source?.metadataJson)
        if (!PixivUpdatePolicy.needsFullCheck(previousAnchor, illust, forceFullCheck)) {
            onStage("锚点未变化，只更新 metadata…")
            val refreshed = try {
                importer.updateMetadata(illust, mappedTags)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                return@withContext PixivGalleryResult.Failure(
                    "metadata 更新失败：${error.message ?: error.javaClass.simpleName}",
                )
            } ?: return@withContext PixivGalleryResult.Failure("本地 Pool 来源记录已不存在")
            try {
                PoolSidecarV4Writer(database).write(refreshed, root)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                return@withContext PixivGalleryResult.Failure(
                    "metadata 已更新，但 Pool sidecar 写入失败：${error.message ?: error.javaClass.simpleName}",
                )
            }
            return@withContext PixivGalleryResult.Downloaded(
                workId = refreshed,
                newFiles = 0,
                uniqueContentCount = 0,
                duplicatePageCount = 0,
                metadataOnly = true,
            )
        }

        if (pages.isEmpty()) {
            return@withContext PixivGalleryResult.Failure("Pixiv 没有可核对的页面")
        }
        val stage = stagingDir ?: File(stagingRoot, "pixiv-${illust.id}-${newStageId()}")
        onStage("锚点已变化，下载当前全部页面…")
        val download = pageDownloader.download(
            illust = illust,
            pages = pages,
            stagingDir = stage,
            stagingRoot = stagingRoot,
            onProgress = onProgress,
        )
        val downloaded = when (download) {
            is PixivDownloadResult.Failure -> return@withContext PixivGalleryResult.Failure(download.message)
            is PixivDownloadResult.Success -> download.pages
        }
        val files = downloaded.map { it.file }
        onStage("正在核对 ${files.size} 页内容…")
        val imported = try {
            importer.import(illust, files, mappedTags)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            return@withContext PixivGalleryResult.Failure(
                "入库失败：${error.message ?: error.javaClass.simpleName}",
            )
        } ?: return@withContext PixivGalleryResult.Failure("入库失败：文件为空或哈希校验不符")

        onStage("正在提交新增图片…")
        try {
            organizer.organize(imported.poolId, root)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            return@withContext PixivGalleryResult.Failure(
                "提交失败：${error.message ?: error.javaClass.simpleName}",
            )
        }
        cleanupStage(stage)
        PixivGalleryResult.Downloaded(
            workId = imported.poolId,
            newFiles = imported.newFiles.size,
            uniqueContentCount = imported.uniqueContentCount,
            duplicatePageCount = imported.duplicatePageCount,
            metadataOnly = false,
        )
    }

    private fun cleanupStage(stage: File) {
        val stageCanonical = runCatching { stage.canonicalFile }.getOrNull() ?: return
        val rootCanonical = runCatching { stagingRoot.canonicalFile }.getOrNull() ?: return
        if (stageCanonical.parentFile == rootCanonical) {
            runCatching { stageCanonical.deleteRecursively() }
        }
    }
}
