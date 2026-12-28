package io.github.universalprogressions.nexus.importflow

import io.github.universalprogressions.nexus.gallerydl.DanbooruPoolRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruPostRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruSearchRef
import io.github.universalprogressions.nexus.gallerydl.DanbooruTree
import io.github.universalprogressions.nexus.gallerydl.TreeScope

/**
 * 预取 key：同一个集合的规范身份，不含 raw URL 的 page/limit 等无关参数。
 * pool / 搜索没有 scope 概念，所以 key 里不带 scope；单帖整树则必须区分。
 */
internal fun previewCacheKey(ref: DanbooruRef, scope: TreeScope): String = when (ref) {
    is DanbooruPostRef -> "post:${ref.siteRoot}:${ref.postId}:${scope.name}"
    is DanbooruPoolRef -> "pool:${ref.siteRoot}:${ref.poolId}"
    is DanbooruSearchRef ->
        "search:${ref.siteRoot}:" + ref.tags.trim().replace(Regex("\\s+"), " ")
}

/**
 * 「预览 → 确认入队」之间复用完整 DanbooruTree，避免对同一链接再发一次完整请求。
 *
 * 预览结果先作为当前结果保存；入队时 [reserve] 把它转移到任务 id 名下，
 * worker 用 [take] 一次性取走。之后预览别的链接调用 [discardCurrent] 不会影响
 * 已经确认入队的任务。缓存不落盘；进程重启后的队列任务会重新请求。
 */
internal class PreviewCache {
    private var currentKey: String? = null
    private var currentTree: DanbooruTree? = null
    private val reserved = mutableMapOf<String, DanbooruTree>()

    fun remember(key: String, tree: DanbooruTree) {
        currentKey = key
        currentTree = tree
    }

    fun discardCurrent() {
        currentKey = null
        currentTree = null
    }

    /** 把当前预览结果绑定给 [taskId]；key 不匹配时返回 false 且不清缓存。 */
    fun reserve(key: String, taskId: String): Boolean {
        val tree = currentTree ?: return false
        if (currentKey != key) return false
        reserved[taskId] = tree
        discardCurrent()
        return true
    }

    /** worker 取走任务预取结果；只能取一次。 */
    fun take(taskId: String): DanbooruTree? = reserved.remove(taskId)

    /** 任务被用户移除 / 清理时释放预取结果，避免内存泄漏。 */
    fun forget(taskId: String) {
        reserved.remove(taskId)
    }

    /** 队列清理后，丢弃已不存在任务的预取结果。 */
    fun retainOnly(taskIds: Set<String>) {
        reserved.keys.retainAll(taskIds)
    }
}
