package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * 本地多图 Pool 的复制式写入。
 *
 * - 来源域 Asset 加入本地 Pool 时，先检查 `Nexus/local` 是否已有同 hash；
 * - 没有才复制文件进 local hash store，并创建独立的 local 域 Asset；
 * - 来源 Asset、来源 Work、来源 sidecar 保持不动；
 * - 本地副本从裸 Asset 开始，不复制 Work；用户之后可独立提升；
 * - 同一个 local hash 只保留一份文件，重复加入只复用同一个 local Asset；
 * - 已经是 local 域的 Asset 直接建立引用，不再制造第二份本地内容。
 */
class LocalCollectionService(private val database: NexusDatabase) {

    data class Result(
        val localAssetId: Id,
        val copiedFile: Boolean,
    )

    fun addSourceAsset(
        poolId: Id,
        sourceAssetId: Id,
        libraryRoot: File,
        now: Long = System.currentTimeMillis(),
        deviceId: String = "local",
        rootId: String = "shared",
    ): Result {
        val pool = database.pools.findById(poolId)
            ?: throw IllegalArgumentException("Pool 不存在：${poolId.asUuidString()}")
        require(pool.authority == PoolAuthority.User) { "来源型 Pool 不能这样添加 Asset" }
        require(pool.kind == PoolKind.LocalCollection) { "这个 Pool 不是本地多图 Pool" }
        val sourceAsset = database.assets.findById(sourceAssetId)
            ?: throw IllegalArgumentException("来源 Asset 不存在：${sourceAssetId.asUuidString()}")

        // 已属于 local 域的 Asset 直接引用；local 内去重已经在它入库时完成。
        if (sourceAsset.fileSourceSite == DOMAIN_LOCAL) {
            database.pools.addMember(pool.id, sourceAsset.id)
            return Result(sourceAsset.id, copiedFile = false)
        }

        val sourceLocation = database.assets.locationsOf(sourceAsset.id)
            .firstOrNull { it.isPrimary && !it.isMissing }
            ?: database.assets.locationsOf(sourceAsset.id).firstOrNull { !it.isMissing }
            ?: throw IllegalArgumentException("来源 Asset 没有可用文件位置")
        val sourceFile = File(sourceLocation.path)
        if (!sourceFile.isFile) throw IOException("来源文件不存在：${sourceFile.absolutePath}")

        val actualHash = sha256(sourceFile)
        require(actualHash == sourceAsset.contentHash.toHex()) {
            "来源文件内容与 Asset hash 不一致，拒绝复制：${sourceFile.absolutePath}"
        }

        val existingFile = LocalHashStore.findExisting(libraryRoot, actualHash)
        val copiedFile: Boolean
        val localFile: File
        if (existingFile != null) {
            localFile = existingFile
            copiedFile = false
        } else {
            val extension = sourceFile.name.substringAfterLast('.', "").ifBlank { "bin" }
            localFile = LocalHashStore.targetFile(libraryRoot, actualHash, extension)
            copyAtomically(sourceFile, localFile)
            copiedFile = true
        }

        val hashBytes = hexToBytes(actualHash)
        val contentHash = ContentHash(hashBytes)
        val localAsset = database.assets.findByHash(DOMAIN_LOCAL, contentHash)
            ?: Asset(
                id = IdFactory.random(),
                contentHash = contentHash,
                indexedAt = now,
                byteSize = localFile.length(),
                mediaKind = sourceAsset.mediaKind,
                fileSourceSite = DOMAIN_LOCAL,
            ).also { database.assets.insert(it) }

        val neededLocation = database.assets.locationsOf(localAsset.id).none {
            File(it.path).absolutePath == localFile.absolutePath
        }
        if (neededLocation) {
            val alreadyHasPrimary = database.assets.locationsOf(localAsset.id).any { it.isPrimary }
            database.assets.insertLocation(
                AssetLocation(
                    id = IdFactory.random(),
                    assetId = localAsset.id,
                    deviceId = deviceId,
                    path = localFile.absolutePath,
                    rootId = rootId,
                    size = localFile.length(),
                    mtimeSeconds = localFile.lastModified() / 1000L,
                    kind = LocationKind.Managed,
                    isPrimary = !alreadyHasPrimary,
                ),
            )
        }

        database.pools.addMember(pool.id, localAsset.id)
        return Result(localAsset.id, copiedFile)
    }

    private fun copyAtomically(source: File, target: File) {
        target.parentFile.mkdirs()
        val temp = File(target.parentFile, target.name + ".tmp")
        try {
            source.copyTo(temp, overwrite = true)
            if (sha256(temp) != sha256(source)) {
                throw IOException("复制后的文件 hash 不一致：${target.absolutePath}")
            }
            if (!temp.renameTo(target)) {
                if (target.exists()) {
                    temp.delete()
                } else {
                    throw IOException("无法写入 local hash store：${target.absolutePath}")
                }
            }
        } catch (error: Throwable) {
            temp.delete()
            throw error
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val n = input.read(buffer)
                if (n <= 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun hexToBytes(hex: String): ByteArray =
        hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private companion object {
        const val DOMAIN_LOCAL = "local"
    }
}
