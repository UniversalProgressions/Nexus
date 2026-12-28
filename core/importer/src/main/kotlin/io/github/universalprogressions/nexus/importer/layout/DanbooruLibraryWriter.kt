package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.gallerydl.DanbooruPostDto
import io.github.universalprogressions.nexus.hashing.Hasher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 把一张 Danbooru 图片落到 **hash 分桶**的布局里，并写配套 sidecar。
 *
 * 见 `docs/spec/storage-layout.md` §3.2.1：
 *
 * ```
 * danbooru/{sha256[0:2]}/{sha256[2:4]}/{sha256}.jpg
 * danbooru/{sha256[0:2]}/{sha256[2:4]}/{sha256}.json
 * ```
 *
 * **关系不进路径** —— 只写进 sidecar 与 DB。
 *
 * ## 为什么不复用 LibraryWriter
 *
 * `LibraryWriter` 是「把一个 work 的多个文件写进一个目录」。
 * Danbooru 反过来：**一张图一个 work**，路径由**内容**（hash）决定，
 * 而不是由 work 决定。不变量不同：
 *
 * | | LibraryWriter | 本类 |
 * |---|---|---|
 * | 路径来源 | work 的 site/id | 文件的 sha256 |
 * | sidecar | 一个 work 一份 | 一个 post 一份 |
 * | 撞名 | 比 sha256 回退 | **不可能撞**（同名必同内容）|
 *
 * ## 幂等
 *
 * 目标文件已存在 = 已经下过了（路径就是 hash）。跳过图片写入，
 * 但仍然重建 sidecar（元数据可能更新）。
 */
