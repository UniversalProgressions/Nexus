package io.github.universalprogressions.nexus.metadata

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.Tag
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.TaggingOrigin

/**
 * 本地词表的改名与合并。
 *
 * 改名只改 name、旧名写 active alias，tagging 的本地 tag id 引用保持不动。
 * 合并必须显式迁移 tagging / alias / work_source_tag / source_tag_mapping /
 * tagging_origin，然后才能删除源 tag；仅加 alias 不够。
 */
class TagMaintenanceService(
    private val database: NexusDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    data class MergeResult(
        val taggingsMoved: Int,
        val taggingsCollapsed: Int,
        val originsMoved: Int,
        val aliasesMoved: Int,
        val sourceTagsMoved: Int,
        val mappingsMoved: Int,
    )

    fun renameTag(sourceId: Id, newName: String, now: Long = clock()): Tag {
        val source = database.tags.findById(sourceId)
            ?: throw IllegalArgumentException("tag not found: $sourceId")
        val normalized = IdFactory.normalizeTagName(newName)
        require(normalized.isNotEmpty())
        database.tags.findByName(normalized)?.let { existing ->
            if (existing.id != sourceId) {
                throw IllegalStateException("tag name already exists: $normalized")
            }
        }
        database.inTransaction {
            database.tags.updateFromRemote(
                tagId = sourceId,
                name = normalized,
                category = source.category.wireName,
                postCount = source.postCount,
                isDeprecated = source.isDeprecated,
                danbooruTagId = source.danbooruTagId,
            )
            if (normalized != source.name) {
                database.tags.putAlias(source.name, sourceId, status = "active", updatedAt = now)
            }
        }
        return database.tags.findById(sourceId) ?: error("tag disappeared after rename")
    }

    fun merge(sourceId: Id, targetId: Id): MergeResult {
        require(sourceId != targetId) { "cannot merge a tag into itself" }
        val source = database.tags.findById(sourceId)
            ?: throw IllegalArgumentException("source tag not found: $sourceId")
        database.tags.findById(targetId)
            ?: throw IllegalArgumentException("target tag not found: $targetId")

        val tagQueries = database.db.tagQueries
        val originQueries = database.db.taggingOriginQueries
        val workSourceQueries = database.db.workSourceQueries
        val mappingQueries = database.db.sourceTagMappingQueries
        var moved = 0
        var collapsed = 0
        var originsMoved = 0
        var aliasesMoved = 0
        var sourceTagsMoved = 0
        var mappingsMoved = 0

        database.inTransaction {
            val sourceTaggings = tagQueries.selectTaggingsForTag(sourceId.toByteArray())
                .executeAsList()
                .map { row ->
                    io.github.universalprogressions.nexus.model.Tagging(
                        targetKind = TagTargetKind.fromWireName(row.target_kind),
                        targetId = Id(row.target_id),
                        tagId = Id(row.tag_id),
                        source = TagSource.fromWireName(row.source),
                        review = TagReview.fromWireName(row.review),
                        createdAt = row.created_at,
                    )
                }
            for (tagging in sourceTaggings) {
                val kind = tagging.targetKind.wireName
                val targetIdBytes = tagging.targetId.toByteArray()
                val sourceWire = tagging.source.wireName
                val existingTarget = tagQueries.selectTaggingByKey(
                    kind,
                    targetIdBytes,
                    targetId.toByteArray(),
                    sourceWire,
                ).executeAsOneOrNull()
                if (existingTarget == null) {
                    tagQueries.updateTaggingTagId(
                        targetId.toByteArray(),
                        kind,
                        targetIdBytes,
                        sourceId.toByteArray(),
                        sourceWire,
                    )
                    moved++
                } else {
                    val mergedReview = mergeReview(
                        TagReview.fromWireName(existingTarget.review),
                        tagging.review,
                    )
                    if (mergedReview.wireName != existingTarget.review) {
                        tagQueries.updateTaggingReview(
                            mergedReview.wireName,
                            kind,
                            targetIdBytes,
                            targetId.toByteArray(),
                            sourceWire,
                        )
                    }
                    tagQueries.deleteTaggingRow(
                        kind,
                        targetIdBytes,
                        sourceId.toByteArray(),
                        sourceWire,
                    )
                    collapsed++
                }
            }

            val origins = originQueries.selectTaggingOriginsForTag(sourceId.toByteArray())
                .executeAsList()
            origins.forEach { row ->
                database.taggings.addOrigin(
                    TaggingOrigin(
                        targetKind = TagTargetKind.fromWireName(row.target_kind),
                        targetId = Id(row.target_id),
                        tagId = targetId,
                        source = TagSource.fromWireName(row.source),
                        workSourceId = Id(row.work_source_id),
                    ),
                )
                originsMoved++
            }
            originQueries.deleteTaggingOriginsForTag(sourceId.toByteArray())

            val aliasRows = tagQueries.selectAliasesForTag(sourceId.toByteArray()).executeAsList()
            tagQueries.updateTagAliasesTarget(targetId.toByteArray(), sourceId.toByteArray())
            aliasesMoved = aliasRows.size

            sourceTagsMoved = workSourceQueries.selectWorkSourceTagsForMappedTag(
                sourceId.toByteArray(),
            ).executeAsList().size
            workSourceQueries.updateWorkSourceTagMapped(
                targetId.toByteArray(),
                sourceId.toByteArray(),
            )

            mappingsMoved = database.sourceTagMappings.all()
                .count { it.mappedTagId == sourceId }
            mappingQueries.updateSourceTagMappingTarget(
                targetId.toByteArray(),
                sourceId.toByteArray(),
            )

            // 多候选列表也保存本地 tag id；合并后把源 id 替换成目标 id。
            database.sourceTagMappings.all().forEach { mapping ->
                if (sourceId in mapping.candidateTagIds) {
                    database.sourceTagMappings.save(
                        mapping.copy(
                            candidateTagIds = mapping.candidateTagIds
                                .map { if (it == sourceId) targetId else it }
                                .distinct(),
                        ),
                    )
                }
            }

            tagQueries.deleteTagById(sourceId.toByteArray())
            database.tags.putAlias(source.name, targetId, status = "active", updatedAt = clock())
        }
        return MergeResult(
            taggingsMoved = moved,
            taggingsCollapsed = collapsed,
            originsMoved = originsMoved,
            aliasesMoved = aliasesMoved,
            sourceTagsMoved = sourceTagsMoved,
            mappingsMoved = mappingsMoved,
        )
    }

    private fun mergeReview(a: TagReview, b: TagReview): TagReview = when {
        a == TagReview.Accepted || b == TagReview.Accepted -> TagReview.Accepted
        a == TagReview.Pending || b == TagReview.Pending -> TagReview.Pending
        else -> TagReview.Rejected
    }
}
