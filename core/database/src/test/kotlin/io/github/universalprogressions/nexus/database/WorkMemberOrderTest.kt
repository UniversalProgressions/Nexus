package io.github.universalprogressions.nexus.database

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.Ownership
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkAssetRole
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkLayout
import io.github.universalprogressions.nexus.sqlite.NexusDb
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.security.MessageDigest
import java.util.Properties

/**
 * work 成员的**展示顺序** —— `docs/spec/storage-layout.md` §4.4。
 *
 * ## 这个测试是为了一个真实 bug 而写的
 *
 * 原本 `selectWorkMembers` 是 `ORDER BY wa.role, wa.asset_id`。
 * `asset_id` 是**随机 UUID**，于是详情页的页序完全是随机的 ——
 * 用户导入一本漫画，图片顺序乱套。
 *
 * 导入和整理时其实都按文件名排过序，但那只影响**写入顺序**；
 * 读出来时又按 UUID 排了一遍，前面的功夫全白费。
 *
 * ## 规则
 *
 * 页序由**文件名**推导：`2.jpg` < `10.jpg` < `100.jpg`。
 * SQL 只能按 path 粗排（`10.jpg` 会跑到 `2.jpg` 前面），
 * 所以 `WorkRepository.members()` 里再用自然排序精排一次。
 */
class WorkMemberOrderTest {

    private lateinit var database: NexusDatabase

    @Before
    fun setUp() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        database = NexusDatabase(driver)
    }

    @Test
    fun `members are ordered by natural file name not by random asset id`() {
        val workId = newWork("/lib/nhentai/1")

        // 故意乱序插入，且让「字典序」与「自然序」不一致：
        // 字符串排序下 10.jpg < 2.jpg，而自然排序要求 2.jpg 在前。
        listOf("10.jpg", "2.jpg", "1.jpg", "100.jpg", "3.jpg").shuffled().forEach { name ->
            addMember(workId, "/lib/nhentai/1/$name", name)
        }

        assertEquals(
            listOf("1.jpg", "2.jpg", "3.jpg", "10.jpg", "100.jpg"),
            memberNames(workId),
        )
    }

    @Test
    fun `zero padded names keep their order`() {
        val workId = newWork("/lib/nhentai/2")
        listOf("003.jpg", "001.jpg", "010.jpg", "002.jpg").forEach { name ->
            addMember(workId, "/lib/nhentai/2/$name", name)
        }

        assertEquals(
            listOf("001.jpg", "002.jpg", "003.jpg", "010.jpg"),
            memberNames(workId),
        )
    }

    @Test
    fun `names with a prefix number sort by that number`() {
        val workId = newWork("/lib/nhentai/3")
        listOf("page-12.jpg", "page-2.jpg", "page-1.jpg").forEach { name ->
            addMember(workId, "/lib/nhentai/3/$name", name)
        }

        assertEquals(
            listOf("page-1.jpg", "page-2.jpg", "page-12.jpg"),
            memberNames(workId),
        )
    }

    @Test
    fun `files without numbers sort after numbered ones`() {
        val workId = newWork("/lib/nhentai/4")
        listOf("cover.jpg", "2.jpg", "1.jpg").forEach { name ->
            addMember(workId, "/lib/nhentai/4/$name", name)
        }

        assertEquals(listOf("1.jpg", "2.jpg", "cover.jpg"), memberNames(workId))
    }

    @Test
    fun `roles stay grouped regardless of file name`() {
        val workId = newWork("/lib/nhentai/5")
        // cover 的文件名编号最小，但它必须排在所有 page 之后
        addMember(workId, "/lib/nhentai/5/0-cover.jpg", "0-cover.jpg", WorkAssetRole.Cover)
        addMember(workId, "/lib/nhentai/5/1.jpg", "1.jpg")
        addMember(workId, "/lib/nhentai/5/2.jpg", "2.jpg")

        val members = database.works.members(workId)
        assertEquals(WorkAssetRole.Page, members.first().role)
        assertEquals(WorkAssetRole.Cover, members.last().role)
    }

    // ------------------------------------------------------------ helpers

    private fun memberNames(workId: io.github.universalprogressions.nexus.model.Id): List<String> =
        database.works.members(workId).map { it.path!!.substringAfterLast('/') }

    private fun newWork(folder: String): io.github.universalprogressions.nexus.model.Id {
        val id = IdFactory.random()
        database.works.insert(
            Work(
                id = id,
                title = "comic",
                kind = WorkKind.Sequence,
                createdAt = 1L,
                ownership = Ownership.Managed,
                layout = WorkLayout.Folder,
                folderPath = folder,
            ),
        )
        return id
    }

    private fun addMember(
        workId: io.github.universalprogressions.nexus.model.Id,
        path: String,
        seed: String,
        role: WorkAssetRole = WorkAssetRole.Page,
    ) {
        val assetId = IdFactory.random()
        // hash 只需唯一，内容无关紧要
        val hash = ContentHash(MessageDigest.getInstance("SHA-256").digest(seed.toByteArray()))
        database.assets.insert(
            Asset(id = assetId, contentHash = hash, indexedAt = 1L, byteSize = 3),
        )
        database.assets.insertLocation(
            AssetLocation(
                id = IdFactory.random(),
                assetId = assetId,
                deviceId = "test",
                path = path,
                rootId = "test",
                size = 3,
                mtimeSeconds = 1L,
                kind = LocationKind.Managed,
                isPrimary = true,
                isMissing = false,
            ),
        )
        database.works.addAsset(workId, assetId, role)
    }
}
