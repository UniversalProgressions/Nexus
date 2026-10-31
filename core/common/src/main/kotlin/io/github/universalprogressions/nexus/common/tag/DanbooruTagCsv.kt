package io.github.universalprogressions.nexus.common.tag

import java.io.BufferedReader

/**
 * Danbooru 官方 tag 导出 CSV 的流式解析器。
 *
 * ## 文件格式
 *
 * 无表头，每行 4 列：
 *
 * ```
 * 1girl,0,8570570,"sole_female,1girls"
 * ^     ^ ^        ^
 * 名称  分类 帖子数  别名（逗号分隔，用双引号包裹；可能为空）
 * ```
 *
 * - 第 2 列是 [TagCategory.code]；
 * - 第 3 列是引用数，用于排序和补全建议；
 * - 第 4 列是别名，**只有约 4% 的行有**。
 *
 * ## 引号不只在第 4 列
 *
 * 真实数据里 **第一列也可能带引号**：tag 名本身含双引号时，整行按
 * RFC 4180 用 `""` 转义。例如：
 *
 * ```
 * "don't_say_""lazy""",3,1104,don't_say_lazy
 * ```
 *
 * 所以这里正经做一个字段扫描器，而不是「切前三列 + 剥第四列引号」。
 * 早期实现就是后者，结果 12.7 万行里漏了 15 行——见 [splitCsvLine]。
 *
 * ## 为什么流式
 *
 * 完整文件约 3.4 MB / 12.7 万行。全部读进内存再解析会峰值占用几十 MB，
 * 在低端机上不可接受。这里逐条产出，内存占用恒定。实测解析约 100 ms。
 *
 * ## 容错
 *
 * **跳过坏行而不是抛异常** —— 这是可重建的参考数据，
 * 一行格式错误不该让整个导入失败。坏行通过 [onSkip] 回调上报，不静默丢弃。
 */
class DanbooruTagCsv(
    private val onSkip: (lineNumber: Int, line: String, reason: String) -> Unit = { _, _, _ -> },
) {

    /**
     * 逐条解析。
     *
     * 本方法**不关闭** [reader] —— 流的所有权在调用方。
     */
    fun parse(reader: BufferedReader): Sequence<DanbooruTag> = sequence {
        var lineNumber = 0
        while (true) {
            val line = reader.readLine() ?: break
            lineNumber++

            if (line.isBlank()) continue

            val parsed = parseLine(line)
            if (parsed == null) {
                onSkip(lineNumber, line, "malformed row")
                continue
            }
            yield(parsed)
        }
    }

    /** 解析单行。格式非法时返回 `null`。 */
    internal fun parseLine(line: String): DanbooruTag? {
        val fields = splitCsvLine(line)
        if (fields.size < 3) return null

        val name = fields[0].trim()
        if (name.isEmpty()) return null

        val categoryCode = fields[1].trim().toIntOrNull() ?: return null
        val category = TagCategory.fromCode(categoryCode)
        val postCount = fields[2].trim().toLongOrNull() ?: 0L

        val aliases = if (fields.size >= 4) {
            fields[3].split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() && it != name }
                .distinct()
        } else {
            emptyList()
        }

        return DanbooruTag(
            name = name,
            category = category,
            postCount = postCount,
            aliases = aliases,
        )
    }

    /**
     * 把一行切成字段，支持 RFC 4180 的引号转义。
     *
     * 规则：
     * - 字段以 `"` 开头 → 读进引号模式，其中 `""` 还原为一个 `"`；
     * - 引号模式下的逗号属于字段内容，不是分隔符；
     * - 引号没闭合时宽容地吃到行尾 —— 多保留一行比少一行好。
     */
    private fun splitCsvLine(line: String): List<String> {
        val fields = ArrayList<String>(4)
        val current = StringBuilder()
        var i = 0
        var inQuotes = false

        while (i < line.length) {
            val c = line[i]
            when {
                c == '"' && !inQuotes -> {
                    inQuotes = true
                    i++
                }

                c == '"' && inQuotes -> {
                    // 可能是 `""` 转义，也可能是闭合引号
                    if (line.getOrNull(i + 1) == '"') {
                        current.append('"')
                        i += 2
                    } else {
                        inQuotes = false
                        i++
                    }
                }

                c == ',' && !inQuotes -> {
                    fields.add(current.toString())
                    current.clear()
                    i++
                }

                else -> {
                    current.append(c)
                    i++
                }
            }
        }
        fields.add(current.toString())
        return fields
    }
}
