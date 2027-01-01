package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Id
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** 在单图 Work 的主图片旁原子写入 `<图片文件名>.nexus-work.json`。 */
class WorkSidecarV4Writer(private val database: NexusDatabase) {

    fun write(workId: Id): File {
        val work = database.works.findById(workId)
            ?: throw IllegalArgumentException("Work 不存在：${workId.asUuidString()}")
        val assetIds = database.works.members(workId).map { it.assetId }.distinct()
        require(assetIds.size == 1) {
            "Work sidecar v4 只支持单图 Work；当前有 ${assetIds.size} 个 Asset"
        }
        val locations = database.assets.locationsOf(assetIds.single())
        val imagePath = (locations.firstOrNull { it.isPrimary && !it.isMissing }
            ?: locations.firstOrNull { !it.isMissing }
            ?: throw IllegalArgumentException("Work 的 Asset 没有可用文件位置")).path
        val sidecar = WorkSidecarV4Builder.build(database, workId)
            ?: throw IllegalArgumentException("不能为 Work 构造来源 sidecar")
        val target = File(imagePath + WorkSidecarV4.FILE_SUFFIX)
        target.parentFile?.mkdirs()
        writeAtomically(target, WorkSidecarV4.encode(sidecar))
        return target
    }

    private fun writeAtomically(target: File, content: String) {
        val temp = File(target.parentFile, target.name + ".tmp")
        try {
            temp.writeText(content, Charsets.UTF_8)
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (error: Throwable) {
            temp.delete()
            throw error
        }
    }
}
