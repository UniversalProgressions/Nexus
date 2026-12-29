package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.common.tag.TagCategory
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

    fun findByDanbooruId(danbooruTagId: Long): Tag? =
        queries.selectTagByDanbooruId(danbooruTagId).executeAsOneOrNull()?.toModel()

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

    /**
     * 解析标签；词表里没有时**新建一条「来源标签」**。
     *
     * ## 为什么允许新建
     *
     * 内置词表是 Danbooru 的**快照**，比站点上的标签旧：
     * 新画师、新角色、nhentai 独有的标签都可能不在里面。
     * 以前这些标签被直接丢掉 —— 结果就是作品标题里写着画师名，
     * 元数据里却看不到这个标签，也没法点它搜索。
     *
     * 现在把它们以**临时标签**的形态落库：
     *
     * - 名字沿用词表的规范化规则（小写、空格→下划线）；
     * - 分类用来源站点给的分类（artist / character / …），未知分类落到 general；
     * - `post_count = 0`，ID 仍用 [IdFactory.forTagName] 确定性生成；
     * - 以后内置词表更新到同名标签时，`insertIfAbsent` 按名字忽略，
     *   **不会覆盖**已有行（ID 由名字决定，两边一致）。
     *
     * 代价是词表不再严格等于内置 CSV；换来的是「看到什么就能搜什么」。
     * 见 docs/spec/importer.md §2.2。
     */
    fun resolveOrCreate(input: String, category: String): Tag? {
        resolve(input)?.let { return it }

        val normalized = IdFactory.normalizeTagName(input)
        if (normalized.isEmpty()) return null

        val cat = TagCategory.fromWireName(category)
            .takeIf { it != TagCategory.Unknown }
            ?: TagCategory.General
        val tag = Tag(
            id = IdFactory.forTagName(normalized),
            name = normalized,
            category = cat,
            postCount = 0L,
            isDeprecated = false,
        )
        insertIfAbsent(tag)

        // 并发/重复插入时以库里已有的那一行为准。
        return resolve(normalized) ?: tag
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
    fun putAlias(
        alias: String,
        tagId: Id,
        status: String = "active",
        updatedAt: Long = System.currentTimeMillis(),
    ) {
        queries.insertOrReplaceAliasWithStatus(alias, tagId.toBytes(), status, updatedAt)
    }

    /** 同步标签时更新外部稳定身份。 */
    fun setDanbooruTagId(tagId: Id, danbooruTagId: Long?) {
        queries.updateTagDanbooruId(danbooruTagId, tagId.toBytes())
    }

    /**
     * 用 Danbooru 的当前标签资料更新本地词表。
     *
     * 本地 `tag.id` 永不换：改名时只改 name、旧名写 active alias，tagging 引用不动。
     * 如果目标名已经被另一个本地标签占用，暂不静默合并（留给显式 merge 流程）。
     */
    fun upsertRemoteTag(
        name: String,
        category: String,
        postCount: Long,
        isDeprecated: Boolean,
        danbooruTagId: Long?,
        now: Long = System.currentTimeMillis(),
    ): Tag {
        val normalized = IdFactory.normalizeTagName(name)
        val byId = danbooruTagId?.let(::findByDanbooruId)
        val byName = findByName(normalized)
        val existing = byId ?: byName ?: resolve(normalized)

        if (existing == null) {
            val tag = Tag(
                id = IdFactory.forTagName(normalized),
                name = normalized,
                category = TagCategory.fromWireName(category)
                    .takeIf { it != TagCategory.Unknown }
                    ?: TagCategory.General,
                postCount = postCount,
                isDeprecated = isDeprecated,
                danbooruTagId = danbooruTagId,
            )
            insertIfAbsent(tag)
            val stored = findByName(normalized) ?: tag
            if (danbooruTagId != null) setDanbooruTagId(stored.id, danbooruTagId)
            return findById(stored.id) ?: stored
        }

        // 只有目标名空闲时才重命名；名字冲突保留到显式合并。
        val finalName = if (existing.name == normalized || byName == null) normalized else existing.name
        val cat = TagCategory.fromWireName(category)
            .takeIf { it != TagCategory.Unknown }
            ?: existing.category
        queries.updateTagFromRemote(
            finalName,
            cat.wireName,
            postCount,
            if (isDeprecated) 1L else 0L,
            danbooruTagId ?: existing.danbooruTagId,
            existing.id.toBytes(),
        )
        if (finalName != existing.name) {
            putAlias(existing.name, existing.id, status = "active", updatedAt = now)
        }
        return findById(existing.id) ?: existing.copy(
            name = finalName,
            category = cat,
            postCount = postCount,
            isDeprecated = isDeprecated,
            danbooruTagId = danbooruTagId ?: existing.danbooruTagId,
        )
    }

    /** 改名等维护操作直接回写本地字段；不负责 alias/tagging 的配套迁移。 */
    fun updateFromRemote(
        tagId: Id,
        name: String,
        category: String,
        postCount: Long,
        isDeprecated: Boolean,
        danbooruTagId: Long?,
    ) {
        queries.updateTagFromRemote(
            name,
            category,
            postCount,
            if (isDeprecated) 1L else 0L,
            danbooruTagId,
            tagId.toBytes(),
        )
    }

    /** 更新 alias 状态；retired/deleted 仍保留，只是不再参与自动解析。 */
    fun setAliasStatus(alias: String, status: String, updatedAt: Long = System.currentTimeMillis()) {
        queries.updateAliasStatus(status, updatedAt, alias)
    }

    fun aliasStatus(alias: String): String? =
        queries.selectAliasStatus(alias).executeAsOneOrNull()
}
