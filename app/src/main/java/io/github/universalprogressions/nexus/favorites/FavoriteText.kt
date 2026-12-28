package io.github.universalprogressions.nexus.favorites

/**
 * 本地库的标签筛选是 AND 语义；转成 Danbooru 查询时用空格连接正好等价。
 * 标题关键词是本地「标题包含」语义，不能直接转成 Danbooru 查询，所以不包含。
 */
fun favoriteQueryFromTagFilters(tags: List<String>): String =
    tags.map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .joinToString(" ")

/**
 * 新建收藏的默认标题：只有查询是单个普通标签时才直接用它，复杂查询留给用户命名。
 */
fun suggestedFavoriteTitle(query: String): String {
    val trimmed = query.trim()
    val simple = trimmed.isNotEmpty() &&
        !trimmed.startsWith("-") &&
        !trimmed.startsWith("~") &&
        trimmed.matches(Regex("[A-Za-z0-9_-]+"))
    return if (simple) trimmed.take(120) else ""
}

/** 收藏列表的本地搜索：按标题或 Markdown 备注，不区分大小写。 */
fun favoriteMatchesSearch(title: String, note: String, search: String): Boolean {
    val needle = search.trim()
    if (needle.isEmpty()) return true
    return title.contains(needle, ignoreCase = true) ||
        note.contains(needle, ignoreCase = true)
}
