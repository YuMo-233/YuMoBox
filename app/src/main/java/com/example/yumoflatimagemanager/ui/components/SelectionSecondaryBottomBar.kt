package com.example.yumoflatimagemanager.ui.components

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.ImageItem

@Composable
fun SelectionSecondaryBottomBar(
    viewModel: MainViewModel,
    isVisible: Boolean,
    onDismiss: () -> Unit,
    orderedImages: List<ImageItem> = emptyList()
) {
    var showSetTimeConfirm by remember { mutableStateOf(false) }
    // 保持当前网格顺序：以传入的显示顺序过滤出已选图片
    val orderedSelected = orderedImages.filter { image ->
        viewModel.selectedImages.any { it.id == image.id }
    }
    AnimatedVisibility(
        visible = isVisible,
        enter = slideInVertically(
            initialOffsetY = { it },
            animationSpec = tween(durationMillis = 300)
        ) + fadeIn(animationSpec = tween(durationMillis = 200)),
        exit = slideOutVertically(
            targetOffsetY = { it },
            animationSpec = tween(durationMillis = 250)
        ) + fadeOut(animationSpec = tween(durationMillis = 150))
    ) {
        // 二级菜单内容 - 直接显示，不覆盖整个屏幕
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .height(80.dp),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 8.dp
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // 添加水印按钮
                SelectionActionButton(
                    icon = Icons.Default.Brush,
                    label = "添加水印",
                    onClick = {
                        onDismiss()
                        viewModel.showWatermarkDialog()
                    }
                )
                // 临时展示按钮
                SelectionActionButton(
                    icon = Icons.Default.Visibility,
                    label = "临时展示",
                    onClick = {
                        onDismiss()
                        viewModel.temporaryExposeSelectedImages()
                    }
                )
                // 设为当前修改时间按钮（仅在存在图片多选上下文时显示）
                if (orderedImages.isNotEmpty()) {
                    SelectionActionButton(
                        icon = Icons.Default.DateRange,
                        label = "设为当前时间",
                        onClick = {
                            showSetTimeConfirm = true
                        }
                    )
                }
            }
        }
    }
    if (showSetTimeConfirm) {
        AlertDialog(
            onDismissRequest = { showSetTimeConfirm = false },
            title = { Text("更新修改时间") },
            text = {
                Text("将选中 ${orderedSelected.size} 张图片的修改日期更新为当前时间，并保持它们当前的先后顺序。是否继续？")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showSetTimeConfirm = false
                        onDismiss()
                        viewModel.updateSelectedModifyTimeToNow(orderedSelected)
                    }
                ) {
                    Text("确定")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSetTimeConfirm = false }) {
                    Text("取消")
                }
            }
        )
    }
}
