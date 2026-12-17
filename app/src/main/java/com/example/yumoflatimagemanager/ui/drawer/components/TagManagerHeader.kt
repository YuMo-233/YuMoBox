package com.example.yumoflatimagemanager.ui.drawer.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import com.example.yumoflatimagemanager.ui.theme.FontSizes
import com.example.yumoflatimagemanager.ui.theme.Sizes
import com.example.yumoflatimagemanager.ui.theme.Spacing

/**
 * 标签抽屉标题行（56dp）。
 *
 * 左「标签管理」16sp/600；右关闭按钮：可见圆 40dp、触控区 48dp（[Sizes.touchComfort]），
 * 图标 20dp。关闭按钮做成"可见圆 + 大触控区"是为了同时满足"眼睛看到的尺寸"与
 * "手指按得到的尺寸"，两者不必相等，但触控区必须 ≥ 最小触控尺寸。
 *
 * 语义变更（相对改版前）：改版前的 × 是"重置标签状态"（清筛选/折树），与本位置
 * 全平台通行的"关闭抽屉"含义冲突，故按设计规范改为关闭；清除筛选项改由逐行取消勾选完成。
 */
@Composable
fun TagManagerHeader(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = drawerColors()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(Sizes.rowTitle)
            .padding(start = Spacing.lg, end = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "标签管理",
            fontSize = FontSizes.title,
            fontWeight = FontWeight.SemiBold,
            color = colors.body,
            modifier = Modifier.weight(1f),
        )
        DrawerIconButton(
            icon = Icons.Filled.Close,
            contentDescription = "关闭标签抽屉",
            onClick = onClose,
            size = Sizes.touchComfort,
            visualSize = Sizes.touchMin,
            iconSize = Sizes.iconLg,
            containerColor = colors.chipBg,
            contentColor = colors.body,
        )
    }
}
