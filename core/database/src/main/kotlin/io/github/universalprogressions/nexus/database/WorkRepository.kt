package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.common.NaturalOrder
import io.github.universalprogressions.nexus.common.tag.TagCategory
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.MediaKind
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkAssetRole
import io.github.universalprogressions.nexus.model.WorkEdge
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkLayout
import io.github.universalprogressions.nexus.model.WorkSource
import io.github.universalprogressions.nexus.model.WorkSourceRecord
import io.github.universalprogressions.nexus.model.WorkSourceTag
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

    /**
     * 轻量库写入版本：SQLite 当前连接的 `total_changes()`。
     *
     * 仅用于进程内的 UI 缓存失效判断——同连接上任何写入（下载、删除、打 tag、
     * 给空 work 挂成员）都会改变它。不是业务 ID，也不是持久化的 schema 版本。
     */
    fun changeRevision(): Long = db.metaQueries.selectTotalChanges().executeAsOne()

    /**
     * 每个 work 的成员文件当前落在哪些 [LocationKind] 上。
     *
     * 没有 location 的 work 不出现在返回的 map 里。存储页据此找「仍在外部」
     * 的遗留作品；Work 上已经没有 ownership 字段可读。
     */
    fun locationKindsByWork(): Map<Id, Set<LocationKind>> =
        queries.selectWorkLocationKinds().executeAsList()
            .groupBy({ it.work_id.toId() }, { LocationKind.fromWireName(it.kind) })
            .mapValues { (_, kinds) -> kinds.toSet() }

    fun findById(id: Id): Work? =
        queries.selectWorkById(id.toBytes()).executeAsOneOrNull()?.let { row ->
            val work = Work(
                id = row.id.toId(),
                title = row.title,
                kind = WorkKind.fromWireName(row.work_kind),
                createdAt = row.created_at,
                source = null,
                layout = WorkLayout.fromWireName(row.layout),
                folderPath = row.folder_path,
                sidecarPath = row.sidecar_path,
            )
            // 元数据的展示来源按最早的 work_source 计算；不存 primary_source_id。
            work.copy(
                source = work.source ?: sources(work.id).firstOrNull()
                    ?.let { WorkSource(it.site, it.sourceId) },
            )
        }

    /** 全量 Work；迁移/审计用，不要放进列表页热路径。 */
    fun all(): List<Work> =
        queries.selectAllWorks().executeAsList().map { row ->
            Work(
                id = row.id.toId(),
                title = row.title,
                kind = WorkKind.fromWireName(row.work_kind),
                createdAt = row.created_at,
                source = null,
                layout = WorkLayout.fromWireName(row.layout),
                folderPath = row.folder_path,
                sidecarPath = row.sidecar_path,
            )
        }

    /**
     * 按来源查 work（新模型：work_source）。用于「这个 gallery/post 已经导入过」的判断。
     *
     * 旧调用方只带 site + 站点内 id；site 的默认 kind 仍按 nhentai=gallery、
     * 其它=post 兼容。新代码应优先用显式 [findWorkBySource]。
     */
    fun findBySource(site: String, post: String): Work? =
        findWorkBySource(site, defaultSourceKind(site), post)

    fun findWorkBySource(site: String, sourceKind: String, sourceId: String): Work? =
        findSource(site, sourceKind, sourceId)?.let { findById(it.workId) }

    fun insert(work: Work) {
        queries.insertWork(
            work.id.toBytes(),
            work.title,
            work.kind.wireName,
            work.createdAt,
            work.layout.wireName,
            work.folderPath,
            work.sidecarPath,
        )
        // `Work.source` 只是构造期的便捷值；持久化身份统一落到 work_source。
        val source = work.source
        if (source != null && source.site.isNotBlank() && source.post.isNotBlank()) {
            addSource(
                workId = work.id,
                site = source.site,
                sourceKind = defaultSourceKind(source.site),
                sourceId = source.post,
                createdAt = work.createdAt,
            )
        }
    }

    // ------------------------------------------------------------ 多来源

    fun sources(workId: Id): List<WorkSourceRecord> =
        db.workSourceQueries.selectWorkSourcesForWork(workId.toBytes())
            .executeAsList()
            .map { row ->
                WorkSourceRecord(
                    id = row.id.toId(),
                    workId = row.work_id.toId(),
                    site = row.site,
                    sourceKind = row.source_kind,
                    sourceId = row.source_id,
                    url = row.url,
                    metadataJson = row.metadata_json,
                    fetchedAt = row.fetched_at,
                    createdAt = row.created_at,
                )
            }

    fun findSource(site: String, sourceKind: String, sourceId: String): WorkSourceRecord? =
        db.workSourceQueries.selectWorkSourceByIdentity(site, sourceKind, sourceId)
            .executeAsOneOrNull()
            ?.let { row ->
                WorkSourceRecord(
                    id = row.id.toId(),
                    workId = row.work_id.toId(),
                    site = row.site,
                    sourceKind = row.source_kind,
                    sourceId = row.source_id,
                    url = row.url,
                    metadataJson = row.metadata_json,
                    fetchedAt = row.fetched_at,
                    createdAt = row.created_at,
                )
            }

    /**
     * 追加一条来源元数据；同一 (site, source_kind, source_id) 已挂在同一个 Work 时
     * 幂等返回已有记录。若身份已属于另一个 Work，则抛 [IllegalStateException]：
     * 同一远程对象只能挂一个 Work，不能静默“抢”过来。
     */
    fun addSource(
        workId: Id,
        site: String,
        sourceKind: String,
        sourceId: String,
        url: String? = null,
        metadataJson: String? = null,
        fetchedAt: Long? = null,
        createdAt: Long = System.currentTimeMillis(),
    ): WorkSourceRecord {
        findSource(site, sourceKind, sourceId)?.let { existing ->
            check(existing.workId == workId) {
                "work_source identity $site/$sourceKind/$sourceId already belongs to ${existing.workId}"
            }
            return existing
        }
        val id = IdFactory.random()
        db.workSourceQueries.insertWorkSource(
            id.toBytes(),
            workId.toBytes(),
            site,
            sourceKind,
            sourceId,
            url,
            metadataJson,
            fetchedAt,
            createdAt,
        )
        return WorkSourceRecord(
            id = id,
            workId = workId,
            site = site,
            sourceKind = sourceKind,
            sourceId = sourceId,
            url = url,
            metadataJson = metadataJson,
            fetchedAt = fetchedAt,
            createdAt = createdAt,
        )
    }

    fun addSourceTag(
        workSourceId: Id,
        tagId: Id?,
        rawName: String,
        rawCategory: String?,
        translatedName: String? = null,
        sourceTagId: String? = null,
    ): WorkSourceTag {
        val existing = db.workSourceQueries
            .selectWorkSourceTag(workSourceId.toBytes(), rawName)
            .executeAsOneOrNull()
        val id = existing?.id?.toId() ?: IdFactory.random()
        if (existing == null) {
            db.workSourceQueries.insertWorkSourceTag(
                id.toBytes(),
                workSourceId.toBytes(),
                rawName,
                rawCategory,
                translatedName,
                sourceTagId,
                tagId?.toBytes(),
            )
        } else {
            db.workSourceQueries.updateWorkSourceTag(
                rawCategory,
                translatedName,
                sourceTagId,
                tagId?.toBytes(),
                id.toBytes(),
            )
        }
        return WorkSourceTag(
            id = id,
            workSourceId = workSourceId,
            rawName = rawName,
            rawCategory = rawCategory,
            translatedName = translatedName,
            sourceTagId = sourceTagId,
            mappedTagId = tagId,
        )
    }

    fun sourceTags(workSourceId: Id): List<WorkSourceTag> =
        db.workSourceQueries.selectWorkSourceTags(workSourceId.toBytes())
            .executeAsList()
            .map { row ->
                WorkSourceTag(
                    id = row.id.toId(),
                    workSourceId = row.work_source_id.toId(),
                    rawName = row.raw_name,
                    rawCategory = row.raw_category,
                    translatedName = row.translated_name,
                    sourceTagId = row.source_tag_id,
                    mappedTagId = row.mapped_tag_id?.toId(),
                )
            }

    /** 恢复/追加来源时回写快照字段。 */
    fun updateSourceMetadata(
        id: Id,
        url: String?,
        metadataJson: String?,
        fetchedAt: Long?,
    ) {
        db.workSourceQueries.updateWorkSourceMetadata(
            url,
            metadataJson,
            fetchedAt,
            id.toBytes(),
        )
    }

    /**
     * 把 asset 加进 work。
     *
     * 复合主键 `(work_id, asset_id, role)` 允许同一个 asset 在同一 work 里
     * 担任多个 role（data-model.md §2）。
     */
    fun addAsset(
        workId: Id,
        assetId: Id,
        role: WorkAssetRole = WorkAssetRole.Page,
        position: Int = 0,
    ) {
        queries.insertWorkAsset(workId.toBytes(), assetId.toBytes(), role.wireName, position.toLong())
    }

    /** 设置已有成员的位置（迁移/恢复/整理后使用）。 */
    fun setAssetPosition(
        workId: Id,
        assetId: Id,
        role: WorkAssetRole,
        position: Int,
    ) {
        queries.updateWorkAssetPosition(
            position.toLong(),
            workId.toBytes(),
            assetId.toBytes(),
            role.wireName,
        )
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
     * 改布局与位置 —— 「整理」成功后调用（storage-layout.md §6）。
     *
     * 只动 `layout` / 两个路径，**不动 title / kind / source**。
     */
    fun updatePlacement(
        id: Id,
        layout: WorkLayout,
        folderPath: String?,
        sidecarPath: String?,
    ) {
        queries.updateWorkPlacement(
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

    /**
     * 最终化删除：显式删除 Work 的所有子表，不依赖 SQLite foreign_keys 开关。
     * tagging（target_kind=work）由调用方在合并用户层后先清理。
     */
    fun deleteFinalized(id: Id) {
        queries.deleteWorkAssetsForWork(id.toBytes())
        queries.deleteWorkArtistsForWork(id.toBytes())
        queries.deleteWorkUserForWork(id.toBytes())
        queries.deleteWorkUserEdgesForWork(id.toBytes(), id.toBytes())
        queries.deleteEdgesOf(id.toBytes(), id.toBytes())
        db.workSourceQueries.deleteWorkSourceTagsForWork(id.toBytes())
        db.workSourceQueries.deleteWorkSourceTaggingOriginsForWork(id.toBytes())
        db.workSourceQueries.deleteWorkSourcesForWork(id.toBytes())
        queries.deleteWork(id.toBytes())
    }

    fun orphanWorkAssetCount(): Long =
        queries.selectOrphanWorkAssetCount().executeAsOne()

    fun orphanWorkSourceCount(): Long =
        db.workSourceQueries.selectOrphanWorkSourceCount().executeAsOne()

    // ------------------------------------------------------------ 库列表

    /**
     * 库列表：每个 work 一行，带封面路径与成员数。
     *
     * 封面是第一个成员的 primary 路径，可能为 null
     * （成员全部 missing，或 work 没有成员）。
     */
    @Suppress("UNUSED_PARAMETER")
    fun summaries(): List<WorkSummary> {
        val works = queries.selectWorkSummaries {
                workId, title, kind, createdAt, layout, folderPath, sidecarPath,
                memberCount, coverPath ->
            WorkSummary(
                id = workId.toId(),
                title = title,
                kind = WorkKind.fromWireName(kind),
                createdAt = createdAt,
                memberCount = memberCount,
                coverPath = coverPath,
                source = null,
                layout = WorkLayout.fromWireName(layout),
                folderPath = folderPath,
                sidecarPath = sidecarPath,
            )
        }.executeAsList()
        val sourcesByWork = db.workSourceQueries.selectAllWorkSources().executeAsList()
            .groupBy({ it.work_id.toId() }) { row ->
                WorkSourceRecord(
                    id = row.id.toId(),
                    workId = row.work_id.toId(),
                    site = row.site,
                    sourceKind = row.source_kind,
                    sourceId = row.source_id,
                    url = row.url,
                    metadataJson = row.metadata_json,
                    fetchedAt = row.fetched_at,
                    createdAt = row.created_at,
                )
            }
        return works.map { work ->
            val sources = sourcesByWork[work.id].orEmpty()
            work.copy(
                sources = sources,
                source = work.source ?: sources.firstOrNull()?.let {
                    WorkSource(it.site, it.sourceId)
                },
            )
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
     * 支持任意数量的标签：先读全部已审核的 work 标签关系，再在内存里求交集。
     * 库规模小，这比写死 1/2/3 个 SQL 查询更正确，也不会静默忽略第 4 个标签。
     */
    fun idsWithAllTags(tagNames: List<String>): Set<Id>? {
        if (tagNames.isEmpty()) return null

        // 先规范化去重，再查词表 —— 同一个名字传两次不能当成两个标签。
        val uniqueNames = tagNames.distinct()

        val ids = uniqueNames.mapNotNull { name ->
            db.tagQueries.selectTagByName(name).executeAsOneOrNull()?.id
        }

        // 有标签不在词表里 → 不可能命中任何作品
        if (ids.size != uniqueNames.size) return emptySet()

        return worksWithAllTagIds(ids.map { it.toId() }.distinct())
    }

    /**
     * 同时求多个标签组的 AND 交集。
     *
     * 收藏页缩略图只对可见卡片调用；每个不同标签各走一次
     * `tagging_accepted(tag_id, ...)` 索引读取它命中的 work，再在内存里求交。
     * 相同标签在多个收藏/标签组间复用同一份结果，不再扫整张关系表。
     * 任一标签不在词表里，对应组直接为空；标签名保持存储时的规范化大小写。
     */
    fun idsByAllTagSets(tagSets: List<List<String>>): List<Set<Id>> {
        if (tagSets.isEmpty()) return emptyList()
        val normalized = tagSets.map { it.distinct() }
        val names = normalized.flatten().distinct()
        val tagIds = names.associateWith { name ->
            db.tagQueries.selectTagByName(name).executeAsOneOrNull()?.id?.toId()
        }
        val worksByTagId = HashMap<Id, Set<Id>>()
        for (id in tagIds.values.filterNotNull().distinct()) {
            worksByTagId[id] = db.searchQueries.selectWorksWithTag(id.toBytes())
                .executeAsList()
                .mapTo(HashSet()) { it.id.toId() }
        }
        return normalized.map { tags ->
            if (tags.isEmpty()) return@map emptySet<Id>()
            val ids = tags.map { name -> tagIds[name] ?: return@map emptySet<Id>() }
            val intersection = worksByTagId[ids.first()].orEmpty().toMutableSet()
            for (index in 1 until ids.size) {
                intersection.retainAll(worksByTagId[ids[index]].orEmpty())
                if (intersection.isEmpty()) break
            }
            intersection
        }
    }

    /** N 标签 AND：读全部 work 标签关系后求交集。 */
    private fun worksWithAllTagIds(tagIds: List<Id>): Set<Id> {
        val rows = db.searchQueries.selectAcceptedWorkTaggings().executeAsList()
        val tagsByWork = HashMap<Id, MutableSet<Id>>()
        rows.forEach { row ->
            tagsByWork.getOrPut(row.target_id.toId()) { mutableSetOf() }
                .add(row.tag_id.toId())
        }
        return tagsByWork
            .filterValues { assigned -> tagIds.all { it in assigned } }
            .keys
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
     * 全部父子边。
     *
     * 供库页面和查看器在内存里推导关系（虚拟系列、DFS 浏览序列）。
     * 一次读齐，避免沿着树逐节点查询。
     */
    fun allEdges(): List<WorkEdge> =
        queries.selectAllWorkEdges().executeAsList().map { row ->
            WorkEdge(parentId = row.parent_id.toId(), childId = row.child_id.toId())
        }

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
        queries.selectWorkMembers(workId.toBytes()) { assetId, role, position, byteSize, mediaKind, path ->
            WorkMember(
                assetId = assetId.toId(),
                role = WorkAssetRole.fromWireName(role),
                position = position.toInt(),
                byteSize = byteSize,
                mediaKind = MediaKind.fromWireName(mediaKind),
                path = path.takeIf { it.isNotBlank() },
            )
        }.executeAsList()
            // 按 role 分组；先看显式 position（新导入），position 相同/旧数据全 0 时
            // 回退到文件名自然排序，保证升级前已有作品顺序不变。
            // 直接对整表排会把 `cover` 之类的角色混进页序里。
            .sortedWith(
                compareBy<WorkMember> { it.role.ordinal }
                    .thenBy { it.position }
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
    /** 多来源元数据记录（ADR-AND-038）。UI 的来源筛选/徽标以它为准；source 仅兼容旧逻辑。 */
    val sources: List<WorkSourceRecord> = emptyList(),
    /** 形态。**决定删哪些路径**，见 [WorkLayout]。 */
    val layout: WorkLayout = WorkLayout.Flat,
    /** Work 对应的目录；仅目录类形态有值。 */
    val folderPath: String? = null,
    /** sidecar 文件路径；整理时读它拿 artist / tags / url。 */
    val sidecarPath: String? = null,
)



/** work 详情里的一个成员。 */
data class WorkMember(
    val assetId: Id,
    val role: WorkAssetRole,
    val byteSize: Long,
    val mediaKind: MediaKind,
    /** 展示路径；null 表示文件不可用。 */
    val path: String?,
    /** 作品内显式页序（ADR-AND-038）；旧数据全 0，用自然文件名排序兜底。 */
    val position: Int = 0,
)

private fun defaultSourceKind(site: String): String =
    if (site == "nhentai" || site == "e-hentai") "gallery" else "post"
