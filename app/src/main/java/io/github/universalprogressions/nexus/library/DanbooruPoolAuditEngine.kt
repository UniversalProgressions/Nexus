package io.github.universalprogressions.nexus.library

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.gallerydl.GalleryDlException
import io.github.universalprogressions.nexus.importer.DanbooruPostImporter
import io.github.universalprogressions.nexus.importer.favorites.FavoriteSyncPolicy
import io.github.universalprogressions.nexus.model.Id
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.Instant

/** 本地成员映射结果：能解析出 Danbooru post id 的为数字，否则为 null。 */
internal data class DanbooruPoolMembershipDiff(
    val missingFromPoolIds: List<Long>,
    val extraLocalMemberIds: List<Long>,
    val orderMatches: Boolean,
    val unmappedLocalMembers: Int,
)

/**
 * 把远端 pool 的 `post_ids`（顺序权威）和本地 Pool 成员映射出的 post id 比较。
 *
 * 只做的差异判断：
 * - 远端有、但不在本地 Pool 成员里；
 * - 本地成员里、远端已经没有；
 * - 本地成员是否有无法映射到 Danbooru post 的 Asset；
 * - 成员顺序是否完全一致。
 */
internal fun diffDanbooruPoolMembership(
    remotePostIds: List<Long>,
    localMemberPostIds: List<Long?>,
): DanbooruPoolMembershipDiff {
    val remoteSet = remotePostIds.toSet()
    val localNonNull = localMemberPostIds.filterNotNull()
    val localSet = localNonNull.toSet()
    return DanbooruPoolMembershipDiff(
        missingFromPoolIds = remotePostIds.filter { it !in localSet },
        extraLocalMemberIds = localNonNull.filter { it !in remoteSet },
        orderMatches = localMemberPostIds.size == remotePostIds.size &&
            localMemberPostIds.all { it != null } &&
            localNonNull == remotePostIds,
        unmappedLocalMembers = localMemberPostIds.count { it == null },
    )
}

data class DanbooruPoolAuditReport(
    val poolId: String,
    val remotePoolId: Long,
    val remoteName: String = "",
    val remoteUpdatedAt: String = "",
    val localUpdatedAt: String? = null,
    val auditedAt: String = "",
    val remotePostCount: Int = 0,
    val localMemberCount: Int = 0,
    /** 远端 post id 中，本地没有完整 Work/文件/sidecar/同 md5 内容的。 */
    val missingLocalContentIds: List<Long> = emptyList(),
    /** 远端 post_ids 中，不在当前本地 Pool 成员里的。 */
    val missingFromPoolIds: List<Long> = emptyList(),
    /** 本地 Pool 成员中，远端 post_ids 已经不再包含的。 */
    val extraLocalMemberIds: List<Long> = emptyList(),
    /** 本地成员中无法映射到 Danbooru post 的数量。 */
    val unmappedLocalMembers: Int = 0,
    val orderMatches: Boolean = false,
    /** 本地来源 metadata/title 与远端 pool 元数据不一致（更新同步会刷新）。 */
    val sourceMetadataOutdated: Boolean = false,
    val error: String? = null,
)

/**
 * Danbooru pool 的只读全量核对。
 *
 * 只获取 pool JSON 的元数据与 `post_ids`，不会拉取/下载全部 post，也不会改本地数据。
 * 与收藏的核对不同，pool 每次直接拿当前远端快照和当前本地 Pool 比较，不需要历史基准。
 */
class DanbooruPoolAuditEngine(
    private val database: NexusDatabase,
    private val client: DanbooruClient,
    private val postImporter: DanbooruPostImporter,
    private val clock: () -> Instant = { Instant.now() },
) {

    suspend fun audit(
        poolId: Id,
        remotePoolId: Long,
        siteRoot: String = DanbooruClient.DEFAULT_SITE_ROOT,
    ): DanbooruPoolAuditReport = withContext(Dispatchers.IO) {
        val pool = database.pools.findById(poolId)
            ?: return@withContext DanbooruPoolAuditReport(
                poolId = poolId.asUuidString(),
                remotePoolId = remotePoolId,
                error = "本地找不到这个 Pool",
            )
        val source = database.pools.sourcesOf(poolId).firstOrNull {
            it.site.equals(SITE, ignoreCase = true) &&
                it.sourceKind == "pool" &&
                it.sourceId == remotePoolId.toString()
        } ?: return@withContext DanbooruPoolAuditReport(
            poolId = poolId.asUuidString(),
            remotePoolId = remotePoolId,
            error = "这个 Pool 不是 Danbooru pool $remotePoolId 的来源 Pool",
        )

        val remote = try {
            client.fetchPool(remotePoolId, siteRoot)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return@withContext DanbooruPoolAuditReport(
                poolId = poolId.asUuidString(),
                remotePoolId = remotePoolId,
                error = describeError(e),
            )
        }

        val localMembers = database.pools.membersOf(poolId).sortedBy { it.position }
        val localMemberPostIds = localMembers.map { member ->
            database.works.worksContaining(member.assetId).firstOrNull()?.let { workId ->
                database.works.sources(workId)
                    .firstOrNull {
                        it.site.equals(SITE, ignoreCase = true) && it.sourceKind == "post"
                    }
                    ?.sourceId
                    ?.toLongOrNull()
            }
        }
        val diff = diffDanbooruPoolMembership(remote.postIds, localMemberPostIds)
        val missingLocalContent = remote.postIds.filterNot { postImporter.hasLocalCopy(it) }

        val remoteUpdatedAt = canonicalTime(remote.updatedAt)
        val localUpdatedAt = source.metadataJson
            ?.let(::updatedAtFromMetadata)
            ?.let(::canonicalTime)
        val metadataOutdated = pool.title != remote.name ||
            localUpdatedAt != remoteUpdatedAt.takeIf { it.isNotBlank() }

        DanbooruPoolAuditReport(
            poolId = poolId.asUuidString(),
            remotePoolId = remotePoolId,
            remoteName = remote.name,
            remoteUpdatedAt = remoteUpdatedAt,
            localUpdatedAt = localUpdatedAt,
            auditedAt = FavoriteSyncPolicy.format(clock()),
            remotePostCount = remote.postIds.size,
            localMemberCount = localMembers.size,
            missingLocalContentIds = missingLocalContent,
            missingFromPoolIds = diff.missingFromPoolIds,
            extraLocalMemberIds = diff.extraLocalMemberIds,
            unmappedLocalMembers = diff.unmappedLocalMembers,
            orderMatches = diff.orderMatches,
            sourceMetadataOutdated = metadataOutdated,
        )
    }

    private fun canonicalTime(value: String): String =
        FavoriteSyncPolicy.parseInstant(value)?.toString() ?: value.trim()

    private fun updatedAtFromMetadata(metadataJson: String): String? = runCatching {
        val obj = json.parseToJsonElement(metadataJson).jsonObject
        obj["updated_at"]?.jsonPrimitive?.contentOrNull
    }.getOrNull()

    private fun describeError(e: Throwable): String = when (e) {
        is GalleryDlException.PostNotFound -> "画集不存在或已被删除"
        is GalleryDlException.Restricted -> "需要登录或更高权限"
        is GalleryDlException.RateLimited -> "请求太频繁，请稍后再试"
        is GalleryDlException.Network -> "网络错误：${e.message ?: "无法连接 Danbooru"}"
        is GalleryDlException.BadResponse -> "服务器响应异常：${e.message.orEmpty()}"
        else -> e.message ?: e.javaClass.simpleName
    }

    private companion object {
        const val SITE = "danbooru"
        val json = Json { ignoreUnknownKeys = true }
    }
}
