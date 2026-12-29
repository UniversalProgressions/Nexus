package io.github.universalprogressions.nexus.download

import android.content.Context
import io.github.universalprogressions.nexus.AppGraph
import io.github.universalprogressions.nexus.importflow.NhentaiClientPageFetcher
import io.github.universalprogressions.nexus.importer.NhentaiDirectDownloader
import io.github.universalprogressions.nexus.importer.NhentaiDirectResult
import io.github.universalprogressions.nexus.nhentai.NhentaiUrl
import io.github.universalprogressions.nexus.queue.DownloadTask
import io.github.universalprogressions.nexus.queue.TaskProgress
import java.io.File

class NhentaiDirectTaskExecutor(private val context: Context) : DownloadTaskExecutor {

    override suspend fun execute(
        task: DownloadTask,
        onProgress: (TaskProgress) -> Unit,
    ): TaskExecutionOutcome {
        val url = TaskPayloads.url(task)
            ?: return TaskExecutionOutcome.Failed("nhentai 下载任务缺少 url")
        val ref = NhentaiUrl.parse(url)
            ?: return TaskExecutionOutcome.Failed("这不是受支持的 nhentai gallery 链接")
        val root = AppGraph.libraryRoot(context)
        val client = AppGraph.nhentaiClient()
        val gallery = runCatching { client.fetchGallery(ref) }.getOrElse { error ->
            return TaskExecutionOutcome.Failed(describe(error))
        }
        val downloader = NhentaiDirectDownloader(
            importer = AppGraph.importer(context),
            organizer = AppGraph.libraryOrganizer(context),
            fetcher = NhentaiClientPageFetcher(client),
            root = root,
        )
        val stage = File(File(root, ".nexus-staging"), TaskPayloads.stagingKeyFor(task))
        var progress = TaskProgress(message = "准备下载 nhentai 元数据…")
        onProgress(progress)
        val result = downloader.download(
            gallery = gallery,
            onProgress = { done, total ->
                progress = TaskProgress(
                    total = total,
                    done = done,
                    succeeded = done,
                    message = "正在下载 $done/$total 页",
                )
                onProgress(progress)
            },
            onStage = { label ->
                progress = progress.copy(message = label)
                onProgress(progress)
            },
            stagingDir = stage,
            retainStagingOnFailure = true,
        )
        return when (result) {
            is NhentaiDirectResult.Success -> TaskExecutionOutcome.Completed
            is NhentaiDirectResult.Failure -> TaskExecutionOutcome.Failed(result.message)
        }
    }

    private fun describe(e: Throwable): String =
        "nhentai 元数据失败：${e.message ?: e.javaClass.simpleName}"
}
