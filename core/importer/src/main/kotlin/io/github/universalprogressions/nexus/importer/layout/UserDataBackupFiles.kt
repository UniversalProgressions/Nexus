package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.database.NexusDatabase
import java.io.File
import java.time.Instant

/**
 * 用户数据备份的磁盘读写。
 *
 * 备份写入 `Nexus/backups/user-data-<UTC>.json`，与收藏备份放在同一目录；
 * 只包含用户可变层。恢复前先完整 decode/校验，损坏或未知格式不会触碰数据库。
 */
class UserDataBackupFiles(
    private val database: NexusDatabase,
    private val libraryRoot: File,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    data class ExportResult(
        val file: File,
        val backup: UserDataBackupV1,
    )

    fun backupDir(): File = File(libraryRoot, BACKUP_DIR)

    /** 按文件名倒序列出用户数据备份；不读取文件内容。 */
    fun list(): List<File> = backupDir().listFiles()
        ?.asSequence()
        ?.filter {
            it.isFile &&
                it.name.startsWith("user-data-") &&
                it.name.endsWith(".json")
        }
        ?.sortedByDescending { it.name }
        ?.toList()
        .orEmpty()

    fun export(now: Long = clock()): ExportResult {
        val dir = backupDir()
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IllegalArgumentException("无法创建备份目录 ${dir.absolutePath}")
        }
        val backup = UserDataBackupExporter(database).export(now)
        val stamp = Instant.ofEpochMilli(now).toString()
            .replace(":", "")
            .replace("-", "")
        var file = File(dir, "user-data-$stamp.json")
        var suffix = 2
        while (file.exists()) {
            file = File(dir, "user-data-$stamp-${suffix++}.json")
        }
        val temporary = File(dir, file.name + ".part")
        try {
            temporary.writeText(UserDataBackupV1.encode(backup), Charsets.UTF_8)
            if (!temporary.renameTo(file)) {
                val text = temporary.readText(Charsets.UTF_8)
                temporary.delete()
                file.writeText(text, Charsets.UTF_8)
            }
        } catch (error: Throwable) {
            temporary.delete()
            throw error
        }
        return ExportResult(file = file, backup = backup)
    }

    /** 解析并校验格式/schema；失败抛异常且不写库。 */
    fun read(file: File): UserDataBackupV1 {
        val text = try {
            file.readText(Charsets.UTF_8)
        } catch (error: Exception) {
            throw IllegalArgumentException("无法读取备份文件：${file.name}", error)
        }
        return UserDataBackupV1.decodeOrNull(text)
            ?: throw IllegalArgumentException("不是有效的 Nexus 用户数据备份，或 schema 不受支持")
    }

    fun restore(
        file: File,
        now: Long = clock(),
    ): UserDataRestoreService.Report {
        val backup = read(file)
        return UserDataRestoreService(database).restore(backup, now)
    }

    private companion object {
        const val BACKUP_DIR = "backups"
    }
}
