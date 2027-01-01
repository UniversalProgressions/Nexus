package io.github.universalprogressions.nexus.importflow

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.universalprogressions.nexus.browse.DirectoryBrowser
import io.github.universalprogressions.nexus.importer.LibraryScanner
import io.github.universalprogressions.nexus.importer.NATURAL_ORDER
import io.github.universalprogressions.nexus.importer.layout.LocalImportService
import io.github.universalprogressions.nexus.permission.StoragePermission
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class LocalImportStep {
    NeedsPermission,
    ChooseFolder,
    Confirm,
    Importing,
    Done,
}

data class LocalImportDirectoryEntry(
    val dir: File,
    val name: String,
    val mediaCount: Int,
)

data class LocalImportBrowseState(
    val currentDir: File,
    val directories: List<LocalImportDirectoryEntry>,
    val currentMediaCount: Int,
)

data class LocalImportUiState(
    val step: LocalImportStep = LocalImportStep.NeedsPermission,
    val browse: LocalImportBrowseState? = null,
    val selectedFolder: File? = null,
    val selectedMediaCount: Int = 0,
    val createPool: Boolean = false,
    val poolTitle: String = "",
    val progressLabel: String? = null,
    val result: LocalImportService.Result? = null,
    val error: String? = null,
)

/**
 * 无来源本地媒体导入。
 *
 * 与现有的 nhentai 文件夹登记不同：这里不贴来源链接、不写来源 sidecar。
 * 单文件导入生成 local Work；多文件默认只生成裸 Asset，用户显式勾选才创建
 * DB-only 的本地用户 Pool。
 */
class LocalImportViewModel(
    private val browser: DirectoryBrowser,
    private val service: LocalImportService,
    private val root: File,
    private val permissionGranted: () -> Boolean = { StoragePermission.isGranted() },
) : ViewModel() {

    private val _state = MutableStateFlow(LocalImportUiState())
    val state: StateFlow<LocalImportUiState> = _state.asStateFlow()

    init {
        refreshPermission()
    }

    fun refreshPermission() {
        _state.update { current ->
            if (permissionGranted()) {
                if (current.step == LocalImportStep.NeedsPermission) {
                    current.copy(
                        step = LocalImportStep.ChooseFolder,
                        browse = browseOf(browser.root),
                    )
                } else {
                    current
                }
            } else {
                current.copy(step = LocalImportStep.NeedsPermission, browse = null)
            }
        }
    }

    fun openDirectory(dir: File) {
        _state.update { it.copy(browse = browseOf(dir), error = null) }
    }

    fun goUp() {
        val current = _state.value.browse?.currentDir ?: return
        val parent = browser.parentOf(current) ?: return
        openDirectory(parent)
    }

    fun selectCurrentFolder() {
        val dir = _state.value.browse?.currentDir ?: return
        val count = mediaFiles(dir).size
        if (count == 0) {
            _state.update {
                it.copy(error = "这个文件夹里没有可导入的图片、视频或音频文件。")
            }
            return
        }
        _state.update {
            it.copy(
                step = LocalImportStep.Confirm,
                selectedFolder = dir,
                selectedMediaCount = count,
                createPool = false,
                poolTitle = dir.name,
                result = null,
                error = null,
            )
        }
    }

    fun reselectFolder() {
        _state.update {
            it.copy(
                step = LocalImportStep.ChooseFolder,
                selectedFolder = null,
                selectedMediaCount = 0,
                error = null,
            )
        }
    }

    fun setCreatePool(enabled: Boolean) {
        _state.update { it.copy(createPool = enabled, error = null) }
    }

    fun onPoolTitleChange(text: String) {
        _state.update { it.copy(poolTitle = text, error = null) }
    }

    fun importSelected() {
        val current = _state.value
        val folder = current.selectedFolder ?: return
        if (current.step != LocalImportStep.Confirm) return
        val files = mediaFiles(folder)
        viewModelScope.launch {
            _state.update {
                it.copy(
                    step = LocalImportStep.Importing,
                    progressLabel = "正在计算哈希并导入 ${files.size} 个文件…",
                    error = null,
                )
            }
            runCatching {
                service.import(
                    files = files,
                    libraryRoot = root,
                    createPool = current.createPool && files.size > 1,
                    poolTitle = current.poolTitle,
                )
            }.fold(
                onSuccess = { result ->
                    _state.update {
                        it.copy(
                            step = LocalImportStep.Done,
                            progressLabel = null,
                            result = result,
                            error = null,
                        )
                    }
                },
                onFailure = { error ->
                    _state.update {
                        it.copy(
                            step = LocalImportStep.Confirm,
                            progressLabel = null,
                            error = "导入失败：${error.message ?: error.javaClass.simpleName}",
                        )
                    }
                },
            )
        }
    }

    fun startOver() {
        val granted = permissionGranted()
        _state.value = LocalImportUiState(
            step = if (granted) LocalImportStep.ChooseFolder else LocalImportStep.NeedsPermission,
            browse = if (granted) browseOf(browser.root) else null,
        )
    }

    /** @return true 表示已消费返回事件；false 表示可以离开本页。 */
    fun onBack(): Boolean {
        return when (_state.value.step) {
            LocalImportStep.Confirm -> {
                reselectFolder()
                true
            }
            LocalImportStep.Importing -> true
            else -> false
        }
    }

    private fun browseOf(dir: File): LocalImportBrowseState {
        val directories = browser.listDirectories(dir).map { child ->
            LocalImportDirectoryEntry(
                dir = child,
                name = child.name,
                mediaCount = mediaFiles(child).size,
            )
        }
        return LocalImportBrowseState(
            currentDir = dir,
            directories = directories,
            currentMediaCount = mediaFiles(dir).size,
        )
    }

    private fun mediaFiles(dir: File): List<File> {
        val children = dir.listFiles() ?: return emptyList()
        return children
            .filter { it.isFile && it.extension.lowercase() in LibraryScanner.MEDIA_EXTENSIONS }
            .sortedWith(NATURAL_ORDER)
    }
}
