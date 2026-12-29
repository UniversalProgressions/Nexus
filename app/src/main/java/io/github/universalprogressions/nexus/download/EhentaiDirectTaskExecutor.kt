package io.github.universalprogressions.nexus.download

import android.content.Context
import io.github.universalprogressions.nexus.AppGraph
import io.github.universalprogressions.nexus.ehentai.EhentaiUrl
import io.github.universalprogressions.nexus.importflow.EhentaiClientImageSource
import io.github.universalprogressions.nexus.importer.EhentaiDirectResult
import io.github.universalprogressions.nexus.importer.EhentaiGalleryDownloader
import io.github.universalprogressions.nexus.importer.EhentaiGalleryImporter
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.queue.DownloadTask
import io.github.universalprogressions.nexus.queue.TaskProgress
import java.io.File

class EhentaiDirectTaskExecutor(private val context: Context) : DownloadTaskExecutor {

    override suspend fun execute(
        task: DownloadTask,
        onProgress: (TaskProgress) -> Unit,
    ): TaskExecutionOutcome {
        val url = TaskPayloads.url(task)
            ?: return TaskExecutionOutcome.Failed("e-hentai 下载任务缺少 url")
        val ref = EhentaiUrl.parse(url)
            ?: return TaskExecutionOutcome.Failed("这不是受支持的 e-hentai/exhentai gallery 链接")
        val root = AppGraph.libraryRoot(context)
        val client = AppGraph.ehentaiClient()
        val gallery = runCatching { client.fetchGallery(ref) }.getOrElse { error ->
            return TaskExecutionOutcome.Failed(describe(error))
        }
        val downloader = EhentaiGalleryDownloader(
            importer = EhentaiGalleryImporter(
                database = AppGraph.database(context),
                hasher = Sha256Hasher(),
                deviceId = AppGraph.DEVICE_ID,
                rootId = AppGraph.ROOT_ID,
            ),
            organizer = AppGraph.libraryOrganizer(context),
            source = EhentaiClientImageSource(client),
            root = root,
        )
        val stage = File(File(root, ".nexus-staging"), TaskPayloads.stagingKeyFor(task))
        var progress = TaskProgress(message = "准备下载 e-hentai 元数据…")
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
            is EhentaiDirectResult.Success -> TaskExecutionOutcome.Completed
            is EhentaiDirectResult.Failure -> TaskExecutionOutcome.Failed(result.message)
        }
    }

    private fun describe(e: Throwable): String =
        "e-hentai 元数据失败：${e.message ?: e.javaClass.simpleName}"
}
