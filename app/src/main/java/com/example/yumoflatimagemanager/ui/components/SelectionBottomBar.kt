package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.yumoflatimagemanager.ui.theme.Spacing

/** 相册列表页面（主页面）。 */
enum class SelectionPageType { ALBUM_LIST, ALBUM_DETAIL }

/**
 * 隐私按钮的四种状态（由各屏幕根据选中相册推导后传入）。
 *
 * 该枚举仅作为「推导结果」的载体，渲染层把它翻译成 [MenuEntry] 的 visible/enabled/label/icon。
 */
enum class PrivacyButtonState { HIDDEN, SET_TO_PRIVATE, REMOVE_PRIVATE, DISABLED }

/**
 * 多选主操作栏（旧两态版）。
 *
 * **注意：本函数已不是任何页面的渲染入口** —— 单容器改造后三屏统一用 [SelectionActionGrid]
 * （收起时只露底行、点「更多」向上展开抽屉段）。此容器连同「更多」浮层一并作废，
 * 仅保留文件里的 [SelectionActionButton] / [MoreToggleButton] 两个可复用按钮供新容器调用。
 *
 * @param entries 外层区条目（已按用户自定义顺序排好；内部再按 visible 过滤）
 * @param moreExpanded 「更多」是否处于展开态（用于切换图标）
 * @param onToggleMore 点击「更多」的回调
 * @param onLongPressAction 长按任一按钮进入整理态的回调；为 null 时禁用长按
 * @param moreEnabled 抽屉里是否还有可见条目；为 false 时整个「更多」按钮不渲染
 *   （否则点开只会得到一张空遮罩，用户会以为卡死）
 */
@Composable
fun SelectionBottomBar(
    entries: List<MenuEntry>,
    moreExpanded: Boolean,
    onToggleMore: () -> Unit,
    modifier: Modifier = Modifier,
    onLongPressAction: (() -> Unit)? = null,
    moreEnabled: Boolean = true
) {
    // 高度用「最小」而非固定 64dp，固定值会把按钮文字底部裁出切割感。
    Box(modifier = modifier.fillMaxWidth().navigationBarsPadding()) {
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
                    .heightIn(min = 64.dp)
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically
            ) {
                entries.filter { it.visible }.forEach { entry ->
                    SelectionActionButton(
                        icon = entry.icon,
                        label = entry.label,
                        onClick = entry.onClick,
                        enabled = entry.enabled,
                        onLongClick = onLongPressAction
                    )
                }
                if (moreEnabled) {
                    MoreToggleButton(
                        expanded = moreExpanded,
                        onClick = onToggleMore,
                        onLongClick = onLongPressAction
                    )
                }
            }
        }
    }
}

@Composable
internal fun MoreToggleButton(
    expanded: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null
) {
    SelectionActionButton(
        icon = if (expanded) Icons.Filled.Close else Icons.Filled.MoreVert,
        label = "更多",
        onClick = onClick,
        enabled = enabled,
        onLongClick = onLongClick
    )
}

/**
 * 单个操作按钮（图标 + 文字）。全仓复用。
 *
 * 注意：点击语义必须挂在**整块 Column** 上（而不仅是图标），
 * 否则会出现「点文字不触发」的历史缺陷。
 *
 * @param onLongClick 长按时回调；为 null 时只响应单击
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SelectionActionButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    compact: Boolean = false,
    onLongClick: (() -> Unit)? = null
) {
    val iconBox = if (compact) 32.dp else 40.dp
    val iconSize = if (compact) 20.dp else 24.dp
    // compact 档（抽屉格）字号降到 10sp 并允许两行：抽屉一行最多 4 格，
    // 「下载中 12/345」这类动态长文案在 11sp 单行下必被省略号截断（第5轮 UX 必修）。
    val fontSize = if (compact) 10.sp else MaterialTheme.typography.labelMedium.fontSize
    val lineHeight = if (compact) 12.sp else MaterialTheme.typography.labelMedium.lineHeight
    val maxLines = if (compact) 2 else 1
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .combinedClickable(
                enabled = enabled,
                onLongClick = onLongClick,
                onClick = onClick
            )
            .semantics(mergeDescendants = true) {
                contentDescription = label
                stateDescription = if (enabled) "可用" else "不可用"
            }
            // widthIn 必须在 padding **之前**（外层）：它约束的是格子总宽，
            // 一行 4 格的可用宽度约 78dp（360dp 屏 - 面板 24 - 内 padding 24 后除以 4），
            // 上限取 76dp 保证 4 格排下来不溢出，下限 64dp 保证「分享」这类短词不被挤成竖排。
            .then(if (compact) Modifier.widthIn(min = 64.dp, max = 76.dp) else Modifier)
            .padding(
                horizontal = if (compact) Spacing.xs else Spacing.sm,
                vertical = Spacing.xs
            )
    ) {
        Box(modifier = Modifier.size(iconBox), contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (enabled) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(iconSize)
            )
        }
        Text(
            text = label,
            fontSize = fontSize,
            lineHeight = lineHeight,
            maxLines = maxLines,
            textAlign = TextAlign.Center,
            overflow = TextOverflow.Ellipsis,
            color = if (enabled) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            }
        )
    }
}
