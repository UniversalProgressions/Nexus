package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.common.tag.TagCategory
import io.github.universalprogressions.nexus.database.LibraryQueryRepository.QuerySpec
import io.github.universalprogressions.nexus.database.LibraryQueryRepository.TagSelector
import io.github.universalprogressions.nexus.model.Asset
import io.github.universalprogressions.nexus.model.AssetLocation
import io.github.universalprogressions.nexus.model.ContentHash
import io.github.universalprogressions.nexus.model.Id
import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.MediaKind
import io.github.universalprogressions.nexus.model.Tag
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.Work
import io.github.universalprogressions.nexus.model.WorkAssetRole
import io.github.universalprogressions.nexus.model.WorkSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LibraryQueryRepositoryTest {

    private lateinit var database: NexusDatabase
    private lateinit var repository: LibraryQueryRepository

    @Before
    fun setUp() {
        database = newTestDatabase()
        repository = LibraryQueryRepository(database)
    }

    private fun work(
        title: String,
        createdAt: Long = 0,
        source: WorkSource? = WorkSource("danbooru", title),
    ): Id {
        val id = IdFactory.random()
        database.works.insert(Work(id, title, createdAt = createdAt, source = source))
        return id
    }

    private fun tag(
        name: String,
        category: TagCategory = TagCategory.General,
    ): Id {
        val id = IdFactory.forTagName(name)
        database.tags.insertIfAbsent(Tag(id = id, name = name, category = category))
        return id
    }

    private fun tagWork(workId: Id, tagId: Id, review: TagReview = TagReview.Accepted) {
        database.taggings.upsert(
            Tagging(
                targetKind = TagTargetKind.Work,
                targetId = workId,
                tagId = tagId,
                source = TagSource.Import,
                review = review,
                createdAt = 0,
            ),
        )
    }

    private fun asset(seed: Int, mediaKind: MediaKind = MediaKind.Image, size: Long = 100): Id {
        val hash = ByteArray(32) { index -> ((seed * 31 + index) and 0xff).toByte() }
        val id = IdFactory.random()
        database.assets.insert(
            Asset(
                id = id,
                contentHash = ContentHash(hash),
                indexedAt = 0,
                byteSize = size,
                mediaKind = mediaKind,
            ),
        )
        return id
    }

    private fun addAsset(workId: Id, assetId: Id, role: WorkAssetRole = WorkAssetRole.Page) {
        database.works.addAsset(workId, assetId, role)
    }

    @Test
    fun `suggest counts accepted work tags and filters prefix and category`() {
        val w1 = work("one")
        val w2 = work("two")
        val w3 = work("three")
        val character = tag("alpha_character", TagCategory.Character)
        val artist = tag("beta_artist", TagCategory.Artist)
        val general = tag("alphabet", TagCategory.General)

        tagWork(w1, character)
        tagWork(w1, artist)
        tagWork(w2, character)
        tagWork(w2, general)
        tagWork(w3, character, review = TagReview.Rejected)
        tagWork(w3, artist, review = TagReview.Pending)

        val all = repository.suggestTags(prefix = "")
        assertEquals(setOf("alpha_character", "beta_artist", "alphabet"), all.map { it.name }.toSet())
        assertEquals(2L, all.first { it.name == "alpha_character" }.workCount)
        assertEquals(1L, all.first { it.name == "beta_artist" }.workCount)
        assertEquals(1L, all.first { it.name == "alphabet" }.workCount)

        val filtered = repository.suggestTags(prefix = "ALPHA", category = TagCategory.Character)
        assertEquals(listOf("alpha_character"), filtered.map { it.name })
        assertEquals(listOf(TagCategory.Character), filtered.map { it.category })
        assertTrue(repository.suggestTags(prefix = "zzz").isEmpty())
    }

    @Test
    fun `query counts distinct images with AND and exclude semantics`() {
        val w1 = work("one", createdAt = 100, source = WorkSource("danbooru", "1"))
        val w2 = work("two", createdAt = 200, source = WorkSource("danbooru", "2"))
        val w3 = work("three", createdAt = 300, source = WorkSource("danbooru", "3"))
        val alpha = tag("alpha", TagCategory.Character)
        val beta = tag("beta", TagCategory.Artist)

        tagWork(w1, alpha)
        tagWork(w2, alpha)
        tagWork(w3, alpha)
        tagWork(w3, beta)

        val a1 = asset(1, size = 11)
        val a2 = asset(2, size = 22)
        val a3 = asset(3, size = 33)
        val shared = asset(4, size = 44)
        addAsset(w1, a1)
        addAsset(w1, a1, WorkAssetRole.Cover) // same asset in two roles: one image
        addAsset(w1, a2)
        addAsset(w2, shared)
        addAsset(w3, a3)
        addAsset(w2, shared, WorkAssetRole.Cover) // same asset in one work: still one
        addAsset(w3, shared) // asset shared between works: total imageCount once

        val all = repository.query(QuerySpec(include = listOf(TagSelector("alpha"))))
        assertEquals(3, all.workCount)
        assertEquals(4, all.imageCount) // a1,a2,a3,shared
        assertEquals(listOf("three", "two", "one"), all.works.map { it.title })
        val one = all.works.first { it.title == "one" }
        assertEquals(2, one.imageCount)
        assertEquals(
            setOf(a1.asUuidString(), a2.asUuidString()),
            one.assets.map { it.assetId.asUuidString() }.toSet(),
        )
        assertEquals(listOf("cover", "page"), one.assets.first { it.assetId == a1 }.roles)
        assertEquals(listOf("alpha" to TagCategory.Character), one.captionTags)
        val three = all.works.first { it.title == "three" }
        assertEquals("danbooru", three.sourceSite)
        assertEquals("3", three.sourcePost)
        assertEquals(3, all.works.size)

        val both = repository.query(
            QuerySpec(include = listOf(TagSelector("alpha"), TagSelector("beta"))),
        )
        assertEquals(1, both.workCount)
        assertEquals(listOf("three"), both.works.map { it.title })
        assertEquals(2, both.imageCount) // a3 + shared

        val excluded = repository.query(
            QuerySpec(
                include = listOf(TagSelector("alpha")),
                exclude = listOf(TagSelector("beta")),
            ),
        )
        assertEquals(setOf("one", "two"), excluded.works.map { it.title }.toSet())
        assertEquals(3, excluded.imageCount) // a1,a2,shared
        assertEquals(
            listOf("three"),
            repository.query(
                QuerySpec(
                    include = listOf(TagSelector("alpha")),
                    exclude = listOf(TagSelector("no_such_tag")),
                ),
            ).works.filter { it.title == "three" }.map { it.title },
        )
        assertEquals(3, repository.query(
            QuerySpec(
                include = listOf(TagSelector("alpha")),
                exclude = listOf(TagSelector("no_such_tag")),
            ),
        ).workCount)
    }

    @Test
    fun `caption tags include accepted work tags only and exclude pending or rejected`() {
        val w = work("one")
        val accepted = tag("accepted_tag", TagCategory.General)
        val rejected = tag("rejected_tag", TagCategory.General)
        val pending = tag("pending_tag", TagCategory.General)
        tagWork(w, accepted, TagReview.Accepted)
        tagWork(w, rejected, TagReview.Rejected)
        tagWork(w, pending, TagReview.Pending)

        val captionTags = repository.query(QuerySpec()).works.single().captionTags
        assertEquals(listOf("accepted_tag" to TagCategory.General), captionTags)
    }

    @Test
    fun `query treats category mismatch and unknown include as no matches`() {
        val w = work("one")
        val general = tag("general_tag", TagCategory.General)
        tagWork(w, general)

        assertEquals(1, repository.query(QuerySpec(include = listOf(TagSelector("general_tag")))).workCount)
        assertEquals(
            0,
            repository.query(
                QuerySpec(include = listOf(TagSelector("general_tag", TagCategory.Character))),
            ).workCount,
        )
        assertEquals(
            0,
            repository.query(QuerySpec(include = listOf(TagSelector("does_not_exist")))).workCount,
        )
        assertEquals(1, repository.query(QuerySpec(include = listOf())).workCount)
    }

    @Test
    fun `query excludes forgotten non-image and handles offset cursor`() {
        val w = work("one", createdAt = 1)
        val alpha = tag("alpha")
        tagWork(w, alpha)
        val good = asset(1)
        val forgotten = asset(2)
        val video = asset(3, mediaKind = MediaKind.Video)
        addAsset(w, good)
        addAsset(w, forgotten)
        addAsset(w, video)
        database.assets.forget(forgotten, at = 99)

        val page1 = repository.query(QuerySpec(limit = 1, cursor = null))
        assertEquals(1, page1.workCount)
        assertEquals(1, page1.imageCount)
        assertEquals(1, page1.works.single().imageCount)
        assertEquals(listOf(good.asUuidString()), page1.works.single().assets.map { it.assetId.asUuidString() })
        assertNull(page1.nextCursor)

        val w2 = work("two", createdAt = 2)
        tagWork(w2, alpha)
        addAsset(w2, asset(4))
        val first = repository.query(QuerySpec(limit = 1, cursor = null))
        assertEquals(2, first.workCount)
        assertEquals("1", first.nextCursor)
        assertEquals(listOf("two"), first.works.map { it.title })
        val second = repository.query(QuerySpec(limit = 1, cursor = "1"))
        assertEquals(2, second.workCount)
        assertEquals(listOf("one"), second.works.map { it.title })
        assertNull(second.nextCursor)
    }

    @Test
    fun `training queries and tag usage only include danbooru works`() {
        val danbooru = work("danbooru")
        val nhentai = work("nhentai", source = WorkSource("nhentai", "n1"))
        val shared = tag("shared_tag")
        val nhentaiOnly = tag("nhentai_only")
        tagWork(danbooru, shared)
        tagWork(nhentai, shared)
        tagWork(nhentai, nhentaiOnly)

        val result = repository.query(QuerySpec(include = listOf(TagSelector("shared_tag"))))
        assertEquals(1, result.workCount)
        assertEquals(setOf("danbooru"), result.works.map { it.title }.toSet())

        val suggestions = repository.suggestTags(prefix = "")
        assertEquals(setOf("shared_tag"), suggestions.map { it.name }.toSet())
        assertEquals(1L, suggestions.first { it.name == "shared_tag" }.workCount)
    }

    @Test
    fun `available counts exclude assets with only missing locations`() {
        val w = work("available")
        val alpha = tag("alpha")
        tagWork(w, alpha)
        val good = asset(31)
        val missing = asset(32)
        addAsset(w, good)
        addAsset(w, missing)
        database.assets.insertLocation(
            AssetLocation(
                id = IdFactory.random(),
                assetId = good,
                deviceId = "device",
                path = "/lib/good.png",
                rootId = "root",
                size = 1,
                mtimeSeconds = 0,
                isPrimary = true,
            ),
        )
        database.assets.insertLocation(
            AssetLocation(
                id = IdFactory.random(),
                assetId = missing,
                deviceId = "device",
                path = "/lib/missing.png",
                rootId = "root",
                size = 1,
                mtimeSeconds = 0,
                isPrimary = true,
                isMissing = true,
            ),
        )

        val result = repository.query(QuerySpec())
        assertEquals(2, result.imageCount)
        assertEquals(1, result.availableImageCount)
        val onlyWork = result.works.single()
        assertEquals(2, onlyWork.imageCount)
        assertEquals(1, onlyWork.availableImageCount)
        assertTrue(onlyWork.assets.first { it.assetId == good }.available)
        assertFalse(onlyWork.assets.first { it.assetId == missing }.available)
    }

    @Test
    fun `excludeOtherCharacters removes works with another named character`() {
        val target = tag("target", TagCategory.Character)
        val other = tag("other", TagCategory.Character)
        val general = tag("general_tag")
        val clean = work("clean")
        val mixed = work("mixed")
        tagWork(clean, target)
        tagWork(clean, general)
        tagWork(mixed, target)
        tagWork(mixed, other)

        val spec = QuerySpec(
            include = listOf(TagSelector("target", TagCategory.Character)),
            excludeOtherCharacters = true,
        )
        val filtered = repository.query(spec)
        assertEquals(1, filtered.workCount)
        assertEquals(setOf("clean"), filtered.works.map { it.title }.toSet())

        val unfiltered = repository.query(spec.copy(excludeOtherCharacters = false))
        assertEquals(2, unfiltered.workCount)
        assertEquals(setOf("clean", "mixed"), unfiltered.works.map { it.title }.toSet())

        val excludedOnly = repository.query(
            spec.copy(excludeOtherCharacters = false, onlyOtherCharacters = true)
        )
        assertEquals(1, excludedOnly.workCount)
        assertEquals(setOf("mixed"), excludedOnly.works.map { it.title }.toSet())
    }

    @Test
    fun `requireAvailableImage excludes works without available images`() {
        val alpha = tag("alpha")
        val withImage = work("with-image")
        val withoutImage = work("without-image")
        tagWork(withImage, alpha)
        tagWork(withoutImage, alpha)
        val good = asset(51)
        addAsset(withImage, good)
        database.assets.insertLocation(
            AssetLocation(
                id = IdFactory.random(),
                assetId = good,
                deviceId = "device",
                path = "/lib/good.png",
                rootId = "root",
                size = 1,
                mtimeSeconds = 0,
                isPrimary = true,
            ),
        )

        assertEquals(2, repository.query(QuerySpec()).workCount)
        val filtered = repository.query(QuerySpec(requireAvailableImage = true))
        assertEquals(1, filtered.workCount)
        assertEquals(setOf("with-image"), filtered.works.map { it.title }.toSet())
    }

    @Test
    fun `work reports non image media kinds when only a video asset exists`() {
        val alpha = tag("alpha")
        val videoWork = work("video-work")
        tagWork(videoWork, alpha)
        addAsset(videoWork, asset(61, mediaKind = MediaKind.Video))
        addAsset(videoWork, asset(62, mediaKind = MediaKind.Archive))

        val result = repository.query(QuerySpec(include = listOf(TagSelector("alpha"))))
        val only = result.works.single()
        assertEquals(0, only.imageCount)
        assertEquals(emptyList<Any>(), only.assets)
        assertEquals(listOf("archive", "video"), only.nonImageMediaKinds)
    }

    @Test
    fun `onlyStaticImages filters and separately counts video gif and ugoira`() {
        val alpha = tag("alpha")
        val videoWork = work("video")
        val gifWork = work("gif")
        val archiveWork = work("ugoira")
        val staticWork = work("static")
        listOf(videoWork, gifWork, archiveWork, staticWork).forEach { tagWork(it, alpha) }
        addAsset(videoWork, asset(71, mediaKind = MediaKind.Video))
        addAsset(archiveWork, asset(72, mediaKind = MediaKind.Archive))
        val gif = asset(73)
        addAsset(gifWork, gif)
        val staticImage = asset(74)
        addAsset(staticWork, staticImage)
        for ((assetId, path) in listOf(gif to "/lib/anim.gif", staticImage to "/lib/static.png")) {
            database.assets.insertLocation(
                AssetLocation(
                    id = IdFactory.random(),
                    assetId = assetId,
                    deviceId = "device",
                    path = path,
                    rootId = "root",
                    size = 1,
                    mtimeSeconds = 0,
                    isPrimary = true,
                ),
            )
        }

        val all = repository.query(QuerySpec(include = listOf(TagSelector("alpha"))))
        assertEquals(4, all.workCount)
        assertEquals(
            LibraryQueryRepository.FilteredMediaCounts(video = 1, gif = 1, ugoira = 1, other = 0),
            all.filteredMediaCounts,
        )
        val staticOnly = repository.query(
            QuerySpec(include = listOf(TagSelector("alpha")), onlyStaticImages = true)
        )
        assertEquals(1, staticOnly.workCount)
        assertEquals(listOf("static"), staticOnly.works.map { it.title })
        assertEquals(all.filteredMediaCounts, staticOnly.filteredMediaCounts)
    }
}
