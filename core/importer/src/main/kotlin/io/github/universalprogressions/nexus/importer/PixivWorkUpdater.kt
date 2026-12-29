package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.importer.layout.GalleryWorkCommitter
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.Tag
import io.github.universalprogressions.nexus.pixiv.PixivDownloadResult
import io.github.universalprogressions.nexus.pixiv.PixivIllust
import io.github.universalprogressions.nexus.pixiv.PixivIllustPage
import io.github.universalprogressions.nexus.pixiv.PixivPageDownloader
import io.github.universalprogressions.nexus.pixiv.PixivUpdatePolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * 已导入 Pixiv illust 的手动“检查更新”。
 *
 * 锚点不变只刷新 metadata 与 sidecar；锚点变化/缺失/强制核对时下载当前全部页，
 * 按 SHA-256 只追加尚未出现的内容，不删除旧图。是否更新永远不依赖
 * `page_count == 本地文件数`。
 */
class PixivWorkUpdater(
    private val database: NexusDatabase,
    private val importer: PixivGalleryImporter,
    private val pageDownloader: PixivPageDownloader,
    private val committer: GalleryWorkCommitter,
    private val stagingRoot: File,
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
        val source = database.works.findSource("pixiv", "illust", illust.id.toString())
            ?: return@withContext PixivGalleryResult.Failure("本地没有这个 Pixiv 作品，无法检查更新")
        val workId = source.workId
        val previousAnchor = PixivUpdatePolicy.parseAnchor(source.metadataJson)

        if (!PixivUpdatePolicy.needsFullCheck(previousAnchor, illust, forceFullCheck)) {
            onStage("锚点未变化，只更新 metadata…")
            val refreshed = try {
                importer.updateMetadata(illust, mappedTags)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                return@withContext PixivGalleryResult.Failure(
                    "metadata 更新失败：${e.message ?: e.javaClass.simpleName}",
                )
            } ?: return@withContext PixivGalleryResult.Failure("本地作品来源记录已不存在")
            return@withContext commitResult(
                workId = refreshed,
                stage = null,
                metadataOnly = true,
                uniqueContentCount = 0,
                duplicatePageCount = 0,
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
        } catch (e: Exception) {
            return@withContext PixivGalleryResult.Failure(
                "入库失败：${e.message ?: e.javaClass.simpleName}",
            )
        } ?: return@withContext PixivGalleryResult.Failure("入库失败：文件为空或哈希校验不符")

        onStage("正在提交新增图片…")
        commitResult(
            workId = imported.workId,
            stage = stage,
            metadataOnly = false,
            uniqueContentCount = imported.uniqueContentCount,
            duplicatePageCount = imported.duplicatePageCount,
        )
    }

    private suspend fun commitResult(
        workId: Id,
        stage: File?,
        metadataOnly: Boolean,
        uniqueContentCount: Int,
        duplicatePageCount: Int,
    ): PixivGalleryResult {
        val committed = try {
            committer.commit(workId)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            return PixivGalleryResult.Failure(
                "提交失败：${e.message ?: e.javaClass.simpleName}",
            )
        }
        return when (committed) {
            is GalleryWorkCommitter.Result.Failure -> PixivGalleryResult.Failure(committed.message)
            is GalleryWorkCommitter.Result.Success -> {
                if (stage != null) cleanupStage(stage)
                PixivGalleryResult.Downloaded(
                    workId = workId,
                    newFiles = committed.committedFiles,
                    uniqueContentCount = uniqueContentCount,
                    duplicatePageCount = duplicatePageCount,
                    metadataOnly = metadataOnly,
                )
            }
        }
    }

    private fun cleanupStage(stage: File) {
        val stageCanonical = runCatching { stage.canonicalFile }.getOrNull() ?: return
        val rootCanonical = runCatching { stagingRoot.canonicalFile }.getOrNull() ?: return
        if (stageCanonical.parentFile == rootCanonical) {
            runCatching { stageCanonical.deleteRecursively() }
        }
    }
}
