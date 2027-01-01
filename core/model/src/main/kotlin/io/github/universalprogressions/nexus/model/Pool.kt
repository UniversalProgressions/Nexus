package io.github.universalprogressions.nexus.model

/**
 * 有序的 Asset 集合。
 *
 * Pool 不拥有媒体文件；成员是 Asset。来源型 Pool 有来源层 sidecar，用户 Pool 的
 * 标题/成员/排序只存数据库和用户数据备份。同一个 Asset 可以属于多个 Pool。
 */
data class Pool(
    val id: Id,
    val title: String = "",
    val kind: PoolKind,
    val authority: PoolAuthority,
    val createdAt: Long = 0L,
    /** 来源型 Pool 的 sidecar 路径；用户 Pool 为 null。 */
    val sidecarPath: String? = null,
)

/** Pool 的语义类型；和来源/用户权威性是正交的两个维度。 */
enum class PoolKind(val wireName: String) {
    Gallery("gallery"),
    PixivIllust("pixiv_illust"),
    DanbooruPool("danbooru_pool"),
    LocalCollection("local_collection"),
    CustomCollection("custom_collection"),
    ;

    companion object {
        fun fromWireName(name: String): PoolKind =
            entries.firstOrNull { it.wireName == name }
                ?: throw IllegalArgumentException("unknown pool kind: $name")
    }
}

/** 来源型 Pool 的来源层只读；用户 Pool 完全由用户维护。 */
enum class PoolAuthority(val wireName: String) {
    Source("source"),
    User("user"),
    ;

    companion object {
        fun fromWireName(name: String): PoolAuthority =
            entries.firstOrNull { it.wireName == name }
                ?: throw IllegalArgumentException("unknown pool authority: $name")
    }
}

/** Pool 的一个有序成员；成员只引用 Asset，不保存 Work ID。 */
data class PoolMember(
    val poolId: Id,
    val position: Int,
    val assetId: Id,
)

/** 来源型 Pool 的一条来源 metadata。 */
data class PoolSourceRecord(
    val id: Id,
    val poolId: Id,
    val site: String,
    val sourceKind: String,
    val sourceId: String,
    val url: String? = null,
    val metadataJson: String? = null,
    val fetchedAt: Long? = null,
    val createdAt: Long = 0L,
)

/** 来源型 Pool 的原始来源标签。 */
data class PoolSourceTag(
    val id: Id,
    val poolSourceId: Id,
    val rawName: String,
    val rawCategory: String? = null,
    val translatedName: String? = null,
    val sourceTagId: String? = null,
    val mappedTagId: Id? = null,
)

/** 来源型 Pool 的用户层非标签补充。 */
data class PoolUserNote(
    val poolId: Id,
    val note: String = "",
    val displayTitle: String? = null,
)

/** Work 的用户层非标签补充。 */
data class WorkUserNote(
    val workId: Id,
    val note: String = "",
    val displayTitle: String? = null,
)

/** 用户对来源 Pool 自己的 artist 补充；不是成员 artists 聚合。 */
data class PoolUserArtist(
    val poolId: Id,
    val artistId: Long,
    val confirmed: Boolean = true,
    val createdAt: Long = 0L,
)

/** 来源型 Pool 自己的来源 artists；不是成员 artists 的聚合。 */
data class PoolSourceArtist(
    val poolId: Id,
    val artistId: Long,
    val origin: String,
    val confirmed: Boolean = true,
    val createdAt: Long = 0L,
)

/** 用户显式创建的 Work parent/child 边；来源派生的边在 work_edge。 */
data class UserWorkEdge(
    val parentId: Id,
    val childId: Id,
    val positionHint: Int = 0,
    val createdAt: Long = 0L,
)
