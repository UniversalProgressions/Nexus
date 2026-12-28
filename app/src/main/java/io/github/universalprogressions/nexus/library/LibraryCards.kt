package io.github.universalprogressions.nexus.library

import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.WorkEdge

/**
 * 库页面的排序方式。
 *
 * - 「添加」是**我们导入这个 work 的时间**（`work.created_at`），不是 Danbooru 的上传时间；
 * - 「Post ID」是 Danbooru 的 post ID；一个虚拟系列取**根 post** 的 ID。
 */
enum class LibrarySort(val label: String) {
    ADDED_NEWEST("添加时间：新 → 旧"),
    ADDED_OLDEST("添加时间：旧 → 新"),
    POST_ID_NEWEST("Danbooru 根 ID：新 → 旧"),
    POST_ID_OLDEST("Danbooru 根 ID：旧 → 新"),
}

/**
 * 库页面的一张卡片。
 *
 * - 普通 work（nhentai、Pixiv、孤立 Danbooru post 等）：[members] 只有它自己；
 * - Danbooru 关系树（两个及以上 work）：[members] 是整棵树的 **DFS 先序**，
 *   [root] 是当前本地树的根（最接近根的可用 post）。
 *
 * 虚拟系列完全由 [members]/[root] 派生，**不是新的 Work 实体**，不写 DB。
 */
data class LibraryCard(
    val root: WorkSummary,
    val members: List<WorkSummary>,
    /** 当前筛选命中的成员 work。无筛选时为空集。 */
    val matchedWorkIds: Set<Id> = emptySet(),
) {
    /** 稳定 key：系列用根 work 的 id；根因补全 parent 改变时会重新分组。 */
    val key: Id get() = root.id

    val isSeries: Boolean get() = members.size > 1

    /**
     * 封面：严格按 DFS 先序取第一个有封面的成员。
     *
     * 正常情况就是根 post；根文件缺失时退到下一个，而不是让整张卡空白。
     */
    val coverPath: String? get() = members.firstNotNullOfOrNull { it.coverPath }

    /** 系列在「添加顺序」里的时间：最近一次有新成员进入库的时间。 */
    val addedAt: Long get() = members.maxOfOrNull { it.createdAt } ?: root.createdAt

    /** Danbooru 根 post 的 ID；非 Danbooru 为 null。 */
    val postId: Long? get() = root.danbooruPostId()
}

/**
 * 把 work 列表按 parent/child 关系聚合成库卡片，并做筛选与排序。
 *
 * 只对 Danbooru work 的边做分组；nhentai 等多页作品是一个 work，天然是一张卡。
 */
object LibraryCards {

    /** 不筛选、不排序的完整卡片列表。[LibrarySort] 在 [view] 里应用。 */
    fun build(
        works: List<WorkSummary>,
        edges: List<WorkEdge>,
    ): List<LibraryCard> {
        val byId = works.associateBy { it.id }
        val danbooruWorks = works.filter { it.danbooruPostId() != null }
        val danbooruIds = danbooruWorks.mapTo(hashSetOf()) { it.id }
        // 只信任两端都是 Danbooru work 的边；孤儿边忽略。
        val danbooruEdges = edges.filter {
            it.parentId in danbooruIds && it.childId in danbooruIds
        }
        val connectedIds = hashSetOf<Id>()
        danbooruEdges.forEach {
            connectedIds += it.parentId
            connectedIds += it.childId
        }

        val cards = mutableListOf<LibraryCard>()
        val used = hashSetOf<Id>()

        danbooruWorks.forEach { seed ->
            if (seed.id in used) return@forEach
            // 大多数 Danbooru 作品是孤立 post。没有边的直接出单卡，
            // 不要为每个孤立 post 都跑一遍整张图的关系扫描。
            if (seed.id !in connectedIds) {
                used += seed.id
                cards += LibraryCard(root = seed, members = listOf(seed))
                return@forEach
            }
            val sequence = DanbooruTreeOrder.sequence(seed.id, danbooruWorks, danbooruEdges)
                ?: listOf(seed.id)
            val members = sequence.mapNotNull { byId[it] }
            if (members.isEmpty()) return@forEach
            used += members.map { it.id }
            cards += LibraryCard(root = members.first(), members = members)
        }

        // 非 Danbooru work、以及任何没有被关系遍历覆盖的 work：各占一张单卡。
        works.forEach { work ->
            if (work.id !in used) {
                cards += LibraryCard(root = work, members = listOf(work))
            }
        }
        return cards
    }

    /**
     * 按当前筛选/排序生成界面列表。
     *
     * @param matchingWorkIds 筛选命中的 work；[filterActive] 为 false 时忽略。
     * @param filterActive 是否有标题或标签筛选。无筛选时所有系列都显示，不标命中。
     */
    fun view(
        cards: List<LibraryCard>,
        matchingWorkIds: Set<Id>,
        filterActive: Boolean,
        sort: LibrarySort,
    ): List<LibraryCard> {
        val visible = if (!filterActive) {
            cards
        } else {
            cards.mapNotNull { card ->
                val matched = card.members
                    .asSequence()
                    .map { it.id }
                    .filter { it in matchingWorkIds }
                    .toSet()
                if (matched.isEmpty()) null else card.copy(matchedWorkIds = matched)
            }
        }
        return visible.sortedWith(comparator(sort))
    }

    private fun comparator(sort: LibrarySort): Comparator<LibraryCard> = when (sort) {
        LibrarySort.ADDED_NEWEST ->
            compareByDescending<LibraryCard> { it.addedAt }
                .thenBy { it.key.asUuidString() }

        LibrarySort.ADDED_OLDEST ->
            compareBy<LibraryCard> { it.addedAt }
                .thenBy { it.key.asUuidString() }

        LibrarySort.POST_ID_NEWEST ->
            compareBy<LibraryCard> { it.postId == null }
                .thenByDescending { it.postId ?: Long.MIN_VALUE }
                .thenByDescending { it.addedAt }
                .thenBy { it.key.asUuidString() }

        LibrarySort.POST_ID_OLDEST ->
            compareBy<LibraryCard> { it.postId == null }
                .thenBy { it.postId ?: Long.MAX_VALUE }
                .thenByDescending { it.addedAt }
                .thenBy { it.key.asUuidString() }
    }
}
