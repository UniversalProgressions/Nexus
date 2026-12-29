package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.TaggingOrigin

/**
 * 旧 nhentai work 的 work_source_tag 一次性回填（ADR-AND-038 第 2 步）。
 *
 * schema v3 之前只有 tagging（TagSource.Import），丢失了“来自哪条 work_source”。
 * 对仍是 legacy 单来源 nhentai 的 Work，把它的 Import 标签复制成 work_source_tag；
 * raw_name/category 只能取统一词表名/分类（旧 nhentai source_type 已不可还原）。
 * 新导入的原始标签由 GalleryImporter 直接写入。幂等：该来源已有任何标签就跳过。
 */
object WorkSourceTagBackfill {

    data class Result(val sources: Int, val tags: Int)

    fun run(database: NexusDatabase): Result {
        var sourceCount = 0
        var tagCount = 0
        val summaries = database.works.summaries()
        database.inTransaction {
            for (summary in summaries) {
                val legacy = summary.source ?: continue
                if (legacy.site != "nhentai") continue
                val sources = database.works.sources(summary.id)
                if (sources.size != 1) continue
                val source = sources.single()
                if (source.site != "nhentai" || source.sourceKind != "gallery") continue
                if (source.sourceId != legacy.post) continue
                if (database.works.sourceTags(source.id).isNotEmpty()) continue

                val imported = database.taggings.forTarget(TagTargetKind.Work, summary.id)
                    .filter { it.source == TagSource.Import }
                for (tagging in imported) {
                    val tag = database.tags.findById(tagging.tagId) ?: continue
                    database.works.addSourceTag(
                        workSourceId = source.id,
                        tagId = tag.id,
                        rawName = tag.name,
                        rawCategory = tag.category.wireName,
                    )
                    database.taggings.addOrigin(
                        TaggingOrigin(
                            targetKind = TagTargetKind.Work,
                            targetId = summary.id,
                            tagId = tag.id,
                            source = TagSource.Import,
                            workSourceId = source.id,
                        ),
                    )
                    tagCount++
                }
                if (imported.isNotEmpty()) sourceCount++
            }
        }
        return Result(sourceCount, tagCount)
    }
}
