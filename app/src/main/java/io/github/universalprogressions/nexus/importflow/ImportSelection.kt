package io.github.universalprogressions.nexus.importflow

import io.github.universalprogressions.nexus.gallerydl.DanbooruPostDto

/** 一次下载真正要处理的帖子，以及因为已存在而跳过的数量。 */
data class TargetSelection(
    val targets: List<DanbooruPostDto>,
    val skipped: Int,
)

/**
 * 根据任务状态决定这次要下载哪些帖子。
 *
 * 两条规则：
 *
 * 1. **重试只重跑失败项**：`retryOnlyFailed && failedPostIds` 非空时，
 *    只在失败过的 post 里选；整条失败（拉列表就挂了，没有 `failedPostIds`）才重跑全部。
 * 2. **已经完整落盘的跳过**：pool / 搜索会重叠，重复导入不该重新下载。
 *
 * 纯函数，方便单测 —— 真实的下载路径太重，不适合在 JVM 测试里跑。
 */
fun selectDownloadTargets(
    task: ImportTask,
    all: List<DanbooruPostDto>,
    hasLocal: (DanbooruPostDto) -> Boolean,
): TargetSelection {
    val requested = if (task.retryOnlyFailed && task.failedPostIds.isNotEmpty()) {
        all.filter { it.id in task.failedPostIds }
    } else {
        all
    }
    val targets = requested.filterNot(hasLocal)
    return TargetSelection(targets = targets, skipped = requested.size - targets.size)
}
