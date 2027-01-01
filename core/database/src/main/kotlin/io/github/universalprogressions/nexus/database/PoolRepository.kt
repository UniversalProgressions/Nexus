package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.Pool
import io.github.universalprogressions.nexus.model.PoolAuthority
import io.github.universalprogressions.nexus.model.PoolKind
import io.github.universalprogressions.nexus.model.PoolMember
import io.github.universalprogressions.nexus.model.PoolSourceRecord
import io.github.universalprogressions.nexus.model.PoolSourceTag
import io.github.universalprogressions.nexus.model.PoolSourceArtist
import io.github.universalprogressions.nexus.model.PoolUserArtist
import io.github.universalprogressions.nexus.model.PoolUserNote
import io.github.universalprogressions.nexus.sqlite.NexusDb

/**
 * Pool、来源层和用户层的基础读写。
 *
 * 这里不决定来源刷新/删除策略；调用方在事务里组合这些方法。Pool 成员只引用 Asset，
 * 不读也不写 Work ID。
 */
class PoolRepository(private val db: NexusDb) {

    private val queries get() = db.poolQueries

    fun findById(id: Id): Pool? =
        queries.selectPoolById(id.toBytes()).executeAsOneOrNull()?.toModel()

    fun findBySource(site: String, sourceKind: String, sourceId: String): Pool? =
        queries.selectPoolBySource(site, sourceKind, sourceId).executeAsOneOrNull()?.toModel()

    fun byAuthority(authority: PoolAuthority): List<Pool> =
        queries.selectPoolsByAuthority(authority.wireName).executeAsList().map { it.toModel() }

    fun allIds(): Set<Id> =
        queries.selectAllPoolIds().executeAsList().mapTo(linkedSetOf()) { it.toId() }

    fun insert(pool: Pool) {
        queries.insertPool(
            pool.id.toBytes(),
            pool.title,
            pool.kind.wireName,
            pool.authority.wireName,
            pool.createdAt,
            pool.sidecarPath,
        )
    }

    fun update(pool: Pool) {
        queries.updatePool(
            pool.title,
            pool.kind.wireName,
            pool.authority.wireName,
            pool.sidecarPath,
            pool.id.toBytes(),
        )
    }

    fun delete(id: Id) {
        queries.deletePool(id.toBytes())
    }

    // ------------------------------------------------------------ members

    fun membersOf(poolId: Id): List<PoolMember> =
        queries.selectPoolMemberRows(poolId.toBytes()).executeAsList().map {
            PoolMember(
                poolId = it.pool_id.toId(),
                position = it.position.toInt(),
                assetId = it.asset_id.toId(),
            )
        }

    fun hasMember(poolId: Id, assetId: Id): Boolean =
        queries.selectPoolMemberRow(poolId.toBytes(), assetId.toBytes()).executeAsOneOrNull() != null

    /** 包含该 Asset 的所有 Pool（只读引用检查）。 */
    fun poolsContaining(assetId: Id): List<Id> =
        queries.selectPoolIdsByAsset(assetId.toBytes()).executeAsList().map { it.toId() }

    /** 追加到末尾；同一 Asset 已在 Pool 中时直接返回已有 position。 */
    fun addMember(poolId: Id, assetId: Id): Int = db.transactionWithResult {
        val existing = membersOf(poolId).firstOrNull { it.assetId == assetId }
        if (existing != null) return@transactionWithResult existing.position
        val position = (membersOf(poolId).maxOfOrNull { it.position } ?: -1) + 1
        queries.insertPoolMember(poolId.toBytes(), position.toLong(), assetId.toBytes())
        position
    }

    fun removeMember(poolId: Id, assetId: Id): Boolean = db.transactionWithResult {
        queries.deletePoolMember(poolId.toBytes(), assetId.toBytes())
        db.tagQueries.lastChangeCount().executeAsOne() > 0L
    }

    /** 用给定顺序整体替换成员；仅用于用户 Pool 的显式编辑/恢复。 */
    fun replaceMembers(poolId: Id, assetIds: List<Id>) {
        db.transaction {
            queries.deletePoolMembers(poolId.toBytes())
            assetIds.forEachIndexed { position, assetId ->
                queries.insertPoolMember(poolId.toBytes(), position.toLong(), assetId.toBytes())
            }
        }
    }

    // ------------------------------------------------------------ sources

    fun sourcesOf(poolId: Id): List<PoolSourceRecord> =
        queries.selectPoolSourceRows(poolId.toBytes()).executeAsList().map {
            PoolSourceRecord(
                id = it.id.toId(),
                poolId = it.pool_id.toId(),
                site = it.site,
                sourceKind = it.source_kind,
                sourceId = it.source_id,
                url = it.url,
                metadataJson = it.metadata_json,
                fetchedAt = it.fetched_at,
                createdAt = it.created_at,
            )
        }

