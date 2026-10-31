package io.github.universalprogressions.nexus.importflow

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.browse.DirectoryBrowser
import io.github.universalprogressions.nexus.nhentai.NhentaiClient
import io.github.universalprogressions.nexus.nhentai.NhentaiException
import io.github.universalprogressions.nexus.nhentai.NhentaiGallery
import io.github.universalprogressions.nexus.nhentai.NhentaiSidecar
import io.github.universalprogressions.nexus.nhentai.NhentaiUrl
import io.github.universalprogressions.nexus.nhentai.toSidecar
import io.github.universalprogressions.nexus.permission.StoragePermission
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File

/** 导入流程所处的阶段。 */
enum class ImportStep {
    /** 没有全文件访问权限，什么都做不了。 */
    NeedsPermission,

    /** 选目录。 */
    ChooseFolder,

    /** 目录已选定，等用户粘 URL。 */
    EnterUrl,

    /** 正在拉取元数据。 */
    Fetching,

    /** 拉取到元数据，等用户确认。 */
    Confirm,

    /** 已写入旁车。 */
    Done,
}

/** 浏览器的一屏状态。 */
data class BrowseState(
    val currentDir: File,
    val directories: List<DirectoryBrowserEntry>,
    /** 当前目录自己的图片数，供用户判断「是不是这本」。只展示，不校验。 */
    val currentImageCount: Int,
    val isEmpty: Boolean,
)

/** 浏览器里的一行。 */
data class DirectoryBrowserEntry(
    val dir: File,
    val name: String,
    val imageCount: Int,
)

/**
 * 一次导入的界面状态。
 *
 * 做成不可变 data class：所有转场都是 [ImportViewModel] 里一次
 * `update {}`，方便排查与以后写测试。
 */
data class ImportUiState(
    val step: ImportStep = ImportStep.NeedsPermission,
    val browse: BrowseState? = null,
    /** 用户已选定的目录。 */
    val selectedFolder: File? = null,
    /** 选定目录里的图片数 —— **只做展示，不参与任何校验**。 */
    val selectedImageCount: Int = 0,
    val urlInput: String = "",
    val error: String? = null,
    val gallery: NhentaiGallery? = null,
    val writtenSidecar: File? = null,
)

/**
 * 手动导入的 ViewModel。
 *
 * ## 流程
 *
 * ```
 * 权限 → 选目录 → 粘 URL → 拉元数据 → 确认 → 写 nhentai.json
 * ```
 *
 * ## 刻意不做的事
 *
 * - **不校验图片数量**：用户手上的可能是去广告的纯净版，数量本来就少
 *   （见 docs/spec/nhentai.md §1.1）；
 * - **不下载图片**：nhentai 只是元数据来源。
 */
