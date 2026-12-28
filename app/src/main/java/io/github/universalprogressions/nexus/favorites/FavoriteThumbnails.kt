package io.github.universalprogressions.nexus.favorites

import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.importer.favorites.FavoriteRecord
import io.github.universalprogressions.nexus.importer.layout.LibraryPath
import io.github.universalprogressions.nexus.model.Id

/** 一条收藏卡片用的本地最新匹配作品封面。 */
data class FavoriteThumbnail(
    /** 本地封面路径（WorkSummary.coverPath）。 */
    val path: String,
    /** Danbooru post id；仅用于说明/排序提示。 */
    val postId: Long?,
    val workId: Id,
)

/** 一条收藏的缩略图查询缓存 key：query 或 site 变了就必须失效。 */
internal fun favoriteThumbnailKey(record: FavoriteRecord): String =
    record.meta.site.trim() + "\u0000" + record.meta.query.trim()

/**
 * 为能无损映射到库筛选的收藏找到最新匹配作品的封面。
 *
 * 缩略图的数据源**固定为 Danbooru 本地下载作品**，不跟随收藏的 site 字段
 * 或未来新增来源；非 Danbooru 收藏不查询、不出缩略图。
 *
 * “最新”按 Danbooru post id 从大到小（与 Danbooru 搜索的默认新→旧一致）。
 * 只考虑有成员、有封面、`work.source.site == danbooru` 的本地作品；
 * 空骨架 work 不参与。
 * 同一组标签只查一次（[idsByTagSet] 会批量求 accepted 标签 AND 交集）。
 */
internal fun resolveFavoriteThumbnails(
    records: List<FavoriteRecord>,
    summaries: List<WorkSummary>,
    idsByTagSet: (List<List<String>>) -> List<Set<Id>>,
): Map<String, FavoriteThumbnail> {
    val targets = records.mapNotNull { record ->
        if (record.meta.site.trim() != LibraryPath.SITE_DANBOORU) return@mapNotNull null
        val filter = favoriteLibraryFilter(record.meta.query, LibraryPath.SITE_DANBOORU)
            ?: return@mapNotNull null
        record.meta.id to filter
    }
    if (targets.isEmpty()) return emptyMap()

    val distinctTagSets = targets.map { it.second.tagFilters }.distinct()
    val idsSets = idsByTagSet(distinctTagSets)
    val idsByTags = distinctTagSets.zip(idsSets).toMap()
    val summariesById = summaries.associateBy { it.id }

    return buildMap {
        for ((favoriteId, filter) in targets) {
            val latest = idsByTags[filter.tagFilters].orEmpty().asSequence()
                .mapNotNull(summariesById::get)
                .filter {
                    it.memberCount > 0L &&
                        it.coverPath != null &&
                        it.source?.site == LibraryPath.SITE_DANBOORU
                }
                .maxWithOrNull(
                    compareBy<WorkSummary> { it.source?.post?.toLongOrNull() ?: Long.MIN_VALUE }
                        .thenBy { it.createdAt },
                )
                ?: continue
            put(
                favoriteId,
                FavoriteThumbnail(
                    path = latest.coverPath!!,
                    postId = latest.source?.post?.toLongOrNull(),
                    workId = latest.id,
                ),
            )
        }
    }
}
