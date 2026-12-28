package io.github.universalprogressions.nexus.favorites

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * 前台服务与收藏界面之间的进程内进度总线。
 *
 * 服务活着时 UI 从它取进度；进程恢复后服务会重新建立进度，而从磁盘读回的
 * 已完成游标/失败记录仍以 `meta.json` 为准。
 */
object FavoriteSyncBus {
    private val _states = MutableStateFlow<Map<String, FavoriteSyncStatus>>(emptyMap())
    val states: StateFlow<Map<String, FavoriteSyncStatus>> = _states.asStateFlow()

    fun set(id: String, status: FavoriteSyncStatus) {
        _states.update { it + (id to status) }
    }

    fun update(id: String, transform: (FavoriteSyncStatus) -> FavoriteSyncStatus) {
        _states.update { current ->
            current + (id to transform(current[id] ?: FavoriteSyncStatus()))
        }
    }

    fun remove(id: String) {
        _states.update { it - id }
    }
}
