package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 已托管 gallery Work 的提交：把 DB 中仍指向 staging 的新增成员补写进现有
 * gallery 目录，重写完整 v3 sidecar，最后把新成员 location 迁为 Managed。
 *
 * 只追加不删除：已有成员、旧图片和文件名都保留；新文件若与旧文件同名但内容
 * 不同，由 [LibraryWriter] 加序号后缀。sidecar 的 files[] 顺序 = 旧成员顺序 +
 * 本次新成员顺序。
 *
 * 也用于“只更新 metadata”的提交：此时没有待迁移成员，仅重写 sidecar。
 */
class GalleryWorkCommitter(
    private val database: NexusDatabase,
    private val writer: LibraryWriter,
    private val root: File,
) {

    sealed interface Result {
        data class Success(
            val sidecarFile: File,
            /** 本次提交的待迁移成员数（可能为 0，只重写 sidecar）。 */
            val committedFiles: Int,
            val copiedFiles: Int,
        ) : Result

        data class Failure(val message: String) : Result
    }

    suspend fun commit(workId: Id): Result = withContext(Dispatchers.IO) {
        val work = database.works.findById(workId)
            ?: return@withContext Result.Failure("工作不存在")
        val target = LibraryPath.Gallery(root, workId.asUuidString())
        val sidecarFile = target.sidecarFile
        if (!sidecarFile.isFile) {
            return@withContext Result.Failure("gallery sidecar 不存在，无法提交更新：${sidecarFile.absolutePath}")
        }
        val existingSidecar = GallerySidecarV3.decodeOrNull(
            runCatching { sidecarFile.readText() }.getOrNull().orEmpty(),
        ) ?: return@withContext Result.Failure("gallery sidecar 无法读取或版本不匹配")
        if (existingSidecar.work.id != workId.asUuidString()) {
            return@withContext Result.Failure("gallery sidecar 的 work id 与目标工作不一致")
        }

        // DB 中所有 location 还在 gallery 目录之外、但文件存在的成员都是待提交的新内容。
        // 这样即使上次导入成功但写盘失败，重试也能续用 staging 文件。
        val pending = database.works.members(workId)
            .mapNotNull { member ->
                val file = member.path?.let(::File) ?: return@mapNotNull null
                if (!file.isFile || isUnder(file, target.workDir)) null else member to file
            }
        val sidecar = GallerySidecarV3Builder.build(
            database = database,
            workId = workId,
            fallbackFileSourceSite = fileSourceSite(workId),
        ) ?: return@withContext Result.Failure("无法从数据库构造 sidecar")

        val written = writer.write(
            LibraryWriter.Request(
                target = target,
                files = pending.map { (_, file) -> LibraryWriter.SourceFile(file = file) },
                sidecar = sidecar,
                deleteSource = true,
                baseFiles = existingSidecar.files,
            ),
        )
        if (!written.ok) {
            val detail = written.failures.joinToString("; ") { failure ->
                "${failure.file.name}: ${failure.reason} ${failure.message}".trim()
            }
            return@withContext Result.Failure("写入 gallery 失败：$detail")
        }
        if (written.all.size != pending.size) {
            return@withContext Result.Failure("写入结果数量与待提交成员不一致")
        }

        database.inTransaction {
            pending.zip(written.all).forEach { (pendingFile, file) ->
                val member = pendingFile.first
                val asset = database.assets.findById(member.assetId) ?: return@forEach
                // 不会再使用的 staging / 其它 Original 位置删除 DB 行，不动其它托管副本。
                database.assets.locationsOf(asset.id)
                    .filter { it.kind != LocationKind.Managed && !isUnder(File(it.path), target.workDir) }
                    .forEach { database.assets.deleteLocation(it.id) }

                val existing = database.assets.findLocation(DEVICE_ID, file.file.absolutePath)
                val locationId = existing?.id ?: IdFactory.random().also { id ->
                    database.assets.insertLocation(
                        AssetLocation(
                            id = id,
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
                }
                database.assets.promoteToPrimary(asset.id, locationId)
            }
            database.works.updatePlacement(
                id = workId,
                layout = work.layout,
                folderPath = target.workDir.absolutePath,
                sidecarPath = target.sidecarFile.absolutePath,
            )
        }

        val sync = WorkPoolShadowSync(database).sync(workId, root)
        if (!sync.ok) {
            return@withContext Result.Failure("新模型写入失败：${sync.describeFailure()}")
        }

        Result.Success(
            sidecarFile = sidecarFile,
            committedFiles = pending.size,
            copiedFiles = written.written.size,
        )
    }

    private fun fileSourceSite(workId: Id): String =
        database.works.members(workId)
            .asSequence()
            .mapNotNull { database.assets.findById(it.assetId)?.fileSourceSite }
            .firstOrNull { it.isNotBlank() }
            ?: "unknown"

    private fun isUnder(file: File, dir: File): Boolean =
        runCatching { file.canonicalPath.startsWith(dir.canonicalPath) }.getOrDefault(false)

    private companion object {
        const val DEVICE_ID = "local"
        const val ROOT_ID = "shared"
    }
}

/**
 * 已有 gallery Work 是否处于完整可用的托管状态。
 *
 * 只看数据库 flag 不够：整理失败可能留下“sidecar 存在但成员 location 仍指向
 * 已删除 staging”的中间状态。这里要求 sidecar 可读、work id 匹配、成员数与
 * files[] 一致，并且每个成员都有指向 gallery 内现存文件的 Managed location。
 * 检查失败时，Pixiv 更新必须走完整下载/整理恢复，不能做 metadata-only。
 */
fun isGalleryWorkComplete(
    database: NexusDatabase,
    workId: Id,
    root: File,
): Boolean {
    val target = LibraryPath.Gallery(root, workId.asUuidString())
    if (!target.workDir.isDirectory || !target.sidecarFile.isFile) return false
    val sidecar = runCatching { target.sidecarFile.readText() }.getOrNull()
        ?.let(GallerySidecarV3::decodeOrNull) ?: return false
    if (sidecar.work.id != workId.asUuidString()) return false
    val members = database.works.members(workId)
    if (members.isEmpty() || sidecar.files.size != members.size) return false
    val workDir = runCatching { target.workDir.canonicalFile }.getOrNull() ?: return false
    return members.all { member ->
        val path = member.path?.let(::File) ?: return@all false
        val canonical = runCatching { path.canonicalFile }.getOrNull() ?: return@all false
        if (!canonical.isFile || canonical.path.startsWith(workDir.path).not()) return@all false
        database.assets.locationsOf(member.assetId).any { location ->
            if (location.kind != LocationKind.Managed) return@any false
            val located = File(location.path)
            val locatedCanonical = runCatching { located.canonicalFile }.getOrNull() ?: return@any false
            locatedCanonical.isFile && locatedCanonical.path.startsWith(workDir.path)
        }
    }
}
