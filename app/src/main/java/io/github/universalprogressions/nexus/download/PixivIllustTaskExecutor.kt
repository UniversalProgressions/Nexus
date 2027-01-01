package io.github.universalprogressions.nexus.download

import android.content.Context
import android.webkit.CookieManager
import io.github.universalprogressions.nexus.AppGraph
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.importer.PixivGalleryDownloader
import io.github.universalprogressions.nexus.importer.PixivGalleryImporter
import io.github.universalprogressions.nexus.importer.PixivGalleryResult
import io.github.universalprogressions.nexus.importer.PixivPoolGalleryDownloader
import io.github.universalprogressions.nexus.importer.PixivPoolImporter
import io.github.universalprogressions.nexus.importer.PixivPoolWorkUpdater
import io.github.universalprogressions.nexus.importer.PixivWorkUpdater
import io.github.universalprogressions.nexus.importer.layout.GalleryWorkCommitter
import io.github.universalprogressions.nexus.importer.layout.LibraryWriter
import io.github.universalprogressions.nexus.importer.layout.PoolGalleryOrganizer
import io.github.universalprogressions.nexus.importer.layout.WorkPoolShadowSync
import io.github.universalprogressions.nexus.importer.layout.isGalleryPoolComplete
import io.github.universalprogressions.nexus.importer.layout.isGalleryWorkComplete
import io.github.universalprogressions.nexus.metadata.TagSyncService
import io.github.universalprogressions.nexus.model.Tag
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.pixiv.PixivClientImageFetcher
import io.github.universalprogressions.nexus.pixiv.PixivException
import io.github.universalprogressions.nexus.pixiv.PixivPageDownloader
import io.github.universalprogressions.nexus.pixiv.PixivTag
import io.github.universalprogressions.nexus.pixiv.PixivUrl
import io.github.universalprogressions.nexus.queue.DownloadTask
import io.github.universalprogressions.nexus.queue.TaskProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 统一队列里的 Pixiv 单作品执行器。
 *
 * - 本地没有这个 illust：下载全部页 → staging → 入库 → gallery。
 * - 本地已有这个 illust：按 metadata 锚点判断只刷新 metadata，或全量下载后按
 *   SHA-256 只追加新内容；`forceFullCheck` 跳过锚点直接全量核对。
 *
 * Cookie 只在本次任务的请求里使用：从 WebView CookieManager 当场读取，不写
 * 日志、数据库或 sidecar。失败/暂停保留 staging；只有用户取消由队列清理。
 */
class PixivIllustTaskExecutor(private val context: Context) : DownloadTaskExecutor {

