package io.github.universalprogressions.nexus.importer.layout

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GallerySidecarV3Test {

    @Test
    fun `round trips the compact gallery sidecar with source payload and tags`() {
        val sidecar = GallerySidecarV3(
            work = GallerySidecarV3.WorkRef(
                id = "5cbb7842-ad2e-465e-a75e-850ff9ad0bbd",
                title = "2023 rkgk 1/2",
            ),
            fileSourceSite = "pixiv",
            files = listOf(
                GallerySidecarV3.FileRef("115093123_p0.jpg", "aa"),
                GallerySidecarV3.FileRef("115093123_p1.jpg", "bb"),
            ),
            sources = listOf(
                GallerySidecarV3.Source(
                    site = "pixiv",
                    sourceKind = "illust",
                    sourceId = "115093123",
                    url = "https://www.pixiv.net/artworks/115093123",
                    fetchedAt = 1234L,
                    metadata = buildJsonObject {
                        put("payload_schema", "pixiv.illust.v1")
                        put("title", "2023 rkgk 1/2")
                    },
                    tags = listOf(
                        GallerySidecarV3.SourceTag(
                            rawName = "狐耳",
                            translatedName = "fox ears",
                            sourceTagId = "tag-1",
                        ),
                    ),
                ),
            ),
            artists = listOf(GallerySidecarV3.ArtistRef(148975L, "pixiv_user_id")),
            userTags = listOf(GallerySidecarV3.UserTag("fox_ears")),
        )

        val encoded = GallerySidecarV3.encode(sidecar)
        assertEquals(sidecar, GallerySidecarV3.decodeOrNull(encoded))

        val root = Json.parseToJsonElement(encoded).jsonObject
        assertEquals(3, root["schema"]!!.jsonPrimitive.content.toInt())
        val file = root["files"]!!.jsonArray.first().jsonObject
        assertEquals(setOf("name", "sha256"), file.keys)
        val source = root["sources"]!!.jsonArray.first().jsonObject
        assertEquals("pixiv.illust.v1", source["metadata"]!!.jsonObject["payload_schema"]!!.jsonPrimitive.content)
        assertTrue("source metadata must be an object, not a string", source["metadata"]!!.jsonObject.isNotEmpty())
    }

    @Test
    fun `rejects unknown schema versions and malformed json`() {
        val sidecar = GallerySidecarV3(
            work = GallerySidecarV3.WorkRef("id"),
            fileSourceSite = "pixiv",
        )
        val encoded = GallerySidecarV3.encode(sidecar)
        assertNull(GallerySidecarV3.decodeOrNull(encoded.replace("\"schema\": 3", "\"schema\": 4")))
        assertNull(GallerySidecarV3.decodeOrNull("{"))
    }
}
