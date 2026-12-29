package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.importer.layout.DanbooruPostSidecar
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.TaggingOrigin
import io.github.universalprogressions.nexus.nhentai.NhentaiSidecar
import java.io.File

/**
 * 从已有 sidecar/来源元数据补全作品标签。
 *
 * ## 为什么需要
 *
 * 早期导入时，词表里没有的标签会被直接丢掉（见 importer.md §2.2 的历史）。
 * 于是一批已经入库的作品会缺画师/角色标签 —— 标题里有名字，元数据里却没有，
 * 也没法点它搜索。重新下载整棵树只为了补几个标签，代价太大。
 *
 * 磁盘 sidecar 保留了导入时的原始 JSON（Danbooru 的 post sidecar，
 * 或 nhentai 的 gallery sidecar），所以可以**离线补全**：读 payload →
 * 解析标签 → 缺的补进词表（来源标签）和 tagging。
 *
 * ## 什么时候调用
 *
 * `LibraryViewModel.openWork()` 里。打开一个作品看到元数据时顺手补，
 * 用户不需要手动触发；已经补过的作品在 `missing` 为空时直接返回，
 * 不产生写入。
 *
 * 只处理**能解析的 payload**；解析失败（未知站点/旧格式）就安静地跳过，
 * 绝不因为补标签而让打开作品失败。
 */
class WorkTagBackfill(private val database: NexusDatabase) {

    /**
     * @return 新写入的 tagging 数（0 表示没有缺失或 payload 不可用）。
     */
    fun backfill(workId: Id): Int {
        val existing = database.works.tags(workId).map { it.first }.toSet()
        val now = System.currentTimeMillis()

        // 主路径：来源标签现在有稳定的 work_source_tag 行。旧 external_ref 已删除，
        // 不再需要为了补标签重新解析 sidecar。Pixiv 原始标签没有映射时不自动建
        // canonical；Danbooru/nhentai/e-hentai 保留原来的投影行为。
        val sourceTagRefs = database.works.sources(workId).flatMap { source ->
            database.works.sourceTags(source.id).map { source to it }
        }
        if (sourceTagRefs.isNotEmpty()) {
            var added = 0
            database.inTransaction {
                sourceTagRefs.forEach { (source, raw) ->
                    val mapped = raw.mappedTagId?.let { database.tags.findById(it) }
                    val canonicalName = mapped?.name ?: IdFactory.normalizeTagName(raw.rawName)
                    if (canonicalName in existing) return@forEach
                    val entity = mapped ?: when (source.site) {
                        "pixiv" -> database.tags.resolve(raw.rawName)
                        else -> database.tags.resolveOrCreate(
                            raw.rawName,
                            canonicalCategoryFor(source.site, raw.rawCategory),
                        )
                    } ?: return@forEach
                    if (raw.mappedTagId == null) {
                        database.works.addSourceTag(
                            workSourceId = source.id,
                            tagId = entity.id,
                            rawName = raw.rawName,
                            rawCategory = raw.rawCategory,
                            translatedName = raw.translatedName,
                            sourceTagId = raw.sourceTagId,
                        )
                    }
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
                    if (inserted) added++
                    database.taggings.addOrigin(
                        TaggingOrigin(
                            targetKind = TagTargetKind.Work,
                            targetId = workId,
                            tagId = entity.id,
                            source = TagSource.Import,
                            workSourceId = source.id,
                        ),
                    )
                }
            }
            return added
        }

        // 兜底：极少见的手工/旧工作没有 work_source_tag，只能读磁盘 sidecar。
        val payload = payloadOf(workId) ?: return 0
        val tags = tagsOf(payload) ?: return 0
        if (tags.isEmpty()) return 0
        val missing = tags.filter { (name, _) -> IdFactory.normalizeTagName(name) !in existing }
        if (missing.isEmpty()) return 0

        var added = 0
        database.inTransaction {
            missing.forEach { (name, category) ->
                val entity = database.tags.resolveOrCreate(name, category) ?: return@forEach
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
                if (inserted) added++
            }
        }
        return added
    }

    private fun canonicalCategoryFor(site: String, rawCategory: String?): String {
        val raw = rawCategory?.lowercase()
        return when (site.lowercase()) {
            "nhentai", "e-hentai", "exhentai" -> when (raw) {
                "artist" -> "artist"
                "parody", "series" -> "copyright"
                "character" -> "character"
                else -> "general"
            }
            else -> raw?.takeIf {
                it in setOf("general", "artist", "copyright", "character", "meta")
            } ?: "general"
        }
    }

    /**
     * 找原始 sidecar：
     * 1. 成员文件旁边的同名 `.json`（Danbooru 平铺布局就是 `{sha}.json`）；
     * 2. 目录里的 `nhentai.json` / `.nexus.json`。
     */
    private fun payloadOf(workId: Id): String? {
        database.works.members(workId).forEach { member ->
            val path = member.path ?: return@forEach
            val file = File(path)
            val dir = file.parentFile ?: return@forEach
            val candidates = listOf(
                File(dir, file.nameWithoutExtension + ".json"),
                File(dir, "nhentai.json"),
                File(dir, ".nexus.json"),
            )
            candidates.firstOrNull { it.isFile }?.let { return it.readText() }
        }
        return null
    }

    /** 从 payload 里取出 (name, category) 列表；不认识就返回 null。 */
    private fun tagsOf(payload: String): List<Pair<String, String>>? {
        DanbooruPostSidecar.decodeOrNull(payload)?.let { post ->
            return post.tags.map { it.name to it.category }
        }
        val nhentai = runCatching { NhentaiSidecar.decode(payload) }.getOrNull()
        return nhentai?.tags?.map { it.name to it.category }
    }
}
