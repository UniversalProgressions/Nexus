package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkAssetRole
import io.github.universalprogressions.nexus.model.WorkLayout
import org.junit.Assert.assertEquals
import org.junit.Test

class WorkMemberPositionBackfillTest {

    @Test
    fun `legacy natural order is frozen into explicit positions`() {
        val db = newTestDatabase()
        val workId = IdFactory.random()
        db.works.insert(Work(id = workId, title = "old gallery", createdAt = 1L, layout = WorkLayout.Folder))
        listOf("10.jpg", "2.jpg", "1.jpg").forEach { addMember(db, workId, it) }

        assertEquals(
            listOf("1.jpg", "2.jpg", "10.jpg"),
            db.works.members(workId).map { it.path!!.substringAfterLast('/') },
        )
        val changed = WorkMemberPositionBackfill.run(db)
        assertEquals(1, changed)

        val byFile = db.works.members(workId).associate {
            it.path!!.substringAfterLast('/') to it.position
        }
        assertEquals(mapOf("1.jpg" to 0, "2.jpg" to 1, "10.jpg" to 2), byFile)
        assertEquals(0, WorkMemberPositionBackfill.run(db))

        // unique index 已建：重复 position 的新成员不会被插入。
        val extra = addAsset(db, "extra.jpg")
        db.works.addAsset(workId, extra, WorkAssetRole.Page, position = 0)
        assertEquals(3, db.works.members(workId).size)
    }

    private fun addMember(db: NexusDatabase, workId: Id, name: String): Id {
        val assetId = addAsset(db, name)
        db.works.addAsset(workId, assetId, WorkAssetRole.Page)
        return assetId
    }

    private fun addAsset(db: NexusDatabase, name: String): Id {
        val assetId = IdFactory.random()
        db.assets.insert(
            Asset(
                id = assetId,
                contentHash = ContentHash(ByteArray(32) { (name.hashCode().toByte().toInt() xor it).toByte() }),
                indexedAt = 1L,
                byteSize = 1L,
            ),
        )
        db.assets.insertLocation(
            AssetLocation(
                id = IdFactory.random(),
                assetId = assetId,
                deviceId = "test",
                path = "/lib/gallery/$name",
                rootId = "test",
                size = 1L,
                mtimeSeconds = 1L,
                kind = LocationKind.Managed,
                isPrimary = true,
            ),
        )
        return assetId
    }
}
