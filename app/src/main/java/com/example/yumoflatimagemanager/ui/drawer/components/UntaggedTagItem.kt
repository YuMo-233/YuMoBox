package com.example.yumoflatimagemanager.ui.drawer.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.ui.theme.StatusColors
import com.example.yumoflatimagemanager.MainViewModel

/**
 * 未分类虚拟标签项组件
 */
@Composable
fun UntaggedTagItem(
    viewModel: MainViewModel,
    lastClickTime: Long,
    onClickTimeUpdate: (Long) -> Unit
) {
    val scope = LocalVirtualAlbumTagFilterScope.current
    val isActive = scope?.activeTagIds?.contains(-1L)
        ?: viewModel.tagViewModel.activeTagFilterIds.contains(-1L)
    val isExcluded = scope?.excludedTagIds?.contains(-1L)
        ?: viewModel.tagViewModel.excludedTagIds.contains(-1L)
    
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable {
                val currentTime = System.currentTimeMillis()
                val isDoubleClick = currentTime - lastClickTime < 300
                onClickTimeUpdate(currentTime)
                
                val isExcluded = scope?.excludedTagIds?.contains(-1L)
                    ?: viewModel.tagViewModel.excludedTagIds.contains(-1L)
                val isActive = scope?.activeTagIds?.contains(-1L)
                    ?: viewModel.tagViewModel.activeTagFilterIds.contains(-1L)

                if (isDoubleClick) {
                    scope?.onToggleExclusion?.invoke(-1L)
                        ?: viewModel.toggleTagExclusion(-1L)
                } else if (isExcluded || isActive) {
                    scope?.onToggleActive?.invoke(-1L)
                        ?: viewModel.toggleTagFilter(-1L)
                } else {
                    scope?.onToggleActive?.invoke(-1L)
                        ?: viewModel.toggleTagFilter(-1L)
                }
            }
            .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Spacer(modifier = Modifier.width(20.dp))
            
            // 标签名称
            Text(
                text = "未分类",
                fontSize = MaterialTheme.typography.bodyLarge.fontSize,
                fontWeight = FontWeight.Normal,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            
            // 未分类图片数量统计
            val untaggedStats = remember {
                derivedStateOf {
                    viewModel.tagViewModel.tagStatistics[-1L]
                }
            }
            val untaggedCount = untaggedStats.value?.totalImageCount ?: 0
            if (untaggedCount > 0) {
                Text(
                    text = "($untaggedCount)",
                    fontSize = MaterialTheme.typography.labelMedium.fontSize,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }
        }
        
        // 激活状态图标
        if (isExcluded) {
            Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "已排除",
                tint = StatusColors.Danger,
                modifier = Modifier.size(16.dp)
            )
        } else if (isActive) {
            Icon(
                imageVector = Icons.Filled.Check,
                contentDescription = "已激活",
                tint = StatusColors.Active,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

