package io.github.universalprogressions.nexus.common

import java.io.File

/**
 * 路径/文件名的**自然排序** —— work 内顺序推导的唯一规则。
 *
 * 见 `docs/spec/storage-layout.md` §4.4 与 `docs/spec/importer.md` §2.5：
 * work 内的顺序由**文件名**推导，没有 `position` 字段，也没有 sidecar 里的 `order`。
 *
 * ## 为什么不能直接字符串排序
 *
 * 用户/站点给的文件名可能是 `1.jpg`、`2.jpg`、… 也可能是 `001.jpg`、
 * `page-10.jpg`。按字符串排，`10` 会排在 `2` 前面。
 *
 * ## 规则
 *
 * 取文件名里**第一段数字**做数值比较：
 *
 * - 都有数字 → 比数值；相等再比全名
 * - 只有一个有数字 → 有数字的在前
 * - 都没有 → 比名字
 *
 * 所以 `2.jpg` < `10.jpg` < `100.jpg`，而 `cover.jpg` 排在所有带编号的后面。
 *
 * ## 为什么放在 `core:common`
 *
 * 比较器要被两处用：
 * - `core:importer`（导入 / 整理时决定写入顺序）；
 * - `core:database`（读 work 成员时决定展示顺序）。
 *
 * 后者不能依赖前者（依赖方向是 importer → database），
 * 所以下沉到这里。**只有一份实现，规则不会漂移。**
 */
object NaturalOrder {

    /** 比较两个**文件名**（不含目录）。 */
    val ByName: Comparator<String> = Comparator { a, b ->
        val na = leadingNumber(a)
        val nb = leadingNumber(b)
        when {
            na != null && nb != null -> {
                val cmp = na.compareTo(nb)
                if (cmp != 0) cmp else a.compareTo(b)
            }

            na != null -> -1
            nb != null -> 1
            else -> a.compareTo(b)
        }
    }

    /**
     * 比较两个**完整路径**。
     *
     * 先在文件名上比（这是 work 成员的实际情况：同一目录内的文件）；
     * 文件名相同才比整条路径，保证全序稳定。
     */
    val ByPath: Comparator<String> = Comparator { a, b ->
        val byName = ByName.compare(nameOf(a), nameOf(b))
        if (byName != 0) byName else a.compareTo(b)
    }

    /** 比较两个 `File`。 */
    val ByFile: Comparator<File> = Comparator { a, b -> ByPath.compare(a.path, b.path) }

    /** 取路径的最后一段。不依赖 `File`，因为 Windows 与 Unix 的分隔符不同。 */
    private fun nameOf(path: String): String =
        path.substringAfterLast('/').substringAfterLast('\\')

    /** 取文件名里第一段数字。没有则返回 null。 */
    fun leadingNumber(name: String): Long? =
        Regex("""\d+""").find(name)?.value?.toLongOrNull()
}
