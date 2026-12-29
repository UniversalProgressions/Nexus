package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.database.WorkSummary
import java.io.File

/**
 * 一次性迁移：旧 nhentai 的 `/Nexus/nhentai/<bucket>/<galleryId>/` →
 * 来源中立的 `/Nexus/gallery/<uuid[0:2]>/<uuid[2:4]>/<workId>/`。
 *
 * - 只处理位于旧 nhentai 根下、确实存在的目录；
 * - 先搬目录，再在一个 DB 事务里更新 work.folder_path / sidecar_path 与
 *   该 work 成员 asset 的所有旧前缀 location 路径；
 * - DB 更新失败时尝试把目录搬回；过程幂等（不在旧目录下的 work 不受影响）。
 */
class GalleryDirectoryMigration(private val database: NexusDatabase) {

    data class Result(
        val migrated: Int,
        val problems: List<String>,
    )

    fun migrateLegacyNhentaiDirectories(root: File): Result {
        val oldRoot = File(root, LibraryPath.SITE_NHENTAI).absoluteFile
        if (!oldRoot.isDirectory) return Result(0, emptyList())
        var migrated = 0
        val problems = mutableListOf<String>()
        val summaries = database.works.summaries()
        for (work in summaries) {
            if (work.source?.site != LibraryPath.SITE_NHENTAI) continue
            val oldDir = work.folderPath?.let(::File)
                ?.takeIf { it.isDirectory }
                ?: continue
            val oldPath = oldDir.absolutePath
            if (!oldPath.startsWith(oldRoot.absolutePath + File.separator)) continue
            if (work.sidecarPath == null) continue

            val newDir = LibraryPath.Gallery(root, work.id.asUuidString()).workDir
            if (!moveFolder(work, oldDir, newDir, problems)) continue
            migrated++
        }
        if (migrated > 0) deleteEmptyDirectories(oldRoot)
        return Result(migrated, problems)
    }

    /**
     * 把已经处于 `gallery/<uuid>/` 的一层目录搬到两级 UUID 桶。
     *
     * 只处理 `gallery` 直接子目录；已经按桶放好的、或不在 gallery 下的目录都跳过。
     * 可重复执行。
     */
    fun migrateOneLevelGalleries(root: File): Result {
        val galleryRoot = File(root, LibraryPath.DIR_GALLERY).absoluteFile
        if (!galleryRoot.isDirectory) return Result(0, emptyList())
        var migrated = 0
        val problems = mutableListOf<String>()

        for (work in database.works.summaries()) {
            val oldDir = work.folderPath?.let(::File)?.takeIf { it.isDirectory } ?: continue
            if (oldDir.absoluteFile.parentFile != galleryRoot) continue
            if (work.sidecarPath == null) continue
            val newDir = LibraryPath.Gallery(root, work.id.asUuidString()).workDir
            if (oldDir.absoluteFile == newDir.absoluteFile) continue
            if (!moveFolder(work, oldDir, newDir, problems)) continue
            migrated++
        }
        if (migrated > 0) deleteEmptyDirectories(galleryRoot)
        return Result(migrated, problems)
    }

    /**
     * 搬一个 Work 的独占目录并更新 DB；顺序与整理一致：先搬盘、再改 DB，
     * DB 失败时尽量搬回。目录里的文件内容和文件名都不改。
     */
    private fun moveFolder(
        work: WorkSummary,
        oldDir: File,
        newDir: File,
        problems: MutableList<String>,
    ): Boolean {
        if (newDir.exists()) {
            problems += "${work.title}: target exists ${newDir.absolutePath}"
            return false
        }
        newDir.parentFile?.mkdirs()
        if (!oldDir.renameTo(newDir)) {
            problems += "${work.title}: move failed ${oldDir.absolutePath}"
            return false
        }

        val newSidecar = File(newDir, LibraryPath.SIDECAR_FOLDER_NAME)
        val dbOk = runCatching {
            database.inTransaction {
                val oldPrefix = oldDir.absolutePath + File.separator
                for (member in database.works.members(work.id)) {
                    for (location in database.assets.locationsOf(member.assetId)) {
                        if (!location.path.startsWith(oldPrefix)) continue
                        database.assets.updateLocationPath(
                            location.id,
                            newDir.absolutePath + File.separator +
                                location.path.removePrefix(oldPrefix),
                        )
                    }
                }
                database.works.updatePlacement(
                    id = work.id,
                    layout = work.layout,
                    folderPath = newDir.absolutePath,
                    sidecarPath = newSidecar.absolutePath,
                )
            }
        }.isSuccess

        if (!dbOk) {
            if (!newDir.renameTo(oldDir)) {
                problems += "${work.title}: DB update failed and rollback move failed"
            } else {
                problems += "${work.title}: DB update failed, directory moved back"
            }
            return false
        }
        return true
    }

    /** 只删除迁移后变空的旧目录树，绝不删除文件。 */
    private fun deleteEmptyDirectories(dir: File) {
        val children = dir.listFiles() ?: return
        children.filter { it.isDirectory }.forEach(::deleteEmptyDirectories)
        if (dir.listFiles()?.isEmpty() == true) dir.delete()
    }
}
