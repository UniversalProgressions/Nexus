package io.github.universalprogressions.nexus.importer.layout

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/**
 * 旧 gallery Work sidecar v3 → 新 Work/Pool sidecar v4 的纯转换。
 *
 * 不读磁盘、不读写数据库。分类只使用来源事实：
 * - Pixiv：来源 metadata 的 page_count（不是本地文件数）；
 * - nhentai/e-hentai/exhentai：始终 Gallery Pool；
 * - Danbooru：post → Work，pool → Pool；
 * - 旧 local 多图 Work：1 个文件 → Work，多文件 → Pool(local_collection)。
 *
 * 用户的 `user_tags[]` 和 `origin = manual` 的 artists 不进入 v4 来源 sidecar，
 * 而是转成 [UserDataBackupV1] 中的用户条目，由迁移程序写入数据库/备份。
 */
object GallerySidecarV4Migration {

    sealed interface Target {
        val createdAt: Long

        data class Work(override val createdAt: Long = 0L) : Target
        data class Pool(
            val kind: String,
            override val createdAt: Long = 0L,
        ) : Target
    }

    data class Result(
        val work: WorkSidecarV4? = null,
        val pool: PoolSidecarV4? = null,
        val userWork: UserDataBackupV1.WorkUserData? = null,
        val userSourcePool: UserDataBackupV1.SourcePoolUserData? = null,
    )

    class ClassificationException(message: String) : IllegalArgumentException(message)

    private val gallerySites = setOf("nhentai", "e-hentai", "exhentai")

    fun classify(sidecar: GallerySidecarV3): Target {
        val fileSite = sidecar.fileSourceSite.lowercase()
        val sourceSites = sidecar.sources.map { it.site.lowercase() }.toSet()
        val sites = sourceSites + fileSite

        if (sites.any { it in gallerySites }) {
            return Target.Pool("gallery")
        }

        if (sites.any { it == "pixiv" }) {
            val pageCount = pixivPageCount(sidecar)
                ?: throw ClassificationException(
                    "Pixiv v3 sidecar ${sidecar.work.id} has no source page_count; refusing to guess from local files",
                )
            return when {
                pageCount == 1 -> Target.Work()
                pageCount > 1 -> Target.Pool("pixiv_illust")
                else -> throw ClassificationException("invalid Pixiv page_count=$pageCount")
            }
        }

        if (sidecar.sources.any { it.site.lowercase() == "danbooru" && it.sourceKind == "pool" }) {
            return Target.Pool("danbooru_pool")
        }
        if (sites.any { it == "danbooru" }) {
            return Target.Work()
        }

        if (sites.any { it == "local" }) {
            return if (sidecar.files.size == 1) {
                Target.Work()
            } else {
                Target.Pool("local_collection")
            }
        }

        throw ClassificationException("unsupported gallery sidecar source sites: $sites")
    }

    fun migrate(sidecar: GallerySidecarV3): Result = migrate(sidecar, classify(sidecar))

    fun migrate(sidecar: GallerySidecarV3, target: Target): Result = when (target) {
        is Target.Work -> toWork(sidecar, target)
        is Target.Pool -> toPool(sidecar, target)
    }

    private fun toWork(sidecar: GallerySidecarV3, target: Target.Work): Result {
        require(sidecar.files.size == 1) {
            "Work target requires exactly one file, got ${sidecar.files.size}"
        }
        val file = sidecar.files.single()
        val sourceArtists = sidecar.artists.filterNot { it.isManual() }
        val manualArtists = sidecar.artists.filter { it.isManual() }
        val work = WorkSidecarV4(
            work = WorkSidecarV4.WorkRef(
                id = sidecar.work.id,
                title = sidecar.work.title,
                createdAt = target.createdAt,
            ),
            asset = WorkSidecarV4.AssetRef(
                fileSourceSite = assetSourceSite(sidecar),
                sha256 = file.sha256,
                name = file.name,
            ),
            sources = sidecar.sources.map { it.toV4() },
            artists = sourceArtists.map { SidecarArtistV4(it.artistId, it.origin) },
            sourceParents = emptyList(),
        )
        val userWork = if (sidecar.userTags.isEmpty() && manualArtists.isEmpty()) {
            null
        } else {
            UserDataBackupV1.WorkUserData(
                id = sidecar.work.id,
                userTags = sidecar.userTags.map { UserDataBackupV1.UserTag(it.name, it.category) },
                userArtists = manualArtists.map {
                    UserDataBackupV1.UserArtist(artistId = it.artistId, confirmed = true)
                },
            )
        }
        return Result(work = work, userWork = userWork)
    }

    private fun toPool(sidecar: GallerySidecarV3, target: Target.Pool): Result {
        val sourceArtists = sidecar.artists.filterNot { it.isManual() }
        val manualArtists = sidecar.artists.filter { it.isManual() }
        val pool = PoolSidecarV4(
            pool = PoolSidecarV4.PoolRef(
                id = sidecar.work.id,
                kind = target.kind,
                title = sidecar.work.title,
                createdAt = target.createdAt,
            ),
            sources = sidecar.sources.map { it.toV4() },
            artists = sourceArtists.map { SidecarArtistV4(it.artistId, it.origin) },
            members = sidecar.files.map {
                SidecarAssetRefV4(
                    fileSourceSite = assetSourceSite(sidecar),
                    sha256 = it.sha256,
                    name = it.name,
                )
            },
        )
        val userPool = if (sidecar.userTags.isEmpty() && manualArtists.isEmpty()) {
            null
        } else {
            UserDataBackupV1.SourcePoolUserData(
                id = sidecar.work.id,
                userTags = sidecar.userTags.map { UserDataBackupV1.UserTag(it.name, it.category) },
                userArtists = manualArtists.map {
                    UserDataBackupV1.UserArtist(artistId = it.artistId, confirmed = true)
                },
            )
        }
        return Result(pool = pool, userSourcePool = userPool)
    }

    private fun assetSourceSite(sidecar: GallerySidecarV3): String =
        sidecar.fileSourceSite.ifBlank {
            sidecar.sources.firstOrNull()?.site ?: "unknown"
        }

    private fun pixivPageCount(sidecar: GallerySidecarV3): Int? {
        val counts = sidecar.sources
            .mapNotNull { source ->
                (source.metadata?.get("page_count") as? JsonPrimitive)?.intOrNull
                    ?.takeIf { it > 0 }
            }
            .distinct()
        if (counts.size > 1) {
            throw ClassificationException(
                "Pixiv sidecar ${sidecar.work.id} has conflicting page_count values: $counts",
            )
        }
        return counts.firstOrNull()
    }

    private fun GallerySidecarV3.Source.toV4(): SidecarSourceV4 = SidecarSourceV4(
        site = site,
        sourceKind = sourceKind,
        sourceId = sourceId,
        url = url,
        fetchedAt = fetchedAt,
        metadata = metadata,
        tags = tags.map {
            SidecarSourceTagV4(
                rawName = it.rawName,
                rawCategory = it.rawCategory,
                translatedName = it.translatedName,
                sourceTagId = it.sourceTagId,
            )
        },
    )

    private fun GallerySidecarV3.ArtistRef.isManual(): Boolean =
        origin.lowercase() == "manual"
}
