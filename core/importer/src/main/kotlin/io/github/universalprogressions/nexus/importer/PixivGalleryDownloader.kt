package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.importer.layout.LibraryOrganizer
import io.github.universalprogressions.nexus.importer.layout.LibraryPath
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.Tag
import io.github.universalprogressions.nexus.pixiv.PixivDownloadResult
import io.github.universalprogressions.nexus.pixiv.PixivIllust
import io.github.universalprogressions.nexus.pixiv.PixivIllustPage
import io.github.universalprogressions.nexus.pixiv.PixivPageDownloader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

sealed interface PixivGalleryResult {
    data class Downloaded(
        val workId: Id,
        /** 本次提交到 gallery 的新增成员数（metadata-only 更新为 0）。 */
        val newFiles: Int,
        /** 本次下载的页里不同内容哈希数。 */
        val uniqueContentCount: Int,
        /** 本次下载的页里被折叠掉的重复内容页数。 */
        val duplicatePageCount: Int,
        val metadataOnly: Boolean,
    ) : PixivGalleryResult

    data class Failure(val message: String) : PixivGalleryResult
}

/**
 * 新 Pixiv illust 的一次性下载：页级原始图 → staging → 入库 → 整理进 gallery。
 *
 * 任何一页失败都不会调用 importer，因此不会创建 Work；已完成的 staging 页面保留，
 * 手动重试直接续用。只有全部页成功、整理完成后才清理本次 staging 目录。
 * 用户取消时由统一队列清理 staging。
 */
class PixivGalleryDownloader(
    private val importer: PixivGalleryImporter,
    private val organizer: LibraryOrganizer,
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
        } catch (e: Exception) {
            return@withContext PixivGalleryResult.Failure(
                "导入失败：${e.message ?: e.javaClass.simpleName}",
            )
        } ?: return@withContext PixivGalleryResult.Failure("导入失败：文件为空或哈希校验不符")

        onStage("正在整理到 gallery…")
        val organized = try {
            organizer.organize(
                workId = imported.workId,
                root = root,
                style = LibraryOrganizer.Style(
                    site = LibraryPath.SITE_PIXIV,
                    workId = illust.id.toString(),
                    kind = "illust",
                    url = "https://www.pixiv.net/artworks/${illust.id}",
                    preserveMemberOrder = true,
                ),
                deleteSource = true,
            )
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            return@withContext PixivGalleryResult.Failure(
                "已导入但整理失败：${e.message ?: e.javaClass.simpleName}",
            )
        }

        val result = PixivGalleryResult.Downloaded(
            workId = imported.workId,
            newFiles = imported.newFiles.size,
            uniqueContentCount = imported.uniqueContentCount,
            duplicatePageCount = imported.duplicatePageCount,
            metadataOnly = false,
        )
        when (organized) {
            is LibraryOrganizer.Result.Success -> {
                cleanupStage(stage)
                result
            }

            // 重试时 Work 已经托管，内容也已在库里：视为成功，避免重复建库。
            is LibraryOrganizer.Result.AlreadyManaged -> {
                cleanupStage(stage)
                result
            }

            is LibraryOrganizer.Result.PartiallyWritten ->
                PixivGalleryResult.Failure("已导入但只写入了部分文件，请重试")

            is LibraryOrganizer.Result.Failed ->
                PixivGalleryResult.Failure(
                    "整理失败：${organized.reason}" +
                        (organized.detail?.let { "（$it）" } ?: ""),
                )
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
