package com.example.yumoflatimagemanager.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.MainViewModel

/**
 * 简易可扩展的设置页面（顶部：左上退出，标题紧随退出按钮，整体右侧留白）
 */
@Composable
fun SettingsScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    // 系统返回键也返回上一层
    BackHandler {
        viewModel.navigateToAlbums()
    }

    Surface(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 顶部栏：左侧退出，标题紧随退出按钮，右侧保持空间
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { viewModel.navigateToAlbums() }) {
                    Icon(imageVector = Icons.Default.ArrowBack, contentDescription = "返回")
                }

                Spacer(modifier = Modifier.width(8.dp))

                Text(
                    text = "设置",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.align(Alignment.CenterVertically)
                )

                Spacer(modifier = Modifier.weight(1f))
            }

            Divider()

            Column(modifier = Modifier.padding(16.dp)) {
                // 常规分组 - 示例项
                Text(text = "常规", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(8.dp))

                val exampleText = remember { "示例选项" }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = exampleText)
                    Switch(checked = false, onCheckedChange = {})
                }

                Spacer(modifier = Modifier.height(16.dp))

                // 隐私分组
                Text(text = "隐私", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(8.dp))
                Text(text = "这里可以放置隐私相关设置，如安全模式、备份等。")
            }
        }
    }
}
