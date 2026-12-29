package io.github.universalprogressions.nexus.pixiv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PixivUpdatePolicyTest {

    private fun illust(
        uploadDate: String = "2024-01-11T22:12:00+00:00",
        reuploadDate: String? = null,
        pageCount: Int = 2,
    ) = PixivIllust(
        id = 1L,
        illustType = 0,
        title = "t",
        descriptionHtml = "",
        descriptionText = "",
        tags = emptyList(),
        userId = "1",
        userName = "u",
        userAccount = "a",
        createDate = "2024-01-11T18:30:00+00:00",
        uploadDate = uploadDate,
        reuploadDate = reuploadDate,
        width = 100,
        height = 100,
        pageCount = pageCount,
        xRestrict = 0,
        aiType = 0,
    )

    @Test
    fun `stored anchor round trips through normalized metadata`() {
        val metadata = illust(pageCount = 3).copy(reuploadDate = "2024-02-01T00:00:00+00:00")
            .toMetadataJson().toString()
        val anchor = PixivUpdatePolicy.parseAnchor(metadata)!!
        assertEquals("2024-01-11T22:12:00+00:00", anchor.uploadDate)
        assertEquals("2024-02-01T00:00:00+00:00", anchor.reuploadDate)
        assertEquals(3, anchor.pageCount)
        assertEquals(anchor, illust(pageCount = 3).copy(reuploadDate = "2024-02-01T00:00:00+00:00").contentAnchor())
    }

    @Test
    fun `missing or invalid stored anchor is uncertain`() {
        assertNull(PixivUpdatePolicy.parseAnchor(null))
        assertNull(PixivUpdatePolicy.parseAnchor(""))
        assertNull(PixivUpdatePolicy.parseAnchor("{}"))
        assertNull(PixivUpdatePolicy.parseAnchor("""{"upload_date":"","page_count":2}"""))
        assertNull(PixivUpdatePolicy.parseAnchor("""{"upload_date":"2024-01-01","page_count":0}"""))
        assertNull(PixivUpdatePolicy.parseAnchor("""{"upload_date":"2024-01-01"}"""))
    }

    @Test
    fun `unchanged anchor refreshes metadata only unless forced`() {
        val previous = illust().contentAnchor()
        assertEquals(previous, illust().contentAnchor())
        assertFalse(PixivUpdatePolicy.needsFullCheck(previous, illust()))
        assertTrue(PixivUpdatePolicy.needsFullCheck(previous, illust(), force = true))
    }

    @Test
    fun `upload date reupload date or page count change forces full check`() {
        val previous = illust().contentAnchor()
        assertTrue(
            PixivUpdatePolicy.needsFullCheck(
                previous,
                illust(uploadDate = "2024-03-01T00:00:00+00:00"),
            ),
        )
        assertTrue(
            PixivUpdatePolicy.needsFullCheck(
                previous,
                illust(reuploadDate = "2024-03-01T00:00:00+00:00"),
            ),
        )
        assertTrue(PixivUpdatePolicy.needsFullCheck(previous, illust(pageCount = 3)))
    }

    @Test
    fun `missing previous or current anchor requires full check`() {
        assertTrue(PixivUpdatePolicy.needsFullCheck(null, illust()))
        assertTrue(PixivUpdatePolicy.needsFullCheck(illust().contentAnchor(), illust(uploadDate = "")))
        assertTrue(PixivUpdatePolicy.needsFullCheck(illust().contentAnchor(), illust(pageCount = 0)))
    }
}
