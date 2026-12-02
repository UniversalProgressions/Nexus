package io.github.universalprogressions.nexus.importer

import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Id
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 删掉一个 work 里的**单张图片**。
 *
 * ## 为什么单独一个类
 *
 * [WorkDeleter] 处理的是「整个作品」——它按归属和形态决定删不删文件、删不删目录。
 * 这里要回答的是另一个问题：**从一本多页作品里摘掉一页**。
 * 两者共享的只有"删文件"这一个动作，判定逻辑完全不同，塞在一起会更难读。
 *
 * 典型用途：汉化组塞进去的广告页、扫图里的多余封面。
 *
 * ## 三条硬规矩
 *
 * 1. **最后一张不能删**。删了作品就空了，那种情况应该删整个作品
 *    （用户能先看到"会删什么"）。所以这里直接拒绝。
 * 2. **共享内容不删文件**。同一个 sha256 可能被多个 work 引用
 *    （danbooru 的重复帖、同一张图放在两本里）。只有确认没有别的 work
 *    引用它时，才动磁盘和 asset 行。
 * 3. **先删文件，再删 DB**。和 [WorkDeleter] 同样的理由：反过来最坏会留下
 *    "DB 里没有、磁盘上有"的孤儿，用户看不到任何线索。
 */
class WorkMemberDeleter(
    private val database: NexusDatabase,
) {

    /** 删除结果。 */
    data class Result(
        val deleted: Boolean,
        /** 拒绝或失败的原因；成功时为 null。 */
        val reason: String? = null,
        /** 真的从磁盘删掉了文件。 */
        val fileDeleted: Boolean = false,
    )

    /**
     * 从 [workId] 里删掉 [assetId] 这一页。
     *
     * @return 拒绝时 [Result.deleted] 为 false，[Result.reason] 说明原因。
     */
    suspend fun delete(workId: Id, assetId: Id): Result = withContext(Dispatchers.IO) {
        val members = database.works.members(workId)
        if (members.isEmpty()) {
            return@withContext Result(false, "这个作品没有成员")
        }
        if (members.size <= 1) {
            return@withContext Result(
                false,
                "这是最后一张。想清掉它请直接删除整个作品。",
            )
        }

        val member = members.firstOrNull { it.assetId == assetId }
            ?: return@withContext Result(false, "这个作品里找不到这一页")

        // 有没有别的 work 也在用这份内容？
        val sharedBy = database.works.worksContaining(assetId).count { it != workId }
        val exclusive = sharedBy == 0

        val file = member.path?.let(::File)
        var fileDeleted = false

        if (exclusive && file != null && file.isFile) {
            fileDeleted = file.delete()
            if (!fileDeleted) {
                return@withContext Result(false, "无法删除文件：${file.absolutePath}")
            }
        }

        database.inTransaction {
            database.works.removeAsset(workId, assetId)
            if (exclusive) {
                database.assets.locationsOf(assetId).forEach { location ->
                    database.assets.deleteLocation(location.id)
                }
                database.assets.delete(assetId)
            }
        }

        Result(deleted = true, fileDeleted = fileDeleted)
    }
}
