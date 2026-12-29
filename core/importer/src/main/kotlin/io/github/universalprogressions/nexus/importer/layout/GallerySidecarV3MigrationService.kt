package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import java.io.File
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 用**当前仍能读旧 schema 的 DB**，把 gallery v2 sidecar 一次性升级为 v3。
 *
 * 这是 Phase 1B 的“导出”一半：v2 只有站内 id，内部 Work UUID、手工标签、
 * 来源标签的原始名/分类和 artist 关系只在 DB/旧 sidecar 中，必须在删旧 DB
 * 之前写进 v3。调用方完成本次升级并确认成功后，才允许切换运行时或重建 DB。
 *
 * 不处理 Danbooru post sidecar（它保留独立磁盘结构）；不是 v2 的文件不猜。
 */
class GallerySidecarV3MigrationService(
    private val database: NexusDatabase,
) {

    sealed interface Outcome {
        data class Migrated(val sidecar: GallerySidecarV3) : Outcome
        data object AlreadyCurrent : Outcome
        data object NoSidecar : Outcome
        data class Problem(val message: String) : Outcome
    }

    data class Report(
        val migrated: Int,
        val alreadyCurrent: Int,
        val problems: List<String>,
    )

    fun migrateAll(): Report {
        var migrated = 0
        var current = 0
        val problems = mutableListOf<String>()
        for (summary in database.works.summaries()) {
            if (summary.sidecarPath.isNullOrBlank() && summary.folderPath.isNullOrBlank()) continue
            // Danbooru 的 post sidecar 是另一种磁盘结构，不能按 gallery v2 解析。
            if (summary.sources.any { it.site == "danbooru" }) continue
            when (val outcome = migrateWork(summary.id)) {
                is Outcome.Migrated -> migrated++
                Outcome.AlreadyCurrent -> current++
                Outcome.NoSidecar -> Unit
                is Outcome.Problem -> problems += "${summary.title}: ${outcome.message}"
            }
        }
        return Report(migrated, current, problems)
    }

    fun migrateWork(workId: Id): Outcome {
        val work = database.works.findById(workId)
            ?: return Outcome.Problem("work not found")
        if (database.works.sources(workId).any { it.site == "danbooru" }) {
            return Outcome.NoSidecar
        }
        val sidecarFile = work.sidecarPath
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
            ?.takeIf { it.isFile }
            ?: work.folderPath
                ?.let { File(it, LibraryPath.SIDECAR_FOLDER_NAME) }
                ?.takeIf { it.isFile }
            ?: return Outcome.NoSidecar

        val text = runCatching { sidecarFile.readText() }.getOrNull()
            ?: return Outcome.Problem("cannot read sidecar: ${sidecarFile.absolutePath}")
        if (GallerySidecarV3.decodeOrNull(text) != null) return Outcome.AlreadyCurrent
        val legacy = LibrarySidecar.decodeOrNull(text)
            ?: return Outcome.Problem("sidecar is not a known gallery v2: ${sidecarFile.absolutePath}")

        // v3 不再存 size/page，但 sha256 是内容身份；旧文件若缺失只能从磁盘补算。
        val dir = sidecarFile.parentFile
            ?: return Outcome.Problem("sidecar has no parent: ${sidecarFile.absolutePath}")
        val files = mutableListOf<LibrarySidecar.FileRef>()
        for (ref in legacy.files) {
            if (ref.sha256.isNotBlank()) {
                files += ref
                continue
            }
            val file = File(dir, ref.name)
            val hash = sha256Hex(file)
                ?: return Outcome.Problem("cannot hash member: ${file.absolutePath}")
            files += ref.copy(sha256 = hash)
        }
        val legacyWithHashes = legacy.copy(files = files)

        val sourceSnapshots = database.works.sources(workId).map { source ->
            val legacySource = legacy.sources.firstOrNull {
                it.site == source.site &&
                    it.sourceKind == source.sourceKind &&
                    it.sourceId == source.sourceId
            }
            GallerySidecarV3Migration.SourceSnapshot(
                site = source.site,
                sourceKind = source.sourceKind,
                sourceId = source.sourceId,
                url = source.url ?: legacySource?.url.orEmpty(),
                fetchedAt = source.fetchedAt ?: legacySource?.fetchedAt ?: 0L,
                metadataJson = source.metadataJson ?: legacySource?.metadataJson,
                tags = database.works.sourceTags(source.id).map { tag ->
                    GallerySidecarV3.SourceTag(
                        rawName = tag.rawName,
                        rawCategory = tag.rawCategory,
                        translatedName = tag.translatedName,
                        sourceTagId = tag.sourceTagId,
                    )
                },
            )
        }

        val fileSourceSite = database.works.members(workId)
            .asSequence()
            .mapNotNull { database.assets.findById(it.assetId)?.fileSourceSite }
            .firstOrNull { it.isNotBlank() }
            ?: legacy.fileSourceSite
            ?: legacy.site

        val userTags = database.taggings.forTarget(TagTargetKind.Work, workId)
            .filter { it.source == TagSource.Manual && it.review == TagReview.Accepted }
            .mapNotNull { tagging ->
                database.tags.findById(tagging.tagId)?.let { tag ->
                    GallerySidecarV3.UserTag(name = tag.name, category = tag.category.wireName)
                }
            }
        val artists = database.artists.workArtists(workId).map { relation ->
            GallerySidecarV3.ArtistRef(
                artistId = relation.artistId,
                origin = relation.origin,
            )
        }

        val v3 = GallerySidecarV3Migration.fromV2(
            legacyWithHashes,
            GallerySidecarV3Migration.Context(
                workId = work.id,
                title = work.title,
                kind = work.kind,
                fileSourceSite = fileSourceSite,
                sources = sourceSnapshots,
                artists = artists,
                userTags = userTags,
            ),
        )

        val part = File(sidecarFile.parentFile, "${sidecarFile.name}.part")
        val written = runCatching {
            part.writeText(GallerySidecarV3.encode(v3))
            Files.move(
                part.toPath(),
                sidecarFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        }
        if (written.isFailure) {
            runCatching { part.delete() }
            return Outcome.Problem(
                "cannot replace sidecar: ${written.exceptionOrNull()?.message ?: sidecarFile.absolutePath}",
            )
        }

        return Outcome.Migrated(v3)
    }

    /** 一次性迁移不依赖协程；缺失 sha256 的旧文件才走这里，分块读取避免整文件进内存。 */
    private fun sha256Hex(file: File): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()
}
