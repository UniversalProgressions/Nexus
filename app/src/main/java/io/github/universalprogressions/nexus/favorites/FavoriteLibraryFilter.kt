package io.github.universalprogressions.nexus.favorites

/**
 * 收藏查询到库页筛选的**无损**映射结果。
 *
 * 库页只支持来源筛选 + 正标签 AND。所以只映射能够用这套语义表达的收藏查询；
 * 其它查询返回 null，绝不把 OR/排除等复杂语法当成普通标签去筛。
 */
data class FavoriteLibraryFilter(
    val tagFilters: List<String>,
    val sourceFilters: List<String>,
)

/**
 * 解析一条收藏查询。支持空白分隔的正标签（AND）；标签自身可以含括号与连字符，
 * 例如 `bennington_(azur_lane)`、`ricochet-gou`。
 *
 * 以下语法库页不能等价表达，返回 null：
 * - `OR` / `AND` 运算符；
 * - 前导 `-`（排除）、前导 `~`（别名）、前导 `(`（分组）；
 * - metatag（含 `:`）、通配符（`*`、`?`）、引号或其它比较语法；
 * - 括号不配对。
 */
fun favoriteLibraryFilter(
    query: String,
    site: String = "danbooru",
): FavoriteLibraryFilter? {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) return null

    val tags = LinkedHashSet<String>()
    for (token in trimmed.split(Regex("\\s+"))) {
        if (token.equals("OR", ignoreCase = true) ||
            token.equals("AND", ignoreCase = true)
        ) {
            return null
        }
        if (token.startsWith("-") || token.startsWith("~") || token.startsWith("(")) {
            return null
        }
        if (token.any { it in ":*?|<>=\"'\\" }) return null
        if (!hasBalancedParentheses(token)) return null
        tags += token
    }
    if (tags.isEmpty()) return null
    return FavoriteLibraryFilter(
        tagFilters = tags.toList(),
        sourceFilters = listOf(site.trim()).filter { it.isNotEmpty() },
    )
}

private fun hasBalancedParentheses(token: String): Boolean {
    var depth = 0
    for (char in token) {
        when (char) {
            '(' -> depth++
            ')' -> {
                depth--
                if (depth < 0) return false
            }
        }
    }
    return depth == 0
}
