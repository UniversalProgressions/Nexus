package io.github.universalprogressions.nexus.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * 库页面与系列详情页共用的删除确认 / 删除文件二次确认 / 结果汇总。
 *
 * 删除状态放在 [LibraryViewModel] 里（待删 work 的预演、确认、执行），
 * 两个页面只负责触发和展示；这样在系列详情里删单张、删多选、删整棵树
 * 和库页面多选删除走的是同一套安全确认流程。
 */
@Composable
internal fun LibraryDeleteDialogs(
    vm: LibraryViewModel,
    onDeleteConfirmed: () -> Unit = {},
) {
    val state by vm.state.collectAsStateWithLifecycle()

    state.pendingBatchDelete?.let { preview ->
        BatchDeleteConfirmDialog(
            preview = preview,
            onConfirm = {
                onDeleteConfirmed()
                vm.confirmBatchDelete()
            },
            onDismiss = vm::cancelBatchDelete,
            onDeleteFiles = vm::prepareFileDelete,
        )
    }

    state.pendingFileDelete?.let { preview ->
        FileDeleteConfirmDialog(
            preview = preview,
            onConfirm = {
                onDeleteConfirmed()
                vm.confirmBatchDelete(includeFiles = true)
            },
            onDismiss = vm::cancelFileDelete,
        )
    }

    state.deleteReport?.let { report ->
        BatchDeleteReportDialog(report = report, onDismiss = vm::dismissDeleteReport)
    }
}
