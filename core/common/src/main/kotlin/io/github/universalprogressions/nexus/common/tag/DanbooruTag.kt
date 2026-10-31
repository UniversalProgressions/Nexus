package io.github.universalprogressions.nexus.common.tag

/**
 * Danbooru 词表里的一条 tag。
 *
 * 这是**词表**条目，不是「某张图上的标签断言」——
 * 后者是 `tagging`（见 docs/spec/data-model.md）。
 *
 * @param name 当前名（唯一）。
 * @param category 分类。
 * @param postCount 引用该 tag 的帖子数，用于排序/补全建议。0 表示未知。
 * @param aliases 指向这个 tag 的旧名/别名。官方表里绝大多数 tag 没有别名。
 */
data class DanbooruTag(
    val name: String,
    val category: TagCategory,
    val postCount: Long = 0L,
    val aliases: List<String> = emptyList(),
)
