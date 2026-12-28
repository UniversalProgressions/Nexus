package io.github.universalprogressions.nexus.model

/**
 * 有边界的作品。
 *
 * 可以是单张图、一组并列图、多页漫画、一个系列。
 *
 * 默认单父，不设「主作品」（data-model.md §2）。
 *
 * 文件能不能由 Nexus 删除，不再由 Work 上有哪个人工维护的「归属」决定，
 * 而是由每个 [AssetLocation.kind] 回答（见 [LocationKind.allowsFileDeletion]）。
 * 这里只保留 [WorkLayout]：它回答「这个 work 的文件在磁盘上怎么摆」。
 *
 * @param source 来源信息。手动登记的 work 为 `null`。
 * @param layout 形态：文件在磁盘上怎么摆。
 * @param folderPath 工作目录；仅 [WorkLayout] 为目录类时有值。
 * @param sidecarPath sidecar 文件路径；平铺形态靠它定位这个 Work 的文件。
 */
data class Work(
    val id: Id,
    val title: String,
    val kind: WorkKind = WorkKind.Standalone,
    val createdAt: Long = 0L,
    val source: WorkSource? = null,
    val layout: WorkLayout = WorkLayout.Flat,
    val folderPath: String? = null,
    val sidecarPath: String? = null,
)

/**
 * 一个 Work 的来源。
 *
 * @param site 站点标识（`nhentai` / `danbooru` / `pixiv`）。
 * @param post 站点内的帖子/作品 id。
 */
data class WorkSource(
    val site: String,
    val post: String,
) {
    /** 可读的展示文本，如 `nhentai · 691431`。 */
    val label: String get() = "$site · $post"
}

/**
 * Work 在磁盘上的**形态** —— 文件怎么摆。
 *
 * 决定「删除时删哪些路径」，但不决定能不能删 —— 后者由
 * [LocationKind.allowsFileDeletion] 决定。
 *
 * 对应 `docs/spec/storage-layout.md` §3.3 的分流规则：
 * 多文件 work → 独占目录；单文件 work → 与同级文件平铺。
 */
enum class WorkLayout(val wireName: String) {

    /**
     * 平铺：所有成员文件直接放在父目录里，work 本身不占子目录。
     *
     * 适用：单文件的插画、Danbooru 单图帖子。
     * 删除时只删这些文件与它们的 sidecar，**父目录保留** ——
     * 目录里还有别的作品的图。
     */
    Flat("flat"),

    /**
     * 独占一个目录：`{父目录}/{work_id}/`。
     *
     * 适用：多页漫画、多图帖子、pool。
     * 删除时：**整个目录**都是这个 Work 的。
     * 目录里如果混了别的文件，拒绝删除并提示用户。
     */
    Folder("folder"),
    ;

    /** 删除时是否连目录一起删（还需 [LocationKind.allowsFileDeletion]）。 */
    val deletesFolder: Boolean get() = this == Folder

    /** 成员文件是否在一个独立子目录里。 */
    val isFolder: Boolean get() = this == Folder

    companion object {
        fun fromWireName(name: String): WorkLayout =
            entries.firstOrNull { it.wireName == name } ?: Flat
    }
}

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