    override suspend fun execute(
        task: DownloadTask,
        onProgress: (TaskProgress) -> Unit,
    ): TaskExecutionOutcome {
        val url = TaskPayloads.url(task)
            ?: return TaskExecutionOutcome.Failed("Pixiv 下载任务缺少 url")
        val ref = PixivUrl.parse(url)
            ?: return TaskExecutionOutcome.Failed("这不是受支持的 Pixiv 作品链接")

        val root = AppGraph.libraryRoot(context)
        val stagingRoot = File(root, ".nexus-staging")
        var stage = File(stagingRoot, TaskPayloads.stagingKeyFor(task))
        var progress = TaskProgress(message = "正在获取 Pixiv 元数据…")
        onProgress(progress)

        val cookie = withContext(Dispatchers.Main) {
            runCatching {
                CookieManager.getInstance().getCookie(PIXIV_SITE)
            }.getOrNull()
        }
        val client = AppGraph.pixivClient { cookie }
        val fetched = try {
            client.fetchIllustWithPages(ref)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            return TaskExecutionOutcome.Failed(describe(e))
        }
        val illust = fetched.illust
        progress = TaskProgress(
            total = fetched.pages.size,
            message = "准备处理 ${fetched.pages.size} 页",
        )
        onProgress(progress)

        val database = AppGraph.database(context)
        val mappedTags = mapTags(database, illust.tags)
        val hasher = Sha256Hasher()
        val importer = PixivGalleryImporter(
            database = database,
            hasher = hasher,
            deviceId = AppGraph.DEVICE_ID,
            rootId = AppGraph.ROOT_ID,
        )
        val pageDownloader = PixivPageDownloader(PixivClientImageFetcher(client))
        val onDownloadProgress: (Int, Int) -> Unit = { done, total ->
            progress = TaskProgress(
                total = total,
                done = done,
                succeeded = done,
                message = "正在下载 $done/$total 页",
            )
            onProgress(progress)
        }
        val onStage: (String) -> Unit = { label ->
            progress = progress.copy(message = label)
            onProgress(progress)
        }

        val result = if (illust.pageCount > 1) {
            // 多页 Pixiv 在新模型里直接是来源 Pool，不再创建多成员 Work。
            val poolImporter = PixivPoolImporter(
                database = database,
                hasher = hasher,
                deviceId = AppGraph.DEVICE_ID,
                rootId = AppGraph.ROOT_ID,
            )
            val poolOrganizer = PoolGalleryOrganizer(database)
            var existingPool = database.pools.findBySource("pixiv", "illust", illust.id.toString())
            if (existingPool == null) {
                // 启动后台迁移与本任务可能并发；旧多页 Work 还没有 Pool 时先做单 Work 同步。
                val legacyWork = database.works.findSource("pixiv", "illust", illust.id.toString())
                if (legacyWork != null) {
                    WorkPoolShadowSync(database).sync(legacyWork.workId, root)
                    existingPool = database.pools.findBySource("pixiv", "illust", illust.id.toString())
                }
            }
            val poolComplete = existingPool != null &&
                isGalleryPoolComplete(database, existingPool.id, root)
            if (existingPool != null && !poolComplete) {
                stage = existingStagingDirForPool(database, existingPool.id, stagingRoot) ?: stage
            }
            if (existingPool == null || !poolComplete) {
                PixivPoolGalleryDownloader(
                    importer = poolImporter,
                    organizer = poolOrganizer,
                    pageDownloader = pageDownloader,
                    root = root,
                    stagingRoot = stagingRoot,
                ).download(
                    illust = illust,
                    pages = fetched.pages,
                    mappedTags = mappedTags,
                    stagingDir = stage,
                    onProgress = onDownloadProgress,
                    onStage = onStage,
                )
            } else {
                PixivPoolWorkUpdater(
                    database = database,
                    importer = poolImporter,
                    pageDownloader = pageDownloader,
                    organizer = poolOrganizer,
                    root = root,
                    stagingRoot = stagingRoot,
                ).update(
                    illust = illust,
                    pages = fetched.pages,
                    mappedTags = mappedTags,
                    forceFullCheck = TaskPayloads.pixivForceFullCheck(task),
                    stagingDir = stage,
                    onProgress = onDownloadProgress,
                    onStage = onStage,
                )
            }
        } else {
            val existing = database.works.findSource("pixiv", "illust", illust.id.toString())
            // 已有 Work 可能是上次整理失败留下的不完整状态（sidecar 在、location 还
            // 指向已删除的 staging）。这种状态不能走 metadata-only 更新，必须重新
            // 下载当前页面并走 organizer 的续写恢复路径。
            val needsRepair = existing != null &&
                !isGalleryWorkComplete(database, existing.workId, root)
            if (needsRepair && existing != null) {
                stage = existingStagingDir(database, existing.workId, stagingRoot) ?: stage
            }
            if (existing == null || needsRepair) {
                PixivGalleryDownloader(
                    importer = importer,
                    organizer = AppGraph.libraryOrganizer(context),
                    pageDownloader = pageDownloader,
                    root = root,
                    stagingRoot = stagingRoot,
                ).download(
                    illust = illust,
                    pages = fetched.pages,
                    mappedTags = mappedTags,
                    stagingDir = stage,
                    onProgress = onDownloadProgress,
                    onStage = onStage,
                )
            } else {
                PixivWorkUpdater(
                    database = database,
                    importer = importer,
                    pageDownloader = pageDownloader,
                    committer = GalleryWorkCommitter(
                        database = database,
                        writer = LibraryWriter(hasher),
                        root = root,
                    ),
                    stagingRoot = stagingRoot,
                ).update(
                    illust = illust,
                    pages = fetched.pages,
                    mappedTags = mappedTags,
                    forceFullCheck = TaskPayloads.pixivForceFullCheck(task),
                    stagingDir = stage,
                    onProgress = onDownloadProgress,
                    onStage = onStage,
                )
            }
        }

        return when (result) {
            is PixivGalleryResult.Downloaded -> {
                progress = progress.copy(
                    message = when {
                        result.metadataOnly -> "metadata 已更新（图片未变化）"
                        result.newFiles == 0 -> "已核对，没有新的图片内容"
                        else -> "已提交 ${result.newFiles} 张新图片"
                    },
                )
                onProgress(progress)
                TaskExecutionOutcome.Completed
            }

            is PixivGalleryResult.Failure -> TaskExecutionOutcome.Failed(result.message)
        }
    }

