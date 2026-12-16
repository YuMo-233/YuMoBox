package com.example.yumoflatimagemanager.ui

/**
 * NavStack：返回优先级决策（ADR 0035 方案 B：自研轻量 back stack 语义，不引入 Navigation Compose）。
 *
 * 说明：本文件提供的是「返回栈决策层」而非可变栈结构——BackStack 的语义在这里是
 * 「按层优先级决定 pop 哪一层」，见 [resolveBackAction]。
 *
 * 本项目导航分散在三处：Screen 状态机、DrawerController 覆盖层布尔、ViewModel 对话框标志。
 * 这里不重写它们，而是抽一个**只读的返回优先级决策器**：给定当前各层状态，
 * 按固定优先级判断"返回键应该先收起哪一层"。
 *
 * 为什么是决策器而不是真正的栈：现有渲染层用 `AnimatedVisibility` 叠放 + 布尔开关，
 * 改成真栈需要重排 MainActivity 全部渲染代码与所有打开/关闭调用点，风险远大于收益。
 * 决策器把「优先级」从 Activity 的 if 链里抽出来，变成可单测的纯函数，后续要接
 * 预测性返回或真栈时，替换点只有一处。
 */
enum class BackAction {
    /** 关闭虚拟相册（最高优先） */
    CLOSE_VIRTUAL_ALBUM,
    /** 关闭子标签相册 */
    CLOSE_SUB_TAG_ALBUM,
    /** 关闭标签抽屉 */
    CLOSE_TAG_MANAGER,
    /** 关闭创建相册对话框 */
    CLOSE_CREATE_ALBUM_DIALOG,
    /** 退出多选（清除选择并退出选择模式） */
    EXIT_SELECTION,
    /** 从当前屏幕回到相册列表（由 ScreenManager 处理） */
    SCREEN_BACK,
    /** 已在根页面：把任务切后台 */
    EXIT_TO_BACKGROUND,
}

/**
 * 计算返回键应执行的动作。纯函数，便于单测覆盖优先级。
 *
 * 优先级（越临时、越局部的状态越先被关掉）：
 * 虚拟相册 → 子标签相册 → 标签抽屉 → 创建相册对话框 → 选择态 → 屏幕返回 → 退后台。
 *
 * 关于「选择态 vs 屏幕返回」：这里是唯一权威的排序点。相册详情里开着多选时按返回，
 * 先退出多选（ADR 0037 的接线改写，语义从 ADR 0035 的「屏幕返回优先」调整为「选择态优先」）。
 */
fun resolveBackAction(
    isVirtualAlbumOpen: Boolean,
    isSubTagAlbumOpen: Boolean,
    isTagManagerOpen: Boolean,
    isCreateAlbumDialogVisible: Boolean,
    isSelectionMode: Boolean,
    isAtRootScreen: Boolean,
): BackAction = when {
    isVirtualAlbumOpen -> BackAction.CLOSE_VIRTUAL_ALBUM
    isSubTagAlbumOpen -> BackAction.CLOSE_SUB_TAG_ALBUM
    isTagManagerOpen -> BackAction.CLOSE_TAG_MANAGER
    isCreateAlbumDialogVisible -> BackAction.CLOSE_CREATE_ALBUM_DIALOG
    isSelectionMode -> BackAction.EXIT_SELECTION
    !isAtRootScreen -> BackAction.SCREEN_BACK
    else -> BackAction.EXIT_TO_BACKGROUND
}
