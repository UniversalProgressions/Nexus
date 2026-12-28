package io.github.universalprogressions.nexus.favorites

import org.json.JSONArray
import java.io.File

/**
 * 待执行的收藏同步队列（只存 favorite UUID）。
 *
 * 它只是“进程被杀后还要重跑什么”的待办，不是库数据：
 * 已经下载完成的文件由 `postImporter.hasLocalContent` 去重，游标由
 * `meta.json` 决定；重跑天然幂等。
 */
class FavoriteSyncQueueStore(private val file: File) {

    fun load(): List<String> {
        if (!file.isFile) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText())
            (0 until array.length()).mapNotNull { index ->
                array.optString(index).takeIf { it.isNotBlank() }
            }.distinct()
        }.getOrElse { emptyList() }
    }

    fun save(ids: List<String>) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(JSONArray(ids.distinct()).toString())
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }
}
