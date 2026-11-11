package com.example.yumoflatimagemanager.ui.components

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * 全应用 Snackbar 入口（唯一来源）。
 *
 * 目的：给"短暂反馈（成功/失败/提示）"一个统一渠道，业务层不必各自裸调系统 Toast。
 *
 * 用法：
 * ```
 * val snackbar = rememberAppSnackbarState()
 * // 在 Scaffold(snackbarHost = { SnackbarHost(snackbar) }) 里挂上
 * scope.launch { snackbar.showMessage("已保存") }
 * ```
 *
 * 注意：必须在页面级 `remember` 一次，并挂到某个 `SnackbarHost` 上；
 * **不要**临时新建 SnackbarHostState 再直接 show（没有对应 Host 时消息不会显示）。
 */
@Composable
fun rememberAppSnackbarState(): SnackbarHostState = remember { SnackbarHostState() }

/** 语义别名：统一入口的推荐写法（与 rememberAppSnackbarState 等价）。 */
@Composable
fun AppSnackbarHostState(): SnackbarHostState = rememberAppSnackbarState()

/** 统一消息入口：成功/失败/信息都走这里，带可选动作（用于撤销等）。 */
suspend fun SnackbarHostState.showMessage(
    message: String,
    actionLabel: String? = null,
    withDismissAction: Boolean = false,
) {
    showSnackbar(
        message = message,
        actionLabel = actionLabel,
        withDismissAction = withDismissAction,
    )
}

/** 便捷重载：从已有协程作用域发送，避免调用点每次写 scope.launch。 */
fun SnackbarHostState.showMessageAsync(
    scope: CoroutineScope,
    message: String,
    actionLabel: String? = null,
) {
    scope.launch { showMessage(message, actionLabel) }
}
