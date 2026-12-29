package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.ehentai.EhentaiGallery
import io.github.universalprogressions.nexus.ehentai.EhentaiPage
import io.github.universalprogressions.nexus.ehentai.EhentaiPageImage
import io.github.universalprogressions.nexus.ehentai.canonicalCategory
import io.github.universalprogressions.nexus.importer.layout.LibraryOrganizer
import io.github.universalprogressions.nexus.importer.layout.LibraryPath
import io.github.universalprogressions.nexus.importer.layout.LibrarySidecar
import io.github.universalprogressions.nexus.model.Id
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

/** 解析单页 #img + 下载图片字节的来源接口；App 用 EhentaiClient 实现，测试可 fake。 */
interface EhentaiImageSource {
    suspend fun resolvePageImage(page: EhentaiPage): EhentaiPageImage
    suspend fun downloadImage(url: String, destination: File)
}

enum class EhentaiDirectFailure {
    NoPages,
    Resolve,
    Download,
    Import,
    Organize,
    Io,
}

sealed interface EhentaiDirectResult {
    data class Success(
        val workId: Id,
        val target: LibraryPath,
        val pages: Int,
    ) : EhentaiDirectResult

    data class Failure(
        val stage: EhentaiDirectFailure,
        val message: String,
    ) : EhentaiDirectResult
}

/**
 * e-hentai 页面直链下载（第 5 步）：逐页解析 #img → staging → 统一 gallery Work。
 *
 * 这是页面显示图的直链下载；`fullimg` 原图链接需登录，留在后续能力。
 */
class EhentaiGalleryDownloader(
    private val importer: EhentaiGalleryImporter,
    private val organizer: LibraryOrganizer,
    private val source: EhentaiImageSource,
    private val root: File,
    private val stagingRoot: File = File(root, ".nexus-staging"),
    private val newStageId: () -> String = { UUID.randomUUID().toString() },
) {
    suspend fun download(
        gallery: EhentaiGallery,
        onProgress: (downloaded: Int, total: Int) -> Unit = { _, _ -> },
        onStage: (String) -> Unit = {},
        stagingDir: File? = null,
        retainStagingOnFailure: Boolean = false,
    ): EhentaiDirectResult = withContext(Dispatchers.IO) {
        val pages = gallery.pages.sortedBy { it.index }
        if (pages.isEmpty()) {
            return@withContext EhentaiDirectResult.Failure(
                EhentaiDirectFailure.NoPages,
                "e-hentai 没有返回可下载的页面",
            )
        }
        if (!stagingRoot.exists() && !stagingRoot.mkdirs()) {
            return@withContext EhentaiDirectResult.Failure(
                EhentaiDirectFailure.Io,
                "无法创建临时目录 ${stagingRoot.absolutePath}",
            )
        }
        val stage = stagingDir ?: File(stagingRoot, "ehentai-${gallery.gid}-${newStageId()}")
        if (!stage.exists() && !stage.mkdirs()) {
            return@withContext EhentaiDirectResult.Failure(
                EhentaiDirectFailure.Io,
                "无法创建临时目录 ${stage.absolutePath}",
            )
        }

        var workId: Id? = null
        try {
            val files = ArrayList<File>(pages.size)
            for ((index, page) in pages.withIndex()) {
                val destination = File(
                    stage,
                    String.format(Locale.ROOT, "%04d.%s", index + 1, "jpg"),
                )
                // 续用 staging：已完成的页面不再解析/下载。扩展名以第一次成功时
                // 的实际后缀为准（下面找不到时按页面信息重新解析）。
                val existing = stage.listFiles()?.firstOrNull {
                    it.isFile && !it.name.endsWith(".part") &&
                        it.name.startsWith(String.format(Locale.ROOT, "%04d.", index + 1))
                }
                if (existing != null && existing.length() > 0L) {
                    files += existing
                    onProgress(index + 1, pages.size)
                    continue
                }
                val image = try {
                    source.resolvePageImage(page)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@withContext EhentaiDirectResult.Failure(
                        EhentaiDirectFailure.Resolve,
                        "第 ${page.index} 页解析失败：${e.message ?: e.javaClass.simpleName}",
                    )
                }
                val actualDestination = File(stage, "${destination.nameWithoutExtension}.${extensionOf(image.url)}")
                val part = File(stage, "${actualDestination.name}.part")
                try {
                    source.downloadImage(image.url, part)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@withContext EhentaiDirectResult.Failure(
                        EhentaiDirectFailure.Download,
                        "第 ${page.index} 页下载失败：${e.message ?: e.javaClass.simpleName}",
                    )
                }
                if (!part.isFile || part.length() == 0L) {
                    return@withContext EhentaiDirectResult.Failure(
                        EhentaiDirectFailure.Download,
                        "第 ${page.index} 页没有下载到内容",
                    )
                }
                if (!part.renameTo(actualDestination)) {
                    runCatching { part.delete() }
                    return@withContext EhentaiDirectResult.Failure(
                        EhentaiDirectFailure.Io,
                        "无法完成第 ${page.index} 页的落盘",
                    )
                }
                files += actualDestination
                onProgress(index + 1, pages.size)
            }

            onStage("正在导入 ${pages.size} 页…")
            val importedWork = try {
                importer.import(stage, gallery, files)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withContext EhentaiDirectResult.Failure(
                    EhentaiDirectFailure.Import,
                    "导入失败：${e.message ?: e.javaClass.simpleName}",
                )
            }
            if (importedWork == null) {
                return@withContext EhentaiDirectResult.Failure(
                    EhentaiDirectFailure.Import,
                    "导入失败：文件数量或哈希校验不符",
                )
            }
            workId = importedWork

            onStage("正在搬进 gallery…")
            val organize = try {
                organizer.organize(
                    workId = importedWork,
                    root = root,
                    style = LibraryOrganizer.Style(
                        site = LibraryPath.SITE_EHENTAI,
                        workId = gallery.gid.toString(),
                        kind = "gallery",
                        tags = gallery.tags.map { tag ->
                            LibrarySidecar.Tag(
                                name = tag.rawTag,
                                category = tag.canonicalCategory().wireName,
                            )
                        },
                        url = gallery.url,
                    ),
                    deleteSource = true,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withContext EhentaiDirectResult.Failure(
                    EhentaiDirectFailure.Organize,
                    "已导入但整理失败：${e.message ?: e.javaClass.simpleName}",
                )
            }

            when (organize) {
                is LibraryOrganizer.Result.Success -> {
                    runCatching { stage.deleteRecursively() }
                    EhentaiDirectResult.Success(
                        workId = importedWork,
                        target = organize.target,
                        pages = pages.size,
                    )
                }

                is LibraryOrganizer.Result.AlreadyManaged -> EhentaiDirectResult.Failure(
                    EhentaiDirectFailure.Organize,
                    "已导入但目标已经处于托管状态，未重新整理",
                )

                is LibraryOrganizer.Result.PartiallyWritten -> EhentaiDirectResult.Failure(
                    EhentaiDirectFailure.Organize,
                    "已导入但只写入了部分文件，请到存储页重试整理",
                )

                is LibraryOrganizer.Result.Failed -> EhentaiDirectResult.Failure(
                    EhentaiDirectFailure.Organize,
                    "已导入但整理失败：${organize.reason}" +
                        (organize.detail?.let { "（$it）" } ?: ""),
                )
            }
        } finally {
            // 未成功导入时删掉 staging；已经建 Work 后的整理失败保留现场。
            // 统一队列失败/暂停保留 staging，取消/成功后由调用方清理。
            if (!retainStagingOnFailure && workId == null) {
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
