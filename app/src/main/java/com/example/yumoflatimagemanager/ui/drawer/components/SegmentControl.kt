package com.example.yumoflatimagemanager.ui.drawer.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.yumoflatimagemanager.ui.theme.StatusColors

/** 段控件模式：筛选（单击纳入）/ 排除（单击剔除）。显式化，替代隐藏双击。 */
enum class SelectionMode { INCLUDE, EXCLUDE }

@Composable
fun SelectionModeSegment(
    mode: SelectionMode,
    onModeChange: (SelectionMode) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SegmentItem("筛选", mode == SelectionMode.INCLUDE, { onModeChange(SelectionMode.INCLUDE) }, Modifier.weight(1f))
        SegmentItem("排除", mode == SelectionMode.EXCLUDE, { onModeChange(SelectionMode.EXCLUDE) }, Modifier.weight(1f))
    }
}

@Composable
private fun SegmentItem(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxHeight()
            .clip(RoundedCornerShape(8.dp))
            .then(
                if (selected) {
                    Modifier
                        .background(StatusColors.SelectedFill)
                        .border(1.dp, StatusColors.AccentInk, RoundedCornerShape(8.dp))
                } else Modifier
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = if (selected) StatusColors.AccentInk else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}