package io.github.universalprogressions.nexus.common.tag

/**
 * Danbooru 的标签分类。
 *
 * 数值与 Danbooru CSV 导出的第二列一致（`category`）：
 * 0 = general，1 = artist，3 = copyright，4 = character，5 = meta。
 * 注意 **2 被跳过** —— 那是 Danbooru 早已废弃的「style」分类，
 * 但历史数据里仍可能出现，所以解析时对未知值要能容错。
 *
 * 见 docs/spec/tagging.md。
 */
enum class TagCategory(val code: Int, val wireName: String) {
    General(0, "general"),
    Artist(1, "artist"),
    Copyright(3, "copyright"),
    Character(4, "character"),
    Meta(5, "meta"),

    /** 未知/新增分类。解析时不丢弃，保留原始码以便以后识别。 */
    Unknown(-1, "unknown");

    companion object {
        fun fromCode(code: Int): TagCategory =
            entries.firstOrNull { it.code == code } ?: Unknown

        fun fromWireName(name: String): TagCategory =
            entries.firstOrNull { it.wireName == name } ?: Unknown

        /** 未知分类不能是 [Unknown]。 */
        fun isKnown(category: TagCategory): Boolean = category != Unknown
    }
}
