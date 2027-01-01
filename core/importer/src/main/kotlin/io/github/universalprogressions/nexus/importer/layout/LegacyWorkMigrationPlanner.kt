package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkSourceRecord
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * 旧 DB（多 Asset Work）→ Work / Pool 的只读迁移规划器。
 *
 * 不写数据库、不写 sidecar，也不碰文件。它只决定每个旧 Work 的目标类型、成员顺序、
 * 需要迁移的用户层条目，以及任何必须人工处理的阻塞项。真正应用迁移前应先要求
 * [Plan.blockers] 为空。
 */
class LegacyWorkMigrationPlanner(private val database: NexusDatabase) {

    data class Plan(
        val works: List<PlannedWork>,
        val pools: List<PlannedPool>,
        val userData: UserDataBackupV1,
        val blockers: List<Blocker>,
    ) {
        val applicable: Boolean get() = blockers.isEmpty()
    }

    data class PlannedWork(
        val id: Id,
        val title: String,
        val assetId: Id,
    )

    data class PlannedPool(
        val id: Id,
        val title: String,
        val kind: PoolKind,
        val assetIds: List<Id>,
    )

    data class Blocker(
        val workId: Id?,
        val message: String,
    )

    private sealed interface Target {
        data class Work(val assetId: Id) : Target
        data class Pool(val kind: PoolKind, val assetIds: List<Id>) : Target
        data class Blocked(val reason: String) : Target
    }

    private val json = Json { ignoreUnknownKeys = true }

    fun plan(now: Long = System.currentTimeMillis()): Plan = planInternal(now, onlyWorkIds = null)

    /**
     * 只为单个旧 Work 规划迁移目标。
     *
     * 新导入在整理完成后可以用它做“单 Work 影子同步”，避免每次导入都扫描全库。
     */
    fun planFor(workId: Id, now: Long = System.currentTimeMillis()): Plan =
        planInternal(now, onlyWorkIds = setOf(workId))

    private fun planInternal(now: Long, onlyWorkIds: Set<Id>?): Plan {
        val works = database.works.all().filter { onlyWorkIds == null || it.id in onlyWorkIds }
        val allEdges = database.works.allEdges()
        val edgeWorkIds = allEdges.flatMap { listOf(it.parentId, it.childId) }.toSet()
        val workTargets = mutableListOf<PlannedWork>()
        val poolTargets = mutableListOf<PlannedPool>()
        val blockers = mutableListOf<Blocker>()
        val userWorks = mutableListOf<UserDataBackupV1.WorkUserData>()
        val userSourcePools = mutableListOf<UserDataBackupV1.SourcePoolUserData>()

        works.forEach { work ->
            val target = classify(work)
            when (target) {
                is Target.Blocked -> blockers += Blocker(work.id, target.reason)
                is Target.Work -> {
                    workTargets += PlannedWork(work.id, work.title, target.assetId)
                    userLayerForWork(work.id)?.let { userWorks += it }
                }
                is Target.Pool -> {
                    if (work.id in edgeWorkIds) {
                        blockers += Blocker(
                            work.id,
                            "Pool 目标不能参与旧 Work parent/child 边",
                        )
                    }
                    poolTargets += PlannedPool(work.id, work.title, target.kind, target.assetIds)
                    userLayerForPool(work.id)?.let { userSourcePools += it }
                }
            }
        }

        // 新模型：一张 Asset 最多一个 Work。多个旧 Work 目标占用同一个 Asset 时，必须
        // 人工决定保留哪个、合并来源还是改变分类，不能静默丢弃。
        workTargets.groupBy { it.assetId }.filterValues { it.size > 1 }.forEach { (assetId, targets) ->
            targets.forEach { target ->
                blockers += Blocker(
                    target.id,
                    "Asset $assetId 被多个 Work 目标引用，违反每 Asset 最多一个 Work",
                )
            }
        }

        return Plan(
            works = workTargets,
            pools = poolTargets,
            userData = UserDataBackupV1(
                exportedAt = now,
                works = userWorks,
                sourcePools = userSourcePools,
            ),
            blockers = blockers,
        )
    }

