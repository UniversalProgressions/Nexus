package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Hasher
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.MediaKind
import io.github.universalprogressions.nexus.model.Pool
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.importer.LibraryScanner
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 本地文件导入（不使用全库哈希去重）。
 *
 * 规则：
 * - 只在 `Nexus/local` 内按 SHA-256 复用内容；
 * - 库外文件命中 local 已有内容时，只引用本地 Asset，不移动/删除库外文件；
 * - 本地没有同 hash 时，先复制并校验进 local hash store，成功登记后再删除库外源文件；
 * - 单文件导入会自动创建 Work 与 Work v4 sidecar；
 * - 多文件导入默认只创建裸 Asset，不自动创建 Work/Pool；显式传 [createPool] 才创建
 *   DB-only 的本地用户 Pool；
 * - 不读取也不合并 Danbooru/Pixiv/gallery 等其他来源域的 Asset。
 */
class LocalImportService(
    private val database: NexusDatabase,
    private val hasher: Hasher,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    data class ImportedAsset(
        val assetId: Id,
        val sourceFile: File,
        val localFile: File,
        val reusedLocalFile: Boolean,
        val movedSource: Boolean,
        val workId: Id? = null,
    )

    data class SkippedFile(val file: File, val reason: String)

    data class Result(
        val items: List<ImportedAsset>,
        val poolId: Id?,
        val skipped: List<SkippedFile>,
    ) {
        val assetIds: List<Id> get() = items.map { it.assetId }
        val workIds: List<Id> get() = items.mapNotNull { it.workId }.distinct()
    }

    suspend fun import(
        files: List<File>,
        libraryRoot: File,
        createPool: Boolean = false,
        poolTitle: String? = null,
        now: Long = clock(),
        deviceId: String = "local",
        rootId: String = "shared",
    ): Result = withContext(Dispatchers.IO) {
        val skipped = mutableListOf<SkippedFile>()
        val candidates = files.filter { file ->
            when {
                !file.isFile -> {
                    skipped += SkippedFile(file, "文件不存在或不是普通文件")
                    false
                }
                file.extension.lowercase() !in LibraryScanner.MEDIA_EXTENSIONS -> {
                    skipped += SkippedFile(file, "不支持的媒体类型")
                    false
                }
                else -> true
            }
        }
        if (candidates.isEmpty()) {
            return@withContext Result(emptyList(), null, skipped)
        }

        val batch = hasher.hashAll(candidates)
        batch.errors.forEach { error ->
            skipped += SkippedFile(
                error.file,
                error.message.ifBlank { error.reason.name },
            )
        }
        val singleFileImport = files.size == 1
        val items = mutableListOf<ImportedAsset>()
        candidates.forEach { source ->
            val hash = batch.hashes[source] ?: return@forEach
            val hashHex = hash.toHex()
            val existing = LocalHashStore.findExisting(libraryRoot, hashHex)
            val placed = existing?.let { LocalCopy(it, created = false) }
                ?: placeLocalCopy(
                    source = source,
                    hashHex = hashHex,
                    extension = source.extension.lowercase(),
                    libraryRoot = libraryRoot,
                )
            val localFile = placed.file
            val createdLocalFile = placed.created
            val assetId = ensureLocalAsset(
                hash = hash,
                localFile = localFile,
                now = now,
                mediaKind = mediaKindOf(source),
                deviceId = deviceId,
                rootId = rootId,
            )
            val workId = if (singleFileImport) {
                ensureSingleFileWork(assetId, localFile, source, now)
            } else {
                null
            }
            val movedSource = if (createdLocalFile) source.delete() else false
            items += ImportedAsset(
                assetId = assetId,
                sourceFile = source,
                localFile = localFile,
                reusedLocalFile = createdLocalFile.not(),
                movedSource = movedSource,
                workId = workId,
            )
        }

        val poolId = if (createPool && files.size > 1 && items.isNotEmpty()) {
            createUserPool(
                assetIds = items.map { it.assetId }.distinct(),
                title = poolTitle?.trim().orEmpty().ifBlank {
                    files.firstOrNull { it.isFile }?.parentFile?.name.orEmpty().ifBlank {
                        "本地收藏"
                    }
                },
                now = now,
            )
        } else {
            null
        }
        Result(items = items, poolId = poolId, skipped = skipped)
    }

    /**
     * 把库外文件复制到 local hash store。复制到同目录临时文件并校验 SHA-256 后才改名；
     * 此时不删除源文件，调用方在登记成功后再删。
     */
    private data class LocalCopy(val file: File, val created: Boolean)

    private fun placeLocalCopy(
        source: File,
        hashHex: String,
        extension: String,
        libraryRoot: File,
    ): LocalCopy {
        val target = LocalHashStore.targetFile(libraryRoot, hashHex, extension)
        val existing = LocalHashStore.findExisting(libraryRoot, hashHex)
        if (existing != null) return LocalCopy(existing, created = false)
        val parent = target.parentFile
            ?: throw IOException("无法确定 local hash store 目录")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IOException("无法创建 local hash store 目录：${parent.absolutePath}")
        }
        val temporary = File(parent, target.name + ".part-" + UUID.randomUUID())
        try {
            source.copyTo(temporary, overwrite = true)
            if (sha256(temporary) != hashHex) {
                throw IOException("复制后的文件 hash 与源文件不一致：${source.absolutePath}")
            }
            if (target.exists()) {
                return LocalCopy(target, created = false)
            }
            if (!temporary.renameTo(target)) {
                throw IOException("无法写入 local hash store：${target.absolutePath}")
            }
            return LocalCopy(target, created = true)
        } finally {
            if (temporary.exists()) temporary.delete()
        }
    }

    private fun ensureLocalAsset(
        hash: ContentHash,
        localFile: File,
        now: Long,
        mediaKind: MediaKind,
        deviceId: String,
        rootId: String,
    ): Id = database.inTransaction {
        val existing = database.assets.findByHash(DOMAIN_LOCAL, hash)
        val asset = existing ?: Asset(
            id = IdFactory.random(),
            contentHash = hash,
            indexedAt = now,
            byteSize = localFile.length(),
            mediaKind = mediaKind,
            fileSourceSite = DOMAIN_LOCAL,
        ).also { database.assets.insert(it) }
        val locations = database.assets.locationsOf(asset.id)
        val samePath = locations.firstOrNull {
            File(it.path).absolutePath == localFile.absolutePath
        }
        if (samePath == null) {
            val hasPrimary = locations.any { it.isPrimary && !it.isMissing }
            database.assets.insertLocation(
                AssetLocation(
                    id = IdFactory.random(),
                    assetId = asset.id,
                    deviceId = deviceId,
                    path = localFile.absolutePath,
                    rootId = rootId,
                    size = localFile.length(),
                    mtimeSeconds = localFile.lastModified() / 1000L,
                    kind = LocationKind.Managed,
                    isPrimary = !hasPrimary,
                    isMissing = false,
                ),
            )
        } else {
            if (samePath.isMissing) {
                database.assets.setMissing(samePath.id, missing = false)
            }
            if (!samePath.isPrimary && locations.none { it.isPrimary && !it.isMissing }) {
                database.assets.promoteToPrimary(asset.id, samePath.id)
            }
        }
        asset.id
    }

    private fun ensureSingleFileWork(
        assetId: Id,
        localFile: File,
        source: File,
        now: Long,
    ): Id {
        val existingWork = database.works.worksContaining(assetId).firstOrNull()
        if (existingWork != null) {
            val sidecar = LocalHashStore.workSidecarFile(localFile)
            if (!sidecar.isFile) {
                runCatching { WorkSidecarV4Writer(database).write(existingWork) }
            }
            return existingWork
        }
        return WorkPromotionService(database).promote(
            assetId = assetId,
            now = now,
            title = source.nameWithoutExtension.ifBlank { localFile.nameWithoutExtension },
        )
    }

    private fun createUserPool(
        assetIds: List<Id>,
        title: String,
        now: Long,
    ): Id {
        val poolId = IdFactory.random()
        database.inTransaction {
            database.pools.insert(
                Pool(
                    id = poolId,
                    title = title,
                    kind = PoolKind.LocalCollection,
                    authority = PoolAuthority.User,
                    createdAt = now,
                    sidecarPath = null,
                ),
            )
            database.pools.replaceMembers(poolId, assetIds)
        }
        return poolId
    }

    private fun mediaKindOf(file: File): MediaKind = when (file.extension.lowercase()) {
        in LibraryScanner.IMAGE_EXTENSIONS -> MediaKind.Image
        in LibraryScanner.VIDEO_EXTENSIONS -> MediaKind.Video
        in LibraryScanner.AUDIO_EXTENSIONS -> MediaKind.Audio
        else -> MediaKind.Other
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

    private companion object {
        const val DOMAIN_LOCAL = "local"
    }
}
