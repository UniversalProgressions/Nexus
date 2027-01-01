package io.github.universalprogressions.nexus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import io.github.universalprogressions.nexus.gallerydl.TreeScope
import org.junit.Test

/**
 * 路由栈的行为与序列化。
 *
 * 这些是纯逻辑，不需要 Android —— 放在 `src/test` 里用 JVM 跑。
 */
class RouteStackTest {

    @Test
    fun `pool and asset library subpages round trip`() {
        listOf(Route.Pools, Route.Assets).forEach { route ->
            assertEquals(route, Route.decode(route.encode()))
        }
        val detail = Route.PoolDetail("0a65f8f3-3000-4201-8994-dd48a19b6f46")
        assertEquals(detail, Route.decode(detail.encode()))
    }

    // ---------------------------------------------------------------- Viewer 路由

    @Test
    fun `viewer route keeps work id and page`() {
        val route = Route.Viewer("0a65f8f3-3000-4201-8994-dd48a19b6f46", 7)
        assertEquals(route, Route.decode(route.encode()))
    }

    @Test
    fun `viewer route parses uuid with dashes`() {
        // workId 是 UUID 字符串（含连字符），page 是数字。
        // 用 lastIndexOf(':') 切分，所以 workId 里出现别的字符也不会错。
        assertEquals(
            Route.Viewer("0a65f8f3-3000-4201-8994-dd48a19b6f46", 3),
            Route.decode("viewer:0a65f8f3-3000-4201-8994-dd48a19b6f46:3"),
        )
    }

    @Test
    fun `malformed viewer route is null`() {
        assertNull(Route.decode("viewer:no-page"))
    }

    @Test
    fun `pool viewer route keeps pool id and member index`() {
        val route = Route.PoolViewer("0a65f8f3-3000-4201-8994-dd48a19b6f46", 7)
        assertEquals(route, Route.decode(route.encode()))
    }

    @Test
    fun `malformed pool viewer route is null`() {
        assertNull(Route.decode("pool-viewer:no-index"))
        assertNull(Route.decode("pool-viewer:"))
        assertNull(Route.decode("pool-viewer:0a65f8f3-3000-4201-8994-dd48a19b6f46:-1"))
    }

    // ---------------------------------------------------------------- 虚拟系列

    @Test
    fun `series route keeps its root work id`() {
        val route = Route.Series("0a65f8f3-3000-4201-8994-dd48a19b6f46")
        assertEquals(route, Route.decode(route.encode()))
    }

    @Test
    fun `blank series route is null`() {
        assertNull(Route.decode("series:"))
    }

    // ---------------------------------------------------------------- Danbooru 导入路由

    @Test
    fun `danbooru import round trips with empty preset`() {
        val route = Route.DanbooruImport()
        assertEquals(route, Route.decode(route.encode()))
    }

    @Test
    fun `danbooru import round trips with preset url`() {
        // URL 里有冒号（https:），所以解析时必须取第一个冒号之后的全部内容
        val url = "https://danbooru.donmai.us/posts/12177412?q=parent%3A12175617"
        val route = Route.DanbooruImport(url)

        assertEquals(route, Route.decode(route.encode()))
        assertEquals(url, (Route.decode(route.encode()) as Route.DanbooruImport).presetUrl)
    }

    @Test
    fun `danbooru import without colon after type is empty preset`() {
        // 兼容旧格式（早期是 data object，编码为 "danbooru-import"）
        assertEquals(Route.DanbooruImport(), Route.decode("danbooru-import"))
    }

    @Test
    fun `danbooru import carries scope and auto start`() {
        val url = "https://danbooru.donmai.us/posts/12177412"
        val route = Route.DanbooruImport(
            presetUrl = url,
            scope = TreeScope.WholeTree,
            autoStart = true,
        )
        // 采集页菜单选完范围后跳过来，这两个字段必须活着 ——
        // 否则进程被回收一次，回来就退化成「单张 + 不自动开始」
        assertEquals(route, Route.decode(route.encode()))
    }

    @Test
    fun `danbooru import legacy encoding means single and no auto start`() {
        val url = "https://danbooru.donmai.us/posts/1"
        val decoded = Route.decode("danbooru-import:$url") as Route.DanbooruImport
        assertEquals(url, decoded.presetUrl)
        assertEquals(TreeScope.Single, decoded.scope)
        assertFalse(decoded.autoStart)
    }

    // ---------------------------------------------------------------- 采集入口路由

    @Test
    fun `collect route round trips with empty preset`() {
        val route = Route.Collect()
        assertEquals(route, Route.decode(route.encode()))
    }

