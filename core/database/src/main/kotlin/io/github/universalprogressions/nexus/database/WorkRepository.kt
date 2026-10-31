package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.common.tag.TagCategory
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.MediaKind
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkAssetRole
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.sqlite.NexusDb

/**
 * 作品与成员关系。
 *
 * 「work 不是目录」—— 它是导入器/用户认定的一组 asset
 * （见 docs/spec/works.md）。
 */
class WorkRepository(private val db: NexusDb) {

    private val queries get() = db.workQueries

    fun count(): Long = queries.countWorks().executeAsOne()

    fun findById(id: Id): Work? =
        queries.selectWorkById(id.toBytes()).executeAsOneOrNull()?.let { row ->
            Work(
                id = row.id.toId(),
                title = row.title,
                kind = WorkKind.fromWireName(row.work_kind),
                createdAt = row.created_at,
            )
        }

    fun insert(work: Work) {
        queries.insertWork(
            work.id.toBytes(),
            work.title,
            work.kind.wireName,
            work.createdAt,
        )
    }

    /**
     * 把一个 asset 加进 work。
     *
     * 复合主键 `(work_id, asset_id, role)` 允许同一个 asset 在同一 work 里
     * 担任多个 role（data-model.md §2）。
     */
    fun addAsset(workId: Id, assetId: Id, role: WorkAssetRole = WorkAssetRole.Page) {
        queries.insertWorkAsset(workId.toBytes(), assetId.toBytes(), role.wireName)
    }

    /** work 的成员及其角色。 */
    fun membersOf(workId: Id): List<Pair<Id, WorkAssetRole>> =
        queries.selectAssetsForWork(workId.toBytes())
            .executeAsList()
            .map { it.asset_id.toId() to WorkAssetRole.fromWireName(it.role) }

    /** 一个 asset 属于哪些 work —— 搜索结果归并成 work 卡片时用。 */
    fun worksContaining(assetId: Id): List<Id> =
        queries.selectWorksForAsset(assetId.toBytes())
            .executeAsList()
            .map { it.toId() }

    // ------------------------------------------------------------ 库列表

    /**
     * 库列表：每个 work 一行，带封面路径与成员数。
     *
     * 封面是第一个成员的 primary 路径，可能为 null
     * （成员全部 missing，或 work 没有成员）。
     */
    fun summaries(): List<WorkSummary> {
        val rows = queries.selectWorkSummaries { workId, title, kind, createdAt, memberCount,
            coverPath, sourcePost, sourceSite ->
            WorkSummary(
                id = workId.toId(),
                title = title,
                kind = WorkKind.fromWireName(kind),
                createdAt = createdAt,
                memberCount = memberCount,
                coverPath = coverPath,
                source = if (sourcePost != null && sourceSite != null) {
                    WorkSource(site = sourceSite, post = sourcePost)
                } else {
                    null
                },
            )
        }.executeAsList()

        // 同一来源的副本数单独查。
        //
        // 不塞进 summaries 的 SQL：那需要自连接子查询，既绕又容易
        // 让 SQLDelight 推断错类型（之前就因此 NPE 过）。
        val counts = HashMap<Pair<String, String>, Long>()
        return rows.map { summary ->
            val source = summary.source ?: return@map summary
            val key = source.site to source.post
            val count = counts.getOrPut(key) {
                db.workQueries.countWorksBySource(source.site, source.post).executeAsOne()
            }
            summary.copy(sameSourceCount = count)
        }
    }

    /** work 的标签（已审核通过的）。 */
    fun tags(workId: Id): List<Pair<String, TagCategory>> =
        queries.selectWorkTags(workId.toBytes()).executeAsList().map { row ->
            row.name to TagCategory.fromWireName(row.category)
        }

    /**
     * 同时带**所有**给定标签的 work id（AND 语义）。
     *
     * 空列表返回 `null` 表示「不筛选」，而不是空集 ——
     * 两者语义不同，调用方需要区分。
     *
     * 任何一个标签在词表里不存在，结果就是空集（不可能命中）。
     *
     * ## 为什么最多只到 3 个
     *
     * SQLDelight 不支持动态 `IN` 列表，`HAVING COUNT(DISTINCT)` 需要固定数量的
     * 占位符，所以按 arity 各写一条。3 个以上的 AND 搜索很少见；
     * 超过就只用前 3 个，并在结果里能看出来。
     */
    fun idsWithAllTags(tagNames: List<String>): Set<Id>? {
        if (tagNames.isEmpty()) return null

        // 先规范化去重，再查词表 —— 否则同一个名字传两次会被当成两个标签，
        // 走到 arity=2 的查询里，HAVING COUNT = 2 永远不成立。
        val uniqueNames = tagNames.distinct()

        val ids = uniqueNames.mapNotNull { name ->
            db.tagQueries.selectTagByName(name).executeAsOneOrNull()?.id
        }

        // 有标签不在词表里 → 不可能命中任何作品
        if (ids.size != uniqueNames.size) return emptySet()

        // 去重后按 arity 选查询。
        // 注意：单列 SELECT 返回的是裸 ByteArray，不是行对象。
        val distinct = ids.distinct()
        val rows: List<ByteArray> = when (distinct.size) {
            1 -> db.searchQueries.selectWorksWithTag(distinct[0])
                .executeAsList().map { it.id }
            2 -> db.searchQueries.selectWorksWithTwoTags(distinct[0], distinct[1])
                .executeAsList()
            else -> db.searchQueries.selectWorksWithThreeTags(
                distinct[0], distinct[1], distinct[2],
            ).executeAsList()
        }

        return rows.map { it.toId() }.toSet()
    }

    /** work 的成员，带展示用路径。 */
    fun members(workId: Id): List<WorkMember> =
        queries.selectWorkMembers(workId.toBytes()) { assetId, role, byteSize, mediaKind, path ->
            WorkMember(
                assetId = assetId.toId(),
                role = WorkAssetRole.fromWireName(role),
                byteSize = byteSize,
                mediaKind = MediaKind.fromWireName(mediaKind),
                path = path,
            )
        }.executeAsList()
}

/** 库列表里的一行。 */
data class WorkSummary(
    val id: Id,
    val title: String,
    val kind: WorkKind,
    val createdAt: Long,
    val memberCount: Long,
    /** 封面图的路径；null 表示没有可用封面。 */
    val coverPath: String?,
    /** 来源 gallery；null 表示手动导入、无外部来源。 */
    val source: WorkSource? = null,
    /**
     * 同一来源被导入了几次。`>1` 说明库里不止这一份。
     *
     * **不是自动去重的依据** —— 不同文件夹确实是不同副本，
     * 是否清理交给用户判断（docs/spec/importer.md §3）。
     */
    val sameSourceCount: Long = 0,
) {
    /** 库里还有同一来源的其他副本。 */
    val hasDuplicates: Boolean get() = sameSourceCount > 1
}

/** 一个 work 的来源。 */
data class WorkSource(
    val site: String,
    val post: String,
) {
    /** 可读的展示文本，如 `nhentai · 691431`。 */
    val label: String get() = "$site · $post"
}

/** work 详情里的一个成员。 */
data class WorkMember(
    val assetId: Id,
    val role: WorkAssetRole,
    val byteSize: Long,
    val mediaKind: MediaKind,
    /** 展示路径；null 表示文件不可用。 */
    val path: String?,
)