class DanbooruLibraryWriter(
    private val hasher: Hasher,
) {

    /**
     * 写入一张图。
     *
     * @param post 元数据。
     * @param body 已下载好的图片内容（本类不碰网络）。
     * @param root Nexus 库根。
     * @param sourceUrl 原始文件 URL，写进 sidecar 供重新下载用。
     */
    suspend fun write(
        post: DanbooruPostDto,
        body: ByteArray,
        root: File,
        sourceUrl: String,
        now: Long = System.currentTimeMillis(),
    ): Result = withContext(Dispatchers.IO) {
        if (post.fileExt.isBlank()) {
            return@withContext Result.Failed(Reason.NoExtension)
        }

        // 先落到库根下的临时目录：
        // 1. `Hasher` 只接受 `File`；
        // 2. 大图不用整份进内存（漫画单张可达 3–5 MB）。
        val staging = File(root, STAGING_DIR).apply { mkdirs() }
        val temp = File.createTempFile("dl-", ".${post.fileExt}", staging)

        try {
            FileOutputStream(temp).use { out ->
                out.write(body)
                out.flush()
                out.fd.sync()
            }

            val sha256 = runCatching { hasher.hash(temp).toHex() }.getOrNull()
                ?: return@withContext Result.Failed(Reason.HashFailed)

            val dir = bucketDir(root, sha256)
            dir.mkdirs()

            val imageFile = File(dir, "$sha256.${post.fileExt}")
            val sidecarFile = File(dir, "$sha256.json")
            val alreadyExisted = imageFile.exists()

            if (!alreadyExisted) {
                // 原子就位（同卷 rename）。中途崩溃不会留下半个文件被当成已完成。
                val moved = runCatching {
                    Files.move(
                        temp.toPath(),
                        imageFile.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                    )
                }
                if (moved.isFailure) {
                    return@withContext Result.Failed(Reason.Io, moved.exceptionOrNull()?.message)
                }
            }

            // sidecar 最后写 —— 它出现表示这个 post 已完整落盘。
            // 已存在时也重写：标签、标题可能更新了。
            val sidecar = buildSidecar(
                post = post,
                imageFile = imageFile,
                sha256 = sha256,
                size = body.size.toLong(),
                sourceUrl = sourceUrl,
                now = now,
            )

            val sidecarOk = runCatching {
                val part = File(dir, "$sha256.json.part")
                part.writeText(DanbooruPostSidecar.encode(sidecar))
                Files.move(
                    part.toPath(),
                    sidecarFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            }.isSuccess

            if (!sidecarOk) {
                return@withContext Result.Failed(Reason.SidecarFailed)
            }

            Result.Success(
                postId = post.id,
                imageFile = imageFile,
                sidecarFile = sidecarFile,
                sha256 = sha256,
                size = body.size.toLong(),
                skippedDownload = alreadyExisted,
            )
        } finally {
            // rename 成功后 temp 已不存在，delete 是 no-op
            runCatching { temp.delete() }
        }
    }

    /**
     * 只重写 sidecar，不碰图片。
     *
     * 用于**元数据回填**：文件早就在了，只是旧 sidecar 缺 `raw` / `md5`。
     * 图片名、sha256、大小都从现有文件来；sidecar 仍是原子写入。
     */
    suspend fun rewriteSidecar(
        post: DanbooruPostDto,
        imageFile: File,
        sha256: String,
        sourceUrl: String,
        now: Long = System.currentTimeMillis(),
    ): Result = withContext(Dispatchers.IO) {
        val dir = imageFile.parentFile
            ?: return@withContext Result.Failed(Reason.Io, "image has no parent directory")
        if (!imageFile.isFile) {
            return@withContext Result.Failed(Reason.Io, "image is missing")
        }

        val sidecarFile = File(dir, "${imageFile.nameWithoutExtension}.json")
        val sidecar = buildSidecar(
            post = post,
            imageFile = imageFile,
            sha256 = sha256,
            size = imageFile.length(),
            sourceUrl = sourceUrl,
            now = now,
        )

        val part = File(dir, "${sidecarFile.name}.part")
        try {
            part.writeText(DanbooruPostSidecar.encode(sidecar))
            Files.move(
                part.toPath(),
                sidecarFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
            Result.Success(
                postId = post.id,
                imageFile = imageFile,
                sidecarFile = sidecarFile,
                sha256 = sha256,
                size = imageFile.length(),
                skippedDownload = true,
            )
        } catch (e: Exception) {
            part.delete()
            Result.Failed(Reason.SidecarFailed, e.message)
        }
    }

    private fun buildSidecar(
        post: DanbooruPostDto,
        imageFile: File,
        sha256: String,
        size: Long,
        sourceUrl: String,
        now: Long,
    ): DanbooruPostSidecar = DanbooruPostSidecar(
        postId = post.id,
        parentId = post.parentId,
        hasChildren = post.hasChildren,
        title = titleOf(post),
        url = POST_URL_PREFIX + post.id,
        rating = post.rating,
        fetchedAt = now,
        sha256 = sha256,
        size = size,
        file = imageFile.name,
        sourceUrl = sourceUrl,
        md5 = post.md5?.takeIf { it.isNotBlank() },
        raw = post.raw,
        tags = post.tags().map {
            DanbooruPostSidecar.Tag(name = it.name, category = it.category)
        },
    )

    /**
     * hash 分桶目录：`{root}/danbooru/{前2位}/{次2位}/`。
     *
     * 两级共 65536 个桶。100 万张图时平均每桶 ~15 个（§3.2.1）。
     */
    fun bucketDir(root: File, sha256: String): File {
        require(sha256.length >= 4) { "sha256 too short: $sha256" }
        return File(File(File(root, SITE), sha256.substring(0, 2)), sha256.substring(2, 4))
    }

    private fun titleOf(post: DanbooruPostDto): String {
        val tags = post.tags()
        val artist = tags.firstOrNull { it.category == "artist" }?.name
        val copyright = tags.firstOrNull { it.category == "copyright" }?.name
        return when {
            artist != null && copyright != null -> "$copyright · $artist"
            artist != null -> artist
            copyright != null -> copyright
            else -> "post ${post.id}"
        }
    }

    // ------------------------------------------------------------ 结果

    sealed interface Result {
        data class Success(
            val postId: Long,
            val imageFile: File,
            val sidecarFile: File,
            val sha256: String,
            val size: Long,
            /** 目标已存在，本次没有重写图片（只更新了 sidecar）。 */
            val skippedDownload: Boolean,
        ) : Result

        data class Failed(
            val reason: Reason,
            val message: String? = null,
        ) : Result
    }

    enum class Reason {
        /** post 没有 `file_ext`，无法确定扩展名。 */
        NoExtension,

        /** 算 hash 失败。 */
        HashFailed,

        /** 写图片失败。 */
        Io,

        /** 图片写成功但 sidecar 失败 —— 下次重试会幂等跳过图片。 */
        SidecarFailed,
    }

    private companion object {
        const val SITE = "danbooru"

        /** 下载暂存目录。启动时由清理逻辑清掉残留。 */
        const val STAGING_DIR = ".nexus-staging"

        const val POST_URL_PREFIX = "https://danbooru.donmai.us/posts/"
    }
}
