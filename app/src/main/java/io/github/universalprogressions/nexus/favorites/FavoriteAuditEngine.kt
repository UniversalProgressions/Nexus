package io.github.universalprogressions.nexus.favorites

import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostStamp
import io.github.universalprogressions.nexus.gallerydl.GalleryDlException
import io.github.universalprogressions.nexus.importer.DanbooruPostImporter
import io.github.universalprogressions.nexus.importer.favorites.FavoriteAuditPost
import io.github.universalprogressions.nexus.importer.favorites.FavoriteAuditState
import io.github.universalprogressions.nexus.importer.favorites.FavoriteStore
import io.github.universalprogressions.nexus.importer.favorites.FavoriteSyncPolicy
import io.github.universalprogressions.nexus.importer.favorites.diffFavoriteAudit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant

data class FavoriteAuditReport(
    val favoriteId: String,
    val query: String = "",
    val auditedAt: String = "",
    val previousAuditedAt: String? = null,
    val remoteCount: Int = 0,
    val localPresentCount: Int = 0,
    val missingLocalIds: List<Long> = emptyList(),
    val newRemoteIds: List<Long> = emptyList(),
    val changedRemoteIds: List<Long> = emptyList(),
    val noLongerReturnedIds: List<Long> = emptyList(),
    val firstBaseline: Boolean = false,
    val error: String? = null,
)

/**
 * 收藏的全量核对：只读取远端轻量列表和本地是否存在，不下载、不删除、不标坏。
 *
 * 核对成功后把当前远端 id + updated_at 保存为下一次比较的基准；
 * 首次没有基准时只建立基准，并报告「远端匹配但本地缺失」的 id。
 * 查询文本改变时 FavoriteStore 会清空旧的核对基准。
 */
class FavoriteAuditEngine(
    private val store: FavoriteStore,
    private val client: DanbooruClient,
    private val postImporter: DanbooruPostImporter,
    private val clock: () -> Instant = { Instant.now() },
) {

    suspend fun audit(favoriteId: String): FavoriteAuditReport = withContext(Dispatchers.IO) {
        val record = store.read(favoriteId)
            ?: return@withContext FavoriteAuditReport(favoriteId, error = "找不到这条收藏")
        val previous = record.meta.audit
        val stamps: List<DanbooruPostStamp> = try {
            client.searchPostStamps(record.meta.query)
        } catch (error: Exception) {
            return@withContext FavoriteAuditReport(
                favoriteId = favoriteId,
                query = record.meta.query,
                error = describeAuditError(error),
            )
        }

        val posts = stamps.map {
            FavoriteAuditPost(id = it.id, updatedAt = canonicalTime(it.updatedAt))
        }.sortedBy { it.id }
        val diff = diffFavoriteAudit(previous, posts)
        val missingLocal = posts.filterNot { postImporter.hasLocalCopy(it.id) }.map { it.id }
        val auditedAt = FavoriteSyncPolicy.format(clock())

        try {
            store.setAuditState(
                favoriteId,
                FavoriteAuditState(auditedAt = auditedAt, posts = posts),
            )
        } catch (error: Exception) {
            return@withContext FavoriteAuditReport(
                favoriteId = favoriteId,
                query = record.meta.query,
                error = "保存核对基准失败：${error.message ?: error.javaClass.simpleName}",
            )
        }

        FavoriteAuditReport(
            favoriteId = favoriteId,
            query = record.meta.query,
            auditedAt = auditedAt,
            previousAuditedAt = previous.auditedAt,
            remoteCount = posts.size,
            localPresentCount = posts.size - missingLocal.size,
            missingLocalIds = missingLocal,
            newRemoteIds = diff.newIds,
            changedRemoteIds = diff.changedIds,
            noLongerReturnedIds = diff.noLongerReturnedIds,
            firstBaseline = diff.firstBaseline,
        )
    }

    private fun canonicalTime(value: String): String =
        FavoriteSyncPolicy.parseInstant(value)?.toString() ?: value

    private fun describeAuditError(error: Throwable): String = when (error) {
        is GalleryDlException.TagLimit -> buildString {
            append("搜索的普通标签超过 Danbooru 当前账号上限")
            error.limit?.let { append("（最多 $it 个）") }
            append("；请减少标签或使用更高级别账号。")
        }
        is GalleryDlException.RateLimited -> "请求太频繁，请稍后再试"
        is GalleryDlException.Restricted -> "需要登录或更高权限"
        is GalleryDlException.Network -> "网络错误：${error.message ?: "无法连接 Danbooru"}"
        is GalleryDlException.BadResponse -> "服务器响应异常：${error.message.orEmpty()}"
        else -> error.message ?: error.javaClass.simpleName
    }
}
