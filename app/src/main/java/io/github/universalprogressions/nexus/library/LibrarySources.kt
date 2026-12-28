package io.github.universalprogressions.nexus.library

import io.github.universalprogressions.nexus.database.WorkSummary

/**
 * 来源筛选的内部 key：没有外部 WorkSource 的手动导入作品。
 *
 * 用带冒号的名字是为了避免和未来的真实 `source.site` 冲突；
 * 真实 site 都是短 slug（如 danbooru / nhentai / pixiv）。
 */
internal const val MANUAL_SOURCE_FILTER = "nexus:manual"

/** 搜索浮层/已应用筛选里的一个来源选项。 */
data class LibrarySourceOption(
    val key: String,
    val label: String,
    val workCount: Int,
)

internal fun librarySourceKey(work: WorkSummary): String =
    work.source?.site ?: MANUAL_SOURCE_FILTER

internal fun librarySourceLabel(key: String): String = when (key) {
    MANUAL_SOURCE_FILTER -> "手动 / 无来源"
    "danbooru" -> "Danbooru"
    "nhentai" -> "nhentai"
    "pixiv" -> "Pixiv"
    else -> key
}

/**
 * 来源选项**从当前库里的 works 动态推导**，不写死站点列表。
 * 未来新增 source.site 时，只要有作品导入就会自动出现在筛选里。
 */
internal fun librarySourceOptions(works: List<WorkSummary>): List<LibrarySourceOption> {
    val counts = works.groupingBy(::librarySourceKey).eachCount()
    return counts
        .map { (key, count) -> LibrarySourceOption(key, librarySourceLabel(key), count) }
        .sortedWith(
            compareBy<LibrarySourceOption>(
                { sourceOrder(it.key) },
                { it.label.lowercase() },
                { it.key },
            ),
        )
}

private fun sourceOrder(key: String): Int = when (key) {
    "danbooru" -> 0
    "nhentai" -> 1
    "pixiv" -> 2
    MANUAL_SOURCE_FILTER -> 10
    else -> 5
}
