package io.github.universalprogressions.nexus.importer.layout

import java.io.File

/**
 * 一个 managed work 在磁盘上的目标路径 —— **纯计算，不碰磁盘**。
 *
 * 规则见 `docs/spec/storage-layout.md` §3：
 *
 * | 来源 | work 标识 | 目录 | 分流 |
 * |---|---|---|---|
 * | e-hentai / nhentai | 内部 Work UUID | `gallery/{workId}/` | 一律建目录（ADR-AND-038） |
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
 * - e-hentai / nhentai → `{root}/gallery/`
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

    /**
     * e-hentai / nhentai / Pixiv 共用的来源中立画廊目录：
     * `{root}/gallery/{uuid[0:2]}/{uuid[2:4]}/{workId}/`。
     *
     * 目录名用内部 Work UUID，而不是任一来源的 gallery id：同一 Work 以后可能同时
     * 拥有 e-hentai 和 nhentai 两条来源元数据，目录不能跟着来源变。UUID 前四个
     * 十六进制字符做两级桶；完整目录名仍保留标准带连字符形式。
     */
    data class Gallery(
        val root: File,
        override val workId: String,
    ) : LibraryPath {
        override val parentDir: File
            get() = File(
                File(File(root, DIR_GALLERY), bucket(workId, 0)),
                bucket(workId, 2),
            )
        override val isFolder: Boolean get() = true
    }

    /**
     * **旧版** nhentai 目录：`{root}/nhentai/{bucket}/{gallery_id}/`。
     *
     * 仅用于读取/迁移历史目录与旧测试；新导入不再使用，改用 [Gallery]。
     *
     * ## 为什么要分桶
     *
     * `/sdcard` 是 FUSE，单目录条目数一多，`ls`/MTP/第三方文件管理器就明显变慢。
     * 实测（这台机器）5000 个子目录时 `ls` 要 0.9 秒。
     *
     * 按 `gallery_id / 1000` 分桶后，**每个目录最多 1000 个作品**。
     * 三位数以内的 ID 落进 `000` 桶，不需要特例 —— 那个桶同样封顶 1000。
     */
    data class Nhentai(
        val root: File,
        val galleryId: String,
    ) : LibraryPath {
        override val parentDir: File
            get() = File(File(root, SITE_NHENTAI), bucketOf(galleryId))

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

    /**
     * 通用兜底：`{root}/{site}/{unknown}/` —— 站点已知、但没有作者信息。
     *
     * ## 为什么需要它
     *
     * 以前兜底分支**硬编码成 [Pixiv]**：于是「danbooru 里没有画师的帖子」
     * 会被整理进 `pixiv/unknown/`。恢复扫描又从那个路径读回来，
     * 看起来就像凭空多了一个 Pixiv 作品 —— 真机上就是这么困惑过。
     *
     * 兜底路径必须**跟着站点走**，永远不要把 A 站的内容放进 B 站的目录。
     *
     * 多一层 `unknown` 是为了和 `artists/{id}` / `{user_id}` 同构：
     * 没有作者的作品不该散落在站点根目录，和别人的目录混在一起。
     */
    data class SiteFolder(
        val root: File,
        val site: String,
        override val workId: String,
        val multiFile: Boolean,
    ) : LibraryPath {
        override val parentDir: File
            get() = File(File(root, site), DIR_UNKNOWN)

        override val isFolder: Boolean get() = multiFile
    }

    companion object {
        const val SITE_NHENTAI = "nhentai"
        const val SITE_EHENTAI = "e-hentai"
        const val SITE_DANBOORU = "danbooru"
        const val SITE_PIXIV = "pixiv"

        const val DIR_POOLS = "pools"
        const val DIR_ARTISTS = "artists"
        const val DIR_GALLERY = "gallery"

        /** 没有作者信息时的目录名（见 [SiteFolder]）。 */
        const val DIR_UNKNOWN = "unknown"

        /**
         * 桶名：`gallery_id / 1000`，补零到 3 位。
         *
         * 补零是为了和 danbooru 的 `{sha[0:2]}/{sha[2:4]}` 保持同一种视觉语言，
         * 一眼能看出这是"桶"而不是作品 ID。
         *
         * 非数字 ID（理论上不该有）落到 `000`，不抛异常 ——
         * 路径计算在扫描热路径上，那里不该因为一个脏数据崩掉。
         */
        fun bucketOf(galleryId: String): String {
            val id = galleryId.toLongOrNull() ?: 0L
            return ((id / 1000L).coerceAtLeast(0L)).toString().padStart(3, '0')
        }

        /** 从 UUID 字符串的指定位置取两位桶名；异常短值用 0 补齐，不让路径计算崩掉。 */
        private fun bucket(id: String, start: Int): String =
            id.drop(start).take(2).padEnd(2, '0')

        /** 多文件 work 的 sidecar 文件名（隐藏文件，免得在文件管理器里很吵）。 */
        const val SIDECAR_FOLDER_NAME = ".nexus.json"

        /** 库根标识。见 storage-layout.md §4.3。 */
        const val ROOT_MARKER_NAME = ".nexus-root.json"

        /** 阻止 MediaStore 索引库里的图片。见 storage-layout.md §2.3。 */
        const val NOMEDIA_NAME = ".nomedia"
    }
}
