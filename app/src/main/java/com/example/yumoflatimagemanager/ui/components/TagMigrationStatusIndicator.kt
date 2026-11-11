package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.ui.theme.StatusColors
import com.example.yumoflatimagemanager.data.model.MigrationStatus

/**
 * 标签迁移状态指示器组件
 * 
 * 用于在标签列表或标签详情页面显示迁移状态
 * 
 * @param migrationStatus 迁移状态
 * @param progress 迁移进度（0.0 - 1.0）
 * @param onRetryClick 重试按钮点击事件
 * @param modifier 修饰符
 */
@Composable
fun TagMigrationStatusIndicator(
    migrationStatus: MigrationStatus,
    progress: Float = 0f,
    onRetryClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    when (migrationStatus) {
        MigrationStatus.NOT_STARTED -> {
            // 显示"需要迁移"提示
            MigrationNotStartedIndicator(
                modifier = modifier
            )
        }
        MigrationStatus.IN_PROGRESS -> {
            // 显示进度条
            MigrationInProgressIndicator(
                progress = progress,
                modifier = modifier
            )
        }
        MigrationStatus.COMPLETED -> {
            // 显示成功图标
            MigrationCompletedIndicator(
                modifier = modifier
            )
        }
        MigrationStatus.FAILED, MigrationStatus.PARTIAL_SUCCESS -> {
            // 显示失败提示和重试按钮
            MigrationFailedIndicator(
                isPartialSuccess = migrationStatus == MigrationStatus.PARTIAL_SUCCESS,
                onRetryClick = onRetryClick,
                modifier = modifier
            )
        }
    }
}

/**
 * 迁移未开始指示器
 */
@Composable
private fun MigrationNotStartedIndicator(
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Default.Info,
            contentDescription = "需要迁移",
            tint = StatusColors.Warning, // 橙色
            modifier = Modifier.size(20.dp)
        )
        
        Spacer(modifier = Modifier.width(8.dp))
        
        Text(
            text = "需要迁移到哈希匹配",
            style = MaterialTheme.typography.bodySmall,
            color = StatusColors.Warning,
            fontWeight = FontWeight.Medium
        )
    }
}

/**
 * 迁移进行中指示器
 */
@Composable
private fun MigrationInProgressIndicator(
    progress: Float,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp
            )
            
            Spacer(modifier = Modifier.width(8.dp))
            
            Text(
                text = "正在迁移到哈希匹配...",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium
            )
            
            Spacer(modifier = Modifier.weight(1f))
            
            Text(
                text = "${(progress * 100).toInt()}%",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary
            )
        }
        
        Spacer(modifier = Modifier.height(4.dp))
        
        LinearProgressIndicator(
            progress = progress,
            modifier = Modifier.fillMaxWidth(),
            trackColor = MaterialTheme.colorScheme.surfaceVariant
        )
    }
}

/**
 * 迁移完成指示器
 */
@Composable
private fun MigrationCompletedIndicator(
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Default.CheckCircle,
            contentDescription = "迁移完成",
            tint = StatusColors.Success, // 绿色
            modifier = Modifier.size(20.dp)
        )
        
        Spacer(modifier = Modifier.width(8.dp))
        
        Text(
            text = "已使用哈希匹配",
            style = MaterialTheme.typography.bodySmall,
            color = StatusColors.Success,
            fontWeight = FontWeight.Medium
        )
    }
}

/**
 * 迁移失败指示器
 */
@Composable
private fun MigrationFailedIndicator(
    isPartialSuccess: Boolean,
    onRetryClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Default.Error,
            contentDescription = if (isPartialSuccess) "部分失败" else "迁移失败",
            tint = StatusColors.Danger, // 红色
            modifier = Modifier.size(20.dp)
        )
        
        Spacer(modifier = Modifier.width(8.dp))
        
        Column(
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = if (isPartialSuccess) "部分迁移失败" else "迁移失败",
                style = MaterialTheme.typography.bodySmall,
                color = StatusColors.Danger,
                fontWeight = FontWeight.Medium
            )
            
            if (isPartialSuccess) {
                Text(
                    text = "部分图片无法计算哈希",
                    style = MaterialTheme.typography.bodySmall,
                    color = StatusColors.Danger.copy(alpha = 0.7f)
                )
            }
        }
        
        TextButton(
            onClick = onRetryClick,
            colors = ButtonDefaults.textButtonColors(
                contentColor = StatusColors.Danger
            )
        ) {
            Text("重试")
        }
    }
}

/**
 * 迁移状态提示对话框
 * 
 * 用于向用户解释迁移的概念和操作
 * 
 * @param onDismiss 关闭对话框
 * @param onMigrate 开始迁移
 */
@Composable
fun MigrationInfoDialog(
    onDismiss: () -> Unit,
    onMigrate: () -> Unit
) {
    AlertDialog(
        icon = {
            Icon(
                imageVector = Icons.Default.Warning,
                contentDescription = "迁移提示"
            )
        },
        title = {
            Text("标签数据迁移")
        },
        text = {
            Column {
                Text(
                    text = "为了提高图片识别的可靠性，需要将标签数据从路径匹配升级为哈希匹配。",
                    style = MaterialTheme.typography.bodyMedium
                )
                
                Spacer(modifier = Modifier.height(16.dp))
                
                Text(
                    text = "优势：",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
                
                Spacer(modifier = Modifier.height(8.dp))
                
                Text(
                    text = "• 不受文件移动、重命名影响\n• 基于像素内容，更准确\n• 可以识别相同图片的不同副本",
                    style = MaterialTheme.typography.bodySmall
                )
                
                Spacer(modifier = Modifier.height(16.dp))
                
                Text(
                    text = "注意：首次迁移可能需要较长时间，取决于图片数量。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        },
        onDismissRequest = onDismiss,
        confirmButton = {
            Button(onClick = onMigrate) {
                Text("开始迁移")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("稍后")
            }
        },
        shape = RoundedCornerShape(16.dp)
    )
}
