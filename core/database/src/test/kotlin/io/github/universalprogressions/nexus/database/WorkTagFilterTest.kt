package io.github.universalprogressions.nexus.database

import io.github.universalprogressions.nexus.model.IdFactory
import io.github.universalprogressions.nexus.model.TagReview
import io.github.universalprogressions.nexus.model.TagSource
import io.github.universalprogressions.nexus.model.TagTargetKind
import io.github.universalprogressions.nexus.model.Tagging
import io.github.universalprogressions.nexus.model.Work
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 多标签 AND 筛选。
 *
 * 对应 docs/spec/search.md §3：「include 多个标签是 AND，必须全部命中」。
 */
class WorkTagFilterTest {

    private lateinit var db: NexusDatabase

    @Before
    fun setUp() {
        db = newTestDatabase()
    }

    // ---------------------------------------------------------------- helpers

    private fun work(title: String): io.github.universalprogressions.nexus.model.Id {
        val id = IdFactory.random()
        db.works.insert(Work(id = id, title = title, createdAt = 0))
        return id
    }

    private fun tag(name: String): io.github.universalprogressions.nexus.model.Id {
        val id = IdFactory.forTagName(name)
        db.db.tagQueries.insertTagIfAbsent(id.toBytes(), name, "general", 0, 0)
        return id
    }

    private fun tagWork(
        workId: io.github.universalprogressions.nexus.model.Id,
        tagId: io.github.universalprogressions.nexus.model.Id,
        review: TagReview = TagReview.Accepted,
    ) {
        db.taggings.upsert(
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

    // ---------------------------------------------------------------- 基本

    @Test
    fun `empty filter means no filtering`() {
        assertNull("empty list must be distinguishable from no matches", db.works.idsWithAllTags(emptyList()))
    }

    @Test
    fun `single tag returns its works`() {
        val a = work("A")
        work("B") // 无标签的作品，不该被筛出来
        val solo = tag("solo")
        tagWork(a, solo)

        assertEquals(setOf(a), db.works.idsWithAllTags(listOf("solo")))
    }

    @Test
    fun `two tags require both to match`() {
        val both = work("both")
        val onlyOne = work("only one")

        val solo = tag("solo")
        val girl = tag("1girl")

        tagWork(both, solo)
        tagWork(both, girl)
        tagWork(onlyOne, solo)

        val result = db.works.idsWithAllTags(listOf("solo", "1girl"))!!

        assertEquals("AND, not OR", setOf(both), result)
    }

    @Test
    fun `three tags require all three`() {
        val full = work("full")
        val partial = work("partial")

        val a = tag("a")
        val b = tag("b")
        val c = tag("c")

        listOf(a, b, c).forEach { tagWork(full, it) }
        listOf(a, b).forEach { tagWork(partial, it) }

        assertEquals(setOf(full), db.works.idsWithAllTags(listOf("a", "b", "c")))
    }

    @Test
    fun `no work matches when one tag is absent from the vocabulary`() {
        val w = work("A")
        tagWork(w, tag("solo"))

        // "nonexistent" 不在词表里 → 不可能命中
        assertEquals(emptySet<Any>(), db.works.idsWithAllTags(listOf("solo", "nonexistent")))
    }

    @Test
    fun `rejected taggings are not matched`() {
        val w = work("A")
        tagWork(w, tag("solo"), review = TagReview.Rejected)

        assertEquals(emptySet<Any>(), db.works.idsWithAllTags(listOf("solo")))
    }

    @Test
    fun `pending taggings are not matched either`() {
        val w = work("A")
        tagWork(w, tag("solo"), review = TagReview.Pending)

        assertEquals(emptySet<Any>(), db.works.idsWithAllTags(listOf("solo")))
    }

    @Test
    fun `duplicate tag names are collapsed`() {
        val w = work("A")
        tagWork(w, tag("solo"))

        // 同一个标签传两次不该被当成 AND 两个不同标签
        assertEquals(setOf(w), db.works.idsWithAllTags(listOf("solo", "solo")))
    }

    @Test
    fun `no works means empty result not null`() {
        assertEquals(emptySet<Any>(), db.works.idsWithAllTags(listOf("solo")))
    }

    // ---------------------------------------------------------------- 边界

    @Test
    fun `more than three tags only uses the first three`() {
        val w = work("A")
        val tags = listOf("t1", "t2", "t3", "t4")
        tags.forEach { tagWork(w, tag(it)) }

        // 传了 4 个，实现只查前 3 个 —— 作品都带，所以命中
        val result = db.works.idsWithAllTags(tags)
        assertTrue("work carrying all four should still match a three-tag query", w in result!!)
    }

    @Test
    fun `tag matching is case sensitive on the stored normalised name`() {
        val w = work("A")
        tagWork(w, tag("solo"))

        // 词表里存的是规范化后的名字；大小写不同就查不到
        assertEquals(emptySet<Any>(), db.works.idsWithAllTags(listOf("SOLO")))
    }
}
