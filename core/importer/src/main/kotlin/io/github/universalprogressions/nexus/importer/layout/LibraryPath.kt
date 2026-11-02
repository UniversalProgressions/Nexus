package io.github.universalprogressions.nexus.importer.layout

import java.io.File

/**
 * 一个 managed work 在磁盘上的目标路径 —— **纯计算，不碰磁盘**。
 *
 * 规则见 `docs/spec/storage-layout.md` §3：
 *
 * | 来源 | work 标识 | 目录 | 分流 |
 * |---|---|---|---|
 * | nhentai | `gallery_id` | `nhentai/{gallery_id}/` | 全部多文件，一律建目录 |
 * | danbooru pool | `pool_id` | `danbooru/pools/{pool_id}/` | 一律建目录 |
 * | danbooru artist | `post_id` / `work_id` | `danbooru/artists/{artist_id}/` | 多文件建目录，单文件平铺 |
 * | pixiv | `illust_id` | `pixiv/{user_id}/` | 多文件建目录，单文件平铺 |
 *
 * ## 为什么目录名只含 ID，不含名字
 *
 * 作者名可以含 `/`、`:`、`?`、`*`、`|`、Windows 保留名、超长日文，
 * 而且**可以随时改名**。名字一旦进路径，就同时在「非法字符」和
 * 「改名后要搬目录」两个问题上破产（§3.6）。
 *
 * 所以 `{artist_id}` 而不是 `{artist_slug}`，`{work_id}` 而不是 `{work_title}`。
 */
sealed interface LibraryPath {

    /**
     * 这个 work 的**父目录** —— 上级固定词目录，不含 work 本身。
     *
     * 例：
     * - nhentai → `{root}/nhentai/`
     * - danbooru pool → `{root}/danbooru/pools/`
     * - danbooru artist → `{root}/danbooru/artists/{artist_id}/`
     */
    val parentDir: File

    /**
     * work 是否独占一个子目录（= 是否多文件）。
     *
     * - `true` → `{parentDir}/{work_id}/`，sidecar 是 `.nexus.json`
     * - `false` → 文件平铺在 [parentDir]，sidecar 是 `{work_id}.json`
     */
    val isFolder: Boolean

    /** work 的站点 ID。单文件 work 的 sidecar 用它命名（`{workId}.json`）。 */
    val workId: String

    /** 成员文件要放进去的目录。 */
    val workDir: File get() = if (isFolder) File(parentDir, workId) else parentDir

    /** sidecar 的期望路径。单文件 work 用 `{workId}.json`，多文件 work 用 `.nexus.json`。 */
    val sidecarFile: File
        get() = if (isFolder) {
            File(workDir, SIDECAR_FOLDER_NAME)
        } else {
            File(parentDir, "$workId.json")
        }

    /** nhentai：`{root}/nhentai/{gallery_id}/` —— 一本漫画一个目录。 */
    data class Nhentai(
        val root: File,
        val galleryId: String,
    ) : LibraryPath {
        override val parentDir: File get() = File(root, SITE_NHENTAI)
        override val isFolder: Boolean get() = true
        override val workId: String get() = galleryId
    }

    /** Danbooru pool：`{root}/danbooru/pools/{pool_id}/` —— 一律建目录。 */
    data class DanbooruPool(
        val root: File,
        val poolId: String,
    ) : LibraryPath {
        override val parentDir: File
            get() = File(File(root, SITE_DANBOORU), DIR_POOLS)
        override val isFolder: Boolean get() = true
        override val workId: String get() = poolId
    }

    /**
     * Danbooru 画师下的 work：`{root}/danbooru/artists/{artist_id}/`。
     *
     * @param multiFile 这个 post 是否有多张图。多张才建 `{workId}/` 子目录。
     */
    data class DanbooruArtist(
        val root: File,
        val artistId: String,
        override val workId: String,
        val multiFile: Boolean,
    ) : LibraryPath {
        override val parentDir: File
            get() = File(File(File(root, SITE_DANBOORU), DIR_ARTISTS), artistId)
        override val isFolder: Boolean get() = multiFile
    }

    /** Pixiv：`{root}/pixiv/{user_id}/`，多页建目录、单页平铺。 */
    data class Pixiv(
        val root: File,
        val userId: String,
        override val workId: String,
        val multiFile: Boolean,
    ) : LibraryPath {
        override val parentDir: File get() = File(File(root, SITE_PIXIV), userId)
        override val isFolder: Boolean get() = multiFile
    }

    companion object {
        const val SITE_NHENTAI = "nhentai"
        const val SITE_DANBOORU = "danbooru"
        const val SITE_PIXIV = "pixiv"

        const val DIR_POOLS = "pools"
        const val DIR_ARTISTS = "artists"

        /** 多文件 work 的 sidecar 文件名（隐藏文件，免得在文件管理器里很吵）。 */
        const val SIDECAR_FOLDER_NAME = ".nexus.json"

        /** 库根标识。见 storage-layout.md §4.3。 */
        const val ROOT_MARKER_NAME = ".nexus-root.json"

        /** 阻止 MediaStore 索引库里的图片。见 storage-layout.md §2.3。 */
        const val NOMEDIA_NAME = ".nomedia"
    }
}
