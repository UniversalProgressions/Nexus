package io.github.universalprogressions.nexus.model

import io.github.universalprogressions.nexus.common.tag.TagCategory

/**
 * 词表实体 —— **世界上有一个标签叫这个名字**。
 *
 * 注意与两个邻居区分：
 * - `core:common` 的 `DanbooruTag` 是 CSV 解析产物，**没有 ID**；
 *   本类是导入 DB 后的形态，有稳定的 [id]；
 * - [Tagging] 是「某张图上有这个标签」的**断言**，不是词表。
 *
 * @param name 当前名。全局唯一。
 * @param category 分类。
 * @param postCount 引用数，来自内置 CSV。用于补全建议排序。
 * @param isDeprecated 已被标记废弃。仍可解析（历史断言存在），但不再建议使用。
 * @param danbooruTagId Danbooru 的稳定 tag id；来源标签和旧数据可为空。
 */
data class Tag(
    val id: Id,
    val name: String,
    val category: TagCategory = TagCategory.General,
    val postCount: Long = 0L,
    val isDeprecated: Boolean = false,
    val danbooruTagId: Long? = null,
)

/**
 * 标签断言 —— **某个目标上有某个标签**。
 *
 * 多态：目标可以是 asset 或 work（[TagTargetKind]）。多态意味着**无法建外键**，
 * 完整性靠应用层 + Doctor 检查（见 data-model.md §9）。
 *
 * @param source 断言来源，决定优先级（manual > import > ai）。
 * @param review 审核状态。**搜索只认 [TagReview.Accepted]**。
 */
data class Tagging(
    val targetKind: TagTargetKind,
    val targetId: Id,
    val tagId: Id,
    val source: TagSource,
    val review: TagReview,
    val createdAt: Long,
) {
    /** 这条断言是否能被搜索看到。 */
    val isSearchable: Boolean get() = review == TagReview.Accepted
}

/**
 * 一条 canonical 标签断言来自哪条来源元数据。
 *
 * `manual` / `ai` 断言不需要 origin；它们没有对应的 `work_source`。
 */
data class TaggingOrigin(
    val targetKind: TagTargetKind,
    val targetId: Id,
    val tagId: Id,
    val source: TagSource,
    val workSourceId: Id,
)

/** 断言挂在什么上。 */
enum class TagTargetKind(val wireName: String) {
    Asset("asset"),
    Work("work"),
    Pool("pool"),
    ;

    companion object {
        fun fromWireName(name: String): TagTargetKind =
            entries.firstOrNull { it.wireName == name }
                ?: throw IllegalArgumentException("unknown tag target kind: $name")
    }
}

/** 断言来源。优先级：manual > import > ai（tagging.md）。 */
enum class TagSource(val wireName: String) {
    Manual("manual"),
    Import("import"),
    Ai("ai"),
    ;

    companion object {
        fun fromWireName(name: String): TagSource =
            entries.firstOrNull { it.wireName == name } ?: Manual

        /** 数值越小优先级越高。用于「同一标签多来源时谁说了算」。 */
        val priority: (TagSource) -> Int = { it.ordinal }
    }
}

/** 审核状态。 */
enum class TagReview(val wireName: String) {
    Pending("pending"),
    Accepted("accepted"),
    Rejected("rejected"),
    ;

    companion object {
        fun fromWireName(name: String): TagReview =
            entries.firstOrNull { it.wireName == name } ?: Pending
    }
}
