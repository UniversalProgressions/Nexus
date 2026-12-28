package io.github.universalprogressions.nexus.favorites

import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostDto
import io.github.universalprogressions.nexus.gallerydl.DanbooruTree
import io.github.universalprogressions.nexus.gallerydl.GalleryDlException
import io.github.universalprogressions.nexus.importer.DanbooruPostImporter
import io.github.universalprogressions.nexus.importer.DanbooruTreeImporter
import io.github.universalprogressions.nexus.importer.favorites.FavoriteRecord
import io.github.universalprogressions.nexus.importer.favorites.FavoriteStore
import io.github.universalprogressions.nexus.importer.favorites.FavoriteSyncPolicy
import io.github.universalprogressions.nexus.importer.layout.DanbooruLibraryWriter
import io.github.universalprogressions.nexus.importflow.DanbooruPostDownloader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant

data class FavoriteSyncProgress(
    val fetched: Int = 0,
    val total: Int = 0,
    val done: Int = 0,
    val downloaded: Int = 0,
    val failed: Int = 0,
)

data class FavoriteSyncReport(
    val favoriteId: String,
    val fetched: Int = 0,
    val alreadyLocal: Int = 0,
    val total: Int = 0,
    val done: Int = 0,
    val downloaded: Int = 0,
    val failedPostIds: List<Long> = emptyList(),
    val failures: List<String> = emptyList(),
    val error: String? = null,
) {
    val completed: Boolean get() = error == null && failures.isEmpty()
}

/**
 * 收藏同步：第一次 `updatedAfter == null` 做全量，之后用 `search[updated_at]`
 * 的 `>=游标` 做增量（新上传和旧帖补标签都会被返回）。
 *
 * 关键不变量：
 * - 下载前按本地 post/md5 去重，不重复下载完整内容；
 * - 只要还有失败就不推进 `updatedAfter` / `lastSyncedAt`，只记录 failedPostIds；
 *   下次同步重新获取同一范围，已完成的条目会被去重跳过，失败项自然重试；
 * - 全部成功后才写游标，游标取服务器 `updated_at` 的最大值（UTC 规范化）。
 */
class FavoriteSyncEngine(
    private val store: FavoriteStore,
    private val client: DanbooruClient,
    treeImporter: DanbooruTreeImporter,
    private val writer: DanbooruLibraryWriter,
    private val postImporter: DanbooruPostImporter,
    root: File,
    private val clock: () -> Instant = { Instant.now() },
) {
    private val treeImporter = treeImporter
    private val downloader = DanbooruPostDownloader(client, writer, postImporter, root)

    suspend fun sync(
        favoriteId: String,
        onProgress: (FavoriteSyncProgress) -> Unit = {},
    ): FavoriteSyncReport = withContext(Dispatchers.IO) {
        val record = store.read(favoriteId)
            ?: return@withContext FavoriteSyncReport(favoriteId, error = "找不到这条收藏")
        val previous = record.meta.sync

        val fetched = try {
            client.searchPosts(record.meta.query, updatedAfter = previous.updatedAfter)
        } catch (_: GalleryDlException.EmptyResult) {
            emptyList()
        } catch (e: Exception) {
            return@withContext FavoriteSyncReport(
                favoriteId = favoriteId,
                error = describeSyncError(e),
            )
        }

        val kept = fetched.filterNot { postImporter.hasLocalContent(it) }
        val alreadyLocal = fetched.size - kept.size
        onProgress(
            FavoriteSyncProgress(
                fetched = fetched.size,
                total = kept.size,
            ),
        )

        if (kept.isNotEmpty()) {
            runCatching {
                treeImporter.import(DanbooruTree(rootId = kept.first().id, nodes = kept))
            }.onFailure { e ->
                return@withContext FavoriteSyncReport(
                    favoriteId = favoriteId,
                    fetched = fetched.size,
                    alreadyLocal = alreadyLocal,
                    total = kept.size,
                    error = "写库失败：${e.message ?: e.javaClass.simpleName}",
                )
            }
        }

        val failures = mutableListOf<String>()
        val failedIds = mutableListOf<Long>()
        var downloaded = 0
        kept.forEachIndexed { index, post ->
            val failure = downloader.download(post, DanbooruClient.DEFAULT_SITE_ROOT)
            if (failure == null) {
                downloaded++
            } else {
                failures += "post ${post.id}：$failure"
                failedIds += post.id
            }
            onProgress(
                FavoriteSyncProgress(
                    fetched = fetched.size,
                    total = kept.size,
                    done = index + 1,
                    downloaded = downloaded,
                    failed = failedIds.size,
                ),
            )
        }

        val hasFailures = failures.isNotEmpty()
        val newSync = if (hasFailures) {
            previous.copy(pendingPostIds = failedIds.toList())
        } else {
            val now = FavoriteSyncPolicy.format(clock())
            val nextCursor = FavoriteSyncPolicy.nextCursor(
                previous = previous.updatedAfter,
                updatedAtValues = fetched.map { it.updatedAt },
            ) ?: previous.updatedAfter ?: now
            previous.copy(
                lastSyncedAt = now,
                updatedAfter = nextCursor,
                lastFullCheckAt = if (previous.updatedAfter == null) now else previous.lastFullCheckAt,
                pendingPostIds = emptyList(),
            )
        }

        val stateError = runCatching { store.setSyncState(favoriteId, newSync) }
            .exceptionOrNull()
            ?.let { "保存同步状态失败：${it.message ?: it.javaClass.simpleName}" }

        val error = when {
            stateError != null -> stateError
            hasFailures -> "有 ${failures.size} 个作品下载失败，游标未推进；再次同步会重试失败项。"
            else -> null
        }
        FavoriteSyncReport(
            favoriteId = favoriteId,
            fetched = fetched.size,
            alreadyLocal = alreadyLocal,
            total = kept.size,
            done = kept.size,
            downloaded = downloaded,
            failedPostIds = failedIds.toList(),
            failures = failures.toList(),
            error = error,
        )
    }

    private fun describeSyncError(e: Throwable): String = when (e) {
        is GalleryDlException.TagLimit -> buildString {
            append("搜索的普通标签超过 Danbooru 当前账号上限")
            e.limit?.let { append("（最多 $it 个）") }
            append("；请减少标签或使用更高级别账号。")
        }
        is GalleryDlException.RateLimited -> "请求太频繁，请稍后再试"
        is GalleryDlException.Restricted -> "需要登录或更高权限"
        is GalleryDlException.Network -> "网络错误：${e.message ?: "无法连接 Danbooru"}"
        is GalleryDlException.BadResponse -> "服务器响应异常：${e.message.orEmpty()}"
        else -> e.message ?: e.javaClass.simpleName
    }
}
