package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.DanbooruArtist
import io.github.universalprogressions.nexus.model.DanbooruArtistUrl
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.WorkArtist
import io.github.universalprogressions.nexus.sqlite.Danbooru_artist
import io.github.universalprogressions.nexus.sqlite.Danbooru_artist_url
import io.github.universalprogressions.nexus.sqlite.NexusDb
import io.github.universalprogressions.nexus.sqlite.Work_artist
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * Danbooru 作者资料、作者 URL 和 Work–artist 关系。
 *
 * 作者资料/URL 是可重新同步的缓存；`work_artist` 是用户可确认的作品关系。
 * 当前只提供数据读写，联网同步和手动匹配在后续阶段接入。
 */
class ArtistRepository(private val db: NexusDb) {

    private val queries get() = db.artistQueries
    private val json = Json { encodeDefaults = true }
    private val namesSerializer = ListSerializer(String.serializer())

    fun find(id: Long): DanbooruArtist? =
        queries.selectArtistById(id).executeAsOneOrNull()?.toModel()

    fun all(): List<DanbooruArtist> =
        queries.selectAllArtists().executeAsList().map { it.toModel() }

    /** 按 artist id 新增或更新资料；不会删除已有关联。 */
    fun save(artist: DanbooruArtist) {
        val otherNames = json.encodeToString(namesSerializer, artist.otherNames)
        val existing = queries.selectArtistById(artist.id).executeAsOneOrNull()
        if (existing == null) {
            queries.insertArtist(
                artist.id,
                artist.name,
                otherNames,
                artist.groupName,
                if (artist.isDeleted) 1L else 0L,
                if (artist.isBanned) 1L else 0L,
                artist.fetchedAt,
            )
        } else {
            queries.updateArtist(
                artist.name,
                otherNames,
                artist.groupName,
                if (artist.isDeleted) 1L else 0L,
                if (artist.isBanned) 1L else 0L,
                artist.fetchedAt,
                artist.id,
            )
        }
    }

    /**
     * 用一次同步的结果替换某个作者的全部 URL。
     *
     * URL 只是作者资料的附属数据；这里先删再插的语义与保存作者资料一致。
     */
    fun replaceUrls(artistId: Long, urls: List<DanbooruArtistUrl>) {
        db.transaction {
            queries.deleteArtistUrlsForArtist(artistId)
            urls.forEach { url ->
                queries.upsertArtistUrl(
                    url.id,
                    url.artistId,
                    url.url,
                    url.platform,
                    url.accountKey,
                    if (url.isActive) 1L else 0L,
                )
            }
        }
    }

    fun urlsFor(artistId: Long): List<DanbooruArtistUrl> =
        queries.selectArtistUrlsForArtist(artistId).executeAsList().map { it.toModel() }

    /** 按平台账号查找 active URL；用于 Pixiv userId → Danbooru 作者的反查。 */
    fun activeUrlsByAccount(platform: String, accountKey: String): List<DanbooruArtistUrl> =
        queries.selectActiveArtistUrlsByAccount(platform, accountKey).executeAsList().map { it.toModel() }

    fun findWorkArtist(workId: Id, artistId: Long): WorkArtist? =
        queries.selectWorkArtist(workId.toBytes(), artistId).executeAsOneOrNull()?.toModel()

    fun workArtists(workId: Id): List<WorkArtist> =
        queries.selectWorkArtists(workId.toBytes()).executeAsList().map { it.toModel() }

    fun worksForArtist(artistId: Long): List<Id> =
        queries.selectWorksForArtist(artistId).executeAsList().map { it.toId() }

    /** 已有作品关联的全部 artist id（不依赖可丢弃的 profile 缓存）。 */
    fun artistsWithWorks(): List<Long> =
        queries.selectDistinctWorkArtistIds().executeAsList()

    /** 建立或更新一条用户/自动作者关联。 */
    fun bindWorkArtist(
        workId: Id,
        artistId: Long,
        origin: String,
        confirmed: Boolean = true,
        createdAt: Long = System.currentTimeMillis(),
    ) {
        db.transaction {
            val existing = queries.selectWorkArtist(workId.toBytes(), artistId).executeAsOneOrNull()
            if (existing == null) {
                queries.insertWorkArtist(
                    workId.toBytes(),
                    artistId,
                    origin,
                    if (confirmed) 1L else 0L,
                    createdAt,
                )
            } else {
                queries.updateWorkArtist(
                    origin,
                    if (confirmed) 1L else 0L,
                    workId.toBytes(),
                    artistId,
                )
            }
        }
    }

    fun unbindWorkArtist(workId: Id, artistId: Long) {
        queries.deleteWorkArtist(workId.toBytes(), artistId)
    }

    private fun Danbooru_artist.toModel(): DanbooruArtist = DanbooruArtist(
        id = id,
        name = name,
        otherNames = runCatching {
            json.decodeFromString(namesSerializer, other_names)
        }.getOrDefault(emptyList()),
        groupName = group_name,
        isDeleted = is_deleted != 0L,
        isBanned = is_banned != 0L,
        fetchedAt = fetched_at,
    )

    private fun Danbooru_artist_url.toModel(): DanbooruArtistUrl = DanbooruArtistUrl(
        id = id,
        artistId = artist_id,
        url = url,
        platform = platform,
        accountKey = account_key,
        isActive = is_active != 0L,
    )

    private fun Work_artist.toModel(): WorkArtist = WorkArtist(
        workId = work_id.toId(),
        artistId = artist_id,
        origin = origin,
        confirmed = confirmed != 0L,
        createdAt = created_at,
    )
}
