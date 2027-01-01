package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkLayout
import java.io.File
import java.io.IOException

/**
 * 把裸 Asset 显式提升为单图 Work。
 *
 * DB 与 Work sidecar 一起落盘：先原子写 sidecar，再在一个事务里插 Work + 成员关系；
 * DB 失败时删除刚写的 sidecar。图片文件本身不移动、不复制。
 *
 * 不自动填充来源 metadata/artists：Asset 若属于来源 Pool，来源信息在 Pool 上；页面
 * Work 的来源关系和 artists 必须由后续导入/匹配流程显式建立。
 */
class WorkPromotionService(private val database: NexusDatabase) {

    fun promote(
        assetId: Id,
        now: Long = System.currentTimeMillis(),
        title: String? = null,
    ): Id {
        require(database.works.worksContaining(assetId).isEmpty()) {
            "这个 Asset 已经拥有 Work"
        }
        val asset = database.assets.findById(assetId)
            ?: throw IllegalArgumentException("Asset 不存在：${assetId.asUuidString()}")
        val locations = database.assets.locationsOf(assetId)
        val location = locations.firstOrNull { it.isPrimary && !it.isMissing }
            ?: locations.firstOrNull { !it.isMissing }
            ?: throw IllegalArgumentException("Asset 没有可用文件位置")
        val image = File(location.path)
        val sidecarFile = File(image.parentFile, image.name + WorkSidecarV4.FILE_SUFFIX)
        if (sidecarFile.exists()) {
            throw IOException("Work sidecar 已存在：${sidecarFile.absolutePath}")
        }

        val workTitle = title?.trim()?.takeIf { it.isNotEmpty() }
            ?: image.nameWithoutExtension.ifBlank { "未命名 Work" }
        val workId = IdFactory.random()
        val sidecar = WorkSidecarV4(
            work = WorkSidecarV4.WorkRef(
                id = workId.asUuidString(),
                title = workTitle,
                createdAt = now,
            ),
            asset = WorkSidecarV4.AssetRef(
                fileSourceSite = asset.fileSourceSite,
                sha256 = asset.contentHash.toHex(),
                name = image.name,
            ),
        )
        writeSidecarAtomically(sidecarFile, WorkSidecarV4.encode(sidecar))
        try {
            database.inTransaction {
                database.works.insert(
                    Work(
                        id = workId,
                        title = workTitle,
                        kind = WorkKind.Standalone,
                        createdAt = now,
                        layout = WorkLayout.Flat,
                        sidecarPath = sidecarFile.absolutePath,
                    ),
                )
                database.works.addAsset(workId, assetId)
            }
        } catch (error: Throwable) {
            sidecarFile.delete()
            throw error
        }
        return workId
    }

    private fun writeSidecarAtomically(target: File, content: String) {
        val temp = File(target.parentFile, target.name + ".tmp")
        try {
            temp.writeText(content, Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                throw IOException("无法写入 Work sidecar：${target.absolutePath}")
            }
        } catch (error: Throwable) {
            temp.delete()
            throw error
        }
    }
}
