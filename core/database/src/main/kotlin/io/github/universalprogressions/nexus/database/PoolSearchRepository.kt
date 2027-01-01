package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.sqlite.NexusDb

/** Pool 搜索页的卡片投影。 */
data class PoolSummary(
    val id: Id,
    val title: String,
    val displayTitle: String,
    val kind: PoolKind,
    val authority: PoolAuthority,
    val createdAt: Long,
    val sidecarPath: String?,
    val note: String,
    val memberCount: Long,
    /** 第一个成员；没有成员时为 null。 */
    val coverAssetId: Id?,
)

/**
 * Pool 搜索域的只读查询。
 *
 * 只读取 target_kind='pool' 的标签；Work 标签不会让 Pool 命中。标题/注释搜索包含来源
 * Pool 的标题、用户 Pool 标题、用户显示标题和用户注释。标签匹配是 AND 语义。
 */
class PoolSearchRepository(private val db: NexusDb) {

    private val poolQueries get() = db.poolQueries

    fun all(): List<PoolSummary> = poolQueries.selectPoolSummaries {
        id, title, kind, authority, createdAt, sidecarPath, displayTitle, note, memberCount ->
        val poolId = id.toId()
        PoolSummary(
            id = poolId,
            title = title,
            displayTitle = displayTitle,
            kind = PoolKind.fromWireName(kind),
            authority = PoolAuthority.fromWireName(authority),
            createdAt = createdAt,
            sidecarPath = sidecarPath,
            note = note,
            memberCount = memberCount,
            coverAssetId = poolQueries.selectPoolCoverAsset(id)
                .executeAsOneOrNull()?.toId(),
        )
    }.executeAsList()

    fun search(
        tagNames: List<String> = emptyList(),
        titleQuery: String = "",
    ): List<PoolSummary> {
        val tagFilter = if (tagNames.isEmpty()) null else idsWithAllTags(tagNames)
            ?: return emptyList()
        val query = titleQuery.trim()
        return all().filter { pool ->
            (tagFilter == null || pool.id in tagFilter) &&
                (
                    query.isEmpty() ||
                        pool.title.contains(query, ignoreCase = true) ||
                        pool.displayTitle.contains(query, ignoreCase = true) ||
                        pool.note.contains(query, ignoreCase = true)
                    )
        }
    }

    /** 同时命中所有给定标签的 Pool id；空输入返回 null 表示不筛选。 */
    fun idsWithAllTags(tagNames: List<String>): Set<Id>? {
        if (tagNames.isEmpty()) return null
        val uniqueNames = tagNames.distinct()
        val ids = uniqueNames.mapNotNull { name ->
            db.tagQueries.selectTagByName(name).executeAsOneOrNull()?.id?.toId()
        }
        if (ids.size != uniqueNames.size) return emptySet()
        val wanted = ids.toSet()
        val byPool = mutableMapOf<Id, MutableSet<Id>>()
        db.searchQueries.selectAcceptedPoolTaggings().executeAsList().forEach { row ->
            val tagId = row.tag_id.toId()
            if (tagId in wanted) {
                byPool.getOrPut(row.target_id.toId()) { mutableSetOf() }.add(tagId)
            }
        }
        return byPool.filterValues { it.size == wanted.size }.keys
    }
}
