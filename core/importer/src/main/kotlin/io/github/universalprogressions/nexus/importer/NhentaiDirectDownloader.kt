package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.importer.layout.LibraryOrganizer
import io.github.universalprogressions.nexus.importer.layout.LibraryPath
import io.github.universalprogressions.nexus.importer.layout.LibrarySidecar
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.nhentai.NhentaiGallery
import io.github.universalprogressions.nexus.nhentai.NhentaiSidecar
import io.github.universalprogressions.nexus.nhentai.toSidecar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

/** 下载器只关心「把这一页写到这个文件」；App 用 NhentaiClient 实现，测试可 fake。 */
fun interface NhentaiPageFetcher {
    suspend fun fetch(url: String, destination: File)
}

enum class NhentaiDirectFailure {
    NoPages,
    Download,
    Import,
    Organize,
    Io,
}

sealed interface NhentaiDirectResult {
    data class Success(
        val workId: Id,
        val target: LibraryPath,
        val pages: Int,
    ) : NhentaiDirectResult

    data class Failure(
        val stage: NhentaiDirectFailure,
        val message: String,
    ) : NhentaiDirectResult
}

/**
 * nhentai 直接下载（ADR-AND-038 第 3 步）：pages → staging → 统一 gallery Work。
 *
 * 不直接往最终目录写：先在 `/<root>/.nexus-staging/nhentai-<galleryId>-<uuid>/`
 * 下载所有页并写 nhentai 输入 sidecar，确认全部成功后才调用
 * [GalleryImporter] + [LibraryOrganizer] 提交到 `/Nexus/gallery/<workId>/`。
 *
 * 下载/写入阶段失败只删 staging，不创建 Work；已经导入后整理失败则保留 Work
 * 与 staging 现场，交给上层显示错误（不伪装成功）。
 */
class NhentaiDirectDownloader(
    private val importer: GalleryImporter,
    private val organizer: LibraryOrganizer,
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
    ): NhentaiDirectResult = withContext(Dispatchers.IO) {
        val pages = gallery.pages.sortedBy { it.number }
        if (pages.isEmpty()) {
            return@withContext NhentaiDirectResult.Failure(
                NhentaiDirectFailure.NoPages,
                "nhentai 没有返回可下载的页面",
            )
        }
        if (!stagingRoot.exists() && !stagingRoot.mkdirs()) {
            return@withContext NhentaiDirectResult.Failure(
                NhentaiDirectFailure.Io,
                "无法创建临时目录 ${stagingRoot.absolutePath}",
            )
        }
        val stage = stagingDir ?: File(stagingRoot, "nhentai-${gallery.galleryId}-${newStageId()}")
        if (!stage.exists() && !stage.mkdirs()) {
            return@withContext NhentaiDirectResult.Failure(
                NhentaiDirectFailure.Io,
                "无法创建临时目录 ${stage.absolutePath}",
            )
        }

        var imported: ImportResult? = null
        try {
            for ((index, page) in pages.withIndex()) {
                val destination = File(
                    stage,
                    String.format(Locale.ROOT, "%04d.%s", index + 1, extensionOf(page.url)),
                )
                // 失败/暂停后继续任务时，已完成页面直接复用。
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
                    return@withContext NhentaiDirectResult.Failure(
                        NhentaiDirectFailure.Download,
                        "第 ${index + 1} 页下载失败：${e.message ?: e.javaClass.simpleName}",
                    )
                }
                if (!part.isFile || part.length() == 0L) {
                    return@withContext NhentaiDirectResult.Failure(
                        NhentaiDirectFailure.Download,
                        "第 ${index + 1} 页没有下载到内容",
                    )
                }
                if (!part.renameTo(destination)) {
                    runCatching { part.delete() }
                    return@withContext NhentaiDirectResult.Failure(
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
                return@withContext NhentaiDirectResult.Failure(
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
                return@withContext NhentaiDirectResult.Failure(
                    NhentaiDirectFailure.Import,
                    "导入失败：${e.message ?: e.javaClass.simpleName}",
                )
            }
            imported = importResult
            if (importResult.importedCount != pages.size || importResult.skipped.isNotEmpty()) {
                return@withContext NhentaiDirectResult.Failure(
                    NhentaiDirectFailure.Import,
                    "导入不完整：${importResult.importedCount}/${pages.size} 页，" +
                        "跳过 ${importResult.skipped.size} 个文件",
                )
            }

            onStage("正在搬进 gallery…")
            val organize = try {
                organizer.organize(
                    workId = importResult.workId,
                    root = root,
                    style = LibraryOrganizer.Style(
                        site = LibraryPath.SITE_NHENTAI,
                        workId = gallery.galleryId.toString(),
                        kind = "gallery",
                        tags = gallery.tags.map { tag ->
                            LibrarySidecar.Tag(tag.name, tag.category.wireName)
                        },
                        url = gallery.canonicalUrl,
                    ),
                    deleteSource = true,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withContext NhentaiDirectResult.Failure(
                    NhentaiDirectFailure.Organize,
                    "已导入但整理失败：${e.message ?: e.javaClass.simpleName}",
                )
            }

            when (organize) {
                is LibraryOrganizer.Result.Success -> {
                    runCatching { stage.deleteRecursively() }
                    NhentaiDirectResult.Success(
                        workId = importResult.workId,
                        target = organize.target,
                        pages = pages.size,
                    )
                }

                is LibraryOrganizer.Result.AlreadyManaged -> NhentaiDirectResult.Failure(
                    NhentaiDirectFailure.Organize,
                    "已导入但目标已经处于托管状态，未重新整理",
                )

                is LibraryOrganizer.Result.PartiallyWritten -> NhentaiDirectResult.Failure(
                    NhentaiDirectFailure.Organize,
                    "已导入但只写入了部分文件，请到存储页重试整理",
                )

                is LibraryOrganizer.Result.Failed -> NhentaiDirectResult.Failure(
                    NhentaiDirectFailure.Organize,
                    "已导入但整理失败：${organize.reason}" +
                        (organize.detail?.let { "（$it）" } ?: ""),
                )
            }
        } finally {
            // 只有还没开始导入时才删除 staging；导入后失败保留现场用于重试排查。
            // 统一队列要求失败/暂停保留 staging；retainStagingOnFailure=true 时
            // 由调用方在“确认取消”或成功后清理。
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
