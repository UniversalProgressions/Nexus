package io.github.universalprogressions.nexus.metadata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FollowedArtistStoreTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `follow and unfollow persist stable artist ids in managed library file`() {
        val root = tmp.newFolder("Nexus")
        val store = FollowedArtistStore(root)

        assertEquals(emptyList<Long>(), store.ids())
        store.follow(200)
        store.follow(100)
        store.follow(200)

        assertEquals(listOf(100L, 200L), store.ids())
        assertTrue(store.isFollowed(200))
        assertTrue(store.file.isFile)
        assertEquals("artists", store.file.parentFile?.name)
        assertTrue(store.file.readText().contains("\"artist_ids\""))

        // 新实例只读文件即可恢复，不依赖数据库。
        assertEquals(listOf(100L, 200L), FollowedArtistStore(root).ids())

        store.unfollow(100)
        assertEquals(listOf(200L), FollowedArtistStore(root).ids())
        assertFalse(store.isFollowed(100))
        assertFalse(java.io.File(store.file.parentFile, "${store.file.name}.part").exists())
    }

    @Test(expected = FollowedArtistStoreException::class)
    fun `corrupt file throws instead of being overwritten`() {
        val root = tmp.newFolder("Nexus")
        val store = FollowedArtistStore(root)
        store.file.parentFile?.mkdirs()
        store.file.writeText("{not json")

        store.ids()
    }
}
