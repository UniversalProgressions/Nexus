package io.github.universalprogressions.nexus.importer.layout

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.universalprogressions.nexus.database.NexusDatabase
import io.github.universalprogressions.nexus.hashing.Sha256Hasher
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.WorkKind
import io.github.universalprogressions.nexus.sqlite.NexusDb
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Properties

class GalleryV3RecoveryTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `v3 sidecar restores UUID, raw tags, manual tags and artists without profile cache`() =
        runTest {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), NexusDb.Schema)
            driver.execute(null, "PRAGMA foreign_keys = ON", 0)
            val db = NexusDatabase(driver)
            val hasher = Sha256Hasher()
            val root = tmp.newFolder("Nexus")
            val workId = IdFactory.random()
            val uuid = workId.asUuidString()
            val dir = File(root, "gallery/${uuid.take(2)}/${uuid.drop(2).take(2)}/$uuid")
                .apply { mkdirs() }
            val image = File(dir, "1.jpg").apply { writeText("aaa") }
            val sha = hasher.hash(image).toHex()

            val sidecar = GallerySidecarV3(
                work = GallerySidecarV3.WorkRef(
                    id = uuid,
                    title = "pixiv title",
                    kind = WorkKind.Sequence.wireName,
                ),
                fileSourceSite = "pixiv",
                files = listOf(GallerySidecarV3.FileRef("1.jpg", sha)),
                sources = listOf(
                    GallerySidecarV3.Source(
                        site = "pixiv",
                        sourceKind = "illust",
                        sourceId = "115093123",
                        url = "https://www.pixiv.net/artworks/115093123",
                        fetchedAt = 123L,
                        tags = listOf(
                            GallerySidecarV3.SourceTag(
                                rawName = "狐耳",
                                translatedName = "fox ears",
                            ),
                        ),
                    ),
                ),
                artists = listOf(
                    GallerySidecarV3.ArtistRef(artistId = 148975, origin = "pixiv_user_id"),
                ),
                userTags = listOf(
                    GallerySidecarV3.UserTag(name = "fox_ears", category = "general"),
                ),
            )
            File(dir, ".nexus.json").writeText(GallerySidecarV3.encode(sidecar))

            val result = LibraryRecovery(db, hasher, "device", "root").recover(root)

            assertEquals(1, result.worksRecovered)
            val work = db.works.findById(workId)!!
            assertEquals("pixiv title", work.title)
            assertEquals(WorkKind.Sequence, work.kind)
            assertEquals("pixiv", work.source?.site)

            val source = db.works.sources(workId).single()
            assertEquals("illust", source.sourceKind)
            assertEquals(123L, source.fetchedAt)
            val raw = db.works.sourceTags(source.id).single()
            assertEquals("狐耳", raw.rawName)
            assertEquals("fox ears", raw.translatedName)
            // pixiv 原始标签没有映射时不能被当作 canonical；手工标签仍独立保留。
            assertNull(raw.mappedTagId)
            assertEquals(listOf("fox_ears"), db.works.tags(workId).map { it.first })

            val taggings = db.taggings.forTarget(TagTargetKind.Work, workId)
            assertTrue(taggings.any {
                it.source == TagSource.Manual && it.review == TagReview.Accepted
            })
            assertTrue(taggings.none { it.source == TagSource.Import })
            assertTrue(db.taggings.originsFor(TagTargetKind.Work, workId).isEmpty())

            // danbooru_artist 行不存在也应恢复关系；资料稍后联网补。
            assertNull(db.artists.find(148975))
            assertEquals(
                listOf(148975L),
                db.artists.workArtists(workId).map { it.artistId },
            )
            assertEquals(listOf(0), db.works.members(workId).map { it.position })
        }
}
