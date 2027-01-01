package io.github.universalprogressions.nexus.library

import io.github.universalprogressions.nexus.download.TaskPayloads
import io.github.universalprogressions.nexus.gallerydl.TreeScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DanbooruPoolAuditDiffTest {

    @Test
    fun `same remote and local members in same order have no diff`() {
        val diff = diffDanbooruPoolMembership(
            remotePostIds = listOf(1L, 2L, 3L),
            localMemberPostIds = listOf(1L, 2L, 3L),
        )
        assertEquals(emptyList<Long>(), diff.missingFromPoolIds)
        assertEquals(emptyList<Long>(), diff.extraLocalMemberIds)
        assertTrue(diff.orderMatches)
        assertEquals(0, diff.unmappedLocalMembers)
    }

    @Test
    fun `remote posts missing from local pool are reported even when another post is extra`() {
        val diff = diffDanbooruPoolMembership(
            remotePostIds = listOf(1L, 2L, 3L),
            localMemberPostIds = listOf(1L, 4L),
        )
        assertEquals(listOf(2L, 3L), diff.missingFromPoolIds)
        assertEquals(listOf(4L), diff.extraLocalMemberIds)
        assertFalse(diff.orderMatches)
    }

    @Test
    fun `same membership in a different order reports only order mismatch`() {
        val diff = diffDanbooruPoolMembership(
            remotePostIds = listOf(1L, 2L, 3L),
            localMemberPostIds = listOf(3L, 2L, 1L),
        )
        assertEquals(emptyList<Long>(), diff.missingFromPoolIds)
        assertEquals(emptyList<Long>(), diff.extraLocalMemberIds)
        assertFalse(diff.orderMatches)
    }

    @Test
    fun `unmapped local member is counted and prevents order match`() {
        val diff = diffDanbooruPoolMembership(
            remotePostIds = listOf(1L, 2L),
            localMemberPostIds = listOf(1L, null),
        )
        assertEquals(listOf(2L), diff.missingFromPoolIds)
        assertEquals(emptyList<Long>(), diff.extraLocalMemberIds)
        assertEquals(1, diff.unmappedLocalMembers)
        assertFalse(diff.orderMatches)
    }

    @Test
    fun `queue task matching finds a pool import task and ignores other danbooru urls`() {
        val poolTask = TaskPayloads.danbooruImportTask(
            "https://danbooru.donmai.us/pools/32863",
            TreeScope.Single,
        )
        val postTask = TaskPayloads.danbooruImportTask(
            "https://danbooru.donmai.us/posts/12345",
            TreeScope.Single,
        )
        assertEquals(32863L, danbooruPoolIdOfSyncTask(poolTask))
        assertNull(danbooruPoolIdOfSyncTask(postTask))
        assertEquals(
            poolTask,
            findLatestDanbooruPoolSyncTask(listOf(postTask, poolTask), 32863L),
        )
        assertNull(findLatestDanbooruPoolSyncTask(listOf(postTask), 32863L))
    }
}
