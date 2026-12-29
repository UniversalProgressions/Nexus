package io.github.universalprogressions.nexus.download

import io.github.universalprogressions.nexus.queue.DownloadTask
import io.github.universalprogressions.nexus.queue.TaskProgress

/** 一个来源执行器；队列只负责排程，不解释来源 payload。 */
interface DownloadTaskExecutor {
    suspend fun execute(
        task: DownloadTask,
        onProgress: (TaskProgress) -> Unit,
    ): TaskExecutionOutcome
}

sealed interface TaskExecutionOutcome {
    data object Completed : TaskExecutionOutcome

    data class Failed(
        val message: String,
        val retryable: Boolean = true,
    ) : TaskExecutionOutcome
}
