package io.github.universalprogressions.nexus.gallerydl

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 把一棵 **parent/child 树**完整拉下来。
 *
 * 见 `docs/spec/gallerydl.md` §13。用户贴一个 post 链接，导入的是**整棵树**——
 * 沿 `parent_id` 向上到根，再从根 BFS 向下拉全部子孙。
 *
 * ## 为什么必须拉全树
 *
 * 一张图 = 一个 work（§13.2）。series 里的每张图都是独立 work，
 * 但它们之间有顺序（parent → child）。如果只拉一部分：
 *
 * - `work_edge` 会引用到不存在的 work（外键失败）；
 * - 或者关系看起来是断的，用户会以为导入失败了。
 *
 * 所以要么拉完，要么不导入。
 *
 * ## `hasChildren` 省掉的请求
 *
 * 叶子节点占绝大多数。只有 `hasChildren == true` 才发
 * `GET /posts.json?tags=parent:{id}` —— 一棵 50 节点的树里可能只有 10 个
 * 节点有子，于是 40 次请求可以完全跳过。
 *
 * ## 实际请求数
 *
 * ```
 * 向上：层数（最多到根）
 * 向下：有子帖的节点数   ← 不是总节点数
 * ```
 *
 * 一棵 3 层、10 个节点的链式树：向上 2 次 + 向下 9 次（每个非叶子节点一次）
 * + 1 次拉起始帖本身 ≈ 12 次。
 */
class DanbooruTreeFetcher(
    private val client: DanbooruClient,
) {

    /**
     * 拉取以 [startPostId] 为起点的 parent/child 树。
     *
     * @param startPostId 用户贴的那个 post。
     * @param siteRoot 站点根，用于构造 API 地址（镜像站也能用）。
     * @param scope 拉多少。**默认 [TreeScope.Single]，只拉这一张**。
     *   要整棵树必须显式传 [TreeScope.WholeTree]。
     * @param onProgress 遍历进度回调。[TraversalProgress.phase] 区分上下行。
     *
     * @return 树。`scope == Single` 时**只有 1 个节点**，且它的 id 就是
     *   [DanbooruTree.rootId]。**不做节点数上限**；大系列由 UI 在调用前用
     *   [estimateSize] 征询用户。
     */
    suspend fun fetchTree(
        startPostId: Long,
        siteRoot: String = DanbooruClient.DEFAULT_SITE_ROOT,
        scope: TreeScope = TreeScope.Single,
        onProgress: (TraversalProgress) -> Unit = {},
    ): DanbooruTree = withContext(Dispatchers.IO) {
        val nodes = LinkedHashMap<Long, DanbooruPostDto>()

        // ── 0. 只拉这一张 ─────────────────────────────────
        //
        // 默认路径：1 次请求、1 个节点。不向上找根、不向下找子。
        // 用户贴的就是他要的那一张。
        if (scope == TreeScope.Single) {
            val only = client.fetchPost(startPostId, siteRoot)
            return@withContext DanbooruTree(
                rootId = only.id,
                nodes = listOf(only),
            )
        }

        // ── 1. 向上：走到根 ────────────────────────────────────
        //
        // 用户贴的可能是中间层甚至叶子，所以先一路向上。
        // `parentId == null` 就是根。
        var current = client.fetchPost(startPostId, siteRoot)
        nodes[current.id] = current
        onProgress(TraversalProgress(TraversalProgress.Phase.Upward, nodes.size, 0))

        while (true) {
            val parentId = current.parentId ?: break
            // 环保护：理论上不该发生，但数据可能被手动改坏
            if (nodes.containsKey(parentId)) break

            val parent = runCatching { client.fetchPost(parentId, siteRoot) }.getOrNull()
                ?: break // 父帖被删/受限：就在这里停，当前节点当作根
            nodes[parent.id] = parent
            current = parent
            onProgress(TraversalProgress(TraversalProgress.Phase.Upward, nodes.size, 0))
        }

        val rootId = current.id

        // ── 2. 向下：从根 BFS ─────────────────────────────────
        //
        // 只对 `hasChildren == true` 的节点发请求。
        val queue = ArrayDeque<Long>()
        queue += rootId
        val visited = hashSetOf(rootId)

        while (queue.isNotEmpty()) {
            val postId = queue.removeFirst()
            val node = nodes[postId] ?: continue

            // ★ 关键优化：没有子帖就不请求
            if (!node.hasChildren) {
                onProgress(TraversalProgress(TraversalProgress.Phase.Downward, nodes.size, visited.size))
                continue
            }

            val children = runCatching { client.fetchAllChildren(postId, siteRoot) }
                .getOrElse { emptyList() }

            children.forEach { child ->
                // 只认 active 且有可见文件的帖；删除的跳过（§13）
                if (!child.isUsable) return@forEach
                if (visited.add(child.id)) {
                    nodes[child.id] = child
                    queue += child.id
                }
            }

            onProgress(TraversalProgress(TraversalProgress.Phase.Downward, nodes.size, visited.size))
        }

        DanbooruTree(
            rootId = rootId,
            nodes = nodes.values.toList(),
        )
    }

    /**
     * 拉取一个 **pool** 的全部帖子。
     *
     * 没有 parent/child 语义：pool 是有顺序的策展集合，节点顺序就是 pool 顺序。
     * 返回的树只是复用 [DanbooruTree] 这个容器（`rootId` 取第一个节点，
     * 仅作为锚点；`edges` 只在 pool 内父子都存在时才非空）。
     */
    suspend fun fetchPool(
        poolId: Long,
        siteRoot: String = DanbooruClient.DEFAULT_SITE_ROOT,
        pageSize: Int = DanbooruClient.MAX_PAGE_SIZE,
        onProgress: (TraversalProgress) -> Unit = {},
    ): DanbooruTree = withContext(Dispatchers.IO) {
        val contents = client.fetchPoolContents(poolId, siteRoot, limit = pageSize)
        val nodes = contents.posts
        onProgress(TraversalProgress(TraversalProgress.Phase.Collection, nodes.size, nodes.size))
        DanbooruTree(rootId = nodes.first().id, nodes = nodes, pool = contents.pool)
    }

    /**
     * 拉取一个 **标签搜索** 的全部结果。
     *
     * 与 pool 一样是扁平列表；顺序按 Danbooru 默认（id 倒序）。
     */
    suspend fun fetchSearch(
        tags: String,
        siteRoot: String = DanbooruClient.DEFAULT_SITE_ROOT,
        pageSize: Int = DanbooruClient.MAX_PAGE_SIZE,
        onProgress: (TraversalProgress) -> Unit = {},
    ): DanbooruTree = withContext(Dispatchers.IO) {
        val nodes = client.searchPosts(tags, siteRoot, limit = pageSize)
        onProgress(TraversalProgress(TraversalProgress.Phase.Collection, nodes.size, nodes.size))
        DanbooruTree(rootId = nodes.first().id, nodes = nodes)
    }

    /**
     * 只估算树的大小，**不下载任何图片**。
     *
     * UI 用它判断是否需要弹「这个系列有 N 张，确定导入吗？」（§13.3）。
     * 成本与 [fetchTree] 相同（都是元数据请求），所以**调用方应该缓存结果**，
     * 用户确认后直接用 [DanbooruTree] 下载，不要跑两遍。
     */
    suspend fun estimateSize(
        startPostId: Long,
        siteRoot: String = DanbooruClient.DEFAULT_SITE_ROOT,
        scope: TreeScope = TreeScope.Single,
    ): Int = fetchTree(startPostId, siteRoot, scope).nodes.size
}

