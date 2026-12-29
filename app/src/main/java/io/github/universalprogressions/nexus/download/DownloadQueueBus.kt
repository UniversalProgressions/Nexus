package io.github.universalprogressions.nexus.download

import io.github.universalprogressions.nexus.queue.DownloadQueue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 统一队列的进程内状态；服务是唯一写者，UI 后续从这里读取队列。 */
object DownloadQueueBus {
    private val _queue = MutableStateFlow(DownloadQueue())
    val queue: StateFlow<DownloadQueue> = _queue.asStateFlow()

    fun publish(value: DownloadQueue) {
        _queue.value = value
    }
}
