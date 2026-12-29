package io.github.universalprogressions.nexus.pixiv

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.UUID

/** 下载一页 original 到指定位置；App 用 PixivClient 实现，测试可 fake。 */
fun interface PixivImageFetcher {
    suspend fun fetch(url: String, destination: File)
}

class PixivClientImageFetcher(private val client: PixivClient) : PixivImageFetcher {
    override suspend fun fetch(url: String, destination: File) {
        val response = client.openOriginal(url)
        response.use {
            if (!it.isSuccessful) throw IOException("HTTP ${it.code}")
            val body = it.body ?: throw IOException("Pixiv 原图响应为空")
            destination.outputStream().use { output ->
                body.byteStream().use { input -> input.copyTo(output) }
            }
        }
    }
}

data class PixivDownloadedPage(
    val index: Int,
    val file: File,
    val originalUrl: String,
)

sealed interface PixivDownloadResult {
    data class Success(val pages: List<PixivDownloadedPage>) : PixivDownloadResult

    data class Failure(
        val pageIndex: Int,
        val message: String,
        val completedPages: List<PixivDownloadedPage>,
    ) : PixivDownloadResult
}

/**
 * 单 artwork 的页级下载：严格按 `/pages` 顺序，串行、只写 original、无 byte-range
 * 断点续传。每页最多自动重试 `retries` 次（默认 3 次）；失败的 `.part` 删除，
 * 已完成页面保留在 staging，重试时直接跳过。
 *
 * 成功时**不删除 staging**：调用方提交 Work 后再清理；失败/取消保留 staging，
 * 只有用户明确取消时才由队列清理。
 */
class PixivPageDownloader(
    private val fetcher: PixivImageFetcher,
    private val retries: Int = 3,
    private val delayBeforeRetry: suspend (attempt: Int) -> Unit = {},
    private val newStageId: () -> String = { UUID.randomUUID().toString() },
) {

    suspend fun download(
        illust: PixivIllust,
        pages: List<PixivIllustPage>,
        stagingDir: File? = null,
        stagingRoot: File,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): PixivDownloadResult = withContext(Dispatchers.IO) {
        val stage = stagingDir ?: File(stagingRoot, "pixiv-${illust.id}-${newStageId()}")
        if (!stage.exists() && !stage.mkdirs()) {
            return@withContext PixivDownloadResult.Failure(
                pageIndex = -1,
                message = "无法创建 Pixiv staging 目录 ${stage.absolutePath}",
                completedPages = emptyList(),
            )
        }

        val completed = mutableListOf<PixivDownloadedPage>()
        pages.forEachIndexed { index, page ->
            val extension = extensionOf(page.originalUrl)
            val destination = File(stage, "${illust.id}_p$index.$extension")
            if (destination.isFile && destination.length() > 0L) {
                completed += PixivDownloadedPage(index, destination, page.originalUrl)
                onProgress(index + 1, pages.size)
                return@forEachIndexed
            }

            val part = File(stage, "${destination.name}.part")
            var lastError: Throwable? = null
            var saved = false
            for (attempt in 0..retries) {
                try {
                    fetcher.fetch(page.originalUrl, part)
                    if (!part.isFile || part.length() == 0L) {
                        throw IOException("没有下载到内容")
                    }
                    if (!part.renameTo(destination)) {
                        throw IOException("无法完成落盘")
                    }
                    saved = true
                    break
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (e: Throwable) {
                    lastError = e
                    runCatching { part.delete() }
                    if (attempt < retries) delayBeforeRetry(attempt + 1)
                }
            }
            if (!saved) {
                return@withContext PixivDownloadResult.Failure(
                    pageIndex = index,
                    message = "第 ${index + 1} 页下载失败：${lastError?.message ?: "未知错误"}",
                    completedPages = completed.toList(),
                )
            }
            completed += PixivDownloadedPage(index, destination, page.originalUrl)
            onProgress(index + 1, pages.size)
        }
        PixivDownloadResult.Success(completed)
    }

    private fun extensionOf(url: String): String {
        val path = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
        val ext = path.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return if (ext.isNotEmpty() && ext.length <= 5 && ext.all { it.isLetterOrDigit() }) ext else "jpg"
    }
}
