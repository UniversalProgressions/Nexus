package io.github.universalprogressions.nexus.importer.favorites

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

class FavoriteBackupTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val at = Instant.parse("2026-12-20T06:10:00Z")

    private fun sampleStore(root: java.io.File): Pair<FavoriteStore, List<FavoriteRecord>> {
        val store = FavoriteStore(root) { at }
        val first = store.create(
            title = "kotobuki_mayuki",
            query = "kotobuki_mayuki",
            keywords = listOf("kotobuki_mayuki"),
            note = "# 描述\n\n[采集](nexus://collect/danbooru?tags=kotobuki_mayuki)",
        )
        store.setKeywordCategories(first.meta.id, mapOf("kotobuki_mayuki" to "character"))
        store.setSyncState(
            first.meta.id,
            FavoriteSyncState(
                lastSyncedAt = "2026-12-20T05:18:08Z",
                updatedAfter = "2026-12-20T02:55:11Z",
                lastFullCheckAt = "2026-12-20T05:18:08Z",
                pendingPostIds = emptyList(),
            ),
        )
        store.create(
            title = "组合测试",
            query = "kotobuki_mayuki or kotobuki_hisako",
            keywords = listOf("kotobuki_mayuki", "kotobuki_hisako"),
            note = "含 **Markdown**\n\n第二行",
        )
        return store to store.scan().records
    }

    @Test
    fun `backup round-trips queries notes categories and sync cursors`() {
        val root = tmp.newFolder("source")
        val (_, records) = sampleStore(root)

        val text = FavoriteBackup.encode(records, at)
        val decoded = FavoriteBackup.decode(text)

        assertTrue(text.contains("\"format\": \"nexus-favorites-backup\""))
        assertTrue(text.contains("\"schema\": 1"))
        assertEquals(at.toString(), FavoriteBackup.exportedAt(text))
        assertEquals(records, decoded)
        assertEquals("character", decoded.first { it.meta.query == "kotobuki_mayuki" }.meta.keywordCategories["kotobuki_mayuki"])
        assertEquals("2026-12-20T02:55:11Z", decoded.first { it.meta.query == "kotobuki_mayuki" }.meta.sync.updatedAfter)
    }

    @Test
    fun `restore recreates all files on an empty library and skips existing ids`() {
        val (_, records) = sampleStore(tmp.newFolder("source"))
        val text = FavoriteBackup.encode(records, at)
        val restoredRoot = tmp.newFolder("restored")
        val restored = FavoriteStore(restoredRoot) { at }

        assertTrue(records.all { restored.importIfAbsent(it) })
        assertEquals(records.toSet(), restored.scan().records.toSet())

        // Existing favorites are not overwritten by a second restore.
        val target = records.first()
        restored.update(target.meta.id, "已被用户修改", target.meta.query, target.meta.keywords, "新描述")
        assertFalse(restored.importIfAbsent(target))
        assertEquals("新描述", restored.read(target.meta.id)?.note)
    }

    @Test
    fun `invalid or unrelated json is rejected`() {
        assertThrows(FavoriteBackupException::class.java) { FavoriteBackup.decode("{}") }
        assertThrows(FavoriteBackupException::class.java) { FavoriteBackup.decode("not json") }
        val good = FavoriteBackup.encode(emptyList(), at)
        assertThrows(FavoriteBackupException::class.java) {
            FavoriteBackup.decode(good.replace("nexus-favorites-backup", "something-else"))
        }
    }
}
