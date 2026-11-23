package com.example.yumoflatimagemanager.ui.components

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * 多选底部菜单（主栏 + “更多”抽屉）里的一项的**渲染描述**。
 *
 * 设计意图：把原先 [SelectionBottomBar]/[SelectionSecondaryBottomBar] 里硬编码的
 * `when(pageType)` 按钮组合，改成「数据驱动」——UI 只认识这份列表并按顺序渲染，
 * 顺序则由 [com.example.yumoflatimagemanager.data.MenuOrderRepository] 持久化。
 * 这样拖拽排序只需要改“id 的先后”，不必触碰每个按钮的实现。
 *
 * @property id 稳定的持久化标识（**不要用中文 label 当 key**，label 会随场景变：
 *   例如同一枚「编辑」按钮在分类相册显示“编辑相册”、普通相册显示“重命名”）。
 * @property icon 图标
 * @property label 当前显示文字（可随状态动态变：如云按钮“接入云端/删除云端备份”）
 * @property onClick 点击动作
 * @property enabled 是否可点（false → 置灰禁用，与 [SelectionActionButton] 的 enabled 一致）
 * @property visible 是否显示。隐藏项**仍占持久化顺序里的位置**（拖拽时不错位），
 *   仅在渲染时被过滤掉。
 * @property pinned 是否固定（不可拖）。目前只有「更多」按钮是 pinned=true。
 */
@Immutable
data class MenuEntry(
    val id: String,
    val icon: ImageVector,
    val label: String,
    val onClick: () -> Unit,
    val enabled: Boolean = true,
    val visible: Boolean = true,
    val pinned: Boolean = false,
) {
    /** 进入拖拽/渲染列表时的去重键。 */
    val key: String get() = id
}
