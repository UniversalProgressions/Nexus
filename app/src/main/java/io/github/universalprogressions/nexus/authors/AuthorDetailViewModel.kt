package io.github.universalprogressions.nexus.authors

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.AppGraph
import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.metadata.ArtistSyncService
import io.github.universalprogressions.nexus.metadata.FollowedArtistStore
import io.github.universalprogressions.nexus.model.DanbooruArtist
import io.github.universalprogressions.nexus.model.DanbooruArtistUrl
import io.github.universalprogressions.nexus.model.Id
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AuthorWorkSite(val label: String) {
    Danbooru("Danbooru"),
    Pixiv("Pixiv 补充"),
    Other("其他来源"),
}

data class AuthorWorkItem(
    val id: Id,
    val title: String,
    val site: AuthorWorkSite,
    val memberCount: Long,
    val coverPath: String?,
)

data class AuthorDetailUiState(
    val loading: Boolean = true,
    val artist: DanbooruArtist? = null,
    val urls: List<DanbooruArtistUrl> = emptyList(),
    val followed: Boolean = false,
    val works: List<AuthorWorkItem> = emptyList(),
    val refreshing: Boolean = false,
    val error: String? = null,
    val message: String? = null,
) {
    val danbooruWorks: List<AuthorWorkItem> get() = works.filter { it.site == AuthorWorkSite.Danbooru }
    val pixivWorks: List<AuthorWorkItem> get() = works.filter { it.site == AuthorWorkSite.Pixiv }
    val otherWorks: List<AuthorWorkItem> get() = works.filter { it.site == AuthorWorkSite.Other }
}

/**
 * 作者页：资料、平台账号、关注状态，以及同时包含 Danbooru 作品和本地 Pixiv
 * 补充（经 work_artist 显式确认）的作品列表。
 */
class AuthorDetailViewModel(
    private val context: Context,
    private val artistId: Long,
) : ViewModel() {

    private val _state = MutableStateFlow(AuthorDetailUiState())
    val state: StateFlow<AuthorDetailUiState> = _state.asStateFlow()

    init {
        reload()
    }

    fun reload(preserveMessage: Boolean = false) {
        viewModelScope.launch {
            val message = if (preserveMessage) _state.value.message else null
            _state.update { it.copy(loading = true, error = null, message = message) }
            val outcome = withContext(Dispatchers.IO) { runCatching { load() } }
            outcome.fold(
                onSuccess = { data ->
                    _state.update {
                        it.copy(
                            loading = false,
                            artist = data.artist,
                            urls = data.urls,
                            followed = data.followed,
                            works = data.works,
                            error = null,
                        )
                    }
                },
                onFailure = { e ->
                    _state.update {
                        it.copy(
                            loading = false,
                            error = "读取作者失败：${e.message ?: e.javaClass.simpleName}",
                        )
                    }
                },
            )
        }
    }

    private data class Loaded(
        val artist: DanbooruArtist?,
        val urls: List<DanbooruArtistUrl>,
        val followed: Boolean,
        val works: List<AuthorWorkItem>,
    )

    private fun load(): Loaded {
        val database = AppGraph.database(context)
        val summaries = database.works.summaries().associateBy { it.id }
        val workIds = database.artists.worksForArtist(artistId)
        val works = workIds.mapNotNull { summaries[it] }.map { it.toItem() }
            .sortedWith(compareBy<AuthorWorkItem> { it.site.ordinal }.thenByDescending { it.title })
        return Loaded(
            artist = database.artists.find(artistId),
            urls = database.artists.urlsFor(artistId),
            followed = runCatching {
                FollowedArtistStore(AppGraph.libraryRoot(context)).isFollowed(artistId)
            }.getOrDefault(false),
            works = works,
        )
    }

    private fun WorkSummary.toItem(): AuthorWorkItem {
        val sites = (sources.map { it.site } + listOfNotNull(source?.site)).toSet()
        val site = authorWorkSite(sites)
        return AuthorWorkItem(
            id = id,
            title = title,
            site = site,
            memberCount = memberCount,
            coverPath = coverPath,
        )
    }

    fun refreshProfile() {
        if (_state.value.refreshing) return
        viewModelScope.launch {
            _state.update { it.copy(refreshing = true, error = null, message = "正在刷新作者资料…") }
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val database = AppGraph.database(context)
                    ArtistSyncService(database, AppGraph.danbooruClient()).refreshArtist(artistId)
                }
            }
            outcome.fold(
                onSuccess = { profile ->
                    _state.update {
                        it.copy(refreshing = false, message = "已刷新 ${profile.name} 的资料与平台账号")
                    }
                    reload(preserveMessage = true)
                },
                onFailure = { e ->
                    _state.update {
                        it.copy(
                            refreshing = false,
                            message = null,
                            error = "刷新失败：${e.message ?: e.javaClass.simpleName}",
                        )
                    }
                },
            )
        }
    }

    fun toggleFollow() {
        val followed = _state.value.followed
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val store = FollowedArtistStore(AppGraph.libraryRoot(context))
                    if (followed) store.unfollow(artistId) else store.follow(artistId)
                }
            }
            outcome.fold(
                onSuccess = {
                    _state.update {
                        it.copy(
                            followed = !followed,
                            message = if (followed) "已取消关注（作品关联保留）" else "已关注作者",
                            error = null,
                        )
                    }
                },
                onFailure = { e ->
                    _state.update { it.copy(error = "更新关注状态失败：${e.message}") }
                },
            )
        }
    }
}
