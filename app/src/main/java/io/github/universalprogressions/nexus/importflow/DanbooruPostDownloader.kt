package io.github.universalprogressions.nexus.importflow

import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostDto
import io.github.universalprogressions.nexus.importer.DanbooruPostImporter
import io.github.universalprogressions.nexus.importer.layout.DanbooruLibraryWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 下载单个 Danbooru post、落盘并登记进库。
 *
 * 普通导入任务和收藏同步共用这一份，避免两边的失败语义/写盘顺序漂移。
 * @return null 表示成功；非 null 是可展示的失败原因。
 */
class DanbooruPostDownloader(
    private val client: DanbooruClient,
    private val writer: DanbooruLibraryWriter,
    private val postImporter: DanbooruPostImporter,
    private val root: File,
) {

    suspend fun download(post: DanbooruPostDto, siteRoot: String): String? =
        withContext(Dispatchers.IO) {
            val url = post.resolveUrl(siteRoot) ?: return@withContext "没有可下载的文件"

            val bytes = runCatching {
                client.openDownload(url).use { response ->
                    if (!response.isSuccessful) {
                        return@withContext "HTTP ${response.code}"
                    }
                    response.body?.bytes()
                }
            }.getOrElse { e ->
                if (e is CancellationException) throw e
                return@withContext "下载失败：${e.message}"
            } ?: return@withContext "响应为空"

            when (val r = writer.write(post, bytes, root, url)) {
                is DanbooruLibraryWriter.Result.Success -> {
                    val assetId = postImporter.import(post, r)
                    if (assetId == null) "找不到对应的 work" else null
                }

                is DanbooruLibraryWriter.Result.Failed -> r.reason.name
            }
        }
}
