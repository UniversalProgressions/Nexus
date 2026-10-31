package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.Id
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
}
