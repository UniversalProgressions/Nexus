package io.github.universalprogressions.nexus.importer.layout

import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.WorkKind
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GallerySidecarV3MigrationTest {

    @Test
    fun `v2 converts to v3 with internal work id and source level tags`() {
        val workId = IdFactory.random()
        val legacy = LibrarySidecar(
            site = "nhentai",
            workId = "691431",
            kind = "gallery",
            title = "legacy title",
            files = listOf(
                LibrarySidecar.FileRef("2.jpg", size = 30, sha256 = "bb", page = 2),
                LibrarySidecar.FileRef("1.jpg", size = 10, sha256 = "aa", page = 1),
            ),
            tags = listOf(
                LibrarySidecar.Tag("big breasts", "general"),
                LibrarySidecar.Tag("artist name", "artist"),
            ),
        )
        val v3 = GallerySidecarV3Migration.fromV2(
            legacy,
            GallerySidecarV3Migration.Context(
                workId = workId,
                title = "independent title",
                kind = WorkKind.Sequence,
                fileSourceSite = "nhentai",
                sources = listOf(
                    GallerySidecarV3Migration.SourceSnapshot(
                        site = "nhentai",
                        sourceKind = "gallery",
                        sourceId = "691431",
                        url = "https://nhentai.net/g/691431",
                        metadataJson = """{"id":691431,"tags":[{"name":"x"}],"titles":{"english":"t"}}""",
                    ),
                ),
            ),
        )

        assertEquals(workId.asUuidString(), v3.work.id)
        assertEquals("independent title", v3.work.title)
        assertEquals("sequence", v3.work.kind)
        assertEquals(listOf("2.jpg", "1.jpg"), v3.files.map { it.name })
        assertTrue(v3.files.all { it.sha256.isNotEmpty() })
        val source = v3.sources.single()
        assertEquals("nhentai.gallery.v1", source.metadata!!["payload_schema"]!!.jsonPrimitive.content)
        assertNull(source.metadata!!["tags"])
        assertEquals(
            listOf("big breasts", "artist name"),
            source.tags.map { it.rawName },
        )
        assertEquals("general", source.tags.first().rawCategory)
    }

    @Test
    fun `multiple sources keep their own tags and legacy global tags are not guessed`() {
        val legacy = LibrarySidecar(
            site = "nhentai",
            workId = "1",
            kind = "gallery",
            tags = listOf(LibrarySidecar.Tag("legacy", "general")),
        )
        val v3 = GallerySidecarV3Migration.fromV2(
            legacy,
            GallerySidecarV3Migration.Context(
                workId = IdFactory.random(),
                title = "merged",
                kind = WorkKind.Sequence,
                fileSourceSite = "nhentai",
                sources = listOf(
                    GallerySidecarV3Migration.SourceSnapshot(
                        "nhentai", "gallery", "1",
                        tags = listOf(GallerySidecarV3.SourceTag("nhentai raw", "tag")),
                    ),
                    GallerySidecarV3Migration.SourceSnapshot(
                        "e-hentai", "gallery", "2",
                        tags = listOf(GallerySidecarV3.SourceTag("ehentai raw", "artist")),
                    ),
                ),
            ),
        )

        assertEquals(2, v3.sources.size)
        assertEquals(listOf("nhentai raw"), v3.sources[0].tags.map { it.rawName })
        assertEquals(listOf("ehentai raw"), v3.sources[1].tags.map { it.rawName })
        assertTrue(v3.sources.none { tag -> tag.tags.any { it.rawName == "legacy" } })
    }

    @Test
    fun `legacy source fallback and payload normalization are conservative`() {
        val legacy = LibrarySidecar(
            site = "e-hentai",
            workId = "4438041",
            kind = "gallery",
            url = "https://e-hentai.org/g/4438041/token/",
            tags = listOf(LibrarySidecar.Tag("female:collar", "general")),
        )
        val v3 = GallerySidecarV3Migration.fromV2(
            legacy,
            GallerySidecarV3Migration.Context(
                workId = IdFactory.random(),
                title = "t",
                kind = WorkKind.Sequence,
                fileSourceSite = "e-hentai",
            ),
        )

        assertEquals("e-hentai", v3.sources.single().site)
        assertEquals("gallery", v3.sources.single().sourceKind)
        assertEquals("4438041", v3.sources.single().sourceId)
        assertEquals("female:collar", v3.sources.single().tags.single().rawName)

        assertEquals(
            "ehentai.gallery.v1",
            GallerySidecarV3Migration.normalizeMetadata("e-hentai", """{"gid":1}""")!!
                .jsonObject["payload_schema"]!!.jsonPrimitive.content,
        )
        assertNull(GallerySidecarV3Migration.normalizeMetadata("nhentai", "not json"))
        assertEquals(
            "x",
            GallerySidecarV3Migration.normalizeMetadata("custom", "\"x\"")!!["value"]!!
                .jsonPrimitive.content,
        )
    }
}
