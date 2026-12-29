package io.github.universalprogressions.nexus.authors

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.AppGraph
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.importer.layout.GalleryWorkCommitter
import io.github.universalprogressions.nexus.importer.layout.LibraryWriter
import io.github.universalprogressions.nexus.metadata.ArtistSyncService
import io.github.universalprogressions.nexus.model.Id
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

data class AuthorRelationItem(val artistId: Long, val name: String)

data class AuthorCandidateItem(
    val artistId: Long,
    val name: String,
    val groupName: String? = null,
)

data class AuthorMatchUiState(
    val loading: Boolean = true,
    val workTitle: String = "",
    val pixivUserId: String? = null,
    val currentAuthors: List<AuthorRelationItem> = emptyList(),
    val candidates: List<AuthorCandidateItem> = emptyList(),
    val busy: Boolean = false,
    val message: String? = null,
    val error: String? = null,
)

/**
 * 选中 Pixiv 作品的“重新匹配作者”。
 *
 * 每次从 work_source 的 Pixiv metadata 取 `user_id`，直接查询 Danbooru
 * `artist_urls`（不依赖旧缓存）；唯一候选/多候选都必须由用户明确确认后才绑定，
 * 绑定后只替换 origin=pixiv_user_id 的旧自动关联（manual 保留），并重写 gallery
 * sidecar 的 artists[]，不重新下载图片。
 */
