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

/**
 * 一个 Work 可以同时属于多个来源筛选项（一个 Work 多条 work_source）。
 * 无任何来源时落到 manual；没有 sources 快照的旧测试数据回退到 legacy source。
 */
internal fun librarySourceKeys(work: WorkSummary): Set<String> {
    val fromSources = work.sources.map { it.site }.filter { it.isNotBlank() }.toSet()
    if (fromSources.isNotEmpty()) return fromSources
    val legacy = work.source?.site
    return if (legacy.isNullOrBlank()) setOf(MANUAL_SOURCE_FILTER) else setOf(legacy)
}

/** 卡片上紧凑显示的来源徽标（站点名；多来源用 · 连接）。 */
internal fun librarySourceBadges(work: WorkSummary): List<String> {
    val sites = work.sources.map { it.site }.filter { it.isNotBlank() }.distinct()
    if (sites.isNotEmpty()) return sites.map(::librarySourceLabel)
    return work.source?.site?.takeIf { it.isNotBlank() }?.let { listOf(librarySourceLabel(it)) }
        .orEmpty()
}

internal fun librarySourceLabel(key: String): String = when (key) {
    MANUAL_SOURCE_FILTER -> "手动 / 无来源"
    "danbooru" -> "Danbooru"
    "nhentai" -> "nhentai"
    "e-hentai" -> "e-hentai"
    "pixiv" -> "Pixiv"
    else -> key
}

/**
 * 来源选项**从当前库里的 works 动态推导**，不写死站点列表。
 * 未来新增 source.site 时，只要有作品导入就会自动出现在筛选里。
 */
internal fun librarySourceOptions(works: List<WorkSummary>): List<LibrarySourceOption> {
    val counts = mutableMapOf<String, Int>()
    for (work in works) {
        for (key in librarySourceKeys(work)) {
            counts[key] = (counts[key] ?: 0) + 1
        }
    }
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
    "e-hentai" -> 2
    "pixiv" -> 3
    MANUAL_SOURCE_FILTER -> 10
    else -> 5
}
