package io.github.universalprogressions.nexus.library

import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.model.Id

/**
 * 在库卡片里导航 —— **work 之间的翻页**（`docs/ui.md`「work 之间翻页」）。
 *
 * ## 为什么单独抽出来
 *
 * 这段逻辑原本内联在 `LibraryViewModel` 里。抽出来有三个理由：
 *
 * 1. **纯函数，能直接单测** —— 不需要构造 `NexusDatabase` 和三个下游组件；
 * 2. **避免测试复制逻辑** —— 之前测试里抄了一份实现，会漂移；
 * 3. **契约集中** —— 所有「到边界怎么办」的规则只在这里定义一次。
 *
 * ## 顺序
 *
 * 就是**传进来的列表顺序**，也就是用户在屏幕上看到的顺序。
 * 调用方传 `state.cards` 的根 work（筛选并排序后的卡片列表），
 * 因此翻页发生在当前屏幕顺序内 —— 系列内部成员不走这里，由 Danbooru
 * 关系树序列负责（见 [DanbooruTreeOrder]）。
 */
object WorkNavigation {

    /**
     * 找相邻的 work。
     *
     * @param works 当前列表（按屏幕顺序）。
     * @param current 当前 work。
     * @param step `+1` 下一个，`-1` 上一个。
     *
     * @return 相邻的 work；**到边界返回 null（不循环）**，
     *   当前 work 不在列表里（被筛掉）时也返回 null。
     */
    fun neighbour(
        works: List<WorkSummary>,
        current: Id,
        step: Int,
    ): WorkSummary? {
        if (step == 0) return null
        val index = works.indexOfFirst { it.id == current }
        if (index < 0) return null
        return works.getOrNull(index + step)
    }

    /**
     * 当前 work 在列表里的位置，展示为 `(第几个, 共几个)`（1-based）。
     *
     * @return 不在列表里（或被筛掉）时返回 null。
     */
    fun position(
        works: List<WorkSummary>,
        current: Id,
    ): Pair<Int, Int>? {
        val index = works.indexOfFirst { it.id == current }
        if (index < 0) return null
        return (index + 1) to works.size
    }

    /** 是否有下一个。用于决定工具栏是否显示「可翻到下一个」的暗示。 */
    fun hasNext(works: List<WorkSummary>, current: Id): Boolean =
        neighbour(works, current, +1) != null

    /** 是否有上一个。 */
    fun hasPrevious(works: List<WorkSummary>, current: Id): Boolean =
        neighbour(works, current, -1) != null

    /**
     * 按库卡片顺序找相邻卡片：当前 work 可以是某张系列卡的任一成员。
     *
     * 关系树序列走到根/末尾后，用它接上库里的上一张/下一张卡片。
     * 系列卡只算一个位置，返回的是相邻卡片的根 work。
     */
    fun neighbourCard(
        cards: List<LibraryCard>,
        currentWork: Id,
        step: Int,
    ): LibraryCard? {
        if (step == 0) return null
        val index = cards.indexOfFirst { card ->
            card.members.any { it.id == currentWork }
        }
        if (index < 0) return null
        return cards.getOrNull(index + step)
    }

    /** 当前 work 所属卡片在库里的位置（1-based）；系列取它所在卡的位置。 */
    fun cardPosition(
        cards: List<LibraryCard>,
        currentWork: Id,
    ): Pair<Int, Int>? {
        val index = cards.indexOfFirst { card ->
            card.members.any { it.id == currentWork }
        }
        if (index < 0) return null
        return (index + 1) to cards.size
    }
}
