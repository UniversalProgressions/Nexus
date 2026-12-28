package io.github.universalprogressions.nexus.storage

import io.github.universalprogressions.nexus.database.WorkSummary
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.LocationKind
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.model.WorkSource
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryStorageClassificationTest {

    @Test
    fun `location kinds decide external works and managed count`() {
        val originalOnly = work(1)
        val managedOnly = work(2)
        val mixed = work(3)
        val torrent = work(4)
        val noLocation = work(5)

        val result = classifyLibraryStorage(
            summaries = listOf(originalOnly, managedOnly, mixed, torrent, noLocation),
            locationKinds = mapOf(
                originalOnly.id to setOf(LocationKind.Original),
                managedOnly.id to setOf(LocationKind.Managed),
                mixed.id to setOf(LocationKind.Managed, LocationKind.Original),
                torrent.id to setOf(LocationKind.Torrent),
            ),
        )

        assertEquals(
            listOf(originalOnly.id, mixed.id),
            result.externalWorks.map { it.id },
        )
        assertEquals(2, result.managedWorkCount)
        assertEquals(1, result.locationlessWorkCount)
    }

    @Test
    fun `empty danbooru work is a pending download candidate`() {
        val emptyDanbooru = work(6, source = WorkSource("danbooru", "11955188"), memberCount = 0)
        val emptyOther = work(7, source = WorkSource("nhentai", "1"), memberCount = 0)

        val result = classifyLibraryStorage(
            summaries = listOf(emptyDanbooru, emptyOther),
            locationKinds = emptyMap(),
        )

        assertEquals(listOf(emptyDanbooru.id), result.pendingDanbooruDownloads.map { it.id })
        assertEquals(2, result.locationlessWorkCount)
        assertEquals(0, result.managedWorkCount)
    }

    private fun work(
        index: Int,
        source: WorkSource? = null,
        memberCount: Long = 1,
    ): WorkSummary = WorkSummary(
        id = Id(ByteArray(16) { i -> (index * 31 + i).toByte() }),
        title = "work-$index",
        kind = WorkKind.Standalone,
        createdAt = index.toLong(),
        memberCount = memberCount,
        coverPath = null,
        source = source,
    )
}
