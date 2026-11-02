package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostDto
import io.github.universalprogressions.nexus.gallerydl.DanbooruTree
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.Ownership
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkLayout
import io.github.universalprogressions.nexus.model.WorkSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 把一棵 **Danbooru parent/child 树**写进 DB。
 *
 * 见 `docs/spec/gallerydl.md` §13。**一张图 = 一个 work**（§13.2），
 * work 之间的关系用 `work_edge` 表达。
 *
 * ```
 * 树的每个节点 → 一个 work（source = danbooru/{post_id}）
 * 树的每条父子边 → 一条 work_edge
 * ```
 *
 * ## work 的身份
 *
 * `source_site = "danbooru"` + `source_post = post_id`。
 * 表上有部分唯一索引 `work_source`，所以**重复导入同一棵树是幂等的**：
 * 已存在的 work 复用，不新建。
 *
 * ## 为什么这一步不碰文件
 *
 * 本类只写 DB，不下载、不落盘。分成两步的理由：
 *
 * 1. 用户可能只想「登记一下」，下载是另一个决定（尤其大系列要确认）；
 * 2. 下载失败时 DB 里仍有完整的树结构，用户能看到「哪些还没下」。
 *
 * > 注意：**先写 DB、后下载**意味着中间状态下 work 没有任何 location。
 * > 这时 Doctor 会把它们报成「孤儿图片」—— 那是预期行为，
 * > 下载完成后就消失了。
 */
class DanbooruTreeImporter(
    private val database: NexusDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /** 写入整棵树。幂等。 */
    suspend fun import(tree: DanbooruTree): Result = withContext(Dispatchers.IO) {
        val now = clock()
        var created = 0
        var reused = 0
        var edges = 0

        database.inTransaction {
            // 先建立 post_id → work.id 的映射，再连边。
            // 不能边插边连：父子顺序不保证（`nodes` 是先序，但向上阶段
            // 拿到的祖先可能排在后面）。
            val workIdByPost = HashMap<Long, Id>(tree.nodes.size)

            tree.nodes.forEach { post ->
                val existing = database.works.findBySource(SITE, post.id.toString())
                val workId: Id = if (existing != null) {
                    reused++
                    existing.id
                } else {
                    val id = IdFactory.random()
                    database.works.insert(
                        Work(
                            id = id,
                            title = titleOf(post),
                            kind = WorkKind.Standalone,
                            createdAt = now,
                            source = WorkSource(site = SITE, post = post.id.toString()),
                            ownership = Ownership.Original,
                            // 一张图一个 work，没有「目录」概念。
                            // 落盘时按 hash 分桶（storage-layout.md §3.2.1），
                            // 那是 asset/location 层面的事，与 work.layout 无关。
                            layout = WorkLayout.Flat,
                        ),
                    )
                    created++
                    id
                }
                workIdByPost[post.id] = workId
            }

            // 连边：父 → 子
            tree.nodes.forEach { post ->
                val parentPostId = post.parentId ?: return@forEach
                val parentWork = workIdByPost[parentPostId] ?: return@forEach
                val childWork = workIdByPost[post.id] ?: return@forEach
                database.works.addEdge(parentWork, childWork)
                edges++
            }
        }

        Result(
            rootId = tree.rootId,
            totalNodes = tree.nodes.size,
            created = created,
            reused = reused,
            edges = edges,
        )
    }

    /**
     * work 的标题。
     *
     * Danbooru 的 post 没有标题字段，所以只能拼一个可读的。
     * 优先「版权 · 画师」，都没有就用 `post {id}`。
     */
    private fun titleOf(post: DanbooruPostDto): String {
        val tags = post.tags()
        val artist = tags.firstOrNull { it.category == "artist" }?.name
        val copyright = tags.firstOrNull { it.category == "copyright" }?.name

        return when {
            artist != null && copyright != null -> "$copyright · $artist"
            artist != null -> artist
            copyright != null -> copyright
            else -> "post ${post.id}"
        }
    }

    data class Result(
        val rootId: Long,
        val totalNodes: Int,
        /** 本次新建的 work 数。 */
        val created: Int,
        /** 已存在、被复用的 work 数（重复导入时为 [totalNodes]）。 */
        val reused: Int,
        /** 建立的父子边数。 */
        val edges: Int,
    ) {
        /** 全量新建（首次导入）。 */
        val isFirstImport: Boolean get() = created == totalNodes
    }

    private companion object {
        const val SITE = "danbooru"
    }
}