class ImportViewModel(
    val browser: DirectoryBrowser,
) : ViewModel() {

    private val _state = MutableStateFlow(ImportUiState())
    val state: StateFlow<ImportUiState> = _state.asStateFlow()

    private val client = NhentaiClient(OkHttpClient())

    init {
        refreshPermission()
    }

    /** 页面回到前台时调用：权限可能刚被授予或撤销。 */
    fun refreshPermission() {
        _state.update { current ->
            if (StoragePermission.isGranted()) {
                if (current.step == ImportStep.NeedsPermission) {
                    current.copy(step = ImportStep.ChooseFolder, browse = browseOf(browser.root))
                } else {
                    current
                }
            } else {
                current.copy(step = ImportStep.NeedsPermission, browse = null)
            }
        }
    }

    // ------------------------------------------------------------------ 浏览

    fun openDirectory(dir: File) {
        _state.update { it.copy(browse = browseOf(dir), error = null) }
    }

    /** 回到上级。已在根则不动。 */
    fun goUp() {
        val current = _state.value.browse?.currentDir ?: return
        val parent = browser.parentOf(current) ?: return
        openDirectory(parent)
    }

    /** 选定当前目录。 */
    fun selectCurrentFolder() {
        val dir = _state.value.browse?.currentDir ?: return
        _state.update {
            it.copy(
                step = ImportStep.EnterUrl,
                selectedFolder = dir,
                selectedImageCount = browser.countImages(dir),
                error = null,
            )
        }
    }

    /** 重新选目录。 */
    fun reselectFolder() {
        _state.update {
            it.copy(
                step = ImportStep.ChooseFolder,
                selectedFolder = null,
                selectedImageCount = 0,
                gallery = null,
                writtenSidecar = null,
                error = null,
            )
        }
    }

    // ------------------------------------------------------------------ 输入

    fun onUrlChanged(text: String) {
        _state.update { it.copy(urlInput = text, error = null) }
    }

    /**
     * 拉取元数据。
     *
     * 先本地解析 URL（快，能立刻给出格式错误），再发网络请求。
     */
    fun fetchGallery() {
        val ref = NhentaiUrl.parse(_state.value.urlInput)
        if (ref == null) {
            _state.update {
                it.copy(
                    error = "这不是受支持的 nhentai gallery 链接。\n" +
                        "例：https://nhentai.net/g/123456",
                )
            }
            return
        }

        viewModelScope.launch {
            _state.update { it.copy(step = ImportStep.Fetching, error = null) }

            runCatching { client.fetchGallery(ref) }.fold(
                onSuccess = { gallery ->
                    _state.update {
                        it.copy(step = ImportStep.Confirm, gallery = gallery, error = null)
                    }
                },
                onFailure = { e ->
                    _state.update {
                        it.copy(step = ImportStep.EnterUrl, error = describe(e))
                    }
                },
            )
        }
    }

    private fun describe(e: Throwable): String = when (e) {
        is NhentaiException.GalleryNotFound ->
            "nhentai 上没有这个 gallery（可能已删除）。"
        is NhentaiException.Blocked ->
            "被 nhentai 拦截了（可能是 Cloudflare 验证）。请稍后重试或换个网络。"
        is NhentaiException.RateLimited ->
            "请求太频繁，被限流了。请等一会儿再试。"
        is NhentaiException.Network ->
            "网络错误，请检查连接后重试。"
        is NhentaiException.BadResponse ->
            "nhentai 返回了无法解析的数据：${e.message}"
        else ->
            "未知错误：${e.javaClass.simpleName}: ${e.message}"
    }

    // ------------------------------------------------------------------ 写入

    /**
     * 把元数据写成 `nhentai.json`。
     *
     * 已有的同名文件会被覆盖 —— 重新拉取的意义就是刷新。
     */
    fun writeSidecar() {
        val folder = _state.value.selectedFolder ?: return
        val gallery = _state.value.gallery ?: return

        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    val target = File(folder, NhentaiSidecar.FILE_NAME)
                    target.writeText(NhentaiSidecar.encode(gallery.toSidecar()))
                    target
                }
            }

            outcome.fold(
                onSuccess = { file ->
                    _state.update {
                        it.copy(step = ImportStep.Done, writtenSidecar = file, error = null)
                    }
                },
                onFailure = { e ->
                    _state.update { it.copy(error = "写入失败：${e.message}") }
                },
            )
        }
    }

    /** 开始下一次导入。 */
    fun startOver() {
        val granted = StoragePermission.isGranted()
        _state.value = ImportUiState(
            step = if (granted) ImportStep.ChooseFolder else ImportStep.NeedsPermission,
            browse = if (granted) browseOf(browser.root) else null,
        )
    }

    // ------------------------------------------------------------------ helper

    private fun browseOf(dir: File): BrowseState {
        val entries = browser.listDirectories(dir).map { child ->
            DirectoryBrowserEntry(
                dir = child,
                name = child.name,
                imageCount = browser.countImages(child),
            )
        }
        return BrowseState(
            currentDir = dir,
            directories = entries,
            currentImageCount = browser.countImages(dir),
            isEmpty = entries.isEmpty(),
        )
    }
}