    @Test
    fun `collect route keeps a url that contains colons`() {
        // 和 danbooru-import 同一个坑：URL 里有 `https:`，只能截前缀不能 split
        val url = "https://danbooru.donmai.us/posts/12177412?a=1&b=2"
        val route = Route.Collect(url)

        assertEquals(route, Route.decode(route.encode()))
        assertEquals(url, (Route.decode(route.encode()) as Route.Collect).presetUrl)
    }

    @Test
    fun `download queue route round trips`() {
        assertEquals(Route.DownloadQueue, Route.decode(Route.DownloadQueue.encode()))
    }

    @Test
    fun `local import route round trips`() {
        assertEquals(Route.LocalImport, Route.decode(Route.LocalImport.encode()))
        assertEquals(Route.LocalImport, Route.decode("local-import"))
    }

    @Test
    fun `collect route without colon is an empty preset`() {
        assertEquals(Route.Collect(), Route.decode("collect"))
    }

    // ---------------------------------------------------------------- 收藏编辑路由

    @Test
    fun `new favorite route keeps preset query through encoding`() {
        val route = Route.FavoriteEdit(
            presetQuery = "kotobuki_mayuki -comic or (foo bar) 100%",
        )
        assertEquals(route, Route.decode(route.encode()))
        assertEquals(
            "kotobuki_mayuki -comic or (foo bar) 100%",
            (Route.decode(route.encode()) as Route.FavoriteEdit).presetQuery,
        )
        assertNull((Route.decode(route.encode()) as Route.FavoriteEdit).id)
    }

    @Test
    fun `existing favorite and plain new favorite routes keep old encoding`() {
        val id = "9ae3a158-cab6-4962-8ee0-392f0bd52835"
        assertEquals(Route.FavoriteEdit(id = id), Route.decode("favorite-edit:$id"))
        assertEquals(Route.FavoriteEdit(), Route.decode("favorite-edit"))
    }

    @Test
    fun `favorite route is not confused with favorites list`() {
        assertEquals(Route.Favorites, Route.decode("favorites"))
        assertEquals(Route.FavoriteEdit(), Route.decode("favorite-edit"))
    }

    // ---------------------------------------------------------------- 导入首页

    @Test
    fun `import home round trips`() {
        val route = Route.ImportHome
        assertEquals(route, Route.decode(route.encode()))
    }

    @Test
    fun `import home is not confused with import`() {
        // 「import-home」以「import」开头，靠的是精确匹配而不是前缀匹配
        assertEquals(Route.Import, Route.decode("import"))
        assertEquals(Route.ImportHome, Route.decode("import-home"))
    }

    // ---------------------------------------------------------------- 栈操作

    @Test
    fun `root cannot go back`() {
        assertFalse(RouteStack.ROOT.canGoBack)
    }

    @Test
    fun `push makes it possible to go back`() {
        val stack = RouteStack.ROOT.push(Route.Detail("abc"))

        assertTrue(stack.canGoBack)
        assertEquals(Route.Detail("abc"), stack.current)
    }

    @Test
    fun `pop from root returns null`() {
        assertNull("popping the root means exit, not a new stack", RouteStack.ROOT.pop())
    }

    @Test
    fun `pop returns to the previous screen`() {
        val stack = RouteStack.ROOT
            .push(Route.Detail("abc"))
            .push(Route.Library(tagFilters = listOf("1girl")))

        val popped = stack.pop()!!

        assertEquals(Route.Detail("abc"), popped.current)
        assertTrue(popped.canGoBack)
    }

    @Test
    fun `replaceTop does not add a level`() {
        // 栈：[库, 详情, 筛选后的库]
        val stack = RouteStack.ROOT
            .push(Route.Detail("abc"))
            .push(Route.Library(tagFilters = listOf("1girl")))

        val replaced = stack.replaceTop(Route.Library())

        assertEquals("depth unchanged", stack.entries.size, replaced.entries.size)
        assertEquals(Route.Library(), replaced.current)
        // 换筛选后返回仍然回到详情，不用连按两次
        assertEquals(Route.Detail("abc"), replaced.pop()!!.current)
    }

    @Test
    fun `resetToRoot keeps only the first entry`() {
        val stack = RouteStack.ROOT
            .push(Route.Import)
            .push(Route.Detail("abc"))

        val reset = stack.resetToRoot()

        assertEquals(1, reset.entries.size)
        assertEquals(Route.Library(), reset.current)
        assertFalse(reset.canGoBack)
    }

    // ---------------------------------------------------------------- 编码

    @Test
    fun `round trips a single route`() {
        val stack = RouteStack.ROOT
        assertEquals(stack, RouteStack.decode(stack.encode()))
    }

