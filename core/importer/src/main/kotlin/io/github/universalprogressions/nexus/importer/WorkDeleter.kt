package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.importer.layout.DanbooruPostSidecar
import io.github.universalprogressions.nexus.importer.layout.GallerySidecarV3
import io.github.universalprogressions.nexus.importer.layout.LibraryPath
import io.github.universalprogressions.nexus.importer.layout.LibrarySidecar
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkLayout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 删除一个 Work 之前的**预演**，以及执行。
 *
 * ## 为什么要有「预演」这一步
 *
 * 「删 Work」对不同文件位置的 work 意味着不同的事：
 * **能不能动文件看每个成员文件的 `AssetLocation.kind`**
 * （[io.github.universalprogressions.nexus.model.LocationKind.allowsFileDeletion]），
 * 而不是 Work 上的人工标记；**删哪些路径**再看 [WorkLayout]。
 *
 * | 位置 | 形态 | 删什么 |
 * |---|---|---|
 * | 有任一位置不是 Managed/Torrent | 任意 | **默认只删 DB，文件不动** |
 * | 全部位置可删 + Folder | 多文件 | 整个 work 目录 |
 * | 全部位置可删 + Flat | 单文件 | 该 Work 的文件 + sidecar，**父目录保留** |
 *
 * 旧版把这三行写成三个枚举值（folder_per_work / flat_with_sidecar /
 * indexed_only），但那是两个正交概念被塑进一个维度。拆开后表格变成二维，
 * 每一格的含义仍然明确。
 *
 * 所以不能有一个全局的「删不删文件」开关 —— 必须先把「会删什么」算出来，
 * 让用户看到再确认。[plan] 只做计算，**不删任何东西**。
 */
