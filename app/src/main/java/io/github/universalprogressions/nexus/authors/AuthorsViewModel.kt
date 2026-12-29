package io.github.universalprogressions.nexus.authors

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.AppGraph
import io.github.universalprogressions.nexus.metadata.ArtistBackfillService
import io.github.universalprogressions.nexus.metadata.ArtistSyncService
import io.github.universalprogressions.nexus.metadata.FollowedArtistStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class AuthorListItem(
    val id: Long,
    val name: String,
    val groupName: String?,
    val followed: Boolean,
    val workCount: Int,
    val profileKnown: Boolean,
)

data class AuthorsUiState(
    val loading: Boolean = true,
    val authors: List<AuthorListItem> = emptyList(),
    val artistIdInput: String = "",
    val busy: Boolean = false,
    val backfilling: Boolean = false,
    val error: String? = null,
    val message: String? = null,
)

/**
 * 作者中心列表：本地关注名单（受管文件）与已有 work_artist 关系的并集。
 * 显示名来自可重建的 danbooru_artist 缓存；缓存缺失时仍按 artist id 显示。
 */
class AuthorsViewModel(private val context: Context) : ViewModel() {

    private val _state = MutableStateFlow(AuthorsUiState())
    val state: StateFlow<AuthorsUiState> = _state.asStateFlow()

    init {
        reload()
    }

    fun onArtistIdChanged(text: String) {
        _state.update { it.copy(artistIdInput = text, error = null) }
    }

    fun reload() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            val outcome = withContext(Dispatchers.IO) {
                runCatching { loadAuthors() }
            }
            outcome.fold(
                onSuccess = { authors ->
                    _state.update { it.copy(loading = false, authors = authors) }
                },
                onFailure = { e ->
                    _state.update {
                        it.copy(
                            loading = false,
                            error = "读取作者名单失败：${e.message ?: e.javaClass.simpleName}",
                        )
                    }
                },
            )
        }
    }

    private fun loadAuthors(): List<AuthorListItem> {
        val database = AppGraph.database(context)
        val followed = FollowedArtistStore(AppGraph.libraryRoot(context)).ids().toSet()
        val linked = database.artists.artistsWithWorks()
        return (followed + linked).distinct().map { id ->
            val profile = database.artists.find(id)
            AuthorListItem(
                id = id,
                name = profile?.name?.takeIf { it.isNotBlank() } ?: "Danbooru 作者 $id",
                groupName = profile?.groupName,
                followed = id in followed,
                workCount = database.artists.worksForArtist(id).size,
                profileKnown = profile != null,
            )
        }.sortedWith(
            compareBy<AuthorListItem> { !it.followed }
                .thenBy { it.name.lowercase() }
                .thenBy { it.id },
        )
    }

    /** 输入 artist id 后关注：先拉一次作者资料确认身份并缓存，再写入受管名单。 */
    fun followFromInput() {
        val id = _state.value.artistIdInput.trim().toLongOrNull()
        if (id == null || id <= 0L) {
            _state.update { it.copy(error = "请输入有效的 Danbooru artist id（正整数）。") }
            return
        }
        follow(id, refreshProfile = true)
    }

    fun followExisting(id: Long, refreshProfile: Boolean = false) {
        follow(id, refreshProfile)
    }

    private fun follow(id: Long, refreshProfile: Boolean) {
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, message = null) }
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val database = AppGraph.database(context)
                    val store = FollowedArtistStore(AppGraph.libraryRoot(context))
                    if (refreshProfile || database.artists.find(id) == null) {
                        ArtistSyncService(database, AppGraph.danbooruClient()).refreshArtist(id)
                    }
                    store.follow(id)
                }
            }
            outcome.fold(
                onSuccess = {
                    val authors = withContext(Dispatchers.IO) { runCatching { loadAuthors() }.getOrNull() }
                    _state.update {
                        it.copy(
                            busy = false,
                            artistIdInput = "",
                            message = "已关注作者 #$id",
                            authors = authors ?: it.authors,
                        )
                    }
                },
                onFailure = { e ->
                    _state.update {
                        it.copy(busy = false, error = "关注失败：${e.message ?: e.javaClass.simpleName}")
                    }
                },
            )
        }
    }

    fun unfollow(id: Long) {
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    FollowedArtistStore(AppGraph.libraryRoot(context)).unfollow(id)
                }
            }
            outcome.fold(
                onSuccess = {
                    val authors = withContext(Dispatchers.IO) { runCatching { loadAuthors() }.getOrNull() }
                    _state.update {
                        it.copy(
                            authors = authors ?: it.authors,
                            message = "已取消关注作者 #$id（作品关联保留）",
                            error = null,
                        )
                    }
                },
                onFailure = { e ->
                    _state.update { it.copy(error = "取消关注失败：${e.message}") }
                },
            )
        }
    }

    /** 用 Danbooru artist 标签回填已有作品的 work_artist；已在运行或正忙时忽略。 */
    fun backfillFromArtistTags() {
        if (_state.value.backfilling || _state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(backfilling = true, error = null, message = "正在回填 Danbooru 作品作者…") }
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val database = AppGraph.database(context)
                    ArtistBackfillService(database, AppGraph.danbooruClient()).backfill()
                }
            }
            outcome.fold(
                onSuccess = { report ->
                    val authors = withContext(Dispatchers.IO) { runCatching { loadAuthors() }.getOrNull() }
                    _state.update {
                        it.copy(
                            backfilling = false,
                            authors = authors ?: it.authors,
                            message = "回填完成：扫描 ${report.scannedWorks} 个作品，新绑定 ${report.bound} 条，" +
                                "已存在 ${report.alreadyLinked} 条，未匹配 ${report.unresolvedNames.size} 个，" +
                                "多候选 ${report.ambiguousNames.size} 个。",
                        )
                    }
                },
                onFailure = { e ->
                    _state.update {
                        it.copy(
                            backfilling = false,
                            error = "回填失败：${e.message ?: e.javaClass.simpleName}",
                        )
                    }
                },
            )
        }
    }
}
