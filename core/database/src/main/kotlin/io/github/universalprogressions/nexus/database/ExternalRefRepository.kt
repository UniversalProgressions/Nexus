package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.sqlite.NexusDb

/**
 * 一条来源记录。
 *
 * @param site 站点标识（`nhentai`、`danbooru`）。
 * @param post 站点内的帖子 id（字符串，因为不同站点格式不同）。
 * @param page 多页作品里的页码；单张图为 0。
 * @param payload 原始 JSON，保留以便以后重新解析而不必重新请求。
 */
data class ExternalRef(
    val site: String,
    val post: String,
    val page: Int,
    val assetId: Id,
    val url: String,
    val payload: String? = null,
    val createdAt: Long = 0L,
) {
    /** 唯一键。 */
    val key: Triple<String, String, Int> get() = Triple(site, post, page)
}

/**
 * 来源记录 —— 「这个 asset 来自哪里」。
 *
 * `(site, post, page)` 唯一：重复导入时**更新而不是新增**
 * （见 docs/spec/data-model.md §3）。
 */
class ExternalRefRepository(private val db: NexusDb) {

    private val queries get() = db.externalRefQueries

    fun count(): Long = queries.countExternalRefs().executeAsOne()

    fun find(site: String, post: String, page: Int): ExternalRef? =
        queries.selectExternalRef(site, post, page.toLong()).executeAsOneOrNull()?.let { row ->
            ExternalRef(
                site = row.site,
                post = row.post,
                page = row.page.toInt(),
                assetId = row.asset_id.toId(),
                url = row.url,
                payload = row.payload,
                createdAt = row.created_at,
            )
        }

    fun forAsset(assetId: Id): List<ExternalRef> =
        queries.selectExternalRefsForAsset(assetId.toBytes())
            .executeAsList()
            .map { row ->
                ExternalRef(
                    site = row.site,
                    post = row.post,
                    page = row.page.toInt(),
                    assetId = row.asset_id.toId(),
                    url = row.url,
                    payload = row.payload,
                    createdAt = row.created_at,
                )
            }

    /** 写一条来源。已存在则覆盖（REPLACE 安全：没有东西引用 external_ref）。 */
    fun upsert(ref: ExternalRef) {
        queries.upsertExternalRef(
            ref.site,
            ref.post,
            ref.page.toLong(),
            ref.assetId.toBytes(),
            ref.url,
            ref.payload,
            ref.createdAt,
        )
    }
}
