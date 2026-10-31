package io.github.universalprogressions.nexus.model

/**
 * 有边界的作品。
 *
 * 可以是单张图、一组并列图、多页漫画、一个系列。**work 不是目录**，
 * 它是用户/导入器认定的一组 asset（见 spec/works.md）。
 *
 * 默认单父，不设「主作品」（data-model.md §2）。
 */
data class Work(
    val id: Id,
    val title: String,
    val kind: WorkKind = WorkKind.Standalone,
    val createdAt: Long = 0L,
)

/** 作品类型。描述成员之间的关系，不是强约束。 */
enum class WorkKind(val wireName: String) {
    /** 单件：一个 asset 就是一个作品。 */
    Standalone("standalone"),

    /** 并列：多个 asset 地位相同（例如同一张图的多种版本）。 */
    Parallel("parallel"),

    /** 顺序：多页漫画、连载，成员有先后。 */
    Sequence("sequence"),

    /** 容器：一个系列/合集，成员本身可能是作品。 */
    Series("series"),
    ;

    companion object {
        fun fromWireName(name: String): WorkKind =
            entries.firstOrNull { it.wireName == name } ?: Standalone
    }
}

/**
 * asset 在 work 中的角色。
 *
 * 同一个 asset 可以在同一个 work 里担任**多个** role
 * （复合主键 `(work_id, asset_id, role)`）。
 */
enum class WorkAssetRole(val wireName: String) {
    Page("page"),
    Cover("cover"),
    Thumbnail("thumbnail"),
    Variant("variant"),
    Attachment("attachment"),
    ;

    companion object {
        fun fromWireName(name: String): WorkAssetRole =
            entries.firstOrNull { it.wireName == name } ?: Page
    }
}

/** work 之间的父子边。构成 DAG（可以有多个父）。 */
data class WorkEdge(
    val parentId: Id,
    val childId: Id,
    /**
     * 排序提示。**不是**权威顺序 —— 排序默认按文件名/mtime 推导
     * （data-model.md §5）。这里只用于「用户显式调整过」的场合。
     */
    val positionHint: Int = 0,
)

/**
 * 策展集合。
 *
 * 与 work 的区别：collection **不定义作品边界**，可以随意装 asset 和 work 的混合。
 */
data class Collection(
    val id: Id,
    val name: String,
    val coverAssetId: Id? = null,
    val createdAt: Long = 0L,
)

/** collection 的成员，可以是 asset 或 work。 */
data class CollectionMember(
    val collectionId: Id,
    val memberKind: CollectionMemberKind,
    val memberId: Id,
    val addedAt: Long = 0L,
)

enum class CollectionMemberKind(val wireName: String) {
    Asset("asset"),
    Work("work"),
    ;

    companion object {
        fun fromWireName(name: String): CollectionMemberKind =
            entries.firstOrNull { it.wireName == name }
                ?: throw IllegalArgumentException("unknown collection member kind: $name")
    }
}
