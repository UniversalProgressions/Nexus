package io.github.universalprogressions.nexus.metadata

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.model.DanbooruArtist
import io.github.universalprogressions.nexus.model.DanbooruArtistUrl
import java.net.URI

/**
 * Danbooru 作者资料同步与 Pixiv userId 反查。
 *
 * 资料同步只拉 artist / artist_urls，不扫描或下载作者全部作品。反查每次走远端
 * `artist_urls.json`，所以 Danbooru 网站补改 URL 后可以重新匹配。
 */
class ArtistSyncService(
    private val database: NexusDatabase,
    private val client: DanbooruClient,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    sealed interface ArtistMatch {
        data class Unique(val artistId: Long) : ArtistMatch
        data class Multiple(val artistIds: List<Long>) : ArtistMatch
        data object None : ArtistMatch
    }

    sealed interface RematchOutcome {
        data class Bound(val artistId: Long) : RematchOutcome
        data class ConfirmUnique(val artistId: Long) : RematchOutcome
        data class Choose(val artistIds: List<Long>) : RematchOutcome
        data object NoMatch : RematchOutcome
        data class NotCandidate(val artistId: Long) : RematchOutcome
        data object WorkNotFound : RematchOutcome
    }

    /** 刷新作者 profile 和全部平台 URL；URL 只是作者的可重建资料。 */
    suspend fun refreshArtist(
        artistId: Long,
        siteRoot: String = DanbooruClient.DEFAULT_SITE_ROOT,
    ): DanbooruArtist {
        val profile = client.fetchArtist(artistId, siteRoot)
        val urls = client.fetchArtistUrlsForArtist(artistId, siteRoot)
        val now = clock()
        val artist = DanbooruArtist(
            id = profile.id,
            name = profile.name,
            otherNames = profile.otherNames,
            groupName = profile.groupName,
            isDeleted = profile.isDeleted,
            isBanned = profile.isBanned,
            fetchedAt = now,
        )
        database.artists.save(artist)
        database.artists.replaceUrls(
            artist.id,
            urls.map { url ->
                val parsed = ArtistUrlNormalizer.parse(url.url)
                DanbooruArtistUrl(
                    id = url.id,
                    artistId = artist.id,
                    url = url.url,
                    platform = parsed.platform,
                    accountKey = parsed.accountKey,
                    isActive = url.isActive,
                )
            },
        )
        return artist
    }

    /** 按 Pixiv userId 查询远端 active artist_urls，不依赖旧的本地作者缓存。 */
    suspend fun findMatches(
        pixivUserId: String,
        siteRoot: String = DanbooruClient.DEFAULT_SITE_ROOT,
    ): ArtistMatch {
        val wanted = "pixiv:user:$pixivUserId"
        val ids = client.fetchArtistUrlsByUrl(
            "https://www.pixiv.net/users/$pixivUserId",
            siteRoot,
        )
            .asSequence()
            .filter { it.isActive }
            .filter { ArtistUrlNormalizer.parse(it.url).accountKey == wanted }
            .map { it.artistId }
            .distinct()
            .toList()
        return when (ids.size) {
            0 -> ArtistMatch.None
            1 -> ArtistMatch.Unique(ids.single())
            else -> ArtistMatch.Multiple(ids)
        }
    }

    /**
     * 明确选中候选后绑定。origin 相同的旧自动关联会被替换；`manual` 等其它
     * origin 的手工关联保留。selected=null 时只报告唯一/多候选/无匹配。
     */
    suspend fun rematchWork(
        workId: io.github.universalprogressions.nexus.model.Id,
        pixivUserId: String,
        selectedArtistId: Long? = null,
        origin: String = "pixiv_user_id",
        siteRoot: String = DanbooruClient.DEFAULT_SITE_ROOT,
    ): RematchOutcome {
        if (database.works.findById(workId) == null) return RematchOutcome.WorkNotFound
        val candidates = when (val match = findMatches(pixivUserId, siteRoot)) {
            ArtistMatch.None -> emptyList()
            is ArtistMatch.Unique -> listOf(match.artistId)
            is ArtistMatch.Multiple -> match.artistIds
        }
        if (selectedArtistId == null) {
            return when (candidates.size) {
                0 -> RematchOutcome.NoMatch
                1 -> RematchOutcome.ConfirmUnique(candidates.single())
                else -> RematchOutcome.Choose(candidates)
            }
        }
        if (selectedArtistId !in candidates) {
            return RematchOutcome.NotCandidate(selectedArtistId)
        }

        database.inTransaction {
            database.artists.workArtists(workId)
                .filter { it.origin == origin }
                .forEach { database.artists.unbindWorkArtist(workId, it.artistId) }
            database.artists.bindWorkArtist(
                workId = workId,
                artistId = selectedArtistId,
                origin = origin,
                confirmed = true,
                createdAt = clock(),
            )
        }
        return RematchOutcome.Bound(selectedArtistId)
    }
}

/** 平台 URL → 稳定的账号键；匹配只比较账号，不把显示名当身份。 */
object ArtistUrlNormalizer {

    data class Parsed(
        val platform: String,
        val accountKey: String,
    )

    fun parse(url: String): Parsed {
        val uri = runCatching { URI(url.trim()) }.getOrNull()
            ?: return Parsed("unknown", "url:$url")
        val host = uri.host?.lowercase()?.removePrefix("www.")
            ?: return Parsed("unknown", "url:$url")
        val segments = uri.path.orEmpty().split('/').filter { it.isNotBlank() }
        return when (host) {
            "pixiv.net" -> when {
                segments.firstOrNull() == "users" && segments.size >= 2 ->
                    Parsed("pixiv", "pixiv:user:${segments[1]}")
                segments.firstOrNull() == "stacc" && segments.size >= 2 ->
                    Parsed("pixiv", "pixiv:stacc:${segments[1].lowercase()}")
                else -> Parsed("pixiv", "pixiv:path:${segments.joinToString("/").lowercase()}")
            }
            "twitter.com", "x.com" -> Parsed(
                "twitter",
                "twitter:${segments.firstOrNull()?.lowercase() ?: ""}",
            )
            "fanbox.cc" -> Parsed(
                "fanbox",
                "fanbox:${segments.firstOrNull()?.removePrefix("@")?.lowercase() ?: ""}",
            )
            else -> Parsed(
                host,
                "$host:${segments.joinToString("/").lowercase()}",
            )
        }
    }
}
