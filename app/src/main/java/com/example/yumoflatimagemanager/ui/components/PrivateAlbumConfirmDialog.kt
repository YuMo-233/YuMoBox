package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 相册子文件夹信息数据类
 */
data class AlbumSubFoldersInfo(
    val albumName: String,
    val subFolders: List<String>
)

/**
 * 私有相册确认对话框
 * 当用户尝试将包含子文件夹的相册添加为私有相册时显示
 */
@Composable
fun PrivateAlbumConfirmDialog(
    albumsInfo: List<AlbumSubFoldersInfo>,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "确认添加私有相册",
                fontWeight = FontWeight.Bold,
                fontSize = MaterialTheme.typography.titleMedium.fontSize
            )
        },
        text = {
            // 使用Box作为外层容器，固定高度并确保内容可滚动
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(400.dp) // 设置固定高度
            ) {
                // 使用LazyColumn实现高效滚动，支持长列表
                LazyColumn(
                    modifier = Modifier.fillMaxSize()
                ) {
                    // 遍历显示每个相册的子文件夹列表
                    items(albumsInfo) { albumInfo ->
                        // 相册标题
                        Text(
                            text = "相册\"${albumInfo.albumName}\"包含以下子文件夹们：",
                            fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                            lineHeight = 20.sp,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )
                        
                        // 子文件夹列表
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                        ) {
                            Column {
                                albumInfo.subFolders.forEach { folder ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "•",
                                            modifier = Modifier.width(16.dp),
                                            fontSize = MaterialTheme.typography.bodyMedium.fontSize
                                        )
                                        Text(
                                            text = folder,
                                            fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                        }
                        
                        // 相册之间的分隔
                        HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp))
                    }
                    
                    // 确认提示
                    item {
                        Text(
                            text = "是否继续？",
                            fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(top = 16.dp, bottom = 24.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("确认")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}