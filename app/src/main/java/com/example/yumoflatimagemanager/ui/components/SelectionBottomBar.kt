package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.example.yumoflatimagemanager.ui.theme.Spacing
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 页面类型枚举，用于区分不同的页面
 */
enum class SelectionPageType {
    ALBUM_LIST,      // 相册列表页面（主页面）
    ALBUM_DETAIL     // 相册详情页面
}

/**
 * 多选模式下的底部操作栏
 *
 * “更多”浮层不再内嵌于此，而是由页面在内容区根部通过
 * [SelectionMoreOverlay] 统一承载；本组件只负责展示主操作栏与受控的展开状态。
 */
@Composable
fun SelectionBottomBar(
    onShare: () -> Unit,
    onAddTo: () -> Unit,
    onDelete: () -> Unit,
    onTag: () -> Unit,
    onMore: () -> Unit,
    onRename: () -> Unit = {},
    onEditAlbum: () -> Unit = {},
    onTogglePrivacy: () -> Unit = {},
    canRename: Boolean = false,
    /** 选中相册是否可删除（主相册/分类相册不可删 → 按钮置灰）。 */
    canDelete: Boolean = true,
    showEditAlbum: Boolean = false,
    privacyButtonState: PrivacyButtonState = PrivacyButtonState.HIDDEN,
    pageType: SelectionPageType = SelectionPageType.ALBUM_LIST,
    modifier: Modifier = Modifier,
    moreExpanded: Boolean = false,
    onToggleMore: (() -> Unit)? = null
) {
    Box(modifier = modifier
        .fillMaxWidth()
        .navigationBarsPadding()) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, bottom = 12.dp, end = 12.dp),
            shape = RoundedCornerShape(16.dp),
            shadowElevation = 8.dp,
            color = MaterialTheme.colorScheme.surface
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // 最小值而非固定高度：写死 64dp 会把按钮文字底部裁出"切割感"
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (pageType) {
                    SelectionPageType.ALBUM_LIST -> {
                        // 主页面（相册列表）的按钮组合：删除、重命名/编辑相册、设为隐私、更多

                        // 删除（主相册/分类相册不可删 → 置灰）
                        SelectionActionButton(
                            icon = Icons.Filled.Delete,
                            label = "删除",
                            onClick = onDelete,
                            enabled = canDelete
                        )

                        if (showEditAlbum) {
                            // 编辑相册（分类相册专用）
                            SelectionActionButton(
                                icon = Icons.Filled.Edit,
                                label = "编辑相册",
                                onClick = onEditAlbum
                            )
                        } else {
                            // 重命名
                            SelectionActionButton(
                                icon = Icons.Filled.Edit,
                                label = "重命名",
                                onClick = onRename,
                                enabled = canRename
                            )
                        }

                        // 私密相册相关按钮
                        when (privacyButtonState) {
                            PrivacyButtonState.SET_TO_PRIVATE -> {
                                SelectionActionButton(
                                    icon = Icons.Filled.Lock,
                                    label = "设为私密",
                                    onClick = onTogglePrivacy
                                )
                            }
                            PrivacyButtonState.REMOVE_PRIVATE -> {
                                SelectionActionButton(
                                    icon = Icons.Filled.LockOpen,
                                    label = "取消私密",
                                    onClick = onTogglePrivacy
                                )
                            }
                            PrivacyButtonState.DISABLED -> {
                                SelectionActionButton(
                                    icon = Icons.Filled.Lock,
                                    label = "设为私密",
                                    onClick = { /* 禁用状态下不执行任何操作 */ },
                                    enabled = false
                                )
                            }
                            else -> { /* 不显示任何私密相关按钮 */ }
                        }

                        MoreToggleButton(
                            expanded = moreExpanded,
                            onClick = {
                                if (onToggleMore != null) onToggleMore() else onMore()
                            }
                        )
                    }

                    SelectionPageType.ALBUM_DETAIL -> {
                        // 相册详情页的按钮组合：分享、添加到、删除、添加标签、更多

                        // 分享按钮
                        SelectionActionButton(
                            icon = Icons.Filled.Share,
                            label = "分享",
                            onClick = onShare
                        )

                        // 添加到（移动/复制）
                        SelectionActionButton(
                            icon = Icons.Filled.DriveFileMove,
                            label = "添加到",
                            onClick = onAddTo
                        )

                        // 删除
                        SelectionActionButton(
                            icon = Icons.Filled.Delete,
                            label = "删除",
                            onClick = onDelete
                        )

                        // 编辑标签
                        SelectionActionButton(
                            icon = Icons.Filled.Tag,
                            label = "编辑标签",
                            onClick = onTag
                        )

                        MoreToggleButton(
                            expanded = moreExpanded,
                            onClick = {
                                if (onToggleMore != null) onToggleMore() else onMore()
                            }
                        )
                    }
                }
            }
        }
    }
}

/**
 * “更多”按钮：浮层展开时切换为 ✕ 图标，提示再次点击可收起
 */
@Composable
private fun MoreToggleButton(
    expanded: Boolean,
    onClick: () -> Unit
) {
    SelectionActionButton(
        icon = if (expanded) Icons.Filled.Close else Icons.Filled.MoreVert,
        label = "更多",
        onClick = onClick
    )
}

/**
 * 私密按钮状态枚举
 */
enum class PrivacyButtonState {
    /** 不显示按钮 */
    HIDDEN,
    /** 显示"设为私密"按钮 */
    SET_TO_PRIVATE,
    /** 显示"取消私密"按钮 */
    REMOVE_PRIVATE,
    /** 显示禁用状态的"设为私密"按钮 */
    DISABLED
}

/**
 * 底部菜单中的操作按钮组件。
 *
 * **整块可点**：点击区域覆盖"图标 + 文字标签"两行。历史缺陷：点击语义只挂在 [IconButton]（仅图标），
 * 文字标签是独立节点——点到文字不触发（`common_debug.md` 记为已知坑，且真人手指也常落在字上）。
 * 修法：把 clickable/semantics 提到外层 [Column]，[IconButton] 改为纯展示（onClick = null）。
 */
@Composable
fun SelectionActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    /** 紧凑模式：更小的图标/内边距/字号，用于与底部主操作栏区分（浮层用）。 */
    compact: Boolean = false
) {
    val iconBox = if (compact) 32.dp else 40.dp
    val iconSize = if (compact) 20.dp else 24.dp
    val fontSize = if (compact) {
        MaterialTheme.typography.labelSmall.fontSize
    } else {
        MaterialTheme.typography.labelMedium.fontSize
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .semantics(mergeDescendants = true) {
                contentDescription = label
                // 无障碍状态：按钮不可用时告知 TalkBack，而不是只靠视觉变灰
                stateDescription = if (enabled) "可用" else "不可用"
            }
            .padding(
                horizontal = if (compact) Spacing.xs else Spacing.sm,
                vertical = Spacing.xs
            )
    ) {
        // 纯展示：点击由外层 Column 统一处理（整块可点），这里不再放可点控件
        Box(modifier = Modifier.size(iconBox), contentAlignment = Alignment.Center) {
            Icon(
                icon,
                contentDescription = null, // 由外层 semantics 统一提供，避免重复节点
                tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(iconSize)
            )
        }
        Text(
            text = label,
            fontSize = fontSize,
            // 固定高度容器内单行标签：系统字号放大到 2.0x 时省略而不是撑破/截断半个字
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
