package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.yumoflatimagemanager.ui.components.progress.CircularProgress
import com.example.yumoflatimagemanager.ui.components.progress.LinearProgress
import com.example.yumoflatimagemanager.ui.components.progress.ProgressHeight
import com.example.yumoflatimagemanager.ui.components.progress.ProgressLabelPlacement
import com.example.yumoflatimagemanager.ui.components.progress.ProgressMetrics
import com.example.yumoflatimagemanager.ui.components.progress.ProgressSizes
import com.example.yumoflatimagemanager.ui.components.progress.ProgressStatus

/**
 * 操作进度对话框
 */
@Composable
fun OperationProgressDialog(
    progress: Int,
    total: Int,
    currentFileName: String,
    operationType: String = "处理",
    onCancel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val fraction = ProgressMetrics.fraction(progress, total)
    Dialog(
        onDismissRequest = { /* 不允许点击外部关闭 */ },
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false
        )
    ) {
        Card(
            modifier = modifier
                .fillMaxWidth()
                .padding(16.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface
            ),
            elevation = CardDefaults.cardElevation(defaultElevation = 8.dp)
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // 标题
                Text(
                    text = "${operationType}中…",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Spacer(modifier = Modifier.height(20.dp))

                // 大号环形主视觉：一眼看出"还剩多少"，不靠粗条
                CircularProgress(
                    progress = fraction,
                    size = ProgressSizes.CircularLarge,
                    strokeWidth = ProgressSizes.CircularStrokeLarge,
                    status = ProgressStatus.Active,
                    contentDescription = operationType
                )

                Spacer(modifier = Modifier.height(20.dp))

                // 标准线性进度 + 右侧百分比（tabular 数字，不跳动）
                LinearProgress(
                    progress = fraction,
                    height = ProgressHeight.Standard,
                    labelPlacement = ProgressLabelPlacement.Trailing
                )

                Spacer(modifier = Modifier.height(10.dp))

                // 进度文本
                Text(
                    text = "$progress / $total",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(6.dp))
                
                // 当前文件名
                Text(
                    text = currentFileName,
                    fontSize = MaterialTheme.typography.labelMedium.fontSize,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 2
                )
                
                Spacer(modifier = Modifier.height(16.dp))
                
                // 取消按钮
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("取消")
                }
            }
        }
    }
}
