package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.TagTargetKind
import java.io.File

/**
 * 删除 Asset 的安全入口。
 *
 * 仍属于 Work 或仍被 Pool 引用的 Asset 默认拒绝删除，避免静默级联清掉成员关系；
 * 用户需要先处理 Work 或从用户 Pool 移出。删除时不碰 Original 位置的文件（那是
 * 用户自己的文件），只删除 Managed/Torrent 位置的文件及 DB 行。
 */
class AssetDeleter(private val database: NexusDatabase) {

    data class Plan(
        val asset: Asset,
        val locations: List<AssetLocation>,
        val workIds: List<Id>,
        val poolIds: List<Id>,
        val files: List<File>,
        val blockers: List<String>,
    ) {
        val canDelete: Boolean get() = blockers.isEmpty()
        val keptOriginalLocations: Int
            get() = locations.count { !it.kind.allowsFileDeletion }
    }

    data class Result(
        val deletedFiles: Int,
        val failedFiles: List<File>,
        val deletedDatabaseRows: Boolean,
    )

    fun plan(assetId: Id): Plan? {
        val asset = database.assets.findById(assetId) ?: return null
        val workIds = database.works.worksContaining(assetId)
        val poolIds = database.pools.poolsContaining(assetId)
        val blockers = buildList {
            if (workIds.isNotEmpty()) {
                add("Asset 仍属于 Work（${workIds.size} 个），不能直接删除")
            }
            if (poolIds.isNotEmpty()) {
                add("Asset 仍被 ${poolIds.size} 个 Pool 引用，请先从 Pool 移出")
            }
        }
        val locations = database.assets.locationsOf(assetId)
        val files = locations
            .filter { it.kind.allowsFileDeletion }
            .map { File(it.path) }
            .filter { it.isFile }
        return Plan(
            asset = asset,
            locations = locations,
            workIds = workIds,
            poolIds = poolIds,
            files = files,
            blockers = blockers,
        )
    }

    fun execute(plan: Plan): Result {
        require(plan.canDelete) {
            "Asset 删除被阻塞：${plan.blockers.joinToString("；")}"
        }
        var deletedFiles = 0
        val failedFiles = mutableListOf<File>()
        plan.files.forEach { file ->
            if (runCatching { file.delete() }.getOrDefault(false)) {
                deletedFiles++
            } else if (file.exists()) {
                failedFiles += file
            }
        }
        database.inTransaction {
            database.taggings.deleteForTarget(TagTargetKind.Asset, plan.asset.id)
            database.assets.delete(plan.asset.id)
        }
        return Result(
            deletedFiles = deletedFiles,
            failedFiles = failedFiles,
            deletedDatabaseRows = true,
        )
    }
}
