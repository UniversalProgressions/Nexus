package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.importer.layout.DanbooruPostSidecar
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.nhentai.NhentaiSidecar
import java.io.File

/**
 * 从已有的 `external_ref.payload` 补全作品标签。
 *
 * ## 为什么需要
 *
 * 早期导入时，词表里没有的标签会被直接丢掉（见 importer.md §2.2 的历史）。
 * 于是一批已经入库的作品会缺画师/角色标签 —— 标题里有名字，元数据里却没有，
 * 也没法点它搜索。重新下载整棵树只为了补几个标签，代价太大。
 *
 * `external_ref` 里保留了导入时的原始 sidecar JSON（Danbooru 的 post sidecar，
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
        val payload = payloadOf(workId) ?: return 0

        val tags = tagsOf(payload) ?: return 0
        if (tags.isEmpty()) return 0

        val existing = database.works.tags(workId).map { it.first }.toSet()
        val missing = tags.filter { (name, _) -> IdFactory.normalizeTagName(name) !in existing }
        if (missing.isEmpty()) return 0

        var added = 0
        val now = System.currentTimeMillis()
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

    /**
     * 找原始 sidecar：
     * 1. `external_ref.payload`（如果导入时存了）；
     * 2. 成员文件旁边的同名 `.json`（Danbooru 平铺布局就是 `{sha}.json`）；
     * 3. 目录里的 `nhentai.json` / `.nexus.json`。
     */
    private fun payloadOf(workId: Id): String? {
        database.works.members(workId).forEach { member ->
            database.externalRefs.forAsset(member.assetId)
                .firstOrNull { !it.payload.isNullOrBlank() }
                ?.let { return it.payload }
        }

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
