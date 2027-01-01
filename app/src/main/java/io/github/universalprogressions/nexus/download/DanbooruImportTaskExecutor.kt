package io.github.universalprogressions.nexus.download

import android.content.Context
import io.github.universalprogressions.nexus.AppGraph
import io.github.universalprogressions.nexus.gallerydl.DanbooruPoolRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruSearchRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruTree
import io.github.universalprogressions.nexus.gallerydl.DanbooruTreeFetcher
import io.github.universalprogressions.nexus.gallerydl.DanbooruUrl
import io.github.universalprogressions.nexus.gallerydl.GalleryDlException
import io.github.universalprogressions.nexus.gallerydl.TreeScope
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.importer.DanbooruPostImporter
import io.github.universalprogressions.nexus.importer.DanbooruTreeImporter
import io.github.universalprogressions.nexus.importer.layout.DanbooruLibraryWriter
import io.github.universalprogressions.nexus.importer.layout.DanbooruPoolRecorder
import io.github.universalprogressions.nexus.importflow.DanbooruPostDownloader
import io.github.universalprogressions.nexus.queue.DownloadTask
import io.github.universalprogressions.nexus.queue.TaskProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class DanbooruImportTaskExecutor(private val context: Context) : DownloadTaskExecutor {

    override suspend fun execute(
        task: DownloadTask,
        onProgress: (TaskProgress) -> Unit,
    ): TaskExecutionOutcome {
        val url = TaskPayloads.url(task)
            ?: return TaskExecutionOutcome.Failed("Danbooru 导入任务缺少 url")
        val scope = TaskPayloads.danbooruScope(task)
        val ref = DanbooruUrl.parseAny(url)
            ?: return TaskExecutionOutcome.Failed("这不是一个受支持的 Danbooru 链接（帖子 / 画集 / 搜索）")

        val database = AppGraph.database(context)
        val client = AppGraph.danbooruClient()
        val fetcher = AppGraph.danbooruTreeFetcher()
        val root = AppGraph.libraryRoot(context)
        val treeImporter = DanbooruTreeImporter(database)
        val writer = DanbooruLibraryWriter(Sha256Hasher())
        val postImporter = DanbooruPostImporter(
            database = database,
            deviceId = AppGraph.DEVICE_ID,
            rootId = AppGraph.ROOT_ID,
        )
        val postDownloader = DanbooruPostDownloader(client, writer, postImporter, root)

        onProgress(TaskProgress(message = "正在查找相关的图片…"))
        val fetched = try {
            fetchFor(fetcher, ref, scope)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (e: Exception) {
            return TaskExecutionOutcome.Failed(describeError(e))
        }

        // 扁平集合先过滤已有内容；整棵树必须保留节点，关系不能因为去重而断掉。
        val canPrefilter = ref is DanbooruPoolRef ||
            ref is DanbooruSearchRef ||
            (ref is DanbooruPostRef && scope == TreeScope.Single)
        val preSkipped: Int
        val toImport: DanbooruTree?
        if (canPrefilter) {
            val kept = withContext(Dispatchers.IO) {
                fetched.nodes.filterNot { postImporter.hasLocalContent(it) }
            }
            preSkipped = fetched.nodes.size - kept.size
            toImport = if (kept.isEmpty()) null else DanbooruTree(kept.first().id, kept)
        } else {
            preSkipped = 0
            toImport = fetched
        }

        if (toImport != null) {
            try {
                treeImporter.import(toImport)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                return TaskExecutionOutcome.Failed("写库失败：${e.message ?: e.javaClass.simpleName}")
            }
        }

        val allTargets = toImport?.downloadable.orEmpty()
        val targets = withContext(Dispatchers.IO) {
            allTargets.filterNot { postImporter.hasLocalContent(it) }
        }
        val skipped = preSkipped + (allTargets.size - targets.size)
        var progress = TaskProgress(
            total = targets.size,
            skipped = skipped,
            message = "正在下载…",
        )
        onProgress(progress)

        var succeeded = 0
        val failures = mutableListOf<String>()
        targets.forEachIndexed { index, post ->
            val failure = postDownloader.download(post, ref.siteRoot)
            if (failure == null) {
                succeeded++
            } else {
                failures += "post ${post.id}：$failure"
            }
            progress = progress.copy(
                done = index + 1,
                succeeded = succeeded,
                failed = failures.size,
                details = failures.toList(),
                message = "正在下载 ${index + 1}/${targets.size}",
            )
            onProgress(progress)
        }

        // Danbooru pool 是独立的来源 Pool：只有全部可下载 post 都成功后，才把
        // pool 顺序写成新 Pool 与 v4 sidecar，避免留下一个不完整成员的 Pool。
        if (failures.isEmpty() && ref is DanbooruPoolRef) {
            progress = progress.copy(message = "正在记录 Danbooru 画集…")
            onProgress(progress)
            try {
                val pool = fetched.pool ?: client.fetchPool(ref.poolId, ref.siteRoot)
                withContext(Dispatchers.IO) {
                    DanbooruPoolRecorder(database).record(
                        pool = pool,
                        orderedPosts = fetched.nodes,
                        libraryRoot = root,
                        siteRoot = ref.siteRoot,
                    )
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: Exception) {
                return TaskExecutionOutcome.Failed(
                    "图片已下载，但写 Danbooru Pool 失败：${e.message ?: e.javaClass.simpleName}",
                )
            }
        }

        return if (failures.isEmpty()) {
            TaskExecutionOutcome.Completed
        } else {
            TaskExecutionOutcome.Failed("有 ${failures.size} 个作品下载失败")
        }
    }

    private suspend fun fetchFor(
        fetcher: DanbooruTreeFetcher,
        ref: DanbooruRef,
        scope: TreeScope,
    ): DanbooruTree = when (ref) {
        is DanbooruPostRef -> fetcher.fetchTree(
            startPostId = ref.postId,
            siteRoot = ref.siteRoot,
            scope = scope,
        )
        is DanbooruPoolRef -> fetcher.fetchPool(ref.poolId, ref.siteRoot)
        is DanbooruSearchRef -> fetcher.fetchSearch(ref.tags, ref.siteRoot)
    }

    private fun describeError(e: Throwable): String = when (e) {
        is GalleryDlException.EmptyResult -> "没有找到可下载的图片（${e.kind}）"
        is GalleryDlException.PostNotFound -> "这个帖子或画集不存在，或已被删除"
        is GalleryDlException.Restricted -> "需要登录才能访问（受限内容）"
        is GalleryDlException.TagLimit -> buildString {
            append("搜索的普通标签超过 Danbooru 当前账号上限")
            e.limit?.let { append("（最多 $it 个）") }
            append("。请减少普通标签；AND/OR 查询里的每个普通标签都会计数，")
            append("更复杂的查询可能需要 Gold 账号。")
        }
        is GalleryDlException.RateLimited -> "请求太频繁，请稍后再试"
        is GalleryDlException.Network -> "网络错误：${e.message}"
        else -> e.message ?: "未知错误"
    }
}
