package io.github.universalprogressions.nexus.metadata

import io.github.universalprogressions.nexus.common.tag.TagCategory
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.model.DanbooruArtist

/**
 * 用已有 Danbooru 作品的 artist 标签回填 `work_artist`。
 *
 * - 只处理 Danbooru 来源的 Work；标签来自已审核的 canonical tagging；
 * - tag 名先在本地作者资料缓存中按规范名精确匹配，缺失时查
 *   `/artists.json?search[name=...]`；只接受唯一精确名称，不做模糊猜测；
 * - 一个作品有多个 artist 标签时全部绑定（多 artist / 组合账号不合并）；
 * - 已存在的关联不覆盖 origin/confirmed，因此 `manual` 等用户确认关系保留；
 * - 返回 unresolved / ambiguous，供作者中心提示用户手动处理。
 */
class ArtistBackfillService(
    private val database: NexusDatabase,
    private val client: DanbooruClient,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    data class Report(
        val scannedWorks: Int,
        val artistTagLinks: Int,
        val bound: Int,
        val alreadyLinked: Int,
        val unresolvedNames: List<String>,
        val ambiguousNames: List<String>,
    )

    suspend fun backfill(
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Report {
        val works = database.works.summaries().filter { work ->
            work.source?.site == "danbooru" || work.sources.any { it.site == "danbooru" }
        }
        val existingByName = database.artists.all()
            .groupBy { artistKey(it.name) }
            .mapValues { (_, artists) -> artists.map { it.id } }
        val resolved = mutableMapOf<String, Long?>()
        val unresolved = linkedSetOf<String>()
        val ambiguous = linkedSetOf<String>()
        var tagLinks = 0
        var bound = 0
        var already = 0

        works.forEachIndexed { index, work ->
            val artistTags = database.works.tags(work.id)
                .filter { (_, category) -> category == TagCategory.Artist }
            for ((tagName, _) in artistTags) {
                tagLinks++
                val key = artistKey(tagName)
                if (!resolved.containsKey(key)) {
                    val local = existingByName[key].orEmpty()
                    resolved[key] = when {
                        local.size > 1 -> {
                            ambiguous += tagName
                            null
                        }

                        local.size == 1 -> local.single()

                        else -> {
                            val exact = client.searchArtistsByName(tagName)
                                .filter { artistKey(it.name) == key }
                            when (exact.size) {
                                0 -> {
                                    unresolved += tagName
                                    null
                                }

                                1 -> {
                                    val profile = exact.single()
                                    database.artists.save(
                                        DanbooruArtist(
                                            id = profile.id,
                                            name = profile.name,
                                            otherNames = profile.otherNames,
                                            groupName = profile.groupName,
                                            isDeleted = profile.isDeleted,
                                            isBanned = profile.isBanned,
                                            fetchedAt = clock(),
                                        ),
                                    )
                                    profile.id
                                }

                                else -> {
                                    ambiguous += tagName
                                    null
                                }
                            }
                        }
                    }
                }
                val artistId = resolved[key]
                if (artistId == null) {
                    continue
                }
                if (database.artists.findWorkArtist(work.id, artistId) != null) {
                    already++
                } else {
                    database.artists.bindWorkArtist(
                        workId = work.id,
                        artistId = artistId,
                        origin = ORIGIN,
                        confirmed = true,
                        createdAt = clock(),
                    )
                    bound++
                }
            }
            onProgress(index + 1, works.size)
        }
        return Report(
            scannedWorks = works.size,
            artistTagLinks = tagLinks,
            bound = bound,
            alreadyLinked = already,
            unresolvedNames = unresolved.sorted(),
            ambiguousNames = ambiguous.sorted(),
        )
    }

    private fun artistKey(name: String): String =
        name.trim().lowercase().replace(' ', '_')

    private companion object {
        const val ORIGIN = "danbooru_tag"
    }
}
