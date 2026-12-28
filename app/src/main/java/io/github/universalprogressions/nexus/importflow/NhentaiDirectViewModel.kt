package io.github.universalprogressions.nexus.importflow

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.importer.GalleryImporter
import io.github.universalprogressions.nexus.importer.NhentaiDirectDownloader
import io.github.universalprogressions.nexus.importer.NhentaiDirectFailure
import io.github.universalprogressions.nexus.importer.NhentaiDirectResult
import io.github.universalprogressions.nexus.importer.layout.LibraryOrganizer
import io.github.universalprogressions.nexus.nhentai.NhentaiClient
import io.github.universalprogressions.nexus.nhentai.NhentaiException
import io.github.universalprogressions.nexus.nhentai.NhentaiGallery
import io.github.universalprogressions.nexus.nhentai.NhentaiUrl
import io.github.universalprogressions.nexus.permission.StoragePermission
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File

enum class NhentaiDirectStep {
    EnterUrl,
    Fetching,
    Confirm,
    Downloading,
    Done,
}

data class NhentaiDirectUiState(
    val step: NhentaiDirectStep = NhentaiDirectStep.EnterUrl,
    val urlInput: String = "",
    val gallery: NhentaiGallery? = null,
    val error: String? = null,
    val progressLabel: String? = null,
    val result: NhentaiDirectResult.Success? = null,
)

/**
 * nhentai 直接下载的 ViewModel（ADR-AND-038 第 3 步）。
 *
 * 只负责 UI 状态与确认；文件下载、staging、GalleryImporter、Organizer 都在
 * [NhentaiDirectDownloader] 里，可独立单测。
 */
class NhentaiDirectViewModel(
    private val importer: GalleryImporter,
    private val organizer: LibraryOrganizer,
    private val root: File,
    private val client: NhentaiClient = NhentaiClient(OkHttpClient()),
) : ViewModel() {
    private val _state = MutableStateFlow(NhentaiDirectUiState())
    val state: StateFlow<NhentaiDirectUiState> = _state.asStateFlow()

    private val downloader = NhentaiDirectDownloader(
        importer = importer,
        organizer = organizer,
        fetcher = NhentaiClientPageFetcher(client),
        root = root,
    )

    fun onUrlChanged(text: String) {
        _state.update { it.copy(urlInput = text, error = null) }
    }

    /** 从采集页/外部入口带着 gallery URL 进来：重置并自动开始抓元数据。 */
    fun presetUrl(url: String) {
        val clean = url.trim()
        if (clean.isEmpty()) return
        if (_state.value.urlInput == clean && _state.value.step != NhentaiDirectStep.EnterUrl) return
        _state.value = NhentaiDirectUiState(urlInput = clean)
        fetchGallery()
    }

    fun editUrl() {
        _state.update {
            it.copy(
                step = NhentaiDirectStep.EnterUrl,
                gallery = null,
                error = null,
                progressLabel = null,
                result = null,
            )
        }
    }

    fun startOver() {
        _state.value = NhentaiDirectUiState()
    }

    fun fetchGallery() {
        val ref = NhentaiUrl.parse(_state.value.urlInput)
        if (ref == null) {
            _state.update {
                it.copy(error = "这不是受支持的 nhentai gallery 链接。\n例：https://nhentai.net/g/123456")
            }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(step = NhentaiDirectStep.Fetching, error = null) }
            runCatching { client.fetchGallery(ref) }.fold(
                onSuccess = { gallery ->
                    _state.update {
                        it.copy(
                            step = NhentaiDirectStep.Confirm,
                            gallery = gallery,
                            error = null,
                        )
                    }
                },
                onFailure = { e ->
                    _state.update { it.copy(step = NhentaiDirectStep.EnterUrl, error = describe(e)) }
                },
            )
        }
    }

    fun confirmDownload() {
        val gallery = _state.value.gallery ?: return
        if (!StoragePermission.isGranted()) {
            _state.update { it.copy(error = "需要「所有文件访问」权限才能把下载写入 Nexus 库。") }
            return
        }
        viewModelScope.launch {
            _state.update {
                it.copy(
                    step = NhentaiDirectStep.Downloading,
                    error = null,
                    progressLabel = "准备下载…",
                    result = null,
                )
            }
            val result = downloader.download(
                gallery = gallery,
                onProgress = { done, total ->
                    _state.update { state ->
                        if (state.step != NhentaiDirectStep.Downloading) state
                        else state.copy(progressLabel = "正在下载 $done/$total 页…")
                    }
                },
                onStage = { label ->
                    _state.update { state ->
                        if (state.step != NhentaiDirectStep.Downloading) state
                        else state.copy(progressLabel = label)
                    }
                },
            )
            when (result) {
                is NhentaiDirectResult.Success -> _state.update {
                    it.copy(
                        step = NhentaiDirectStep.Done,
                        progressLabel = null,
                        result = result,
                        error = null,
                    )
                }

                is NhentaiDirectResult.Failure -> {
                    val retrySafe = result.stage == NhentaiDirectFailure.NoPages ||
                        result.stage == NhentaiDirectFailure.Download ||
                        result.stage == NhentaiDirectFailure.Io
                    _state.update {
                        it.copy(
                            step = if (retrySafe) NhentaiDirectStep.Confirm else NhentaiDirectStep.Done,
                            progressLabel = null,
                            result = null,
                            error = result.message,
                        )
                    }
                }
            }
        }
    }

    /** @return true 表示已消费返回事件。 */
    fun onBack(): Boolean = when (_state.value.step) {
        NhentaiDirectStep.Confirm -> {
            editUrl()
            true
        }
        NhentaiDirectStep.Downloading, NhentaiDirectStep.Fetching -> true
        else -> false
    }

    private fun describe(e: Throwable): String = when (e) {
        is NhentaiException.GalleryNotFound -> "nhentai 上没有这个 gallery（可能已删除）。"
        is NhentaiException.Blocked -> "被 nhentai 拦截了（可能是 Cloudflare 验证）。请稍后重试或换个网络。"
        is NhentaiException.RateLimited -> "请求太频繁，被限流了。请等一会儿再试。"
        is NhentaiException.Network -> "网络错误，请检查连接后重试。"
        is NhentaiException.BadResponse -> "nhentai 返回了无法解析的数据：${e.message}"
        else -> "未知错误：${e.javaClass.simpleName}: ${e.message}"
    }
}
