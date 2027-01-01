package io.github.universalprogressions.nexus.library

import io.github.universalprogressions.nexus.database.AssetLibrarySummary
import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.model.Id

/**
 * Pool 详情页的显示排序。
 *
 * 默认 [POOL_ORDER] 是 Pool 自身的有序成员；其余选项与库页 [LibrarySort] 一致。
 * 排序只改变显示顺序（以及从 Pool 进入查看器时的翻看顺序），不会改写 Pool 成员顺序。
 */
enum class PoolMemberSort(val label: String) {
    POOL_ORDER("Pool 顺序"),
    ADDED_NEWEST(LibrarySort.ADDED_NEWEST.label),
    ADDED_OLDEST(LibrarySort.ADDED_OLDEST.label),
    POST_ID_NEWEST(LibrarySort.POST_ID_NEWEST.label),
    POST_ID_OLDEST(LibrarySort.POST_ID_OLDEST.label),
}

/** 按 [sort] 返回显示用的成员列表；同值时保持 Pool 原顺序（稳定排序）。 */
internal fun sortPoolMembers(
    members: List<AssetLibrarySummary>,
    works: Map<Id, WorkSummary>,
    sort: PoolMemberSort,
): List<AssetLibrarySummary> {
    if (sort == PoolMemberSort.POOL_ORDER) return members

    // 有 Work 的成员用 Work 的添加时间；裸 Asset 没有 Work，退到 Asset 入库时间。
    val addedAt: (AssetLibrarySummary) -> Long = { asset ->
        works[asset.id]?.createdAt ?: asset.indexedAt
    }
    val postId: (AssetLibrarySummary) -> Long? = { asset ->
        works[asset.id]?.danbooruPostId()
    }
    val comparator: Comparator<AssetLibrarySummary> = when (sort) {
        PoolMemberSort.POOL_ORDER -> return members
        PoolMemberSort.ADDED_NEWEST -> compareByDescending<AssetLibrarySummary>(addedAt)
        PoolMemberSort.ADDED_OLDEST -> compareBy<AssetLibrarySummary>(addedAt)
        PoolMemberSort.POST_ID_NEWEST ->
            compareBy<AssetLibrarySummary> { postId(it) == null }
                .thenByDescending { postId(it) ?: Long.MIN_VALUE }
                .thenByDescending(addedAt)
        PoolMemberSort.POST_ID_OLDEST ->
            compareBy<AssetLibrarySummary> { postId(it) == null }
                .thenBy { postId(it) ?: Long.MAX_VALUE }
                .thenByDescending(addedAt)
    }
    return members.sortedWith(comparator)
}
