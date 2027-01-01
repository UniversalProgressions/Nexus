package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * 来源 Pool（Gallery / Pixiv illust）的磁盘整理。
 *
 * 按 Pool 成员顺序把待整理文件复制到 `gallery/<uuid bucket>/<uuid>/`，校验 SHA-256，
 * 写入 Managed 位置并提升为 primary，然后写 `.nexus-pool.json`。
 * 不创建 Work；不写旧 `.nexus.json`。池成员本身和对应用户层不被改写。
 */
class PoolGalleryOrganizer(
    private val database: NexusDatabase,
    private val deviceId: String = "local",
    private val rootId: String = "shared",
) {

    data class Result(
        val poolId: Id,
        val target: LibraryPath,
        val copiedFiles: Int,
        val alreadyManagedFiles: Int,
        val sidecarFile: File,
        val sourceRemoved: Boolean,
        val skippedMembers: List<String>,
    )

    fun organize(
        poolId: Id,
        root: File,
        deleteSource: Boolean = false,
    ): Result {
        val pool = database.pools.findById(poolId)
            ?: throw IllegalArgumentException("Pool 不存在：${poolId.asUuidString()}")
        require(pool.authority == PoolAuthority.Source) {
            "只有来源 Pool 才会整理到画廊目录"
        }
        require(pool.kind == PoolKind.Gallery || pool.kind == PoolKind.PixivIllust) {
            "Pool ${poolId.asUuidString()} 不是画廊式来源 Pool"
        }
        val members = database.pools.membersOf(poolId)
        require(members.isNotEmpty()) { "Pool 没有成员，无法整理" }
        val target = LibraryPath.Gallery(root, poolId.asUuidString())
        if (!target.workDir.exists() && !target.workDir.mkdirs()) {
            throw IOException("无法创建画廊目录：${target.workDir.absolutePath}")
        }

        var copied = 0
        var alreadyManaged = 0
        val skipped = mutableListOf<String>()
        val sourceFiles = mutableListOf<File>()
        members.forEach { member ->
            val asset = database.assets.findById(member.assetId)
            if (asset == null) {
                skipped += "${member.assetId.asUuidString()}: Asset 不存在"
                return@forEach
            }
            val locations = database.assets.locationsOf(asset.id)
            val usable = locations
                .map { it to File(it.path) }
                .filter { it.second.isFile }
            val source = usable.firstOrNull { it.first.isPrimary && !it.first.isMissing }
                ?: usable.firstOrNull { !it.first.isMissing }
                ?: usable.firstOrNull()
            if (source == null) {
                skipped += "${asset.id.asUuidString()}: 没有可用文件位置"
                return@forEach
            }
            val sourceFile = source.second
            if (isUnder(sourceFile, target.workDir)) {
                alreadyManaged++
                if (deleteSource) {
                    // 已经在目标目录中的文件不能删除。
                }
                updateLocations(
                    assetId = asset.id,
                    targetFile = sourceFile,
                    targetDir = target.workDir,
                    existingLocations = locations,
                )
                return@forEach
            }

            val targetFile = targetFileFor(
                dir = target.workDir,
                source = sourceFile,
                contentHashHex = asset.contentHash.toHex(),
            )
            if (!targetFile.isFile) {
                copyVerified(sourceFile, targetFile, asset.contentHash.toHex())
                copied++
            } else {
                if (sha256(targetFile) != asset.contentHash.toHex()) {
                    skipped += "${asset.id.asUuidString()}: 目标文件 hash 不一致"
                    return@forEach
                }
                alreadyManaged++
            }
            updateLocations(
                assetId = asset.id,
                targetFile = targetFile,
                targetDir = target.workDir,
                existingLocations = locations,
            )
            if (deleteSource) sourceFiles += sourceFile
        }

        if (skipped.isNotEmpty()) {
            throw IOException("Pool 整理不完整：${skipped.take(5).joinToString("；")}")
        }
        val sidecar = PoolSidecarV4Writer(database).write(poolId, root)
        val sourceRemoved = if (deleteSource) {
            sourceFiles.all { !it.exists() || it.delete() }
        } else {
            false
        }
        return Result(
            poolId = poolId,
            target = target,
            copiedFiles = copied,
            alreadyManagedFiles = alreadyManaged,
            sidecarFile = sidecar,
            sourceRemoved = sourceRemoved,
            skippedMembers = skipped,
        )
    }

    private fun updateLocations(
        assetId: Id,
        targetFile: File,
        targetDir: File,
        existingLocations: List<AssetLocation>,
    ) {
        database.inTransaction {
            existingLocations
                .filter { !isUnder(File(it.path), targetDir) && it.kind == LocationKind.Original }
                .forEach { database.assets.deleteLocation(it.id) }
            val current = database.assets.locationsOf(assetId)
            val targetPath = targetFile.absolutePath
            val existing = current.firstOrNull {
                File(it.path).absolutePath == targetPath
            }
            val locationId = existing?.id ?: IdFactory.random().also { id ->
                database.assets.insertLocation(
                    AssetLocation(
                        id = id,
                        assetId = assetId,
                        deviceId = deviceId,
                        path = targetPath,
                        rootId = rootId,
                        size = targetFile.length(),
                        mtimeSeconds = targetFile.lastModified() / 1000L,
                        kind = LocationKind.Managed,
                        isPrimary = false,
                        isMissing = false,
                    ),
                )
            }
            if (existing?.isMissing == true) {
                database.assets.setMissing(locationId, missing = false)
            }
            database.assets.promoteToPrimary(assetId, locationId)
        }
    }

    private fun targetFileFor(
        dir: File,
        source: File,
        contentHashHex: String,
    ): File {
        val stem = source.nameWithoutExtension
        val extension = source.extension
        var candidate = File(dir, source.name)
        var suffix = 2
        while (candidate.exists()) {
            if (candidate.isFile && sha256(candidate) == contentHashHex) return candidate
            candidate = File(
                dir,
                if (extension.isBlank()) "$stem-$suffix" else "$stem-$suffix.$extension",
            )
            suffix++
        }
        return candidate
    }

    private fun copyVerified(source: File, target: File, expectedHash: String) {
        val temp = File(target.parentFile, target.name + ".part-" + UUID.randomUUID())
        try {
            source.copyTo(temp, overwrite = true)
            if (sha256(temp) != expectedHash) {
                throw IOException("复制后的文件 hash 与 Asset 不一致：${source.absolutePath}")
            }
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (error: Throwable) {
            temp.delete()
            throw error
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private fun isUnder(file: File, dir: File): Boolean =
        runCatching { file.canonicalPath.startsWith(dir.canonicalPath) }.getOrDefault(false)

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
}

/** 多页 Pixiv / gallery Pool 是否已经完整整理到目标目录并写出来源 sidecar。 */
fun isGalleryPoolComplete(
    database: NexusDatabase,
    poolId: Id,
    root: File,
): Boolean {
    val target = LibraryPath.Gallery(root, poolId.asUuidString())
    val sidecar = File(target.workDir, PoolSidecarV4.FILE_NAME)
    if (!sidecar.isFile) return false
    val decoded = runCatching {
        PoolSidecarV4.decodeOrNull(sidecar.readText(Charsets.UTF_8))
    }.getOrNull() ?: return false
    if (decoded.pool.id != poolId.asUuidString()) return false
    val members = database.pools.membersOf(poolId)
    if (members.isEmpty() || members.size != decoded.members.size) return false
    val sidecarHashes = decoded.members.map { it.sha256 }.toSet()
    val targetCanonical = runCatching { target.workDir.canonicalPath }.getOrNull() ?: return false
    return members.all { member ->
        val asset = database.assets.findById(member.assetId) ?: return@all false
        if (asset.contentHash.toHex() !in sidecarHashes) return@all false
        database.assets.locationsOf(asset.id).any { location ->
            if (location.kind != LocationKind.Managed || location.isMissing) return@any false
            val file = File(location.path)
            val canonical = runCatching { file.canonicalPath }.getOrNull() ?: return@any false
            file.isFile && canonical.startsWith(targetCanonical)
        }
    }
}
