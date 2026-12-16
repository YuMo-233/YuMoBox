package com.example.yumoflatimagemanager.feature.nav

import com.example.yumoflatimagemanager.ui.BackAction
import com.example.yumoflatimagemanager.ui.resolveBackAction

/**
 * 返回键编排。
 *
 * 返回键不是"一个 if"，而是一条**优先级链**：越临时、越局部的状态越先被关掉。
 * 把它单独放在导航域，是因为这条链会持续生长（将来还要接进度对话框、水印预览等），
 * 留在 ViewModel 里只会让 `else if` 越堆越长。见 ADR 0022 ⑤4、ADR 0035、ADR 0037。
 *
 * 优先级计算收敛到纯函数 [resolveBackAction]（`ui/NavStack.kt`），本类只负责
 * 「取状态 → resolve → 分派 **ViewModel 侧的**动作」。UI 侧动作（关抽屉、退后台）
 * 由 Activity 依据返回的 [BackAction] 执行，避免把渲染层状态塞进本类。
 */
class NavigationCoordinator(
    private val host: NavigationHost
) {

    /** 宿主能力：ViewModel 提供状态读取与动作，本类只负责"谁先谁后" */
    interface NavigationHost {
        fun isSelectionMode(): Boolean
        fun clearSelectionAndExitSelectionMode()
        fun isCreateAlbumDialogVisible(): Boolean
        fun hideCreateAlbumDialog()
        fun isInAlbumDetail(): Boolean
        fun refreshSelectionMode()
        fun screenBack()
    }

    /**
     * 一次返回涉及的全部层级状态。
     *
     * 抽屉三布尔与"是否在根屏"由 Activity（渲染层 owner）提供，其余由宿主读取；
     * 统一装进这个不可变快照，交给纯函数决策。
     */
    data class BackLayerState(
        val isVirtualAlbumOpen: Boolean,
        val isSubTagAlbumOpen: Boolean,
        val isTagManagerOpen: Boolean,
        val isAtRootScreen: Boolean,
    )

    /**
     * 处理返回键：取状态 → 纯函数决策 → 分派。
     *
     * ViewModel 侧动作（退选择态、关创建相册对话框、屏幕返回）在此执行；
     * 抽屉类动作与退后台**不执行**，由调用方按返回的 [BackAction] 处理。
     *
     * @return 本次决策得到的动作（供 Activity 分派 UI 侧动作）
     */
    fun handleBackPress(state: BackLayerState): BackAction {
        val action = resolveBackAction(
            isVirtualAlbumOpen = state.isVirtualAlbumOpen,
            isSubTagAlbumOpen = state.isSubTagAlbumOpen,
            isTagManagerOpen = state.isTagManagerOpen,
            isCreateAlbumDialogVisible = host.isCreateAlbumDialogVisible(),
            isSelectionMode = host.isSelectionMode(),
            isAtRootScreen = state.isAtRootScreen,
        )
        when (action) {
            // ViewModel 侧：直接执行
            BackAction.CLOSE_CREATE_ALBUM_DIALOG -> host.hideCreateAlbumDialog()
            BackAction.EXIT_SELECTION -> host.clearSelectionAndExitSelectionMode()
            BackAction.SCREEN_BACK -> {
                // 在返回操作之前只刷新选择模式状态，避免不必要的UI刷新
                if (host.isInAlbumDetail()) {
                    host.refreshSelectionMode()
                }
                host.screenBack()
            }
            // UI 侧：由 Activity 执行（关抽屉 / moveTaskToBack）
            BackAction.CLOSE_VIRTUAL_ALBUM,
            BackAction.CLOSE_SUB_TAG_ALBUM,
            BackAction.CLOSE_TAG_MANAGER,
            BackAction.EXIT_TO_BACKGROUND -> Unit
        }
        return action
    }
}
