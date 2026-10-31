package io.github.universalprogressions.nexus.browse

import java.io.File

/**
 * 目录浏览的数据层。
 *
 * 只做「列出子目录」和「回到上级」两件事，不含任何 UI。
 * 用 `java.io.File` 真实路径，与 `core:storage` 的 `FileStorage` 保持同一套模型
 * （见 docs/spec/core-storage.md §2：不保留 SAF backend）。
 *
 * @param root 浏览的起点。通常是共享存储根 `/storage/emulated/0`。
 */
class DirectoryBrowser(val root: File) {

    init {
        require(root.isDirectory) { "browser root must be an existing directory: $root" }
    }

    /**
     * 列出某个目录下的子目录（**不列文件**）。
     *
     * 导入流程只需要选文件夹，列文件只会让界面变吵。
     *
     * ## 为什么默认隐藏点开头目录
     *
     * 实测设备上 `/storage/emulated/0/Download` 里有 `.stversions`、
     * `.7934039a`、`.td2d6d09_868F1E7F...` 这类同步工具和应用留下的目录，
     * 数量上能盖过用户真正想找的动漫文件夹。
     *
     * 漫画放在 `.hidden/` 里是极少数情况，而噪音是常态 ——
     * 所以默认隐藏，用户真需要时再打开（未实现开关）。
     *
     * 结果按名称排序，不可读的目录直接跳过（不报错，否则停在某个
     * 系统目录上整个列表就空了）。
     */
    fun listDirectories(dir: File, includeHidden: Boolean = false): List<File> {
        val children = dir.listFiles() ?: return emptyList()
        return children
            .filter { it.isDirectory }
            .filter { includeHidden || !it.name.startsWith('.') }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    /**
     * 回到上级。
     *
     * **不会越过 [root]**：到了根就返回 null，避免用户在同一层反复试探。
     */
    fun parentOf(dir: File): File? {
        val canonicalDir = runCatching { dir.canonicalFile }.getOrNull() ?: return null
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: return null

        if (canonicalDir == canonicalRoot) return null
        if (!canonicalDir.path.startsWith(canonicalRoot.path + File.separator)) return null

        val parent = canonicalDir.parentFile ?: return null
        if (parent.path.length < canonicalRoot.path.length) return null
        return parent
    }

    /** 当前路径相对于 [root] 的展示文本，根用 `/` 表示。 */
    fun displayPath(dir: File): String {
        val canonicalDir = runCatching { dir.canonicalFile }.getOrNull() ?: dir
        val canonicalRoot = runCatching { root.canonicalFile }.getOrNull() ?: root
        if (canonicalDir == canonicalRoot) return "/"
        return canonicalDir.path.removePrefix(canonicalRoot.path)
    }

    /**
     * 目录里的图片数量 —— 帮助用户确认「这是不是我要的那本」。
     *
     * **只数，不读内容**；不做页数校验（去广告版数量本就不同，见 docs/spec/nhentai.md §1.1）。
     */
    fun countImages(dir: File): Int {
        val children = dir.listFiles() ?: return 0
        return children.count { it.isFile && it.extension.lowercase() in IMAGE_EXTENSIONS }
    }

    companion object {
        /** 视为「图片」的扩展名。只用于计数展示。 */
        val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "avif")

        /** 共享存储根。 */
        fun sharedRoot(): File = File("/storage/emulated/0")
    }
}