class AuthorMatchViewModel(
    private val context: Context,
    private val workId: Id,
) : ViewModel() {

    private val _state = MutableStateFlow(AuthorMatchUiState())
    val state: StateFlow<AuthorMatchUiState> = _state.asStateFlow()

    init {
        loadWork()
        findCandidates()
    }

    private fun loadWork() {
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val database = AppGraph.database(context)
                    val source = database.works.sources(workId).firstOrNull { it.site == "pixiv" }
                    val userId = source?.metadataJson?.let(::readPixivUserId)
                    val summary = database.works.summaries().firstOrNull { it.id == workId }
                    val authors = currentAuthors(database)
                    Triple(summary?.title.orEmpty(), userId, authors)
                }
            }
            outcome.fold(
                onSuccess = { (title, userId, authors) ->
                    _state.update {
                        it.copy(
                            loading = false,
                            workTitle = title,
                            pixivUserId = userId,
                            currentAuthors = authors,
                            error = if (userId == null) {
                                "这个作品没有 Pixiv userId，无法按 Pixiv 来源重新匹配作者。"
                            } else {
                                it.error
                            },
                        )
                    }
                },
                onFailure = { e ->
                    _state.update {
                        it.copy(loading = false, error = "读取作品失败：${e.message ?: e.javaClass.simpleName}")
                    }
                },
            )
        }
    }

    private fun currentAuthors(
        database: io.github.universalprogressions.nexus.database.NexusDatabase,
    ): List<AuthorRelationItem> = database.artists.workArtists(workId).map { relation ->
        AuthorRelationItem(
            artistId = relation.artistId,
            name = database.artists.find(relation.artistId)?.name ?: "#${relation.artistId}",
        )
    }

    private fun readPixivUserId(metadataJson: String): String? = runCatching {
        Json.parseToJsonElement(metadataJson).jsonObject["user_id"]?.jsonPrimitive?.contentOrNull
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /** 查询 Danbooru artist_urls 并显示唯一候选/多候选；不自动绑定。 */
    fun findCandidates() {
        val userId = _state.value.pixivUserId ?: return
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, candidates = emptyList(), error = null, message = "正在查询作者候选…") }
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val database = AppGraph.database(context)
                    val service = ArtistSyncService(database, AppGraph.danbooruClient())
                    val match = service.rematchWork(workId, userId, selectedArtistId = null)
                    val candidateIds = when (match) {
                        is ArtistSyncService.RematchOutcome.ConfirmUnique -> listOf(match.artistId)
                        is ArtistSyncService.RematchOutcome.Choose -> match.artistIds
                        else -> emptyList()
                    }
                    val candidates = candidateIds.map { artistId ->
                        val profile = runCatching { service.refreshArtist(artistId) }.getOrNull()
                            ?: database.artists.find(artistId)
                        AuthorCandidateItem(
                            artistId = artistId,
                            name = profile?.name ?: "Danbooru 作者 #$artistId",
                            groupName = profile?.groupName,
                        )
                    }
                    val message = when (match) {
                        is ArtistSyncService.RematchOutcome.ConfirmUnique ->
                            "找到唯一候选，请确认后绑定。"
                        is ArtistSyncService.RematchOutcome.Choose ->
                            "找到多个候选，请选择正确的作者。"
                        is ArtistSyncService.RematchOutcome.NoMatch ->
                            "没有找到匹配此 Pixiv userId 的作者。请先在 Danbooru 网站补充/修改作者 URL 后重试。"
                        is ArtistSyncService.RematchOutcome.NotCandidate -> "候选不在匹配结果中。"
                        is ArtistSyncService.RematchOutcome.Bound -> "已绑定作者 #${match.artistId}。"
                        is ArtistSyncService.RematchOutcome.WorkNotFound -> "这个作品已不存在。"
                    }
                    candidates to message
                }
            }
            outcome.fold(
                onSuccess = { (candidates, message) ->
                    _state.update {
                        it.copy(
                            busy = false,
                            candidates = candidates,
                            message = message,
                            error = null,
                        )
                    }
                },
                onFailure = { e ->
                    _state.update {
                        it.copy(
                            busy = false,
                            message = null,
                            error = "查询作者失败：${e.message ?: e.javaClass.simpleName}",
                        )
                    }
                },
            )
        }
    }

    fun bind(artistId: Long) {
        val userId = _state.value.pixivUserId ?: return
        if (_state.value.busy) return
        viewModelScope.launch {
            _state.update { it.copy(busy = true, error = null, message = "正在绑定作者…") }
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val database = AppGraph.database(context)
                    val service = ArtistSyncService(database, AppGraph.danbooruClient())
                    val match = service.rematchWork(workId, userId, selectedArtistId = artistId)
                    if (match !is ArtistSyncService.RematchOutcome.Bound) {
                        return@runCatching Triple(match, null, null)
                    }
                    val root = AppGraph.libraryRoot(context)
                    val commit = GalleryWorkCommitter(
                        database = database,
                        writer = LibraryWriter(Sha256Hasher()),
                        root = root,
                    ).commit(workId)
                    val authors = currentAuthors(database)
                    Triple(match, commit, authors)
                }
            }
            outcome.fold(
                onSuccess = { (match, commit, authors) ->
                    if (match !is ArtistSyncService.RematchOutcome.Bound) {
                        _state.update {
                            it.copy(
                                busy = false,
                                message = null,
                                error = "绑定失败：候选已变化或不在匹配结果中，请重新匹配。",
                            )
                        }
                        return@fold
                    }
                    val commitMessage = when (commit) {
                        is GalleryWorkCommitter.Result.Success ->
                            "已绑定作者 #$artistId，sidecar 已更新（图片未重新下载）。"
                        is GalleryWorkCommitter.Result.Failure ->
                            "作者关联已保存到数据库，但 sidecar 更新失败：${commit.message}"
                        null -> "已绑定作者 #$artistId。"
                    }
                    _state.update {
                        it.copy(
                            busy = false,
                            candidates = emptyList(),
                            currentAuthors = authors ?: it.currentAuthors,
                            message = commitMessage,
                            error = if (commit is GalleryWorkCommitter.Result.Failure) commit.message else null,
                        )
                    }
                },
                onFailure = { e ->
                    _state.update {
                        it.copy(
                            busy = false,
                            message = null,
                            error = "绑定失败：${e.message ?: e.javaClass.simpleName}",
                        )
                    }
                },
            )
        }
    }
}
