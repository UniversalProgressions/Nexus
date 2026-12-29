package io.github.universalprogressions.nexus.metadata

import io.github.universalprogressions.nexus.common.tag.TagCategory
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.gallerydl.DanbooruClient
import io.github.universalprogressions.nexus.gallerydl.DanbooruTag
import io.github.universalprogressions.nexus.gallerydl.DanbooruTagAlias
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.SourceTagMapping
import io.github.universalprogressions.nexus.model.SourceTagMappingStatus
import io.github.universalprogressions.nexus.model.Tag

/**
 * Danbooru 标签资料、alias 与来源原始标签映射。
 *
 * 所有在线数据都是可重建缓存；手工 tagging 不被这些刷新操作覆盖。标签改名时
 * 本地 id 不变，旧名写 alias，因此已有 tagging 引用保留。
 */
class TagSyncService(
    private val database: NexusDatabase,
    private val client: DanbooruClient,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    data class SourceMappingOutcome(
        val mapping: SourceTagMapping,
        val mappedTag: Tag?,
        val candidates: List<Tag>,
    )

    /** 刷新一个 canonical tag 的当前资料与外部 id。 */
    suspend fun refreshTag(
        name: String,
        siteRoot: String = DanbooruClient.DEFAULT_SITE_ROOT,
    ): Tag? {
        val remote = client.fetchTag(name, siteRoot) ?: return null
        return saveRemoteTag(remote)
    }

    /**
     * 收藏查询等保存的旧标签输入：先查本地当前名/active alias，再按需联网解析
     * tag alias。inactive alias 只记录为历史状态，不参与解析。
     */
    suspend fun resolveSavedQuery(
        input: String,
        siteRoot: String = DanbooruClient.DEFAULT_SITE_ROOT,
    ): Tag? {
        database.tags.resolve(input)?.let { return it }

        client.fetchTag(input, siteRoot)?.let { remote ->
            return saveRemoteTag(remote)
        }

        val aliases = client.fetchTagAliasesForAntecedent(input, siteRoot)
            .filter { it.antecedentName.equals(input, ignoreCase = true) }
        if (aliases.isEmpty()) return null

        val active = aliases.firstOrNull { it.status.equals("active", ignoreCase = true) }
        val targetName = (active ?: aliases.first()).consequentName
        val target = refreshTag(targetName, siteRoot) ?: return null
        aliases.forEach { alias ->
            database.tags.putAlias(
                alias = alias.antecedentName,
                tagId = target.id,
                status = alias.status.trim().lowercase().ifBlank { "active" },
                updatedAt = clock(),
            )
        }
        return if (active != null) target else null
    }

    /** 把某个 canonical tag 的 Danbooru alias 列表写入本地状态缓存。 */
    suspend fun refreshAliasesForTag(
        consequentName: String,
        siteRoot: String = DanbooruClient.DEFAULT_SITE_ROOT,
    ): List<DanbooruTagAlias> {
        val target = refreshTag(consequentName, siteRoot) ?: return emptyList()
        val aliases = client.fetchTagAliasesForConsequent(target.name, siteRoot)
        aliases.forEach { alias ->
            database.tags.putAlias(
                alias = alias.antecedentName,
                tagId = target.id,
                status = alias.status.trim().lowercase().ifBlank { "active" },
                updatedAt = clock(),
            )
        }
        return aliases
    }

    /**
     * 来源原始标签 → canonical 候选。查询缓存优先；每个原标签一个缓存槽。
     * 唯一候选才自动写入 mappedTag；多候选保留全部 candidate，供用户选择。
     */
    suspend fun mapSourceTag(
        site: String,
        rawName: String,
        force: Boolean = false,
        siteRoot: String = DanbooruClient.DEFAULT_SITE_ROOT,
    ): SourceMappingOutcome {
        require(site.isNotBlank() && rawName.isNotBlank())
        val existing = database.sourceTagMappings.find(site, rawName)
        if (!force && existing != null) {
            val mapped = existing.mappedTagId?.let(database.tags::findById)
            if (existing.status != SourceTagMappingStatus.Unique || mapped != null) {
                return existing.toOutcome(mapped)
            }
        }

        val normalizedRaw = IdFactory.normalizeTagName(rawName)
        val remoteCandidates = client.fetchWikiPagesByOtherName(rawName, siteRoot)
            .asSequence()
            .filter { page ->
                page.otherNames.any { IdFactory.normalizeTagName(it) == normalizedRaw }
            }
            .mapNotNull { it.tag }
            .distinctBy { it.id ?: "name:${IdFactory.normalizeTagName(it.name)}" }
            .toList()

        val localCandidates = remoteCandidates.map(::ensureCanonicalTag)
        val now = clock()
        val mapping = when (localCandidates.size) {
            0 -> SourceTagMapping(
                id = existing?.id ?: IdFactory.random(),
                site = site,
                rawName = rawName,
                status = SourceTagMappingStatus.Unmapped,
                fetchedAt = now,
            )
            1 -> SourceTagMapping(
                id = existing?.id ?: IdFactory.random(),
                site = site,
                rawName = rawName,
                status = SourceTagMappingStatus.Unique,
                mappedTagId = localCandidates.single().id,
                candidateTagIds = localCandidates.map { it.id },
                fetchedAt = now,
            )
            else -> SourceTagMapping(
                id = existing?.id ?: IdFactory.random(),
                site = site,
                rawName = rawName,
                status = SourceTagMappingStatus.Ambiguous,
                mappedTagId = null,
                candidateTagIds = localCandidates.map { it.id },
                fetchedAt = now,
            )
        }
        database.sourceTagMappings.save(mapping)
        return mapping.toOutcome(
            mapped = mapping.mappedTagId?.let(database.tags::findById),
            candidateTags = localCandidates,
        )
    }

    private fun saveRemoteTag(remote: DanbooruTag): Tag {
        val category = TagCategory.fromCode(remote.category)
            .takeIf { it != TagCategory.Unknown }
            ?: TagCategory.General
        return database.tags.upsertRemoteTag(
            name = remote.name,
            category = category.wireName,
            postCount = remote.postCount,
            isDeprecated = remote.isDeprecated,
            danbooruTagId = remote.id,
            now = clock(),
        )
    }

    private fun ensureCanonicalTag(remote: DanbooruTag): Tag {
        val existing = remote.id?.let(database.tags::findByDanbooruId)
            ?: database.tags.resolve(remote.name)
        if (existing != null) {
            if (existing.danbooruTagId == null && remote.id != null) {
                database.tags.setDanbooruTagId(existing.id, remote.id)
            }
            // Wiki 搜索结果可能不完整，不覆盖已有词的统计；只在本地缺失时新建。
            return database.tags.findById(existing.id) ?: existing
        }
        return saveRemoteTag(remote)
    }

    private fun SourceTagMapping.toOutcome(
        mapped: Tag?,
        candidateTags: List<Tag> = candidateTagIds.mapNotNull(database.tags::findById),
    ): SourceMappingOutcome = SourceMappingOutcome(
        mapping = this,
        mappedTag = mapped,
        candidates = candidateTags,
    )
}
