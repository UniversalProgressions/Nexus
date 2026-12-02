package io.github.universalprogressions.nexus.importer

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.Ownership
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkLayout
import io.github.universalprogressions.nexus.sqlite.NexusDb
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.Properties

/**
 * 删作品里的**单张图片**。
 *
 * 三条规矩各一个用例：
 * 1. 多页作品可以删掉其中一页（文件和 DB 都清）
 * 2. 最后一张不能删（应该去删整个作品）
 * 3. 共享内容只摘关系，**不动文件**
 */
class WorkMemberDeleterTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var database: NexusDatabase
    private lateinit var deleter: WorkMemberDeleter

    private fun setUpDatabase() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        database = NexusDatabase(driver)
        deleter = WorkMemberDeleter(database)
    }

    @Test
    fun `deletes one page of a multi-page work`() = runTest {
        setUpDatabase()

        val dir = tmp.newFolder("nhentai", "1")
        val keep = file(dir, "01.jpg", "page one")
        val drop = file(dir, "02.jpg", "page two")

        val workId = insertWork(Ownership.Managed, listOf(keep, drop))
        val dropAsset = assetIdOf(workId, drop)

        val result = deleter.delete(workId, dropAsset)

        assertTrue("应该删成功：${result.reason}", result.deleted)
        assertTrue(result.fileDeleted)
        assertFalse("文件要从磁盘上消失", drop.exists())
        assertTrue("别的页必须留着", keep.exists())

        val members = database.works.members(workId)
        assertEquals(1, members.size)
        assertEquals(keep.absolutePath, members.single().path)

        // asset 行也该清掉（没有别的 work 引用它）
        assertEquals(null, database.assets.findById(dropAsset))
    }

    @Test
    fun `refuses to delete the last page`() = runTest {
        setUpDatabase()

        val dir = tmp.newFolder("nhentai", "2")
        val only = file(dir, "01.jpg", "page one")
        val workId = insertWork(Ownership.Managed, listOf(only))
        val assetId = assetIdOf(workId, only)

        val result = deleter.delete(workId, assetId)

        assertFalse(result.deleted)
        assertTrue("要说清为什么：${result.reason}", result.reason!!.contains("最后一张"))
        assertTrue("文件不能动", only.exists())
        assertEquals(1, database.works.members(workId).size)
    }

    @Test
    fun `shared content only loses the link, not the file`() = runTest {
        setUpDatabase()

        val dir = tmp.newFolder("shared")
        val shared = file(dir, "same.jpg", "same bytes")

        // 两个 work 用同一个 asset（同一份内容被两本引用）
        val workA = insertWork(Ownership.Managed, listOf(shared))
        val workB = insertWork(Ownership.Managed, listOf(shared), reuseAssetOf = workA)
        // 再给 A 补一页，这样删 A 里的共享页不会踩到"最后一张"
        val extra = file(dir, "extra.jpg", "different")
        attachFile(workA, extra)

        val sharedAsset = assetIdOf(workA, shared)
        val result = deleter.delete(workA, sharedAsset)

        assertTrue("应该摘掉关系：${result.reason}", result.deleted)
        assertFalse("共享文件不能删", result.fileDeleted)
        assertTrue("磁盘上的共享文件必须还在", shared.exists())
        assertEquals("B 还在引用它", 1, database.works.worksContaining(sharedAsset).size)
    }

    // ------------------------------------------------------------ helpers

    private fun file(dir: File, name: String, content: String): File =
        File(dir, name).apply {
            parentFile?.mkdirs()
            writeText(content)
        }

    private fun insertWork(
        ownership: Ownership,
        files: List<File>,
        reuseAssetOf: Id? = null,
    ): Id {
        val workId = IdFactory.random()
        database.works.insert(
            Work(
                id = workId,
                title = "t",
                kind = WorkKind.Sequence,
                createdAt = 1L,
                ownership = ownership,
                layout = WorkLayout.Folder,
                folderPath = files.first().parentFile?.absolutePath,
            ),
        )

        files.forEach { f ->
            val assetId = if (reuseAssetOf != null && f.name == files.first().name) {
                // 复用对方 work 里同路径的 asset
                database.works.members(reuseAssetOf)
                    .first { it.path == f.absolutePath }
                    .assetId
            } else {
                newAsset(f)
            }
            database.works.addAsset(workId, assetId)
        }

        return workId
    }

    private fun attachFile(workId: Id, f: File) {
        database.works.addAsset(workId, newAsset(f))
    }

    private fun newAsset(f: File): Id {
        val assetId = IdFactory.random()
        database.assets.insert(
            Asset(
                id = assetId,
                // 用真 SHA-256：路径字节直接 copyOf(32) 会被截断，
                // 同一临时目录下的两个文件前缀相同 → 撞 content_hash。
                contentHash = ContentHash(
                    MessageDigest.getInstance("SHA-256").digest(f.absolutePath.toByteArray()),
                ),
                indexedAt = 1L,
                byteSize = f.length(),
            ),
        )
        database.assets.insertLocation(
            AssetLocation(
                id = IdFactory.random(),
                assetId = assetId,
                deviceId = "test",
                path = f.absolutePath,
                rootId = "test",
                kind = LocationKind.Managed,
                isPrimary = true,
                isMissing = false,
                size = f.length(),
                mtimeSeconds = 1L,
            ),
        )
        return assetId
    }

    private fun assetIdOf(workId: Id, file: File): Id =
        database.works.members(workId).first { it.path == file.absolutePath }.assetId
}