class WorkDeleter(
    private val database: NexusDatabase,
) {

    /**
     * 预演结果。
     *
     * @param databaseRows 会删的 DB 行数（work 本身 + 成员关系）。
     * @param files 会删的文件。
     * @param folders 会删的目录（仅可删位置 + Folder）。
     * @param blockers 阻止删除的理由；非空时 [canDelete] 为 false。
     * @param fileDeletionAllowed 成员的全部 location.kind 是否都允许删文件。
     * @param orphans 删除后没有其他 Work 引用的 asset 数。
     *   这些 asset **不会被自动清掉** —— 它们的 location 还在磁盘上。
     */
    data class Plan(
        val work: Work,
        val layout: WorkLayout,
        val fileDeletionAllowed: Boolean,
        val databaseRows: Int,
        val files: List<File>,
        val folders: List<File>,
        val blockers: List<Blocker>,
        val orphans: Int,
    ) {
        val canDelete: Boolean get() = blockers.isEmpty()
        val deletesFiles: Boolean get() = files.isNotEmpty() || folders.isNotEmpty()
    }

    /** 阻止删除的理由。 */
    sealed interface Blocker {
        /**
         * `FolderPerWork` 布局，但目录里还有**不属于这个 Work** 的文件。
         *
         * 删整个目录会误伤，所以拒绝 —— 让用户先手工清掉或移走。
         */
        data class ForeignFilesInFolder(val folder: File, val count: Int) : Blocker

        /**
         * 给用户看的一句话。
         *
         * 批量删除时要拼汇总，不能只展示 `toString()`。
         */
        fun describe(): String = when (this) {
            is ForeignFilesInFolder ->
                "目录里还有 $count 个不属于这个作品的文件：${folder.absolutePath}"
        }
    }

    /**
     * 算出删除计划。
     *
     * **纯计算**，不删任何东西。
     *
     * 安全性来自成员文件的具体 location.kind：
     * 1. 只要有一个位置不是 Managed/Torrent → 默认只删 DB；给了 [includeFiles]
     *    才走旧的显式二次确认路径删成员文件；
     * 2. 全部位置可删 → 再按 [WorkLayout] 决定删文件还是删整个目录。
     *
     * @param includeFiles 外部位置的作品默认**不碰文件**（那是用户的东西），
     *   只有用户显式选了「删除文件」才传 true。
     */
    suspend fun plan(workId: Id, includeFiles: Boolean = false): Plan? =
        withContext(Dispatchers.IO) {
            val work = database.works.findById(workId) ?: return@withContext null
            val members = database.works.members(workId)
            val memberPaths = members.mapNotNull { it.path }
            val locations = members.flatMap { database.assets.locationsOf(it.assetId) }
            val fileDeletionAllowed = locations.isNotEmpty() &&
                locations.all { it.kind.allowsFileDeletion }
            val orphans = countOrphans(workId)
            val databaseRows = 1 + memberPaths.size

            // ── 维度 1：文件位置的安全性 ───────────────────────────
            //
            // 有外部（非 Nexus 可删）位置时默认只删 DB。这一分支必须在看
            // layout 之前，否则「外部 + folder」会被误判成「删目录」。
            if (!fileDeletionAllowed) {
                return@withContext Plan(
                    work = work,
                    layout = work.layout,
                    fileDeletionAllowed = false,
                    databaseRows = databaseRows,
                    files = if (includeFiles) collectOriginalFiles(work, memberPaths) else emptyList(),
                    // 目录永远不删：Original 的目录是用户的，里面可能还有别的东西。
                    folders = emptyList(),
                    blockers = emptyList(),
                    orphans = orphans,
                )
            }

            // ── 维度 2：形态 ──────────────────────────────────────
            when (work.layout) {
                WorkLayout.Flat -> Plan(
                    work = work,
                    layout = work.layout,
                    fileDeletionAllowed = true,
                    databaseRows = databaseRows,
                    files = collectFlatFiles(work, memberPaths),
                    folders = emptyList(),
                    blockers = emptyList(),
                    orphans = orphans,
                )

                WorkLayout.Folder -> planFolder(work, memberPaths, databaseRows, orphans)
            }
        }

    /**
     * Original 的删文件：成员文件 + **确认是我们写的** sidecar。
     *
     * 为什么 sidecar 要单独确认：图旁边那个同名 `.json` 也可能是用户自己的文件。
     * 只有能解析成我们的两种 sidecar 格式时才认领 —— 否则宁可不删，
     * 让残留的 sidecar 把作品复活（至少数据还在），也不能误删用户的东西。
     *
     * 为什么必须连 sidecar 一起删：文件系统是权威来源，
     * 只删图不删 sidecar 的话，下次「从磁盘恢复」会把作品原样建回来。
     */
    private fun collectOriginalFiles(work: Work, memberPaths: List<String>): List<File> {
        val files = linkedSetOf<File>()

        memberPaths.forEach { path ->
            val file = File(path)
            if (file.exists()) files += file
            sidecarBeside(file)?.let { files += it }
        }

        work.sidecarPath?.let { path ->
            File(path).takeIf { it.isFile }?.let { files += it }
        }

        return files.toList()
    }

    /** 成员文件旁边那份 sidecar —— 只在它确实是**我们的格式**时才返回。 */
    private fun sidecarBeside(file: File): File? {
        val dir = file.parentFile ?: return null
        val candidates = listOf(
            File(dir, "${file.nameWithoutExtension}.json"),
            File(dir, LibraryPath.SIDECAR_FOLDER_NAME),
        )
        return candidates.firstOrNull { candidate -> candidate.isFile && isOurSidecar(candidate) }
    }

    private fun isOurSidecar(file: File): Boolean {
        val text = runCatching { file.readText() }.getOrNull() ?: return false
        return LibrarySidecar.decodeOrNull(text) != null ||
            GallerySidecarV3.decodeOrNull(text) != null ||
            DanbooruPostSidecar.decodeOrNull(text) != null
    }

    // ---------------------------------------------------------------- 各布局

    /**
     * 平铺：每个成员文件 + 它的 sidecar，**父目录保留**。
     *
     * 注意 sidecar 名有两种（storage-layout.md §4.1）：
     * - 单文件 work → `{work_id}.json`（**不是**与图片同名！因为图片名是
     *   原样保留的，可能重复或被用户改）；
     * - 其余情况 → `.nexus.json`。
     *
     * 所以优先用 `work.sidecarPath`，只有它缺失时才退回旧逻辑。
     */
    private fun collectFlatFiles(work: Work, memberPaths: List<String>): List<File> {
        val files = linkedSetOf<File>()

        memberPaths.forEach { path ->
            files += File(path)
            // 旧式「同名旁车」：只在没有记录 sidecarPath 时兼容。
            // 新布局的 sidecar 名由 sidecarPath 给出，不在循环里猜。
            if (work.sidecarPath == null) {
                files += File(File(path).parentFile, "${File(path).nameWithoutExtension}.json")
            }
        }

        // 旁车路径存在但不在成员里（Work 没有可用 location 时的兜底）
        work.sidecarPath?.let { files += File(it) }

        return files.filter { it.exists() }
    }

    /** 独占目录：删整个目录，但目录里不能有别人的文件。 */
    private fun planFolder(
        work: Work,
        memberPaths: List<String>,
        databaseRows: Int,
        orphans: Int,
    ): Plan {
        val folderPath = work.folderPath
        val folder = folderPath?.let(::File)

        // 没有目录记录，或目录已经不在了 —— 只删 DB，不阻止。
        if (folder == null || !folder.isDirectory) {
            return Plan(
                work = work,
                layout = work.layout,
                fileDeletionAllowed = true,
                databaseRows = databaseRows,
                files = emptyList(),
                folders = emptyList(),
                blockers = emptyList(),
                orphans = orphans,
            )
        }

        // 目录里除了这个 Work 的东西，还有别的吗？
        //
        // 「这个 Work 的东西」= 成员文件 + **它自己的 sidecar**。
        // sidecar 不是 asset，不会出现在 memberPaths 里，但它是我们的，
        // 必须计入 owned —— 否则自己写的 `.nexus.json` 会被当成「外来文件」，
        // 导致永远删不掉自己的作品。
        val owned = buildSet {
            memberPaths.forEach { path ->
                runCatching { File(path).canonicalPath }.getOrNull()?.let(::add)
            }
            work.sidecarPath?.let { path ->
                runCatching { File(path).canonicalPath }.getOrNull()?.let(::add)
            }
        }

        val foreign = folder.listFiles()?.count { child ->
            child.isFile && runCatching { child.canonicalPath }.getOrNull() !in owned
        } ?: 0

        val blockers = if (foreign > 0) {
            listOf(Blocker.ForeignFilesInFolder(folder, foreign))
        } else {
            emptyList()
        }

        return Plan(
            work = work,
            layout = work.layout,
            fileDeletionAllowed = true,
            databaseRows = databaseRows,
            files = emptyList(),
            folders = if (blockers.isEmpty()) listOf(folder) else emptyList(),
            blockers = blockers,
            orphans = orphans,
        )
    }

    private fun countOrphans(workId: Id): Int =
        database.works.members(workId).count { (assetId, _) ->
            database.works.worksContaining(assetId).size <= 1
        }

    // ---------------------------------------------------------------- 执行

    /**
     * 执行删除。
     *
     * ## 为什么先删文件再删 DB
     *
     * 反过来的话，删文件中途失败时 DB 已经没了 —— 文件就成了无人认领的
     * 孤儿，用户也看不到「这里原本有东西」。
     *
     * 先删文件则最坏留下「文件没了但 DB 还记着」，下次刷新会标 missing，
     * 至少是可观察、可恢复的。
     */
    suspend fun execute(plan: Plan): DeleteResult = withContext(Dispatchers.IO) {
        require(plan.canDelete) { "plan has blockers: ${plan.blockers}" }

        val errors = mutableListOf<String>()
        var deletedFiles = 0
        var deletedFolders = 0

        plan.folders.forEach { folder ->
            if (folder.deleteRecursively()) {
                deletedFolders++
            } else {
                errors += "无法删除目录：${folder.absolutePath}"
            }
        }

        plan.files.forEach { file ->
            if (file.delete()) {
                deletedFiles++
            } else {
                errors += "无法删除文件：${file.absolutePath}"
            }
        }

        database.inTransaction {
            database.works.delete(plan.work.id)
        }

        DeleteResult(
            deletedFiles = deletedFiles,
            deletedFolders = deletedFolders,
            orphans = plan.orphans,
            errors = errors,
        )
    }

    /**
     * 删除结果。
     *
     * @param orphans 删除后没有其他 Work 引用的 asset 数。它们仍在库里，
     *   location 也还在磁盘上 —— 下次扫描会把它们重新发现成一个新 asset。
     *   想彻底清掉需要单独的「清理孤儿」操作（未实现）。
     */
    data class DeleteResult(
        val deletedFiles: Int,
        val deletedFolders: Int,
        val orphans: Int,
        val errors: List<String>,
    ) {
        val succeeded: Boolean get() = errors.isEmpty()
    }
}