    private fun classify(work: Work): Target {
        val members = database.works.members(work.id)
        val assetIds = members.map { it.assetId }.distinct()
        if (assetIds.isEmpty()) {
            return Target.Blocked("Work 没有任何 Asset")
        }
        val assetSites = assetIds.mapNotNull { database.assets.findById(it)?.fileSourceSite }
            .map { it.lowercase() }
            .filter { it.isNotBlank() }
        val sources = database.works.sources(work.id)

        if (sources.isNotEmpty()) {
            val targets = sources.map { sourceTarget(it, assetIds) }.distinct()
            if (targets.any { it is Target.Blocked }) {
                return targets.filterIsInstance<Target.Blocked>().first()
            }
            val nonBlocked = targets.filterNot { it is Target.Blocked }
            if (nonBlocked.size > 1) {
                return Target.Blocked("多个来源给出不同的目标类型：$nonBlocked")
            }
            return when (val target = nonBlocked.single()) {
                is Target.Work -> if (assetIds.size == 1) {
                    Target.Work(assetIds.single())
                } else {
                    Target.Blocked("Work 目标有多个 Asset（${assetIds.size}）")
                }
                is Target.Pool -> if (assetIds.isEmpty()) {
                    Target.Blocked("Pool 目标没有 Asset")
                } else {
                    Target.Pool(target.kind, assetIds)
                }
                is Target.Blocked -> target
            }
        }

        // 无来源 metadata 的旧 Work：按文件来源域和成员数保守分类。
        val sites = assetSites.toSet()
        return when {
            sites.any { it in gallerySites } ->
                Target.Pool(PoolKind.Gallery, assetIds)
            sites.any { it == "pixiv" } ->
                Target.Blocked("Pixiv 来源缺少 page_count，不能凭文件数猜测")
            sites.any { it == "danbooru" } ->
                if (assetIds.size == 1) Target.Work(assetIds.single())
                else Target.Blocked("Danbooru post Work 目标有多个 Asset")
            sites.isNotEmpty() && sites.all { it == "local" || it == "unknown" } ->
                if (assetIds.size == 1) {
                    Target.Work(assetIds.single())
                } else {
                    Target.Pool(PoolKind.LocalCollection, assetIds)
                }
            sites.isEmpty() ->
                if (assetIds.size == 1) Target.Work(assetIds.single())
                else Target.Blocked("无法判断无来源 Work 的目标类型")
            else -> Target.Blocked("不支持的文件来源域：$sites")
        }
    }

    private fun sourceTarget(source: WorkSourceRecord, assetIds: List<Id>): Target {
        val site = source.site.lowercase()
        return when {
            site in gallerySites -> Target.Pool(PoolKind.Gallery, assetIds)
            site == "pixiv" -> {
                val pageCount = pageCount(source.metadataJson)
                    ?: return Target.Blocked("Pixiv 来源缺少 page_count")
                when {
                    pageCount == 1 -> if (assetIds.size == 1) {
                        Target.Work(assetIds.single())
                    } else {
                        Target.Blocked("Pixiv 单页 Work 目标有多个 Asset")
                    }
                    pageCount > 1 -> Target.Pool(PoolKind.PixivIllust, assetIds)
                    else -> Target.Blocked("非法 Pixiv page_count：$pageCount")
                }
            }
            site == "danbooru" && source.sourceKind == "pool" ->
                Target.Pool(PoolKind.DanbooruPool, assetIds)
            site == "danbooru" -> if (assetIds.size == 1) {
                Target.Work(assetIds.single())
            } else {
                Target.Blocked("Danbooru post Work 目标有多个 Asset")
            }
            else -> Target.Blocked("不支持的来源：$site")
        }
    }

    private fun pageCount(metadataJson: String?): Int? {
        if (metadataJson.isNullOrBlank()) return null
        val root = runCatching { json.parseToJsonElement(metadataJson) as? JsonObject }.getOrNull()
            ?: return null
        return (root["page_count"] as? JsonPrimitive)?.intOrNull
            ?: (root["page_count"] as? JsonPrimitive)?.content?.toIntOrNull()
    }

    private fun userLayerForWork(workId: Id): UserDataBackupV1.WorkUserData? {
        val tags = manualTags(workId)
        val artists = manualArtists(workId)
        if (tags.isEmpty() && artists.isEmpty()) return null
        return UserDataBackupV1.WorkUserData(
            id = workId.asUuidString(),
            userTags = tags,
            userArtists = artists,
        )
    }

    private fun userLayerForPool(workId: Id): UserDataBackupV1.SourcePoolUserData? {
        val tags = manualTags(workId)
        val artists = manualArtists(workId)
        if (tags.isEmpty() && artists.isEmpty()) return null
        return UserDataBackupV1.SourcePoolUserData(
            id = workId.asUuidString(),
            userTags = tags,
            userArtists = artists,
        )
    }

    private fun manualTags(workId: Id): List<UserDataBackupV1.UserTag> =
        database.taggings.forTarget(TagTargetKind.Work, workId)
            .filter { it.source == TagSource.Manual && it.review == TagReview.Accepted }
            .mapNotNull { tagging ->
                database.tags.findById(tagging.tagId)?.let { tag ->
                    UserDataBackupV1.UserTag(tag.name, tag.category.wireName)
                }
            }
            .distinctBy { it.name to it.category }

    private fun manualArtists(workId: Id): List<UserDataBackupV1.UserArtist> =
        database.artists.workArtists(workId)
            .filter { it.origin.equals("manual", ignoreCase = true) }
            .map { UserDataBackupV1.UserArtist(it.artistId, it.confirmed) }
            .distinctBy { it.artistId }

    private companion object {
        val gallerySites = setOf("nhentai", "e-hentai", "exhentai")
    }
}
