package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.ehentai.EhentaiGallery
import io.github.universalprogressions.nexus.importer.layout.LibraryPath
import io.github.universalprogressions.nexus.importer.layout.PoolGalleryOrganizer
import io.github.universalprogressions.nexus.model.Id
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface EhentaiPoolDirectResult {
    data class Success(
        val poolId: Id,
        val target: LibraryPath,
        val pages: Int,
    ) : EhentaiPoolDirectResult

    data class Failure(
        val stage: EhentaiDirectFailure,
        val message: String,
    ) : EhentaiPoolDirectResult
}

/**
 * e-hentai / exhentai 直接下载的 Pool 原生管线：staging 页面 → 来源 Gallery Pool →
 * PoolGalleryOrganizer 整理与 `.nexus-pool.json`。
 */
class EhentaiPoolGalleryDownloader(
    private val importer: EhentaiPoolImporter,
    private val organizer: PoolGalleryOrganizer,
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
    ): EhentaiPoolDirectResult = withContext(Dispatchers.IO) {
        val pages = gallery.pages.sortedBy { it.index }
        if (pages.isEmpty()) {
            return@withContext EhentaiPoolDirectResult.Failure(
                EhentaiDirectFailure.NoPages,
                "e-hentai 没有返回可下载的页面",
            )
        }
        if (!stagingRoot.exists() && !stagingRoot.mkdirs()) {
            return@withContext EhentaiPoolDirectResult.Failure(
                EhentaiDirectFailure.Io,
                "无法创建临时目录 ${stagingRoot.absolutePath}",
            )
        }
        val stage = stagingDir ?: File(stagingRoot, "ehentai-${gallery.gid}-${newStageId()}")
        if (!stage.exists() && !stage.mkdirs()) {
            return@withContext EhentaiPoolDirectResult.Failure(
                EhentaiDirectFailure.Io,
                "无法创建临时目录 ${stage.absolutePath}",
            )
        }

        var importedPool: Id? = null
        try {
            val files = ArrayList<File>(pages.size)
            for ((index, page) in pages.withIndex()) {
                val destination = File(
                    stage,
                    String.format(Locale.ROOT, "%04d.%s", index + 1, "jpg"),
                )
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
                    return@withContext EhentaiPoolDirectResult.Failure(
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
                    return@withContext EhentaiPoolDirectResult.Failure(
                        EhentaiDirectFailure.Download,
                        "第 ${page.index} 页下载失败：${e.message ?: e.javaClass.simpleName}",
                    )
                }
                if (!part.isFile || part.length() == 0L) {
                    return@withContext EhentaiPoolDirectResult.Failure(
                        EhentaiDirectFailure.Download,
                        "第 ${page.index} 页没有下载到内容",
                    )
                }
                if (!part.renameTo(actualDestination)) {
                    runCatching { part.delete() }
                    return@withContext EhentaiPoolDirectResult.Failure(
                        EhentaiDirectFailure.Io,
                        "无法完成第 ${page.index} 页的落盘",
                    )
                }
                files += actualDestination
                onProgress(index + 1, pages.size)
            }

            onStage("正在导入 ${pages.size} 页…")
            val imported = try {
                importer.import(stage, gallery, files)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withContext EhentaiPoolDirectResult.Failure(
                    EhentaiDirectFailure.Import,
                    "导入失败：${e.message ?: e.javaClass.simpleName}",
                )
            }
            if (imported == null) {
                return@withContext EhentaiPoolDirectResult.Failure(
                    EhentaiDirectFailure.Import,
                    "导入失败：文件数量或哈希校验不符",
                )
            }
            importedPool = imported.poolId

            onStage("正在搬进 gallery…")
            val organize = try {
                organizer.organize(
                    poolId = imported.poolId,
                    root = root,
                    deleteSource = true,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withContext EhentaiPoolDirectResult.Failure(
                    EhentaiDirectFailure.Organize,
                    "已导入但整理失败：${e.message ?: e.javaClass.simpleName}",
                )
            }
            runCatching { stage.deleteRecursively() }
            EhentaiPoolDirectResult.Success(
                poolId = imported.poolId,
                target = organize.target,
                pages = pages.size,
            )
        } finally {
            if (!retainStagingOnFailure && importedPool == null) {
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
