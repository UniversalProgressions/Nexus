package io.github.universalprogressions.nexus.importer.favorites

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FavoriteSyncPolicyTest {

    @Test
    fun `cursor uses the newest server timestamp and normalizes it to UTC`() {
        assertEquals(
            "2026-12-20T04:00:00Z",
            FavoriteSyncPolicy.nextCursor(
                previous = null,
                updatedAtValues = listOf(
                    "2026-12-20T00:00:00-04:00",
                    "2026-12-19T06:00:00.123Z",
                ),
            ),
        )
    }

    @Test
    fun `cursor never moves backwards and stays null without timestamps`() {
        assertEquals(
            "2026-12-21T00:00:00Z",
            FavoriteSyncPolicy.nextCursor(
                previous = "2026-12-21T00:00:00Z",
                updatedAtValues = listOf("2026-12-20T00:00:00Z"),
            ),
        )
        assertNull(FavoriteSyncPolicy.nextCursor(null, emptyList()))
        assertNull(FavoriteSyncPolicy.nextCursor(null, listOf("", "not-a-date")))
    }
}
