package com.example.yumoflatimagemanager.feature.nav

/**
 * 返回键编排。
 *
 * 返回键不是"一个 if"，而是一条**优先级链**：越临时、越局部的状态越先被关掉。
 * 把它单独放在导航域，是因为这条链会持续生长（将来还要接进度对话框、水印预览等），
 * 留在 ViewModel 里只会让 `else if` 越堆越长。见 ADR 0022 ⑤4。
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
     * 处理返回键：选中态 → 创建相册对话框 → 屏幕返回。
     *
     * 注：原第四条分支"移动对话框"已随 `moveSelectedImages` 的死代码清理一并移除
     * （`b822d71` 删掉了唯一写入口，该分支永不可达）。
     */
    fun handleBackPress() {
        if (host.isSelectionMode()) {
            // 处于选择模式：清除选择并退出选择模式
            host.clearSelectionAndExitSelectionMode()
        } else if (host.isCreateAlbumDialogVisible()) {
            // 创建相册对话框显示：先关对话框
            host.hideCreateAlbumDialog()
        } else {
            // 在返回操作之前只刷新选择模式状态，避免不必要的UI刷新
            if (host.isInAlbumDetail()) {
                host.refreshSelectionMode()
            }
            host.screenBack()
        }
    }
}
