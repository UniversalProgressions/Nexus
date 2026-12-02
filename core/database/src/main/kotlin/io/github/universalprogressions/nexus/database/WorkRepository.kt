package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.common.NaturalOrder
import io.github.universalprogressions.nexus.common.tag.TagCategory
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.MediaKind
import io.github.universalprogressions.nexus.model.Ownership
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkAssetRole
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkLayout
import io.github.universalprogressions.nexus.model.WorkSource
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
                source = sourceOf(row.source_site, row.source_post),
                ownership = Ownership.fromWireName(row.ownership),
                layout = WorkLayout.fromWireName(row.layout),
                folderPath = row.folder_path,
                sidecarPath = row.sidecar_path,
            )
        }

    /** 按来源查 work。用于「这个 gallery 已经导入过」的判断。 */
    fun findBySource(site: String, post: String): Work? =
        queries.selectWorkBySource(site, post).executeAsOneOrNull()?.let { row ->
            Work(
                id = row.id.toId(),
                title = row.title,
                kind = WorkKind.fromWireName(row.work_kind),
                createdAt = row.created_at,
                source = WorkSource(site = site, post = post),
                ownership = Ownership.fromWireName(row.ownership),
                layout = WorkLayout.fromWireName(row.layout),
                folderPath = row.folder_path,
                sidecarPath = row.sidecar_path,
            )
        }

    fun insert(work: Work) {
        queries.insertWork(
            work.id.toBytes(),
            work.title,
            work.kind.wireName,
            work.createdAt,
            work.source?.site,
            work.source?.post,
            work.ownership.wireName,
            work.layout.wireName,
            work.folderPath,
            work.sidecarPath,
        )
    }

    /**
     * 把 asset 加进 work。
     *
     * 复合主键 `(work_id, asset_id, role)` 允许同一个 asset 在同一 work 里
     * 担任多个 role（data-model.md §2）。
     */
    fun addAsset(workId: Id, assetId: Id, role: WorkAssetRole = WorkAssetRole.Page) {
        queries.insertWorkAsset(workId.toBytes(), assetId.toBytes(), role.wireName)
    }

    /**
     * 把一个 asset 从 work 的成员里摘掉。
     *
     * 只删关系。asset / location / 文件由调用方在确认「没有别的 work 引用它」
     * 之后再清理 —— 同一份内容可能被多个 work 共享。
     */
    fun removeAsset(workId: Id, assetId: Id) {
        queries.deleteWorkAsset(workId.toBytes(), assetId.toBytes())
    }

    /**
     * 改归属与位置 —— 「整理」成功后调用（storage-layout.md §6）。
     *
     * 只动 `ownership` / `layout` / 两个路径，**不动 title / kind / source**。
     */
    fun updatePlacement(
        id: Id,
        ownership: Ownership,
        layout: WorkLayout,
        folderPath: String?,
        sidecarPath: String?,
    ) {
        queries.updateWorkPlacement(
            ownership.wireName,
            layout.wireName,
            folderPath,
            sidecarPath,
            id.toBytes(),
        )
    }

    /** work 的成员及其角色。 */
    fun membersOf(workId: Id): List<Pair<Id, WorkAssetRole>> =
        queries.selectAssetsForWork(workId.toBytes())
            .executeAsList()
            .map { it.asset_id.toId() to WorkAssetRole.fromWireName(it.role) }

    /**
     * 拼一个 [WorkSource]；两个字段任一为空就返回 null。
     *
     * 写成辅助函数是因为跨模块的 `val` 不能 smart cast，
     * 每次都要写成 `if (a != null && b != null) X(a, b) else null` 很啰嗦。
     */
    private fun sourceOf(site: String?, post: String?): WorkSource? =
        if (site != null && post != null) WorkSource(site = site, post = post) else null

    /** 一个 asset 属于哪些 work —— 搜索结果归并成 work 卡片时用。 */
    fun worksContaining(assetId: Id): List<Id> =
        queries.selectWorksForAsset(assetId.toBytes())
            .executeAsList()
            .map { it.toId() }

    /**
     * 只删 DB 记录。**不碰文件**。
     *
     * `work_asset` 和 `work_edge` 都有 `ON DELETE CASCADE`，
     * 所以成员关系会跟着走。
     *
     * ⚠️ location 不会自动删 —— asset 可能还被别的 work 引用。
     * 清理 location 是调用方的责任（见 `WorkDeletionPlan`）。
     */
    fun delete(id: Id) {
        db.workQueries.deleteWork(id.toBytes())
    }

    // ------------------------------------------------------------ 库列表

    /**
     * 库列表：每个 work 一行，带封面路径与成员数。
     *
     * 封面是第一个成员的 primary 路径，可能为 null
     * （成员全部 missing，或 work 没有成员）。
     */
    @Suppress("UNUSED_PARAMETER")
    fun summaries(): List<WorkSummary> {
        // 注意最后两个参数：`source_post_` / `source_site_` 是 SQL 里原有的
        // external_ref 子查询（它们比 work 表的新列更早存在），
        // 加列后重名，SQLDelight 自动加了尾随下划线。
        // 我们只用 work 表上的 source_site / source_post，这两列忽略。
        val rows = queries.selectWorkSummaries { workId, title, kind, createdAt, sourceSite,
            sourcePost, ownership, layout, folderPath, sidecarPath, memberCount, coverPath,
            _, _ ->
            WorkSummary(
                id = workId.toId(),
                title = title,
                kind = WorkKind.fromWireName(kind),
                createdAt = createdAt,
                memberCount = memberCount,
                coverPath = coverPath,
                source = sourceOf(sourceSite, sourcePost),
                ownership = Ownership.fromWireName(ownership),
                layout = WorkLayout.fromWireName(layout),
                folderPath = folderPath,
                sidecarPath = sidecarPath,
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

    // ------------------------------------------------------------ DAG 边

    /** 建一条父子边。幂等（重复导入同一棵树不会报错）。 */
    fun addEdge(parentId: Id, childId: Id, positionHint: Int = 0) {
        queries.insertWorkEdge(parentId.toBytes(), childId.toBytes(), positionHint.toLong())
    }

    /** 直接子节点。 */
    fun childrenOf(workId: Id): List<Id> =
        queries.selectChildWorks(workId.toBytes()).executeAsList().map { it.toId() }

    /** 直接父节点（单亲，但表允许 DAG，所以返回列表）。 */
    fun parentsOf(workId: Id): List<Id> =
        queries.selectParentWorks(workId.toBytes()).executeAsList().map { it.toId() }

    /**
     * 孪生（siblings）—— 同一父下的其他 work。
     *
     * 见 `docs/spec/gallerydl.md` §13.2：**孪生不单独存**，由父子关系推导。
     * 根节点没有父，所以返回空。
     */
    fun siblingsOf(workId: Id): List<Id> =
        queries.selectSiblingWorks(workId.toBytes(), workId.toBytes())
            .executeAsList()
            .map { it.toId() }

    /** 删掉指向某个 work 的所有边（重导时用）。 */
    fun deleteEdgesOf(workId: Id) {
        queries.deleteEdgesOf(workId.toBytes(), workId.toBytes())
    }

    /**
     * work 的成员，带展示用路径，**按页序**。
     *
     * ## 顺序为什么在 Kotlin 里排，不在 SQL 里
     *
     * SQL 那边只能 `ORDER BY wa.role, wa.asset_id`：
     * - `role` 对一本漫画的所有页都相同，等于没排；
     * - `asset_id` 是**随机 UUID**，排出来是随机顺序。
     *
     * 真正的页序来自**文件名**（storage-layout.md §4.4），比如
     * `1.jpg` < `2.jpg` < `10.jpg` —— 而这个「自然排序」SQLite 没有
     * 内置函数，所以在 Kotlin 里做。
     *
     * SQL 里已经按 `path` 粗排过了，这里只是把 `2.jpg` 修正到 `10.jpg` 前面。
     */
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
            // 按 role 分组，组内按文件名自然排序。
            // 直接对整表排会把 `cover` 之类的角色混进页序里。
            .sortedWith(
                compareBy<WorkMember> { it.role.ordinal }
                    .thenBy(NaturalOrder.ByPath) { it.path.orEmpty() },
            )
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
    /** 来源；null 表示手动导入、无外部来源。 */
    val source: WorkSource? = null,
    /** 归属。**决定能不能删文件**，见 [Ownership]。 */
    val ownership: Ownership = Ownership.Original,
    /** 形态。**决定删哪些路径**，见 [WorkLayout]。 */
    val layout: WorkLayout = WorkLayout.Flat,
    /** Work 对应的目录；仅目录类形态有值。 */
    val folderPath: String? = null,
    /** sidecar 文件路径；整理时读它拿 artist / tags / url。 */
    val sidecarPath: String? = null,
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



/** work 详情里的一个成员。 */
data class WorkMember(
    val assetId: Id,
    val role: WorkAssetRole,
    val byteSize: Long,
    val mediaKind: MediaKind,
    /** 展示路径；null 表示文件不可用。 */
    val path: String?,
)
