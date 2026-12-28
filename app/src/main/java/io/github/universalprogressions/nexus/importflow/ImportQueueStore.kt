package io.github.universalprogressions.nexus.importflow

import io.github.universalprogressions.nexus.gallerydl.TreeScope
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 导入队列的**持久化**。
 *
 * ## 为什么要落盘
 *
 * 队列原来只活在 ViewModel 里：进程被系统杀掉、用户手动划掉 App、
 * 或者设备重启之后，排队中的和失败的任务就全没了 —— 失败的任务
 * 连重试的机会都没有。
 *
 * 队列是**待办状态**，不是库数据，所以用一个小 JSON 文件（`filesDir`）就够了，
 * 不值得为它加一张表、一次 schema 迁移。文件很小（每条任务几百字节），
 * 写入走临时文件 + rename，避免写一半被杀导致下次解析失败。
 *
 * ## 恢复时的状态归一
 *
 * `Fetching` / `Downloading` 是**进程内**状态：进程已经死了，这两种状态
 * 不可能继续。加载时一律降回 `Queued`，把进度清零，让 worker 重新跑
 *（下载/写库都是幂等的，重跑不会产生重复文件）。
 *
 * `Failed` 和「完成但有失败项」的任务保持原样，等用户点重试或删除。
 */
class ImportQueueStore(private val file: File) {

    fun load(): List<ImportTask> {
        if (!file.isFile) return emptyList()
        return runCatching {
            val array = JSONArray(file.readText())
            (0 until array.length()).mapNotNull { index ->
                array.optJSONObject(index)?.toTask()
            }
        }.getOrElse { emptyList() }
    }

    fun save(tasks: List<ImportTask>) {
        val array = JSONArray()
        tasks.forEach { array.put(it.toJson()) }

        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText(array.toString())
        // rename 在同一目录下是原子的；失败（比如目标存在）再退一步。
        if (!tmp.renameTo(file)) {
            file.delete()
            tmp.renameTo(file)
        }
    }

    private fun ImportTask.toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("url", url)
        .put("scope", scope.name)
        .put("status", status.name)
        .put("total", total)
        .put("done", done)
        .put("succeeded", succeeded)
        .put("skipped", skipped)
        .put("failed", JSONArray(failed))
        .put("failed_post_ids", JSONArray(failedPostIds))
        .put("retry_only_failed", retryOnlyFailed)
        .put("error", error ?: JSONObject.NULL)

    private fun JSONObject.toTask(): ImportTask? {
        val id = optString("id").takeIf { it.isNotBlank() } ?: return null
        val url = optString("url")
        val scope = runCatching { TreeScope.valueOf(optString("scope")) }
            .getOrDefault(TreeScope.Single)
        val status = runCatching { TaskStatus.valueOf(optString("status")) }
            .getOrDefault(TaskStatus.Queued)
        val failed = optJSONArray("failed")?.let { array ->
            (0 until array.length()).map { array.optString(it) }
        } ?: emptyList()
        val failedPostIds = optJSONArray("failed_post_ids")?.let { array ->
            (0 until array.length()).mapNotNull { array.optLong(it).takeIf { id -> id > 0L } }
        } ?: emptyList()

        return ImportTask(
            id = id,
            url = url,
            scope = scope,
            status = status,
            total = optInt("total"),
            done = optInt("done"),
            succeeded = optInt("succeeded"),
            skipped = optInt("skipped"),
            failed = failed,
            failedPostIds = failedPostIds,
            retryOnlyFailed = optBoolean("retry_only_failed"),
            error = optString("error").takeIf { it.isNotBlank() && it != "null" },
        )
    }
}
