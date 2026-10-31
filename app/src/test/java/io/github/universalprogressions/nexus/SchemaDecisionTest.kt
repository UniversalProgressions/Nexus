package io.github.universalprogressions.nexus

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「要不要重建库」的判定逻辑。
 *
 * 这是数据安全相关代码：判错一次就是用户库被清。
 *
 * 只测纯逻辑（[SchemaDecision]）；读 `user_version` 那部分需要 Android 的
 * `SQLiteDatabase`，在真机上验证。
 */
class SchemaDecisionTest {

    private val expected = 1L

    // ---------------------------------------------------------------- 不重建

    @Test
    fun `version 0 is a fresh database and is kept`() {
        // user_version = 0 表示「从没设置过」——
        // 全新库或首次建库中途失败，重建没有意义。
        assertFalse(SchemaDecision.needsRebuild(storedVersion = 0, expectedVersion = expected))
    }

    @Test
    fun `same version does not need rebuild`() {
        assertFalse(SchemaDecision.needsRebuild(storedVersion = 1, expectedVersion = 1))
    }

    @Test
    fun `lower version does not need rebuild`() {
        // 库是 version 1，代码是 version 3 → SQLDelight 跑 1.sqm 和 2.sqm
        assertFalse(
            "migrations handle upgrades",
            SchemaDecision.needsRebuild(storedVersion = 1, expectedVersion = 3),
        )
    }

    @Test
    fun `version 0 with higher expected still does not need rebuild`() {
        assertFalse(SchemaDecision.needsRebuild(storedVersion = 0, expectedVersion = 5))
    }

    // ---------------------------------------------------------------- 重建

    @Test
    fun `null version needs rebuild`() {
        // 文件存在但读不出 user_version → 损坏
        assertTrue(
            "unreadable version means a corrupt database",
            SchemaDecision.needsRebuild(storedVersion = null, expectedVersion = expected),
        )
    }

    @Test
    fun `higher version needs rebuild`() {
        // 降级安装：库是 version 5，代码是 version 3，SQLDelight 无法回退
        assertTrue(
            "downgrade cannot be migrated",
            SchemaDecision.needsRebuild(storedVersion = 5, expectedVersion = 3),
        )
    }

    @Test
    fun `one version ahead needs rebuild`() {
        assertTrue(SchemaDecision.needsRebuild(storedVersion = 2, expectedVersion = 1))
    }
}
