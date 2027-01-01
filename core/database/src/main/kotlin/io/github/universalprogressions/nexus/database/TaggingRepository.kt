package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.TaggingOrigin
import io.github.universalprogressions.nexus.sqlite.NexusDb

/**
 * 标签断言 —— 「某个目标上有某个标签」。
 *
 * 与 [TagRepository] 的区别：那边是**词表**（世界上有哪些标签），
 * 这边是**断言**（这张图/这个作品上有哪些标签）。
 * 见 docs/spec/tag-vocabulary.md §5。
 */
class TaggingRepository(private val db: NexusDb) {

    private val queries get() = db.tagQueries
    private val originQueries get() = db.taggingOriginQueries

    /**
     * 写一条断言。
     *
     * 同一 `(target, tag, source)` 已存在时只更新 `review` —— 用两条语句实现，
     * 因为 SQLDelight 2.4.1 不支持 `ON CONFLICT ... DO UPDATE`
     * （见 docs/spec/core-database.md §3）。
     *
     * @return true 表示这次真的插入了新行；false 表示只是更新了已有的行。
     */
    fun upsert(tagging: Tagging): Boolean {
        val kind = tagging.targetKind.wireName
        val targetId = tagging.targetId.toBytes()
        val tagId = tagging.tagId.toBytes()
        val source = tagging.source.wireName

        // 先试着更新；更新到行说明它已存在
        queries.updateTaggingReview(tagging.review.wireName, kind, targetId, tagId, source)
        if (queries.lastChangeCount().executeAsOne() > 0L) return false

        queries.insertTagging(
            kind,
            targetId,
            tagId,
            source,
            tagging.review.wireName,
            tagging.createdAt,
        )
        return queries.lastChangeCount().executeAsOne() > 0L
    }

    /** 一次性写多条断言，在同一个事务里。 */
    fun upsertAll(taggings: List<Tagging>): Int {
        if (taggings.isEmpty()) return 0
        return db.transactionWithResult {
            taggings.count { upsert(it) }
        }
    }

    fun forTarget(kind: TagTargetKind, targetId: Id): List<Tagging> =
        queries.selectTaggingForTarget(kind.wireName, targetId.toBytes())
            .executeAsList()
            .map { row ->
                Tagging(
                    targetKind = TagTargetKind.fromWireName(row.target_kind),
                    targetId = row.target_id.toId(),
                    tagId = row.tag_id.toId(),
                    source = TagSource.fromWireName(row.source),
                    review = TagReview.fromWireName(row.review),
                    createdAt = row.created_at,
                )
            }

    /** 目标上所有**可被搜索**的标签 id。 */
    fun acceptedTagIds(kind: TagTargetKind, targetId: Id): List<Id> =
        queries.selectAcceptedTagIdsForTarget(kind.wireName, targetId.toBytes())
            .executeAsList()
            .map { it.toId() }

    /** 删除目标上的全部断言（例如删除一个用户 Pool 时清理它的标签）。 */
    fun deleteForTarget(kind: TagTargetKind, targetId: Id) {
        queries.deleteTaggingsForTarget(kind.wireName, targetId.toBytes())
    }

    /** 只删除某个来源的断言，保留用户手动标签。 */
    fun deleteBySource(kind: TagTargetKind, targetId: Id, source: TagSource) {
        forTarget(kind, targetId)
            .filter { it.source == source }
            .forEach { tagging ->
                queries.deleteTaggingRow(
                    kind.wireName,
                    targetId.toBytes(),
                    tagging.tagId.toBytes(),
                    source.wireName,
                )
            }
    }

    /** 删除目标上某个标签的一条来源断言。 */
    fun delete(
        kind: TagTargetKind,
        targetId: Id,
        tagId: Id,
        source: TagSource,
    ) {
        queries.deleteTaggingRow(
            kind.wireName,
            targetId.toBytes(),
            tagId.toBytes(),
            source.wireName,
        )
    }

    // ------------------------------------------------------------ provenance

    /**
     * 记录一条来源标签对 canonical 标签断言的贡献。
     *
     * 断言本身的搜索语义仍在 [tagging] 表中；origin 只用于展示来源、移除某条
     * 来源时回滚，以及训练/训练前审核。
     */
    fun addOrigin(origin: TaggingOrigin) {
        originQueries.insertTaggingOrigin(
            origin.targetKind.wireName,
            origin.targetId.toBytes(),
            origin.tagId.toBytes(),
            origin.source.wireName,
            origin.workSourceId.toBytes(),
        )
    }

    fun originsFor(kind: TagTargetKind, targetId: Id): List<TaggingOrigin> =
        originQueries.selectTaggingOriginsForTarget(kind.wireName, targetId.toBytes())
            .executeAsList()
            .map { row ->
                TaggingOrigin(
                    targetKind = TagTargetKind.fromWireName(row.target_kind),
                    targetId = row.target_id.toId(),
                    tagId = row.tag_id.toId(),
                    source = TagSource.fromWireName(row.source),
                    workSourceId = row.work_source_id.toId(),
                )
            }

    fun clearOriginsForWorkSource(workSourceId: Id) {
        originQueries.deleteTaggingOriginsForWorkSource(workSourceId.toBytes())
    }
}