    /**
     * 只把成功解析的原始标签放进 map：value=null 表示多候选/无匹配（清除旧映射），
     * 网络失败则省略 key，保留数据库里已有的映射。
     */
    private suspend fun mapTags(
        database: NexusDatabase,
        tags: List<PixivTag>,
    ): Map<String, Tag?> {
        if (tags.isEmpty()) return emptyMap()
        val sync = TagSyncService(database, AppGraph.danbooruClient())
        val mapped = LinkedHashMap<String, Tag?>()
        for (tag in tags) {
            val outcome = try {
                sync.mapSourceTag("pixiv", tag.name)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                null
            }
            if (outcome != null) mapped[tag.name] = outcome.mappedTag
        }
        return mapped
    }

    private fun describe(e: Throwable): String = when (e) {
        is PixivException -> e.message ?: "Pixiv 请求失败"
        else -> "Pixiv 请求失败：${e.message ?: e.javaClass.simpleName}"
    }

    /**
     * 已入库 Work 的成员仍在 staging 时，返回它们共同的 staging 目录；只有该
     * 目录确实是库的 .nexus-staging 直接子目录才采用，避免误把别的路径当现场。
     */
    private fun existingStagingDir(
        database: NexusDatabase,
        workId: io.github.universalprogressions.nexus.model.Id,
        stagingRoot: File,
    ): File? {
        val rootCanonical = runCatching { stagingRoot.canonicalFile }.getOrNull() ?: return null
        val dirs = database.works.members(workId)
            .mapNotNull { member ->
                member.path?.let(::File)?.parentFile?.let { parent ->
                    runCatching { parent.canonicalFile }.getOrNull()
                }
            }
            .distinct()
        val candidate = dirs.singleOrNull() ?: return null
        return candidate.takeIf { it.parentFile == rootCanonical }
    }

    private fun existingStagingDirForPool(
        database: NexusDatabase,
        poolId: io.github.universalprogressions.nexus.model.Id,
        stagingRoot: File,
    ): File? {
        val rootCanonical = runCatching { stagingRoot.canonicalFile }.getOrNull() ?: return null
        val dirs = database.pools.membersOf(poolId)
            .flatMap { database.assets.locationsOf(it.assetId) }
            .filter { it.kind == LocationKind.Original }
            .mapNotNull { location ->
                File(location.path).parentFile?.let { parent ->
                    runCatching { parent.canonicalFile }.getOrNull()
                }
            }
            .distinct()
        val candidate = dirs.singleOrNull() ?: return null
        return candidate.takeIf { it.parentFile == rootCanonical }
    }

    private companion object {
        const val PIXIV_SITE = "https://www.pixiv.net"
    }
}