    @Test
    fun `round trips a deep stack`() {
        val stack = RouteStack(
            listOf(
                Route.Library(),
                Route.Detail("0a65f8f3-3000-4201-8994-dd48a19b6f46"),
                Route.Viewer("0a65f8f3-3000-4201-8994-dd48a19b6f46", 3),
                Route.Library(tagFilters = listOf("big breasts")),
                Route.Import,
            ),
        )

        assertEquals(stack, RouteStack.decode(stack.encode()))
    }

    @Test
    fun `filter with spaces survives encoding`() {
        val stack = RouteStack(listOf(Route.Library(tagFilters = listOf("big breasts"))))

        assertEquals(
            listOf("big breasts"),
            (RouteStack.decode(stack.encode()).current as Route.Library).tagFilters,
        )
    }

    @Test
    fun `multiple filters survive encoding in order`() {
        val tags = listOf("big breasts", "sole female", "dark skin")
        val stack = RouteStack(listOf(Route.Library(tagFilters = tags)))

        assertEquals(
            tags,
            (RouteStack.decode(stack.encode()).current as Route.Library).tagFilters,
        )
    }

    @Test
    fun `tag names containing commas do not break encoding`() {
        // nhentai 的标签里可能出现逗号、引号、颜文字 ——
        // 所以分隔符不能用逗号
        val tags = listOf("a,b", "c\"d", ":}")
        val stack = RouteStack(listOf(Route.Library(tagFilters = tags)))

        assertEquals(
            tags,
            (RouteStack.decode(stack.encode()).current as Route.Library).tagFilters,
        )
    }

    @Test
    fun `empty filter decodes as empty list`() {
        val stack = RouteStack(listOf(Route.Library(tagFilters = emptyList())))

        val restored = RouteStack.decode(stack.encode()).current as Route.Library

        assertTrue("no filter must decode as an empty list", restored.tagFilters.isEmpty())
    }

    @Test
    fun `source filters survive encoding with tags and future sites`() {
        val stack = RouteStack(
            listOf(
                Route.Library(
                    tagFilters = listOf("big breasts", "solo"),
                    sourceFilters = listOf("danbooru", "future_site", "nexus:manual"),
                ),
            ),
        )

        val restored = RouteStack.decode(stack.encode()).current as Route.Library

        assertEquals(listOf("big breasts", "solo"), restored.tagFilters)
        assertEquals(listOf("danbooru", "future_site", "nexus:manual"), restored.sourceFilters)
    }

    @Test
    fun `legacy library encoding decodes with no source filters`() {
        val decoded = Route.decode("library:one\u0001two") as Route.Library

        assertEquals(listOf("one", "two"), decoded.tagFilters)
        assertTrue(decoded.sourceFilters.isEmpty())
        assertEquals("library:one\u0001two", decoded.encode())
    }

    // ---------------------------------------------------------------- 容错

    @Test
    fun `blank input falls back to root`() {
        assertEquals(RouteStack.ROOT, RouteStack.decode(""))
        assertEquals(RouteStack.ROOT, RouteStack.decode("   "))
    }

    @Test
    fun `unrecognised entries are dropped`() {
        val decoded = RouteStack.decode("library:\ngarbage\ndetail:abc")

        assertEquals("only the valid ones survive", 2, decoded.entries.size)
        assertEquals(Route.Detail("abc"), decoded.current)
    }

    @Test
    fun `all garbage falls back to root`() {
        assertEquals(RouteStack.ROOT, RouteStack.decode("garbage\nalso-garbage"))
    }

    @Test
    fun `detail with empty id is dropped`() {
        val decoded = RouteStack.decode("library:\ndetail:")

        assertEquals("empty work id is not a valid route", 1, decoded.entries.size)
        assertEquals(Route.Library(), decoded.current)
    }

    @Test
    fun `viewer with non numeric page is dropped`() {
        val decoded = RouteStack.decode("library:\nviewer:abc")

        assertEquals(1, decoded.entries.size)
    }

    // ---------------------------------------------------------------- 场景

    @Test
    fun `tag navigation returns to the work it came from`() {
        // 详情 → 点标签 → 筛选后的库 → 返回 → 详情
        val atDetail = RouteStack.ROOT.push(Route.Detail("abc"))
        val atFilteredLibrary = atDetail.push(Route.Library(tagFilters = listOf("1girl")))

        val back = atFilteredLibrary.pop()!!

        assertEquals("back should land on the work, not exit", Route.Detail("abc"), back.current)
    }

    @Test
    fun `viewer returns to detail`() {
        val stack = RouteStack.ROOT
            .push(Route.Detail("abc"))
            .push(Route.Viewer("abc", 0))

        assertEquals(Route.Detail("abc"), stack.pop()!!.current)
    }
}