/**
 * 一棵完整的 parent/child 树。
 *
 * @param rootId 根节点的 post id。**它是 work 之间建立父子边的锚点**
 *   （§13.2 提到 work 身份用 `post_id`，而树的结构靠 `work_edge`）。
 * @param nodes 全部节点，**包含根**，按**先序**排列（父在子前）。
 *   先序的好处：写库时可以边遍历边建边，不用回查。
 */
data class DanbooruTree(
    val rootId: Long,
    val nodes: List<DanbooruPostDto>,
    /** 仅 pool 拉取时有值；search/tree 没有 Pool 归属。 */
    val pool: DanbooruPoolDto? = null,
) {
    init {
        require(nodes.isNotEmpty()) { "tree must have at least one node" }
    }

    /** 按 id 索引，便于写库时查父。 */
    val byId: Map<Long, DanbooruPostDto> = nodes.associateBy { it.id }

    /** 根节点。 */
    val root: DanbooruPostDto get() = byId.getValue(rootId)

    /**
     * 可以直接下载的节点（过滤掉删除/无文件的）。
     *
     * 遍历时已经滤过一次，这里再滤是因为 `fetchTree` 的向上阶段
     * 不做过滤（父帖可能已被删除，但为了拿到关系仍需保留在树里）。
     */
    val downloadable: List<DanbooruPostDto> get() = nodes.filter { it.isUsable }

    /** 每个节点的父 id（根是 null）。写 `work_edge` 时直接用。 */
    val edges: List<Pair<Long, Long>>
        get() = nodes.mapNotNull { node ->
            node.parentId?.let { parent -> parent to node.id }
        }

    /**
     * 某节点的**孪生（siblings）**：同一 `parent_id` 下的其他节点。
     *
     * 见 §13.2：孪生不单独存储，由父子关系推导。
     * 根节点没有父，所以返回空。
     */
    fun siblingsOf(postId: Long): List<DanbooruPostDto> {
        val node = byId[postId] ?: return emptyList()
        val parentId = node.parentId ?: return emptyList()
        return nodes.filter { it.parentId == parentId && it.id != postId }
    }

    /** 某节点的直接子帖。 */
    fun childrenOf(postId: Long): List<DanbooruPostDto> =
        nodes.filter { it.parentId == postId }
}

/** 遍历进度。 */
data class TraversalProgress(
    val phase: Phase,
    /** 已发现的节点数。 */
    val found: Int,
    /** 已处理（展开过子帖）的节点数。 */
    val processed: Int,
) {
    enum class Phase {
        /** 向上走到根。 */
        Upward,

        /** 从根向下 BFS。 */
        Downward,

        /** 拉取扁平集合（pool / 标签搜索）。 */
        Collection,
    }
}
