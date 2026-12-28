package io.github.universalprogressions.nexus.library

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.universalprogressions.nexus.model.IdFactory
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 删除确认框的按钮接线。
 *
 * 预演内容本身由 WorkDeleter 的测试保证；这里只确认移除、取消、
 * 「同时删除文件…」三个入口确实接到各自回调上。
 */
@RunWith(AndroidJUnit4::class)
class BatchDeleteConfirmDialogTest {

    @get:Rule
    val compose = createComposeRule()

    @Test
    fun `remove cancel and delete-files buttons invoke their callbacks`() {
        var confirmed = 0
        var dismissed = 0
        var deleteFiles = 0
        compose.setContent {
            BatchDeleteConfirmDialog(
                preview = listOf(
                    PreviewItem(
                        id = IdFactory.random(),
                        title = "test work",
                        willDelete = true,
                        detail = "只从库中移除（文件不动）",
                    ),
                ),
                onConfirm = { confirmed++ },
                onDismiss = { dismissed++ },
                onDeleteFiles = { deleteFiles++ },
            )
        }

        compose.onNodeWithText("移除").performClick()
        compose.onNodeWithText("取消").performClick()
        compose.onNodeWithText("同时删除文件…").performClick()

        assertEquals(1, confirmed)
        assertEquals(1, dismissed)
        assertEquals(1, deleteFiles)
    }

    @Test
    fun `file delete shortcut is hidden when the caller does not offer it`() {
        compose.setContent {
            BatchDeleteConfirmDialog(
                preview = listOf(
                    PreviewItem(
                        id = IdFactory.random(),
                        title = "test work",
                        willDelete = true,
                        detail = "只从库中移除（文件不动）",
                    ),
                ),
                onConfirm = {},
                onDismiss = {},
                onDeleteFiles = null,
            )
        }

        compose.onNodeWithText("同时删除文件…").assertDoesNotExist()
    }
}
