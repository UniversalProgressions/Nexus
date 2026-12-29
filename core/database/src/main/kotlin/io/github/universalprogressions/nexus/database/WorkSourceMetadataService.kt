package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.TaggingOrigin
import io.github.universalprogressions.nexus.model.WorkSourceRecord

/**
 * 给**已有** Work 追加一条来源元数据（ADR-AND-038 第 2 步）。
 *
 * 只写元数据/标签：
 * - 不动文件，不修正图片版本，不做 edition/upgrade；
 * - 同一远程对象已属于别的 Work → 返回冲突，不自动合并；
 * - 追加到当前 Work 后，来源标签写 work_source_tag（保留原始名/分类），并把
 *   canonical 标签以 Import 断言投影进 tagging；manual 标签不会被覆盖。
 *
 * 后续 nhentai/e-hentai 适配器只需把站点元数据映射成 [SourceInput]/[TagInput]。
 */
class WorkSourceMetadataService(private val database: NexusDatabase) {

    data class SourceInput(
        val site: String,
        val sourceKind: String,
        val sourceId: String,
        val url: String? = null,
        val metadataJson: String? = null,
        val fetchedAt: Long? = null,
    )

    data class TagInput(
        val name: String,
        val category: String = "general",
        val rawCategory: String? = null,
        val translatedName: String? = null,
        val sourceTagId: String? = null,
    )

    sealed interface Result {
        data class Attached(
            val workId: Id,
            val source: WorkSourceRecord,
            val newSource: Boolean,
            val sourceTagsWritten: Int,
            val effectiveTagsAdded: Int,
        ) : Result

        data class Conflict(
            val existingWorkId: Id,
        ) : Result

        data object WorkNotFound : Result
    }

    fun attach(
        workId: Id,
        source: SourceInput,
        tags: List<TagInput> = emptyList(),
        now: Long = System.currentTimeMillis(),
    ): Result = database.inTransaction {
        database.works.findById(workId) ?: return@inTransaction Result.WorkNotFound
        val existing = database.works.findSource(source.site, source.sourceKind, source.sourceId)
        if (existing != null && existing.workId != workId) {
            return@inTransaction Result.Conflict(existing.workId)
        }

        val record = if (existing == null) {
            database.works.addSource(
                workId = workId,
                site = source.site,
                sourceKind = source.sourceKind,
                sourceId = source.sourceId,
                url = source.url,
                metadataJson = source.metadataJson,
                fetchedAt = source.fetchedAt,
                createdAt = now,
            )
        } else {
            val url = source.url ?: existing.url
            val metadata = source.metadataJson ?: existing.metadataJson
            val fetchedAt = source.fetchedAt ?: existing.fetchedAt
            database.works.updateSourceMetadata(existing.id, url, metadata, fetchedAt)
            existing.copy(url = url, metadataJson = metadata, fetchedAt = fetchedAt)
        }

        var sourceTagsWritten = 0
        var effectiveTagsAdded = 0
        for (tag in tags) {
            val entity = database.tags.resolveOrCreate(tag.name, tag.category) ?: continue
            database.works.addSourceTag(
                workSourceId = record.id,
                tagId = entity.id,
                rawName = tag.name,
                rawCategory = tag.rawCategory ?: tag.category,
                translatedName = tag.translatedName,
                sourceTagId = tag.sourceTagId,
            )
            sourceTagsWritten++
            val inserted = database.taggings.upsert(
                Tagging(
                    targetKind = TagTargetKind.Work,
                    targetId = workId,
                    tagId = entity.id,
                    source = TagSource.Import,
                    review = TagReview.Accepted,
                    createdAt = now,
                ),
            )
            if (inserted) effectiveTagsAdded++
            database.taggings.addOrigin(
                TaggingOrigin(
                    targetKind = TagTargetKind.Work,
                    targetId = workId,
                    tagId = entity.id,
                    source = TagSource.Import,
                    workSourceId = record.id,
                ),
            )
        }

        Result.Attached(
            workId = workId,
            source = record,
            newSource = existing == null,
            sourceTagsWritten = sourceTagsWritten,
            effectiveTagsAdded = effectiveTagsAdded,
        )
    }
}
