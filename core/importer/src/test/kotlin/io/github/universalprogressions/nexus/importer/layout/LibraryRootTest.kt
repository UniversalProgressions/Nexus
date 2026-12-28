package io.github.universalprogressions.nexus.importer.layout

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 库根「就绪」不能只看标识文件在不在。
 *
 * 回归：重新安装 app 后 UID 变了，系统把「所有文件访问」权限收回去；
 * LibraryRoot 仍报告已初始化，恢复却只能读到 0 个文件。
 */
class LibraryRootTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `ensure initializes a new root and can list it`() = runTest {
        val root = File(tmp.root, "Nexus")

        val result = LibraryRoot.ensure(root)

        assertTrue("应初始化成功：${result.errors}", result.ok)
        assertTrue(result.created)
        assertTrue(LibraryRoot.looksLikeRoot(root))
        assertTrue(File(root, LibraryPath.NOMEDIA_NAME).isFile)
        assertTrue(LibraryRoot.hasListingAccess(root))
    }

    @Test
    fun `ensure does not call a root ready when its directory cannot be listed`() = runTest {
        val real = tmp.newFolder("Nexus")
        File(real, LibraryPath.ROOT_MARKER_NAME).writeText("{}")

        // 模拟 Android 上「目录能 stat 到，但 listFiles() 返回 null」的 EACCES。
        val denied = object : File(real.absolutePath) {
            override fun listFiles(): Array<File>? = null
        }

        val result = LibraryRoot.ensure(denied)

        assertFalse(result.ok)
        assertTrue(result.errors.single().contains("所有文件访问"))
        // 标识文件仍“看起来像库根”，但 rootReady 是 ensure.ok && looksLikeRoot，
        // 所以不能仅凭 looksLikeRoot 把恢复按钮点亮。
        assertTrue(LibraryRoot.looksLikeRoot(denied))
        assertFalse(result.ok && LibraryRoot.looksLikeRoot(denied))
    }
}
