package io.github.universalprogressions.nexus.importflow

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.browse.DirectoryBrowser
import io.github.universalprogressions.nexus.importer.GalleryImporter
import io.github.universalprogressions.nexus.importer.layout.LibraryOrganizer
import io.github.universalprogressions.nexus.importer.layout.LibraryPath
import io.github.universalprogressions.nexus.importer.layout.LibrarySidecar
import io.github.universalprogressions.nexus.importer.ImportResult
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

    /** 确认后：先写旁车，再导入库。 */
    Importing,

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

    // ── 导入进度 ─────────────────────────────────────────────
    /** 当前阶段说明，给用户看的。 */
    val progressLabel: String? = null,
    /** 旁车文件（成功后才有）。 */
    val writtenSidecar: File? = null,
    /** 导入结果（成功后才有）。 */
    val importResult: ImportResult? = null,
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
    private val importer: GalleryImporter,
    /** 导入成功后把作品**搬进** Nexus 布局（导入 = 移动，不是只登记）。 */
    private val organizer: LibraryOrganizer,
    /** Nexus 库根。 */
    private val root: File,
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

    /**
     * 处理系统返回键。
     *
     * ## 为什么需要
     *
     * 不拦截时，用户在 URL 页按返回会直接弹回目录页，
     * **已经选好的文件夹和粘好的链接全丢**。这里按阶段回退：
     *
     * - `EnterUrl` → 回目录选择（保留浏览位置）
     * - `Confirm` → 回 URL 输入（保留已拉到的元数据，可以不重拉）
     * - 其他阶段 → 交给调用方（通常是退出导入）
     *
     * @return true 表示已消费这个返回事件。
     */
    fun onBack(): Boolean {
        val current = _state.value
        return when (current.step) {
            ImportStep.EnterUrl -> {
                _state.update {
                    it.copy(
                        step = ImportStep.ChooseFolder,
                        selectedFolder = null,
                        selectedImageCount = 0,
                        error = null,
                    )
                }
                true
            }

            ImportStep.Confirm -> {
                _state.update {
                    it.copy(step = ImportStep.EnterUrl, error = null)
                }
                true
            }

            // 导入中不许退 —— 半途退会留下已经写了一半的旁车
            ImportStep.Importing -> true

            else -> false
        }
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
                importResult = null,
                progressLabel = null,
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
     * 确认：**先写旁车，再导入库**。
     *
     * ## 为什么是这个顺序
     *
     * 旁车是一个几 KB 的幂等文本文件，导入是重操作（算 hash、写库）。
     * 先写旁车的好处：即使导入中途失败，旁车已经落盘，重试时只需重跑导入，
     * 不用重新拉网络。
     *
     * 两步都失败时，第一步的错误优先（旁车都没写成，导入无从谈起）。
     */
    fun confirmAndImport() {
        val folder = _state.value.selectedFolder ?: return
        val gallery = _state.value.gallery ?: return

        viewModelScope.launch {
            _state.update {
                it.copy(
                    step = ImportStep.Importing,
                    progressLabel = "正在写入元数据…",
                    error = null,
                )
            }

            // ── 第一步：旁车 ────────────────────────────────────────
            val sidecarFile = withContext(Dispatchers.IO) {
                runCatching {
                    val target = File(folder, NhentaiSidecar.FILE_NAME)
                    target.writeText(NhentaiSidecar.encode(gallery.toSidecar()))
                    target
                }
            }.getOrElse { e ->
                _state.update {
                    it.copy(
                        step = ImportStep.Confirm,
                        progressLabel = null,
                        error = "写入旁车失败：${e.message}",
                    )
                }
                return@launch
            }

            // ── 第二步：导入库 ──────────────────────────────────────
            _state.update {
                it.copy(writtenSidecar = sidecarFile, progressLabel = "正在导入图片…")
            }

            val outcome = runCatching {
                importer.import(
                    folder = folder,
                    sidecar = gallery.toSidecar(),
                    sidecarFile = sidecarFile,
                )
            }

            outcome.fold(
                onSuccess = { result ->
                    // 导入成功 → 立刻搬进库。
                    //
                    // **这一步才是"导入即移动"**：以前只写了一条记录，
                    // 文件留在用户的文件夹里、没有 sidecar，数据库一丢就恢复不出来。
                    // 现在 copy-first 复制进布局、校验 sha256、成功后才删源。
                    _state.update { it.copy(progressLabel = "正在搬进库…") }

                    val organizeResult = withContext(Dispatchers.IO) {
                        runCatching {
                            organizer.organize(
                                workId = result.workId,
                                root = root,
                                style = LibraryOrganizer.Style(
                                    site = LibraryPath.SITE_NHENTAI,
                                    workId = gallery.galleryId.toString(),
                                    kind = "gallery",
                                    tags = gallery.tags.map {
                                        LibrarySidecar.Tag(
                                            name = it.name,
                                            category = it.category.wireName,
                                        )
                                    },
                                    url = gallery.canonicalUrl,
                                ),
                                // 只有整理成功、校验通过，writer 才会删源。
                                deleteSource = true,
                            )
                        }
                    }

                    organizeResult.exceptionOrNull()?.let { e ->
                        // 文件已经进库了，只是"搬"这步失败 —— 告诉用户，别当成功。
                        _state.update {
                            it.copy(
                                step = ImportStep.Done,
                                progressLabel = null,
                                importResult = result,
                                error = "已登记，但搬进库失败：${e.message}",
                            )
                        }
                        return@launch
                    }

                    _state.update {
                        it.copy(
                            step = ImportStep.Done,
                            progressLabel = null,
                            importResult = result,
                            error = null,
                        )
                    }
                },
                onFailure = { e ->
                    // 旁车已经写好了，告诉用户这一点 —— 重试不用重新拉网络
                    _state.update {
                        it.copy(
                            step = ImportStep.Confirm,
                            progressLabel = null,
                            error = "旁车已写入，但导入失败：${e.message}",
                        )
                    }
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
