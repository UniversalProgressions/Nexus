package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import java.io.File

/**
 * 一次性迁移：旧 nhentai 的 `/Nexus/nhentai/<bucket>/<galleryId>/` →
 * 来源中立的 `/Nexus/gallery/<workId>/`（ADR-AND-038）。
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
        val galleryRoot = File(root, LibraryPath.DIR_GALLERY)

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

            val newDir = File(galleryRoot, work.id.asUuidString())
            if (newDir.exists()) {
                problems += "${work.title}: target exists ${newDir.absolutePath}"
                continue
            }
            galleryRoot.mkdirs()
            if (!oldDir.renameTo(newDir)) {
                problems += "${work.title}: move failed ${oldDir.absolutePath}"
                continue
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
                // 尽量恢复旧目录；即使恢复失败也只是移动失败，数据文件仍在磁盘上。
                if (!newDir.renameTo(oldDir)) {
                    problems += "${work.title}: DB update failed and rollback move failed"
                } else {
                    problems += "${work.title}: DB update failed, directory moved back"
                }
                continue
            }
            migrated++
        }
        if (migrated > 0) deleteEmptyDirectories(oldRoot)
        return Result(migrated, problems)
    }

    /** 只删除迁移后变空的旧目录树，绝不删除文件。 */
    private fun deleteEmptyDirectories(dir: File) {
        val children = dir.listFiles() ?: return
        children.filter { it.isDirectory }.forEach(::deleteEmptyDirectories)
        if (dir.listFiles()?.isEmpty() == true) dir.delete()
    }
}
