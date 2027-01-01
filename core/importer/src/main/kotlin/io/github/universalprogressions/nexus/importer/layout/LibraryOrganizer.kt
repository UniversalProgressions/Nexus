package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.importer.NATURAL_ORDER
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 「整理」：把一个**就地**（original）的 work 变成**托管**（managed）。
 *
 * 见 `docs/spec/storage-layout.md` §6。这是用户点一个按钮触发的一次性动作，
 * 不是自动的：
 *
 * ```
 * 用户在应用里点「整理」
 *   ↓
 * 按 LibraryPath 算目标路径
 *   ↓
 * 目标已存在？── 是 ──▶ 停止，报冲突（不覆盖、不合并、不静默跳过）
 *   ↓ 否
 * copy-first（LibraryWriter，§5）
 *   ↓
 * work 改为 managed；location 换成新路径；旧 location 删掉
 * ```
 *
 * ## 删除顺序：先写盘，再改 DB
 *
 * 与 `WorkDeleter` 相反（那边先删文件再删 DB，因为删是不可逆的）。
 * 这里是**创建**，所以先把文件复制到位、sidecar 落盘，最后才动 DB ——
 * 中途崩溃最坏是「磁盘上多一份副本，DB 还说它是 original」，
 * 下次整理会命中幂等分支（sha256 相同 → 不重写）。
 *
 * ## 它不做的事
 *
 * - **不删源**（`deleteSource = false`）。用户点「整理」是让我们纳管，
 *   不是让我们删他原来的文件。是否清源是另一件事，由 UI 单独问。
 * - 不改 title / tags / 成员关系。只动路径与归属。
 */
