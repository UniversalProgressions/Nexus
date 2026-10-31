package io.github.universalprogressions.nexus.model

import io.github.universalprogressions.nexus.common.tag.DanbooruTag

/**
 * 把 CSV 解析产物（[DanbooruTag]）转换成 DB 实体（[Tag]）。
 *
 * 这是「词表条目」与「词表实体」两个概念的**唯一转换点**
 * （见 docs/spec/tag-vocabulary.md §5）。
 *
 * ## 为什么单独抽出来
 *
 * - 转换规则是纯函数，可以 JVM 单测；
 * - 导入器（`core:database`）只负责事务与 upsert，不掺业务规则；
 * - 规范化、ID 生成、别名清洗的规则集中在一处，改的时候只有一处要看。
 */
object TagVocabularyImport {

    /** 转换结果：实体本身 + 它拥有的别名。 */
    data class Imported(
        val tag: Tag,
        val aliases: List<String>,
    )

    /**
     * 把一条 CSV 记录转换成实体。
     *
     * 注意 **ID 由 [name] 确定性生成**，不是随机 —— 重建后同一 tag 得到同一 ID。
     */
    fun from(danbooruTag: DanbooruTag): Imported {
        val normalizedName = IdFactory.normalizeTagName(danbooruTag.name)

        val normalizedAliases = danbooruTag.aliases
            .map(::normalizeAlias)
            .filter { it.isNotEmpty() && it != normalizedName }
            .distinct()

        return Imported(
            tag = Tag(
                id = IdFactory.forTagName(danbooruTag.name),
                name = normalizedName,
                category = danbooruTag.category,
                postCount = danbooruTag.postCount,
                isDeprecated = false,
            ),
            aliases = normalizedAliases,
        )
    }

    /**
     * 别名规范化。
     *
     * 比 tag 名宽松一点：Danbooru 的别名里有 `/lh`、`:}`、`:)` 这类
     * 非单词字符（见真实数据），**不能**把它们当空格剔除，
     * 否则 `:}` 和 `:)` 会变成空串。
     *
     * 所以这里只做：trim + 小写化重复空白。
     */
    private fun normalizeAlias(raw: String): String =
        raw.trim().lowercase().replace(Regex("\\s+"), " ")
}
