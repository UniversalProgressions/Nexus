package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.Tag
import io.github.universalprogressions.nexus.sqlite.NexusDb

/**
 * 词表读写。
 *
 * 只碰 `tag` / `tag_alias` 两张表，不碰 `tagging`（那是断言，见 [TaggingRepository]，
 * 后续实现）。两者的区别见 docs/spec/tag-vocabulary.md §5。
 */
class TagRepository(private val db: NexusDb) {

    private val queries get() = db.tagQueries

    fun count(): Long = queries.countTags().executeAsOne()

    fun countAliases(): Long = queries.countAliases().executeAsOne()

    fun findById(id: Id): Tag? =
        queries.selectTagById(id.toBytes()).executeAsOneOrNull()?.toModel()

    fun findByName(name: String): Tag? =
        queries.selectTagByName(name).executeAsOneOrNull()?.toModel()

    /**
     * 前缀补全。
     *
     * 按 `post_count` 倒序 —— 热门 tag 排在前面，这是 Danbooru 用户的直觉。
     */
    fun suggestByPrefix(prefix: String, limit: Long = 20): List<Tag> =
        queries.selectTagPrefix(prefix, limit).executeAsList().map { it.toModel() }

    /**
     * 解析用户输入到标签实体：先当前名，再活跃别名。
     *
     * 输入会先**规范化**（`IdFactory.normalizeTagName`），因为：
     * - nhentai 的标签用空格（`big breasts`），词表里是下划线（`big_breasts`）；
     * - 用户手输时大小写不定。
     *
     * 返回 `null` 表示「词表里没有这个标签」—— 调用方应提示用户
     * 「未知标签」，而不是静默忽略（见 spec/search.md §2）。
     */
    fun resolve(input: String): Tag? {
        val normalized = IdFactory.normalizeTagName(input)
        if (normalized.isEmpty()) return null
        return queries.resolveTagByNameOrAlias(normalized)
            .executeAsList()
            .firstOrNull()
            ?.toModel()
    }

    fun aliasesOf(tagId: Id): List<String> =
        queries.selectAliasesForTag(tagId.toBytes()).executeAsList()

    /**
     * 插入标签（名字冲突则跳过）。
     *
     * **不覆盖已有行** —— 词表导入时这样才能保住既有实体的 ID，
     * 进而保住 `tagging` 里的引用。
     *
     * @return 影响行数。**1 = 真的插入了；0 = 名字已存在**。
     *   调用方可以用它区分「新增」与「已存在」，避免额外一次 SELECT。
     */
    fun insertIfAbsent(tag: Tag): Long {
        val f = tag.toRowFields()
        queries.insertTagIfAbsent(f.id, f.name, f.category, f.postCount, f.isDeprecated)
        return queries.lastChangeCount().executeAsOne()
    }

    /** 只更新统计字段，不动 id。 */
    fun updateStats(name: String, category: String, postCount: Long) {
        queries.updateTagStats(category, postCount, name)
    }

    /** 写一条别名。别名没有东西引用它，可以直接 REPLACE。 */
    fun putAlias(alias: String, tagId: Id) {
        queries.insertOrReplaceAlias(alias, tagId.toBytes())
    }
}
