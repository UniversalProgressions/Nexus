package io.github.universalprogressions.nexus.library

/**
 * 搜索浮层里的草稿。
 *
 * 草稿的变化只发生在这个不可变对象里；只有用户点「应用」时才由
 * `SearchOverlay` 调用 `LibraryViewModel.applySearch`。这样加标签、改标题
 * 不会顺手触发一次数据库查询。
 */
data class SearchDraft(
    val query: String = "",
    val tags: List<String> = emptyList(),
    /** 暂存的来源筛选 key；多选为 OR，空集合 = 全部来源。 */
    val sources: Set<String> = emptySet(),
) {
    /** 从当前已应用的条件打开浮层；重复标签只保留一个。 */
    companion object {
        fun fromApplied(
            query: String,
            tags: List<String>,
            sources: Set<String> = emptySet(),
        ): SearchDraft = SearchDraft(query = query, tags = tags.distinct(), sources = sources)
    }

    fun withQuery(value: String): SearchDraft = copy(query = value)

    /** 暂存一个标签；空白和重复项忽略，不改变标题。 */
    fun addTag(name: String): SearchDraft {
        val trimmed = name.trim()
        if (trimmed.isEmpty() || trimmed in tags) return this
        return copy(tags = tags + trimmed)
    }

    fun removeTag(name: String): SearchDraft =
        copy(tags = tags.filterNot { it == name })

    /** 暂存/取消一个来源；不影响标题、标签或其它来源。 */
    fun toggleSource(key: String): SearchDraft =
        if (key in sources) copy(sources = sources - key) else copy(sources = sources + key)

    fun clear(): SearchDraft = SearchDraft()

    /** 点「应用」时提交的标题；只去掉首尾空白，不修改草稿本身。 */
    fun submitQuery(): String = query.trim()
}
