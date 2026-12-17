package com.example.yumoflatimagemanager.ui.drawer.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.ui.theme.FontSizes
import com.example.yumoflatimagemanager.ui.theme.Sizes
import com.example.yumoflatimagemanager.ui.theme.Spacing

/**
 * 「未分类」行（56dp）：与标签行同款式，只是不带勾选圈、也没有重命名/添加引用。
 *
 * 右侧留出与标签行同宽的空白（两个 40dp 动作位），让所有行的计数列在竖直方向对齐——
 * 对齐是"表格式列表"最省力的可读性手段，比给每行加分隔线有效。
 */
@Composable
fun UntaggedTagItem(
    viewModel: MainViewModel,
    lastClickTime: Long,
    onClickTimeUpdate: (Long) -> Unit,
) {
    val scope = LocalVirtualAlbumTagFilterScope.current
    val colors = drawerColors()
    val isActive = scope?.activeTagIds?.contains(-1L)
        ?: viewModel.tagViewModel.activeTagFilterIds.contains(-1L)
    val isExcluded = scope?.excludedTagIds?.contains(-1L)
        ?: viewModel.tagViewModel.excludedTagIds.contains(-1L)
    val count = viewModel.tagViewModel.tagStatistics[-1L]?.totalImageCount ?: 0

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(Sizes.rowTag)
            .background(
                when {
                    isExcluded -> colors.excludedRowBg
                    isActive -> colors.activeRowBg
                    else -> Color.Transparent
                }
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 与标签行的拖拽手柄位同宽的占位：未分类行不可拖拽，但名称起点要与上方统一
        Spacer(modifier = Modifier.width(Sizes.dragHandleSlot))
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .clickable {
                    val currentTime = System.currentTimeMillis()
                    val isDoubleClick = currentTime - lastClickTime < UntaggedDoubleClickWindowMillis
                    onClickTimeUpdate(currentTime)
                    val excludedNow = scope?.excludedTagIds?.contains(-1L)
                        ?: viewModel.tagViewModel.excludedTagIds.contains(-1L)
                    if (isDoubleClick) {
                        scope?.onToggleExclusion?.invoke(-1L)
                            ?: viewModel.toggleTagExclusion(-1L)
                    } else {
                        if (excludedNow) {
                            scope?.onToggleExclusion?.invoke(-1L)
                                ?: viewModel.toggleTagExclusion(-1L)
                        }
                        scope?.onToggleActive?.invoke(-1L)
                            ?: viewModel.toggleTagFilter(-1L)
                    }
                }
                .padding(start = Spacing.xs, end = Spacing.sm)
                .semantics {
                    contentDescription = when {
                        isExcluded -> "未分类，已排除"
                        isActive -> "未分类，已选中"
                        else -> "未分类"
                    }
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "未分类",
                fontSize = FontSizes.title,
                fontWeight = if (isActive) FontWeight.Medium else FontWeight.Normal,
                color = when {
                    isExcluded -> colors.secondary
                    isActive -> colors.accentText
                    else -> colors.body
                },
                textDecoration = if (isExcluded) TextDecoration.LineThrough else null,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }

        Box(
            modifier = Modifier
                .width(Sizes.countsColumn)
                .fillMaxHeight()
                .padding(end = Spacing.sm),
            contentAlignment = Alignment.CenterEnd,
        ) {
            DrawerCountsColumn(primary = count, total = 0)
        }
        // 与标签行的「重命名 + 添加引用」两个动作位同宽，保持计数列对齐
        Spacer(modifier = Modifier.width(Sizes.touchMin * 2))
        Box(
            modifier = Modifier
                .width(Sizes.selectionSlot)
                .fillMaxHeight(),
            contentAlignment = Alignment.Center,
        ) {
            DrawerSelectionMark(active = isActive, excluded = isExcluded)
        }
    }
}

/** 双击判定窗口（毫秒）：与原实现一致。 */
private const val UntaggedDoubleClickWindowMillis = 300L
