package io.github.universalprogressions.nexus.storage

/**
 * 遍历时要跳过什么。
 *
 * **只做物理层面的忽略** —— 这里没有任何业务知识：
 * 「`.json` 是旁车」「`.png` 是媒体」这类判定属于扫描编排层，不在这里。
 *
 * 接口按「目录」和「文件」分开，因为跳过目录意味着**整棵子树不展开**，
 * 这是性能上最重要的一档优化。
 */
interface IgnorePolicy {

    /** 是否跳过这个目录及其整棵子树。 */
    fun skipDirectory(name: String): Boolean

    /** 是否跳过这个文件。 */
    fun skipFile(name: String): Boolean

    companion object {
        /** 没有任何忽略规则，遍历一切。主要用于测试与「索引隐藏文件」的开关。 */
        val Everything: IgnorePolicy = object : IgnorePolicy {
            override fun skipDirectory(name: String) = false
            override fun skipFile(name: String) = false
        }
    }
}

/**
 * 默认忽略规则（docs/spec/core-storage.md §6）。
 *
 * @param ignoreHidden 跳过 `.` 开头的隐藏文件与目录。用户想索引隐藏文件时关掉它。
 * @param ignoreTemporary 跳过未完成的下载临时文件。
 * @param ignoreSystemJunk 跳过系统垃圾文件。
 */
class DefaultIgnorePolicy(
    private val ignoreHidden: Boolean = true,
    private val ignoreTemporary: Boolean = true,
    private val ignoreSystemJunk: Boolean = true,
) : IgnorePolicy {

    override fun skipDirectory(name: String): Boolean {
        // 硬编码：其他 App 的 data/obb 不可读且极慢，遍历会抛异常或卡死。
        if (name == "Android") return true
        if (ignoreHidden && name.startsWith('.')) return true
        return false
    }

    override fun skipFile(name: String): Boolean {
        if (ignoreHidden && name.startsWith('.')) return true

        if (ignoreTemporary && TEMPORARY_SUFFIXES.any { name.endsWith(it, ignoreCase = true) }) {
            return true
        }

        if (ignoreSystemJunk && name in SYSTEM_JUNK) return true

        return false
    }

    private companion object {
        val TEMPORARY_SUFFIXES = listOf(".part", ".tmp", ".crdownload", ".download")

        // .nomedia 会被 ignoreHidden 覆盖，但显式列出更清楚；
        // Thumbs.db / desktop.ini 常随库目录一起从 Windows 拷过来。
        val SYSTEM_JUNK = setOf(".nomedia", "Thumbs.db", "desktop.ini")
    }
}
