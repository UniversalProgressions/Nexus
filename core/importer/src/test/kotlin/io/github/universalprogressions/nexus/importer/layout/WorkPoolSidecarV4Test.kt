package io.github.universalprogressions.nexus.importer.layout

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class WorkPoolSidecarV4Test {

    private val hashA = "ab".repeat(32)
    private val hashB = "cd".repeat(32)

    @Test
    fun `work sidecar round trips source layer and never includes user tags`() {
        val sidecar = WorkSidecarV4(
            work = WorkSidecarV4.WorkRef(
                id = "work-uuid",
                title = "source title",
                createdAt = 1234L,
            ),
            asset = WorkSidecarV4.AssetRef("danbooru", hashA, "a.jpg"),
            sources = listOf(
                SidecarSourceV4(
                    site = "danbooru",
                    sourceKind = "post",
                    sourceId = "12345",
                    url = "https://danbooru.donmai.us/posts/12345",
                    fetchedAt = 1234L,
                    metadata = buildJsonObject { put("payload_schema", "danbooru.post.v1") },
                    tags = listOf(SidecarSourceTagV4("fox_ears", "general")),
                ),
            ),
            artists = listOf(SidecarArtistV4(148975L, "danbooru_tag")),
            sourceParents = listOf(SidecarSourceParentV4("danbooru", "post", "12344")),
        )

        val encoded = WorkSidecarV4.encode(sidecar)
        assertEquals(sidecar, WorkSidecarV4.decodeOrNull(encoded))
        assertFalse("user tags must not be part of Work sidecar v4", "\"user_tags\"" in encoded)
        assertEquals("p0.jpg.nexus-work.json", WorkSidecarV4.sidecarFileName("p0.jpg"))
        assertNotNull(WorkSidecarV4.decodeOrNull(encoded))
    }

    @Test
    fun `work sidecar rejects wrong schema or type`() {
        val sidecar = WorkSidecarV4(
            work = WorkSidecarV4.WorkRef("work-uuid"),
            asset = WorkSidecarV4.AssetRef("danbooru", hashA),
        )
        val encoded = WorkSidecarV4.encode(sidecar)
        assertNull(WorkSidecarV4.decodeOrNull(encoded.replace("\"schema\": 4", "\"schema\": 3")))
        assertNull(WorkSidecarV4.decodeOrNull(encoded.replace("\"type\": \"work\"", "\"type\": \"pool\"")))
    }

    @Test
    fun `pool sidecar preserves member order and Asset-only references`() {
        val sidecar = PoolSidecarV4(
            pool = PoolSidecarV4.PoolRef(
                id = "pool-uuid",
                kind = "pixiv_illust",
                title = "source title",
            ),
            sources = listOf(
                SidecarSourceV4(
                    site = "pixiv",
                    sourceKind = "illust",
                    sourceId = "115093123",
                ),
            ),
            artists = listOf(SidecarArtistV4(148975L, "pixiv_user_id")),
            members = listOf(
                SidecarAssetRefV4("pixiv", hashB, "p0.jpg"),
                SidecarAssetRefV4("pixiv", hashA, "p1.jpg"),
            ),
        )

        val encoded = PoolSidecarV4.encode(sidecar)
        val decoded = PoolSidecarV4.decodeOrNull(encoded)!!
        assertEquals(sidecar, decoded)
        assertEquals(listOf(hashB, hashA), decoded.members.map { it.sha256 })
        assertFalse("pool member must not store work_id", "\"work_id\"" in encoded)
        assertEquals(".nexus-pool.json", PoolSidecarV4.FILE_NAME)
    }

    @Test
    fun `pool sidecar rejects user authority`() {
        val sidecar = PoolSidecarV4(
            pool = PoolSidecarV4.PoolRef(id = "pool-uuid", kind = "custom_collection"),
        )
        val encoded = PoolSidecarV4.encode(sidecar)
            .replace("\"authority\": \"source\"", "\"authority\": \"user\"")
        assertNull(PoolSidecarV4.decodeOrNull(encoded))
    }

    @Test
    fun `user data backup round trips user layer only`() {
        val backup = UserDataBackupV1(
            exportedAt = 1234L,
            works = listOf(
                UserDataBackupV1.WorkUserData(
                    id = "work-uuid",
                    userTags = listOf(UserDataBackupV1.UserTag("待临摹")),
                    note = "note",
                    displayTitle = "display",
                    userArtists = listOf(UserDataBackupV1.UserArtist(148975L)),
                ),
            ),
            sourcePools = listOf(
                UserDataBackupV1.SourcePoolUserData(
                    id = "source-pool-uuid",
                    userTags = listOf(UserDataBackupV1.UserTag("待阅读", "general")),
                    note = "pool note",
                    userArtists = listOf(UserDataBackupV1.UserArtist(42L)),
                ),
            ),
            userPools = listOf(
                UserDataBackupV1.UserPoolData(
                    id = "user-pool-uuid",
                    kind = "local_collection",
                    title = "本地合集",
                    note = "local note",
                    members = listOf(
                        SidecarAssetRefV4("local", hashA, "page_1.jpg"),
                        SidecarAssetRefV4("local", hashB, "page_2.jpg"),
                    ),
                ),
            ),
            workEdges = listOf(
                UserDataBackupV1.UserWorkEdge("parent-uuid", "child-uuid", 2),
            ),
        )

        val encoded = UserDataBackupV1.encode(backup)
        assertEquals(backup, UserDataBackupV1.decodeOrNull(encoded))
        assertNull(UserDataBackupV1.decodeOrNull(encoded.replace("\"schema\": 1", "\"schema\": 2")))
        assertNull(
            UserDataBackupV1.decodeOrNull(
                encoded.replace("\"format\": \"nexus-user-data\"", "\"format\": \"other\""),
            ),
        )
    }
}
