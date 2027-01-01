package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 来源型 Pool 的 `.nexus-pool.json` 原子写入。
 *
 * 已存在 `pool.sidecar_path` 时沿用；gallery / pixiv_illust 等文件夹式 Pool 未设置时
 * 从第一个成员图片旁推导；Danbooru pool 需要调用方提供库根，写到
 * `danbooru/pools/<source_id>/.nexus-pool.json`。用户 Pool 永不写 sidecar。
 */
class PoolSidecarV4Writer(private val database: NexusDatabase) {

    fun write(poolId: Id, libraryRoot: File? = null): File {
        val pool = database.pools.findById(poolId)
            ?: throw IllegalArgumentException("Pool 不存在：${poolId.asUuidString()}")
        require(pool.authority == PoolAuthority.Source) { "用户 Pool 不写 sidecar" }
        val sidecar = PoolSidecarV4Builder.build(database, poolId)
            ?: throw IllegalArgumentException("不能为该 Pool 构造来源 sidecar")
        val target = pool.sidecarPath?.let(::File)
            ?: derivePath(pool.kind, poolId, libraryRoot)
        target.parentFile?.mkdirs()
        writeAtomically(target, PoolSidecarV4.encode(sidecar))
        if (pool.sidecarPath != target.absolutePath) {
            database.pools.update(pool.copy(sidecarPath = target.absolutePath))
        }
        return target
    }

    private fun derivePath(kind: PoolKind, poolId: Id, libraryRoot: File?): File {
        if (kind == PoolKind.DanbooruPool) {
            val root = libraryRoot ?: throw IllegalArgumentException("Danbooru Pool 需要库根来定位 sidecar")
            val source = database.pools.sourcesOf(poolId)
                .firstOrNull { it.site == "danbooru" && it.sourceKind == "pool" }
                ?: throw IllegalArgumentException("Danbooru Pool 缺少 pool 来源记录")
            return File(
                File(File(File(root, "danbooru"), "pools"), source.sourceId),
                PoolSidecarV4.FILE_NAME,
            )
        }
        val member = database.pools.membersOf(poolId).firstOrNull()
            ?: throw IllegalArgumentException("Pool 没有成员，无法推导 sidecar 位置")
        val locations = database.assets.locationsOf(member.assetId)
        val path = (locations.firstOrNull { it.isPrimary } ?: locations.firstOrNull())?.path
            ?: throw IllegalArgumentException("Pool 成员没有可用文件位置")
        val parent = File(path).parentFile
            ?: throw IllegalArgumentException("无法定位 Pool 成员目录")
        return File(parent, PoolSidecarV4.FILE_NAME)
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
