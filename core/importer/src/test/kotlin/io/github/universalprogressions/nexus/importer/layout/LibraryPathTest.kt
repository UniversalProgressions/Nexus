package io.github.universalprogressions.nexus.importer.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 路径规则 —— 见 `docs/spec/storage-layout.md` §3。
 *
 * 这些用例把「布局规则」钉死：以后谁想改目录结构，先过这里。
 */
class LibraryPathTest {

    private val root = File("/storage/emulated/0/Nexus")

    // ------------------------------------------------------------ nhentai

    @Test
    fun `nhentai gallery always gets its own folder`() {
        val path = LibraryPath.Nhentai(root, "691431")

        assertEquals(File(root, "nhentai/691/691431"), path.workDir)
        assertTrue(path.isFolder)
        // 多文件 work 的 sidecar 在 work 目录里
        assertEquals(File(root, "nhentai/691/691431/.nexus.json"), path.sidecarFile)
    }

    @Test
    fun `nhentai organizer uses the shared gallery directory keyed by work uuid`() {
        val style = LibraryOrganizer.Style(
            site = LibraryPath.SITE_NHENTAI,
            workId = "691431",
            kind = "gallery",
        )
        val path = style.toPath(
            root = root,
            multiFile = true,
            galleryWorkId = "internal-work-uuid",
        )

        assertTrue(path is LibraryPath.Gallery)
        assertEquals(File(root, "gallery/in/te/internal-work-uuid"), path.workDir)
        assertEquals(
            File(root, "gallery/in/te/internal-work-uuid/.nexus.json"),
            path.sidecarFile,
        )
    }

    @Test
    fun `nhentai id is bucketed by thousands`() {
        // 三位数以内落进 000 桶，不需要特例；边界 999/1000 必须分开
        assertEquals(File(root, "nhentai/000/1"), LibraryPath.Nhentai(root, "1").workDir)
        assertEquals(File(root, "nhentai/000/999"), LibraryPath.Nhentai(root, "999").workDir)
        assertEquals(File(root, "nhentai/001/1000"), LibraryPath.Nhentai(root, "1000").workDir)
        assertEquals(
            File(root, "nhentai/656/656189"),
            LibraryPath.Nhentai(root, "656189").workDir,
        )
    }
    // ------------------------------------------------------------ danbooru
    @Test
    fun `danbooru without artist never lands under pixiv`() {
        // 回归：兜底分支曾经硬编码 `LibraryPath.Pixiv`，
        // 于是没有画师的 danbooru 帖子被搬进 `pixiv/unknown/`，
        // 恢复后看起来像凭空多了一个 Pixiv 作品。
        val style = LibraryOrganizer.Style(
            site = LibraryPath.SITE_DANBOORU,
            workId = "7424449",
            kind = "artist_post",
            artist = null,
        )
        val path = style.toPath(root, multiFile = false, galleryWorkId = "work")

        assertFalse(
            "danbooru 的作品不能出现在 pixiv 目录下：${path.workDir}",
            path.workDir.absolutePath.contains(LibraryPath.SITE_PIXIV),
        )
        assertEquals(File(root, "danbooru/artists/unknown"), path.parentDir)
    }

    @Test
    fun `unknown site falls back to its own site directory`() {
        val style = LibraryOrganizer.Style(
            site = "twitter",
            workId = "999",
            kind = "artist_post",
            artist = null,
        )
        val path = style.toPath(root, multiFile = false, galleryWorkId = "work")

        assertEquals(File(root, "twitter/unknown"), path.parentDir)
    }

    @Test
    fun `danbooru pool always gets its own folder`() {
        val path = LibraryPath.DanbooruPool(root, "12345")

        assertEquals(File(root, "danbooru/pools/12345"), path.workDir)
        assertTrue(path.isFolder)
        assertEquals(File(root, "danbooru/pools/12345/.nexus.json"), path.sidecarFile)
    }

    @Test
    fun `danbooru single-file post is flat under artist`() {
        val path = LibraryPath.DanbooruArtist(
            root = root,
            artistId = "98765",
            workId = "1234567",
            multiFile = false,
        )

        // 单文件：workDir 就是 artist 目录本身，不额外建 work_id 子目录
        assertEquals(File(root, "danbooru/artists/98765"), path.workDir)
        assertFalse(path.isFolder)
        // sidecar 用 work_id 命名，与图片同名配对不同 —— 因为图片名原样保留、可能撞名
        assertEquals(File(root, "danbooru/artists/98765/1234567.json"), path.sidecarFile)
    }

    @Test
    fun `danbooru multi-file post gets a folder under artist`() {
        val path = LibraryPath.DanbooruArtist(
            root = root,
            artistId = "98765",
            workId = "1234567",
            multiFile = true,
        )

        assertEquals(File(root, "danbooru/artists/98765/1234567"), path.workDir)
        assertTrue(path.isFolder)
        assertEquals(
            File(root, "danbooru/artists/98765/1234567/.nexus.json"),
            path.sidecarFile,
        )
    }

    // ------------------------------------------------------------ pixiv

    @Test
    fun `pixiv single-page illust is flat under user`() {
        val path = LibraryPath.Pixiv(root, "111", "222", multiFile = false)

        assertEquals(File(root, "pixiv/111"), path.workDir)
        assertFalse(path.isFolder)
        assertEquals(File(root, "pixiv/111/222.json"), path.sidecarFile)
    }

    @Test
    fun `pixiv multi-page illust gets a folder`() {
        val path = LibraryPath.Pixiv(root, "111", "222", multiFile = true)

        assertEquals(File(root, "pixiv/111/222"), path.workDir)
        assertTrue(path.isFolder)
        assertEquals(File(root, "pixiv/111/222/.nexus.json"), path.sidecarFile)
    }

    // ------------------------------------------------------------ 字符集

    @Test
    fun `paths contain only fixed words and ids`() {
        // 规则：目录名只允许 [a-z0-9_-]，不允许作者名/标题进路径（§3.6）。
        // 关键点是：作者名根本**没有**入口 —— LibraryPath 的构造参数里
        // 只有 id，没有 name。这里用它做反证：即便作者名长这样，路径也不变。
        val path = LibraryPath.DanbooruArtist(
            root = root,
            artistId = "98765",
            workId = "1234567",
            multiFile = false,
        )

        val relative = path.workDir.relativeTo(root).invariantSeparatorsPath
        assertTrue(
            "目录里出现了非法字符：$relative",
            relative.matches(Regex("""[a-z0-9_\-/]+""")),
        )
    }
}
