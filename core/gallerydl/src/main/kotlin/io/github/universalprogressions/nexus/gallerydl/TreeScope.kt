package io.github.universalprogressions.nexus.gallerydl

/**
 * 拉取 parent/child 树的**范围**。
 *
 * ## 为什么要有选项
 *
 * Danbooru 的 parent/child 树有两个语义方向：
 *
 * - **纵向**（parent → child）= 先后顺序；
 * - **横向**（siblings，同一个 parent 下的其他帖）= 同一张图的不同版本。
 *
 * 但用户不一定想要全部：
 *
 * - 有时候只想看**这一张**（用户明确知道要点进来的是什么）；
 * - 有时候想要整棵树（比如一个系列的第一张）。
 *
 * 早期版本**默认整棵树**，这对只想看单张的用户是意外的大批量下载。
 * 所以现在改成选项，默认 [Single] —— **保守，不会给用户意外惊喜**。
 *
 * 见 `docs/spec/gallerydl.md` §13.1。
 */
enum class TreeScope {
    /**
     * 只要**这一张**。
     *
     * 不向上找根、不向下找子。只发 1 次请求（拉这个 post 的元数据）。
     */
    Single,

    /**
     * **向上到根 + 向下整棵子树**（含所有 siblings）。
     *
     * 请求数 = 层数（向上）+ 有子帖的节点数（向下）。
     */
    WholeTree,
}