    fun addSource(source: PoolSourceRecord) {
        queries.insertPoolSource(
            source.id.toBytes(),
            source.poolId.toBytes(),
            source.site,
            source.sourceKind,
            source.sourceId,
            source.url,
            source.metadataJson,
            source.fetchedAt,
            source.createdAt,
        )
    }

    /** 只刷新来源自身字段；来源 tags 由调用方按需整体替换。 */
    fun updateSource(id: Id, url: String?, metadataJson: String?, fetchedAt: Long?) {
        queries.updatePoolSource(url, metadataJson, fetchedAt, id.toBytes())
    }

    /** 整体替换一个来源的 tags；调用方负责事务。 */
    fun replaceSourceTags(poolSourceId: Id, tags: List<PoolSourceTag>) {
        queries.deletePoolSourceTags(poolSourceId.toBytes())
        tags.forEach { tag ->
            queries.insertPoolSourceTag(
                tag.id.toBytes(),
                poolSourceId.toBytes(),
                tag.rawName,
                tag.rawCategory,
                tag.translatedName,
                tag.sourceTagId,
                tag.mappedTagId?.toBytes(),
            )
        }
    }

    /** 整体替换来源 artists；不触碰用户层 pool_user_artist。 */
    fun replaceSourceArtists(poolId: Id, artists: List<PoolSourceArtist>) {
        queries.deletePoolSourceArtists(poolId.toBytes())
        artists.forEach { artist ->
            queries.insertPoolSourceArtist(
                poolId.toBytes(),
                artist.artistId,
                artist.origin,
                if (artist.confirmed) 1L else 0L,
                artist.createdAt,
            )
        }
    }

    fun tagsOfSource(poolSourceId: Id): List<PoolSourceTag> =
        queries.selectPoolSourceTagRows(poolSourceId.toBytes()).executeAsList().map {
            PoolSourceTag(
                id = it.id.toId(),
                poolSourceId = it.pool_source_id.toId(),
                rawName = it.raw_name,
                rawCategory = it.raw_category,
                translatedName = it.translated_name,
                sourceTagId = it.source_tag_id,
                mappedTagId = it.mapped_tag_id?.toId(),
            )
        }

    fun addSourceTag(tag: PoolSourceTag) {
        queries.insertPoolSourceTag(
            tag.id.toBytes(),
            tag.poolSourceId.toBytes(),
            tag.rawName,
            tag.rawCategory,
            tag.translatedName,
            tag.sourceTagId,
            tag.mappedTagId?.toBytes(),
        )
    }

    // ------------------------------------------------------------ user layer

    fun userNoteOf(poolId: Id): PoolUserNote? =
        queries.selectPoolUserRow(poolId.toBytes()).executeAsOneOrNull()?.let {
            PoolUserNote(
                poolId = it.pool_id.toId(),
                note = it.note,
                displayTitle = it.display_title,
            )
        }

    fun setUserNote(poolId: Id, note: String, displayTitle: String?) {
        queries.upsertPoolUser(poolId.toBytes(), note, displayTitle)
    }

    fun userArtistsOf(poolId: Id): List<PoolUserArtist> =
        queries.selectPoolUserArtistRows(poolId.toBytes()).executeAsList().map {
            PoolUserArtist(
                poolId = it.pool_id.toId(),
                artistId = it.artist_id,
                confirmed = it.confirmed != 0L,
                createdAt = it.created_at,
            )
        }

    fun sourceArtistsOf(poolId: Id): List<PoolSourceArtist> =
        queries.selectPoolSourceArtistRows(poolId.toBytes()).executeAsList().map {
            PoolSourceArtist(
                poolId = it.pool_id.toId(),
                artistId = it.artist_id,
                origin = it.origin,
                confirmed = it.confirmed != 0L,
                createdAt = it.created_at,
            )
        }

    fun bindSourceArtist(
        poolId: Id,
        artistId: Long,
        origin: String,
        confirmed: Boolean = true,
        createdAt: Long = System.currentTimeMillis(),
    ) {
        queries.insertPoolSourceArtist(
            poolId.toBytes(),
            artistId,
            origin,
            if (confirmed) 1L else 0L,
            createdAt,
        )
    }

    fun bindUserArtist(
        poolId: Id,
        artistId: Long,
        confirmed: Boolean = true,
        createdAt: Long = System.currentTimeMillis(),
    ) {
        queries.insertPoolUserArtist(
            poolId.toBytes(),
            artistId,
            if (confirmed) 1L else 0L,
            createdAt,
        )
    }

    fun unbindUserArtist(poolId: Id, artistId: Long) {
        queries.deletePoolUserArtist(poolId.toBytes(), artistId)
    }

    private fun io.github.universalprogressions.nexus.sqlite.Pool.toModel(): Pool = Pool(
        id = id.toId(),
        title = title,
        kind = PoolKind.fromWireName(kind),
        authority = PoolAuthority.fromWireName(authority),
        createdAt = created_at,
        sidecarPath = sidecar_path,
    )
}
