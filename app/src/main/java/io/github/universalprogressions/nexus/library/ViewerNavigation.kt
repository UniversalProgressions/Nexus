package io.github.universalprogressions.nexus.library

import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.model.Id

/** 查看器当前项的位置，以及是否处在 Danbooru 关系树序列中。 */
data class ViewerPosition(
    val index: Int,
    val total: Int,
    val isTree: Boolean,
)

/**
 * 切到相邻 work 后的落点。
 *
 * 向后（上一步）进入上一个卡片时从**末尾**开始：系列取 DFS 的最后一个成员，
 * 多页作品取最后一页；向前（下一步）进入下一个卡片时从根/第一页开始。
 */
data class ViewerTarget(
    val workId: Id,
    /** 进入后停在第几页（0-based）。 */
    val page: Int,
)

/**
 * 查看器的上一项 / 下一项与位置显示。
 *
 * 顺序来源只有两种：
 * - Danbooru 本地关系树：DFS 先序（ADR-AND-031）；
 * - 其他（或孤立 work）：库卡片顺序（ADR-AND-034）。
 *
 * 树序列只当作序列用的情况是**含当前 work 且至少两个节点**；单元素序列或
 * 不相干的旧序列都退回库卡片顺序。树根/末尾再向外滑时，继续接库里的
 * 上一张/下一张卡片；没有相邻卡片才返回 null（不循环）。
 *
 * 这些规则只在这里实现、可纯函数测试；`NexusApp` 只负责把结果接到路由。
 */
object ViewerNavigation {

    /**
     * 当前 work 真正可用的关系树序列；不可用时返回 null。
     *
     * @param current 当前 work；null 表示详情尚未加载。
     */
    fun activeTreeSequence(current: Id?, viewerSequence: List<Id>?): List<Id>? =
        viewerSequence?.takeIf { seq ->
            current != null && seq.size > 1 && current in seq
        }

    /**
     * 在当前浏览上下文里找 [step] 方向的相邻 work。
     *
     * 先走关系树序列；到树的根或末尾后回落库卡片顺序（当前 work 可以是
     * 系列卡的任一成员）；没有相邻项返回 null，不循环。
     *
     * 向后进入目标时返回它的末尾（上一张系列卡的最后一个成员 / 多页作品的
     * 最后一页）；向前进入目标时返回根/第一页。
     */
    fun target(
        current: Id,
        step: Int,
        viewerSequence: List<Id>?,
        cards: List<LibraryCard>,
    ): ViewerTarget? {
        if (step == 0) return null
        val seq = activeTreeSequence(current, viewerSequence)
        if (seq != null) {
            seq.getOrNull(seq.indexOf(current) + step)?.let { targetId ->
                return ViewerTarget(
                    workId = targetId,
                    page = if (step < 0) lastPageOf(targetId, cards) else 0,
                )
            }
        }
        val targetCard = WorkNavigation.neighbourCard(cards, current, step) ?: return null
        return if (step < 0) {
            // 上一张卡是系列时，从它的最后一个成员进入；单作品则是它本身。
            val lastMember = targetCard.members.lastOrNull() ?: targetCard.root
            ViewerTarget(
                workId = lastMember.id,
                page = lastPageOf(lastMember),
            )
        } else {
            ViewerTarget(
                workId = targetCard.root.id,
                page = 0,
            )
        }
    }

    /** 当前项在关系树或库卡片里的位置；不在任何序列中返回 null。 */
    fun position(
        current: Id,
        viewerSequence: List<Id>?,
        cards: List<LibraryCard>,
    ): ViewerPosition? {
        val seq = activeTreeSequence(current, viewerSequence)
        if (seq != null) {
            return ViewerPosition(
                index = seq.indexOf(current) + 1,
                total = seq.size,
                isTree = true,
            )
        }
        val cardPosition = WorkNavigation.cardPosition(cards, current) ?: return null
        return ViewerPosition(
            index = cardPosition.first,
            total = cardPosition.second,
            isTree = false,
        )
    }

    /** 上一个目标 work 的最后一页；找不到 work 时保守按第 0 页。 */
    private fun lastPageOf(workId: Id, cards: List<LibraryCard>): Int {
        val work = cards.asSequence()
            .flatMap { it.members.asSequence() }
            .firstOrNull { it.id == workId }
            ?: return 0
        return lastPageOf(work)
    }

    private fun lastPageOf(work: WorkSummary): Int =
        (work.memberCount - 1).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
}
