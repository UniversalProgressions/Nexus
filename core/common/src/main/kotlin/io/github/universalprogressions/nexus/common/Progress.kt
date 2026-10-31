package io.github.universalprogressions.nexus.common

/**
 * 长操作的进度回调。
 *
 * 约定：
 * - 在**后台线程**上被调用，实现方自行切换线程才能更新 UI；
 * - 允许被高频调用，实现方需要自己节流（例如只在百分比变化时刷新）；
 * - **不保证**最终一定收到 `bytesRead == totalBytes` 的一次调用
 *   （操作可能被取消或失败）。
 *
 * @param bytesRead 当前已完成量。
 * @param totalBytes 总量；`-1` 表示未知。
 */
fun interface Progress {
    fun onProgress(bytesRead: Long, totalBytes: Long)

    companion object {
        /** 不关心进度时的空实现。单例，无额外分配。 */
        val None: Progress = Progress { _, _ -> }
    }
}
