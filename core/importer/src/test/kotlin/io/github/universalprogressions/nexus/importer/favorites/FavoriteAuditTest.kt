package io.github.universalprogressions.nexus.importer.favorites

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant

class FavoriteAuditTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val at = Instant.parse("2026-12-20T07:00:00Z")

    @Test
    fun `diff reports new changed and no-longer-returned ids after a baseline`() {
        val previous = FavoriteAuditState(
            auditedAt = "2026-12-20T06:00:00Z",
            posts = listOf(
                FavoriteAuditPost(1, "t1"),
                FavoriteAuditPost(2, "t2"),
                FavoriteAuditPost(3, "t3"),
            ),
        )
        val current = listOf(
            FavoriteAuditPost(1, "t1"),
            FavoriteAuditPost(2, "t2-changed"),
            FavoriteAuditPost(4, "t4"),
        )

        val diff = diffFavoriteAudit(previous, current)

        assertEquals(false, diff.firstBaseline)
        assertEquals(listOf(4L), diff.newIds)
        assertEquals(listOf(2L), diff.changedIds)
        assertEquals(listOf(3L), diff.noLongerReturnedIds)
    }

    @Test
    fun `first audit establishes a baseline without reporting every post as new`() {
        val diff = diffFavoriteAudit(
            previous = FavoriteAuditState(),
            current = listOf(FavoriteAuditPost(1, "t1"), FavoriteAuditPost(2, "t2")),
        )

        assertTrue(diff.firstBaseline)
        assertTrue(diff.newIds.isEmpty())
        assertTrue(diff.changedIds.isEmpty())
        assertTrue(diff.noLongerReturnedIds.isEmpty())
    }

    @Test
    fun `audit baseline persists without changing timestamps and clears when query changes`() {
        val root = tmp.newFolder("Nexus")
        var now = at
        val store = FavoriteStore(root) { now }
        val favorite = store.create("Mayuki", "kotobuki_mayuki", listOf("kotobuki_mayuki"))
        val audit = FavoriteAuditState(
            auditedAt = "2026-12-20T07:00:00Z",
            posts = listOf(FavoriteAuditPost(12804360, "2026-12-20T01:58:15Z")),
        )

        val saved = store.setAuditState(favorite.meta.id, audit)

        assertEquals(audit, saved.meta.audit)
        assertEquals(favorite.meta.updatedAt, saved.meta.updatedAt)
        assertEquals(favorite.meta.sync, saved.meta.sync)
        assertEquals(audit, store.read(favorite.meta.id)!!.meta.audit)

        val changed = store.update(favorite.meta.id, "Mayuki", "kotobuki_mayuki or x", note = "")
        assertTrue(changed.meta.audit.posts.isEmpty())
        assertEquals(null, changed.meta.audit.auditedAt)
    }
}
