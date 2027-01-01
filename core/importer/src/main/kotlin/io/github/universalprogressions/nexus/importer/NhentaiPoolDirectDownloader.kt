package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.importer.layout.LibraryPath
import io.github.universalprogressions.nexus.importer.layout.PoolGalleryOrganizer
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.nhentai.NhentaiGallery
import io.github.universalprogressions.nexus.nhentai.NhentaiSidecar
import io.github.universalprogressions.nexus.nhentai.toSidecar
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface NhentaiPoolDirectResult {
    data class Success(
        val poolId: Id,
        val target: LibraryPath,
        val pages: Int,
    ) : NhentaiPoolDirectResult

    data class Failure(
        val stage: NhentaiDirectFailure,
        val message: String,
    ) : NhentaiPoolDirectResult
}

/**
 * nhentai 直接下载的 Pool 原生管线：staging 下载 → 写来源 Gallery Pool →
 * `PoolGalleryOrganizer` 整理到 `gallery/<uuid>/` 并写 `.nexus-pool.json`。
 */
class NhentaiPoolDirectDownloader(
    private val importer: NhentaiPoolImporter,
    private val organizer: PoolGalleryOrganizer,
    private val fetcher: NhentaiPageFetcher,
    private val root: File,
    private val stagingRoot: File = File(root, ".nexus-staging"),
    private val newStageId: () -> String = { UUID.randomUUID().toString() },
) {

    suspend fun download(
        gallery: NhentaiGallery,
        onProgress: (downloaded: Int, total: Int) -> Unit = { _, _ -> },
        onStage: (String) -> Unit = {},
        stagingDir: File? = null,
        retainStagingOnFailure: Boolean = false,
    ): NhentaiPoolDirectResult = withContext(Dispatchers.IO) {
        val pages = gallery.pages.sortedBy { it.number }
        if (pages.isEmpty()) {
            return@withContext NhentaiPoolDirectResult.Failure(
                NhentaiDirectFailure.NoPages,
                "nhentai 没有返回可下载的页面",
            )
        }
        if (!stagingRoot.exists() && !stagingRoot.mkdirs()) {
            return@withContext NhentaiPoolDirectResult.Failure(
                NhentaiDirectFailure.Io,
                "无法创建临时目录 ${stagingRoot.absolutePath}",
            )
        }
        val stage = stagingDir ?: File(stagingRoot, "nhentai-${gallery.galleryId}-${newStageId()}")
        if (!stage.exists() && !stage.mkdirs()) {
            return@withContext NhentaiPoolDirectResult.Failure(
                NhentaiDirectFailure.Io,
                "无法创建临时目录 ${stage.absolutePath}",
            )
        }

        var imported: PoolImportResult? = null
        try {
            for ((index, page) in pages.withIndex()) {
                val destination = File(
                    stage,
                    String.format(Locale.ROOT, "%04d.%s", index + 1, extensionOf(page.url)),
                )
                if (destination.isFile && destination.length() > 0L) {
                    onProgress(index + 1, pages.size)
                    continue
                }
                val part = File(stage, "${destination.name}.part")
                try {
                    fetcher.fetch(page.url, part)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@withContext NhentaiPoolDirectResult.Failure(
                        NhentaiDirectFailure.Download,
                        "第 ${index + 1} 页下载失败：${e.message ?: e.javaClass.simpleName}",
                    )
                }
                if (!part.isFile || part.length() == 0L) {
                    return@withContext NhentaiPoolDirectResult.Failure(
                        NhentaiDirectFailure.Download,
                        "第 ${index + 1} 页没有下载到内容",
                    )
                }
                if (!part.renameTo(destination)) {
                    runCatching { part.delete() }
                    return@withContext NhentaiPoolDirectResult.Failure(
                        NhentaiDirectFailure.Io,
                        "无法完成第 ${index + 1} 页的落盘",
                    )
                }
                onProgress(index + 1, pages.size)
            }

            val sidecar = gallery.toSidecar()
            val sidecarFile = File(stage, NhentaiSidecar.FILE_NAME)
            try {
                sidecarFile.writeText(NhentaiSidecar.encode(sidecar))
            } catch (e: Exception) {
                return@withContext NhentaiPoolDirectResult.Failure(
                    NhentaiDirectFailure.Io,
                    "写入临时元数据失败：${e.message}",
                )
            }

            onStage("正在导入 ${pages.size} 页…")
            val importResult = try {
                importer.import(stage, sidecar, sidecarFile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withContext NhentaiPoolDirectResult.Failure(
                    NhentaiDirectFailure.Import,
                    "导入失败：${e.message ?: e.javaClass.simpleName}",
                )
            }
            imported = importResult
            if (importResult.importedCount != pages.size || importResult.skipped.isNotEmpty()) {
                return@withContext NhentaiPoolDirectResult.Failure(
                    NhentaiDirectFailure.Import,
                    "导入不完整：${importResult.importedCount}/${pages.size} 页，" +
                        "跳过 ${importResult.skipped.size} 个文件",
                )
            }

            onStage("正在搬进 gallery…")
            val organize = try {
                organizer.organize(
                    poolId = importResult.poolId,
                    root = root,
                    deleteSource = true,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withContext NhentaiPoolDirectResult.Failure(
                    NhentaiDirectFailure.Organize,
                    "已导入但整理失败：${e.message ?: e.javaClass.simpleName}",
                )
            }
            runCatching { stage.deleteRecursively() }
            NhentaiPoolDirectResult.Success(
                poolId = importResult.poolId,
                target = organize.target,
                pages = pages.size,
            )
        } finally {
            if (!retainStagingOnFailure && imported == null) {
                runCatching { stage.deleteRecursively() }
            }
        }
    }

    private fun extensionOf(url: String): String {
        val path = url.substringBefore('?').substringBefore('#')
        val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return if (ext.isNotEmpty() && ext.length <= 5 && ext.all { it.isLetterOrDigit() }) ext else "jpg"
    }
}
