package io.github.universalprogressions.nexus.library

import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.WorkEdge

/**
 * Danbooru parent/child 树的本地浏览顺序。
 *
 * Danbooru 的网站关系栏不是一条全局线性列表，而是「当前 post 的直接关系」；
 * 但在 Nexus 的查看器里，左右滑必须落到一个确定的序列上。这里采用：
 *
 * 1. **父在子前**（与 post ID 大小无关；父贴可以比子贴晚上传）；
 * 2. **同一父的 children 按 Danbooru post ID 升序**（即上传顺序）；
 * 3. 整棵树用 **DFS 先序**：先输出父，再依次输出每个 child 的整棵子树。
 *
 * 例如：
 * ```
 * 12175617
 * ├─ 12177412
 * ├─ 12201100
 * └─ 12201102
 *    └─ 12132894
 * ```
 * 序列为 `12175617, 12177412, 12201100, 12201102, 12132894`。
 *
 * 只读本地已有的 work 与边：祖先不在本地时，走到本地最上面的那个节点就当根；
 * 缺失的子节点自然不出现（虚拟系列/查看器都只展示本地内容）。
 */
object DanbooruTreeOrder {

    /**
     * 当前 work 所在的本地树的完整 DFS 先序序列（含当前 work）。
     *
     * @return 当前 work 不在 [works] 中时返回 null；没有关系的孤立 work 返回只含它自己的列表。
     */
    fun sequence(
        current: Id,
        works: List<WorkSummary>,
        edges: List<WorkEdge>,
    ): List<Id>? {
        val byId = works.associateBy { it.id }
        if (current !in byId) return null

        val children = mutableMapOf<Id, MutableList<Id>>()
        val parents = mutableMapOf<Id, MutableList<Id>>()
        edges.forEach { edge ->
            // 防御：忽略自环和指向本地不存在 work 的边（部分导入/DB 不一致时会遇到）。
            if (edge.parentId == edge.childId) return@forEach
            if (edge.parentId !in byId || edge.childId !in byId) return@forEach
            children.getOrPut(edge.parentId) { mutableListOf() }.add(edge.childId)
            parents.getOrPut(edge.childId) { mutableListOf() }.add(edge.parentId)
        }

        val postOrder = compareBy<Id>(
            { id -> byId[id]?.danbooruPostId() ?: Long.MAX_VALUE },
            { id -> id.asUuidString() },
        )

        // 从当前节点向上找本地根。Danbooru 是单亲；表允许 DAG，这里取确定性的一个父。
        var root = current
        val upward = hashSetOf<Id>()
        while (upward.add(root)) {
            root = parents[root]?.minWithOrNull(postOrder) ?: break
        }

        // 迭代 DFS，避免深树递归爆栈。children 已按 post ID 排序，倒序入栈保证先访问小的。
        val result = mutableListOf<Id>()
        val visited = hashSetOf<Id>()
        val stack = ArrayDeque<Id>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            if (!visited.add(node)) continue
            result += node
            val kids = children[node].orEmpty().sortedWith(postOrder)
            for (i in kids.lastIndex downTo 0) {
                stack.addLast(kids[i])
            }
        }

        // 孤立的环等异常数据可能导致 current 不在根的可达集合里；调用方会退回库顺序。
        return result.takeIf { current in it }
    }

}

/** Danbooru post ID；非 Danbooru 或 id 不是数字时为 null。 */
internal fun WorkSummary.danbooruPostId(): Long? =
    source?.takeIf { it.site == "danbooru" }?.post?.toLongOrNull()