class LibraryOrganizer(
    private val database: NexusDatabase,
    private val writer: LibraryWriter,
) {

    /**
     * 整理一个 work。
     *
     * @param workId 要整理的 work。
     * @param root Nexus 库根（默认 `{外部存储}/Nexus`）。
     * @param style 来源专属的路径风格。决定目标是 `nhentai/{id}/` 还是
     *   `danbooru/artists/{aid}/` 等 —— 见 [LibraryPath]。
     * @param deleteSource 写成功后是否删源文件。**默认 false**（见类注释）。
     */
    suspend fun organize(
        workId: Id,
        root: File,
        style: Style,
        deleteSource: Boolean = false,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Result = withContext(Dispatchers.IO) {

        val work = database.works.findById(workId)
            ?: return@withContext Result.Failed(Reason.WorkNotFound)

        // 成员文件已经在 Nexus 管理的位置上了（全是可删的 location），
        // 不再搬一遍 —— 幂等。判断看真实的 location.kind，不看 Work 上的旧标记。
        val locations = database.works.members(workId)
            .flatMap { database.assets.locationsOf(it.assetId) }
        if (locations.isNotEmpty() && locations.all { it.kind.allowsFileDeletion }) {
            val sync = WorkPoolShadowSync(database).sync(workId, root)
            if (!sync.ok) {
                return@withContext Result.Failed(
                    Reason.NewModelSyncFailed,
                    sync.describeFailure(),
                )
            }
            return@withContext Result.AlreadyManaged(work)
        }

        // 成员的**顺序**必须自己定，不能直接用 `works.members()` 的顺序。
        //
        // 那边是 `ORDER BY role, asset_id`，而 asset_id 是随机 UUID ——
        // 顺序是随机的。对 Danbooru pool 来说这是致命的：序号前缀必须来自
        // 站点给的顺序，不能来自 UUID 的字节序。
        //
        // 这里按文件名自然排序，与 importer.md §2.5 一致：
        // `2.jpg` < `10.jpg` < `100.jpg`。
        val memberFiles: List<File> = database.works.members(workId)
            .mapNotNull { it.path }
            .map(::File)
            .filter { it.isFile }
        // Pixiv 的 `{illustId}_p{n}` 文件名第一段数字都是 illustId；通用自然排序会
        // 退化成字符串序（p10 在 p2 前）。这类 Work 的页序由 DB position /
        // sidecar 数组顺序表达，整理时必须原样保留。
        val files: List<File> = if (style.preserveMemberOrder) {
            memberFiles
        } else {
            memberFiles.sortedWith(NATURAL_ORDER)
        }

        if (files.isEmpty()) {
            return@withContext Result.Failed(Reason.NoMembers)
        }

        // 多文件才建目录（§3.3）
        val target = style.toPath(
            root = root,
            multiFile = files.size > 1,
            galleryWorkId = workId.asUuidString(),
        )

        // 目标已存在 → 报冲突，不动任何东西（§6「目标冲突：报错并中止」）。
        // 例外：目录里是本 Work 上次整理留下的 sidecar（UUID 相同）。上次可能
        // 已写文件但 DB 迁移失败；允许继续就是恢复路径，writer 会按 sha256 幂等
        // 复用文件并重写正确的 sidecar。陌生目录仍然拒绝。
        if (target.workDir != files.first().parentFile && target.workDir.exists()) {
            val existingSidecar = if (target.sidecarFile.isFile) {
                runCatching { target.sidecarFile.readText() }.getOrNull()
                    ?.let(GallerySidecarV3::decodeOrNull)
            } else {
                null
            }
            if (existingSidecar?.work?.id != workId.asUuidString()) {
                return@withContext Result.Failed(Reason.TargetExists)
            }
        }

        val sidecar = GallerySidecarV3Builder.build(
            database = database,
            workId = workId,
            fallbackFileSourceSite = style.site,
            fallbackUrl = style.url,
            fallbackSourceTags = style.tags.map {
                GallerySidecarV3.SourceTag(rawName = it.name, rawCategory = it.category)
            },
        ) ?: return@withContext Result.Failed(Reason.WorkNotFound)

        // ── copy-first：先落盘，再动 DB ────────────────────────────
        //
        // 用 `mapIndexed` 而不是 `map { ... files.indexOf(it) }`：
        // `indexOf` 是 O(n²)，而且对内容相同的文件会返回**第一个**下标，
        // 导致 Danbooru pool 的序号前缀错位（实测两个文件都拿到索引 0）。
        val written = writer.write(
            LibraryWriter.Request(
                target = target,
                files = files.mapIndexed { index, source ->
                    LibraryWriter.SourceFile(
                        file = source,
                        name = style.renamedFor(source, index),
                    )
                },
                sidecar = sidecar,
                // 不能在 DB 迁移成功前删源：复制/写 sidecar 完成但 location 迁移
                // 失败时，Work 仍指向 staging；源一旦被删，库里的作品就全黑且
                // 无法在没有重新下载的情况下恢复。源在 DB 提交后才删。
                deleteSource = false,
                onProgress = onProgress,
            ),
        )

        if (!written.ok) {
            // 部分失败：**不动 DB**。用户看到报错后可以重试；
            // 已经写下去的文件下次会因为 sha256 命中而幂等跳过。
            return@withContext Result.PartiallyWritten(written)
        }

        // ── DB：把 work 与 location 迁到新路径 ───────────────────
        val moved = try {
            database.inTransaction {
                migrateLocations(workId, written, target)
            }
        } catch (e: Exception) {
            // 源文件仍保留在 staging，Work 仍处于 original 状态，可重试；
            // 已经把文件写进目标目录的 sidecar 带本 Work UUID，重试会复用它们。
            return@withContext Result.Failed(
                Reason.LocationsFailed,
                "位置迁移失败：${e.message ?: e.javaClass.simpleName}",
            )
        }

        // DB 已经指向托管位置，现在才允许删源。
        val sourceRemoved = if (deleteSource) {
            files.all { source -> !source.exists() || source.delete() }
        } else {
            false
        }

        // 文件已到最终位置；此时写出的 v4 sidecar 才能指向整理后的文件名和目录。
        val sync = WorkPoolShadowSync(database).sync(workId, root)
        if (!sync.ok) {
            return@withContext Result.Failed(
                Reason.NewModelSyncFailed,
                sync.describeFailure(),
            )
        }

        Result.Success(
            work = work,
            target = target,
            files = written.all,
            sourceRemoved = sourceRemoved,
            locationsMoved = moved,
        )
    }

    /**
     * 把 work 的 location 指到托管后的新路径。
     *
     * 对每个成功写入的成员：
     * 1. 按 sha256 找回 asset（写的时候已经算过）；
     * 2. 删掉旧的 original location（**只删 DB 行，不动文件**）；
     * 3. 插入新的 managed location，并修正 primary。
     *
     * @return 迁移的 location 数。
     */
    private fun migrateLocations(
        workId: Id,
        written: LibraryWriter.Result,
        target: LibraryPath,
    ): Int {
        var moved = 0
        val fileSourceSite = database.works.findById(workId)?.source?.site ?: "unknown"
        val existingMembers = database.works.members(workId)
        val roleByAsset = existingMembers.associate { it.assetId to it.role }
        // (work_id, role, position) 有唯一索引。直接把旧位置重新编号成
        // 别人的旧位置会中途撞约束（典型：p10 被排到 p2 前面）。先整体挪到
        // 负数临时位置，再写最终 0..n；这样任意重排都是安全的。
        existingMembers.forEachIndexed { index, member ->
            database.works.setAssetPosition(workId, member.assetId, member.role, -(index + 1))
        }
        val nextPosition = mutableMapOf<io.github.universalprogressions.nexus.model.WorkAssetRole, Int>()
        val assigned = mutableSetOf<Pair<Id, io.github.universalprogressions.nexus.model.WorkAssetRole>>()

        written.all.forEach { file ->
            val hash = hasherHash(file.sha256) ?: return@forEach
            val asset = database.assets.findByHash(fileSourceSite, hash) ?: return@forEach
            val role = roleByAsset[asset.id]
                ?: io.github.universalprogressions.nexus.model.WorkAssetRole.Page
            val position = nextPosition.getOrDefault(role, 0)
            database.works.setAssetPosition(workId, asset.id, role, position)
            nextPosition[role] = position + 1
            assigned += asset.id to role

            // 旧位置：不在新 work 目录下的那些。分三种情况，**不能一律删行**：
            // - Original（就地的源）：整理完就不属于这个 work 了，删行、不动文件；
            // - 托管的旧副本、文件还在：留着，且**不能标 missing** ——
            //   文件明明在，标 missing 会让一致性检查一直报假警报；
            // - 文件真没了：删行。
            database.assets.locationsOf(asset.id)
                .filter { !isUnder(text = it.path, dir = target.workDir) }
                .forEach { old ->
                    when {
                        old.kind == LocationKind.Original ->
                            database.assets.deleteLocation(old.id)

                        File(old.path).isFile ->
                            database.assets.setMissing(old.id, missing = false)

                        else -> database.assets.deleteLocation(old.id)
                    }
                }

            // 新位置可能已经存在（幂等重跑），先查再插
            val existing = database.assets.findLocation(DEVICE_ID, file.file.absolutePath)
            if (existing == null) {
                val newLocationId = IdFactory.random()
                database.assets.insertLocation(
                    AssetLocation(
                        id = newLocationId,
                        assetId = asset.id,
                        deviceId = DEVICE_ID,
                        path = file.file.absolutePath,
                        rootId = ROOT_ID,
                        size = file.size,
                        mtimeSeconds = file.file.lastModified() / 1000L,
                        kind = LocationKind.Managed,
                        isPrimary = false,
                        isMissing = false,
                        lastSeenRun = 0L,
                    ),
                )
                // 必须显式提为主位置：旧位置（源文件还在）可能还留着 primary，
                // 不提的话 work 的成员路径还会解析到��的那份。
                database.assets.promoteToPrimary(asset.id, newLocationId)
                moved++
            }
        }

        // 极少数情况下（成员文件缺失或 hash 未匹配）某个成员没有出现在 written 中；
        // 它也被临时挪成了负数，必须补回非负位置，不能把负位置留在库里。
        existingMembers
            .filterNot { (it.assetId to it.role) in assigned }
            .forEach { member ->
                val position = nextPosition.getOrDefault(member.role, 0)
                database.works.setAssetPosition(workId, member.assetId, member.role, position)
                nextPosition[member.role] = position + 1
            }

        // work 本身改为 managed + 新的形态与路径
        database.works.updatePlacement(
            id = workId,
            layout = if (target.isFolder) WorkLayout.Folder else WorkLayout.Flat,
            folderPath = target.workDir.absolutePath,
            sidecarPath = target.sidecarFile.absolutePath,
        )

        return moved
    }

    private fun isUnder(text: String, dir: File): Boolean =
        runCatching { File(text).canonicalPath.startsWith(dir.canonicalPath) }.getOrDefault(false)

    /** 把已存的十六进制 sha256 还原成 [io.github.universalprogressions.nexus.model.ContentHash]。 */
    private fun hasherHash(hex: String = ""): io.github.universalprogressions.nexus.model.ContentHash? =
        runCatching {
            val bytes = ByteArray(hex.length / 2) { i ->
                hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            io.github.universalprogressions.nexus.model.ContentHash(bytes)
        }.getOrNull()

    // ------------------------------------------------------------ 结果

    sealed interface Result {
        /** 成功整理。 */
        data class Success(
            val work: Work,
            val target: LibraryPath,
            val files: List<LibraryWriter.WrittenFile>,
            val sourceRemoved: Boolean,
            /** 迁到新路径的 location 数。 */
            val locationsMoved: Int,
        ) : Result

        /** 已经是托管状态，什么都没做。 */
        data class AlreadyManaged(val work: Work) : Result

        /**
         * 部分文件写失败。
         *
         * **DB 未被改动** —— work 仍是 original。已写下去的文件会保留，
         * 下次重试时会因 sha256 命中而幂等跳过。
         */
        data class PartiallyWritten(val result: LibraryWriter.Result) : Result

        /** 无法开始。 */
        data class Failed(val reason: Reason, val detail: String? = null) : Result
    }

    enum class Reason {
        /** work 不存在。 */
        WorkNotFound,

        /** work 没有任何可用文件（成员全 missing、或都没了）。 */
        NoMembers,

        /** 目标目录已经存在。不覆盖、不合并。 */
        TargetExists,

        /** 文件和 sidecar 已写入，但 DB 位置迁移失败；源仍保留，可重试。 */
        LocationsFailed,

        /** 文件整理完成，但新 Pool/Work 模型或其 v4 sidecar 写入失败；可重试同步。 */
        NewModelSyncFailed,
    }

    /**
     * 来源专属的路径风格。
     *
     * 这是 [LibraryPath] 的构造参数集合 —— 由调用方（UI / 导入流程）
     * 按 work 的来源决定，因为它们知道 site / artist 等上下文。
     */
    data class Style(
        val site: String,
        val workId: String,
        val kind: String,
        val artist: LibrarySidecar.Artist? = null,
        val tags: List<LibrarySidecar.Tag> = emptyList(),
        val url: String? = null,
        /**
         * 每个成员在目标目录里的文件名。
         *
         * 默认 `null` = **原样保留源文件名**（§3.6）。
         * 唯一需要改名的场景是 Danbooru pool（`0001_{post_id}_{原名}`，§4.4.1）。
         */
        val renaming: ((File, Int) -> String)? = null,
        /**
         * true 表示按 DB 的成员 position 顺序写入，不再用文件名自然排序。
         * Pixiv 多页文件名共享 illustId 前缀，必须用显式页序。
         */
        val preserveMemberOrder: Boolean = false,
    ) {
        fun renamedFor(source: File, index: Int): String =
            renaming?.invoke(source, index) ?: source.name

        fun toPath(root: File, multiFile: Boolean, galleryWorkId: String): LibraryPath {
            // e-hentai / nhentai（旧数据源 id 仍为 nhentai）共用来源中立的 gallery 目录。
            if (site == LibraryPath.SITE_NHENTAI ||
                site == LibraryPath.SITE_EHENTAI ||
                site == LibraryPath.SITE_PIXIV
            ) {
                return LibraryPath.Gallery(root, galleryWorkId)
            }

            // danbooru 的 pool 与 artist 是两种容器
            val artistId = artist?.id
            if (site == LibraryPath.SITE_DANBOORU && kind == "pool") {
                return LibraryPath.DanbooruPool(root, workId)
            }
            if (site == LibraryPath.SITE_DANBOORU && artistId != null) {
                return LibraryPath.DanbooruArtist(
                    root = root,
                    artistId = artistId,
                    workId = workId,
                    multiFile = multiFile,
                )
            }

            // pixiv：用 author 的 id 作父目录
            if (site == LibraryPath.SITE_PIXIV && artistId != null) {
                return LibraryPath.Pixiv(
                    root = root,
                    userId = artistId,
                    workId = workId,
                    multiFile = multiFile,
                )
            }

            // 兜底：没有作者信息。
            //
            // **必须按站点分目录**。以前这里硬编码 `LibraryPath.Pixiv`，
            // 于是 danbooru 的无画师作品被整理进 `pixiv/unknown/` ——
            // 恢复时又从那个路径读回来，看起来像凭空多了一个 Pixiv 作品。
            if (site == LibraryPath.SITE_DANBOORU) {
                return LibraryPath.DanbooruArtist(
                    root = root,
                    artistId = LibraryPath.DIR_UNKNOWN,
                    workId = workId,
                    multiFile = multiFile,
                )
            }
            return LibraryPath.SiteFolder(
                root = root,
                site = site,
                workId = workId,
                multiFile = multiFile,
            )
        }
    }

    private companion object {
        /** 与 `AppGraph` 中长期使用的标识保持一致。 */
        const val DEVICE_ID = "local"
        const val ROOT_ID = "shared"
    }
}
