package io.github.universalprogressions.nexus.importflow

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.ehentai.EhentaiClient
import io.github.universalprogressions.nexus.ehentai.EhentaiException
import io.github.universalprogressions.nexus.ehentai.EhentaiGallery
import io.github.universalprogressions.nexus.ehentai.EhentaiUrl
import io.github.universalprogressions.nexus.importer.EhentaiDirectFailure
import io.github.universalprogressions.nexus.importer.EhentaiDirectResult
import io.github.universalprogressions.nexus.importer.EhentaiGalleryDownloader
import io.github.universalprogressions.nexus.importer.EhentaiGalleryImporter
import io.github.universalprogressions.nexus.importer.layout.LibraryOrganizer
import io.github.universalprogressions.nexus.permission.StoragePermission
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

enum class EhentaiDirectStep {
    EnterUrl,
    Fetching,
    Confirm,
    Downloading,
    Done,
}

data class EhentaiDirectUiState(
    val step: EhentaiDirectStep = EhentaiDirectStep.EnterUrl,
    val urlInput: String = "",
    val gallery: EhentaiGallery? = null,
    val error: String? = null,
    val progressLabel: String? = null,
    val result: EhentaiDirectResult.Success? = null,
)

/** e-hentai / exhentai 页面直链下载的 ViewModel（第 5 步）。 */
class EhentaiDirectViewModel(
    importer: EhentaiGalleryImporter,
    organizer: LibraryOrganizer,
    private val root: File,
    private val client: EhentaiClient,
) : ViewModel() {
    private val _state = MutableStateFlow(EhentaiDirectUiState())
    val state: StateFlow<EhentaiDirectUiState> = _state.asStateFlow()
    private val downloader = EhentaiGalleryDownloader(
        importer = importer,
        organizer = organizer,
        source = EhentaiClientImageSource(client),
        root = root,
    )

    fun onUrlChanged(text: String) {
        _state.update { it.copy(urlInput = text, error = null) }
    }

    fun editUrl() {
        _state.update {
            it.copy(step = EhentaiDirectStep.EnterUrl, gallery = null, error = null, progressLabel = null, result = null)
        }
    }

    fun startOver() {
        _state.value = EhentaiDirectUiState()
    }

    fun fetchGallery() {
        val ref = EhentaiUrl.parse(_state.value.urlInput)
        if (ref == null) {
            _state.update {
                it.copy(error = "这不是受支持的 e-hentai / exhentai gallery 链接。\n例：https://e-hentai.org/g/123456/token/")
            }
            return
        }
        viewModelScope.launch {
            _state.update { it.copy(step = EhentaiDirectStep.Fetching, error = null) }
            runCatching { client.fetchGallery(ref) }.fold(
                onSuccess = { gallery ->
                    _state.update {
                        it.copy(step = EhentaiDirectStep.Confirm, gallery = gallery, error = null)
                    }
                },
                onFailure = { e -> _state.update { it.copy(step = EhentaiDirectStep.EnterUrl, error = describe(e)) } },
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
                it.copy(step = EhentaiDirectStep.Downloading, error = null, progressLabel = "准备下载…", result = null)
            }
            val result = downloader.download(
                gallery = gallery,
                onProgress = { done, total ->
                    _state.update { state ->
                        if (state.step != EhentaiDirectStep.Downloading) state
                        else state.copy(progressLabel = "正在下载 $done/$total 页…")
                    }
                },
                onStage = { label ->
                    _state.update { state ->
                        if (state.step != EhentaiDirectStep.Downloading) state
                        else state.copy(progressLabel = label)
                    }
                },
            )
            when (result) {
                is EhentaiDirectResult.Success -> _state.update {
                    it.copy(step = EhentaiDirectStep.Done, progressLabel = null, result = result, error = null)
                }

                is EhentaiDirectResult.Failure -> {
                    val retrySafe = result.stage == EhentaiDirectFailure.NoPages ||
                        result.stage == EhentaiDirectFailure.Download ||
                        result.stage == EhentaiDirectFailure.Io
                    _state.update {
                        it.copy(
                            step = if (retrySafe) EhentaiDirectStep.Confirm else EhentaiDirectStep.Done,
                            progressLabel = null,
                            result = null,
                            error = result.message,
                        )
                    }
                }
            }
        }
    }

    fun onBack(): Boolean = when (_state.value.step) {
        EhentaiDirectStep.Confirm -> {
            editUrl()
            true
        }
        EhentaiDirectStep.Downloading, EhentaiDirectStep.Fetching -> true
        else -> false
    }

    private fun describe(e: Throwable): String = when (e) {
        is EhentaiException.GalleryNotFound -> "e-hentai 上没有这个 gallery（可能已删除）。"
        is EhentaiException.LoginRequired -> "exhentai 需要有效登录 Cookies。请点右上角 Cookies 粘贴浏览器里的 Cookie 串。"
        is EhentaiException.Blocked -> "被 e-hentai 拦截了（可能未登录或临时限制）。请稍后重试或检查 Cookies。"
        is EhentaiException.RateLimited -> "请求太频繁，请等一会儿再试。"
        is EhentaiException.Network -> "网络错误，请检查连接后重试。"
        is EhentaiException.BadResponse -> "e-hentai 返回了无法解析的数据：${e.message}"
        else -> "未知错误：${e.javaClass.simpleName}: ${e.message}"
    }
}
