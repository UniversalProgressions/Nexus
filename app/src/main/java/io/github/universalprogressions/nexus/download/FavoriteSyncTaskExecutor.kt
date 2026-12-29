package io.github.universalprogressions.nexus.download

import android.content.Context
import io.github.universalprogressions.nexus.AppGraph
import io.github.universalprogressions.nexus.favorites.FavoriteSyncBus
import io.github.universalprogressions.nexus.favorites.FavoriteSyncEngine
import io.github.universalprogressions.nexus.favorites.FavoriteSyncStatus
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.importer.DanbooruPostImporter
import io.github.universalprogressions.nexus.importer.DanbooruTreeImporter
import io.github.universalprogressions.nexus.importer.favorites.FavoriteStore
import io.github.universalprogressions.nexus.importer.layout.DanbooruLibraryWriter
import io.github.universalprogressions.nexus.queue.DownloadTask
import io.github.universalprogressions.nexus.queue.TaskProgress
import kotlinx.coroutines.CancellationException

class FavoriteSyncTaskExecutor(private val context: Context) : DownloadTaskExecutor {

    override suspend fun execute(
        task: DownloadTask,
        onProgress: (TaskProgress) -> Unit,
    ): TaskExecutionOutcome {
        val favoriteId = TaskPayloads.favoriteId(task)
            ?: return TaskExecutionOutcome.Failed("收藏同步任务缺少 favorite_id")

        FavoriteSyncBus.set(favoriteId, FavoriteSyncStatus(running = true))
        return try {
            val report = createEngine().sync(favoriteId) { progress ->
                FavoriteSyncBus.update(favoriteId) { old ->
                    old.copy(
                        running = true,
                        fetched = progress.fetched,
                        total = progress.total,
                        done = progress.done,
                        downloaded = progress.downloaded,
                        failed = progress.failed,
                        error = null,
                    )
                }
                onProgress(
                    TaskProgress(
                        total = progress.total,
                        done = progress.done,
                        succeeded = progress.downloaded,
                        failed = progress.failed,
                        message = "同步收藏 ${progress.done}/${progress.total}",
                    ),
                )
            }
            FavoriteSyncBus.update(favoriteId) { old ->
                old.copy(
                    running = false,
                    fetched = report.fetched,
                    total = report.total,
                    done = report.done,
                    downloaded = report.downloaded,
                    failed = report.failedPostIds.size,
                    error = report.error,
                )
            }
            if (report.error == null) {
                TaskExecutionOutcome.Completed
            } else {
                TaskExecutionOutcome.Failed(report.error)
            }
        } catch (cancel: CancellationException) {
            FavoriteSyncBus.update(favoriteId) { old ->
                old.copy(running = false, error = "已暂停或取消")
            }
            throw cancel
        } catch (e: Exception) {
            val message = "同步异常：${e.message ?: e.javaClass.simpleName}"
            FavoriteSyncBus.update(favoriteId) { old ->
                old.copy(running = false, error = message)
            }
            TaskExecutionOutcome.Failed(message)
        }
    }

    private fun createEngine(): FavoriteSyncEngine {
        val root = AppGraph.libraryRoot(context)
        val database = AppGraph.database(context)
        val client = AppGraph.danbooruClient()
        return FavoriteSyncEngine(
            store = FavoriteStore(root),
            client = client,
            treeImporter = DanbooruTreeImporter(database),
            writer = DanbooruLibraryWriter(Sha256Hasher()),
            postImporter = DanbooruPostImporter(
                database = database,
                deviceId = AppGraph.DEVICE_ID,
                rootId = AppGraph.ROOT_ID,
            ),
            root = root,
        )
    }
}
