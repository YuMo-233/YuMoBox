package com.example.yumoflatimagemanager.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.microsoft.identity.client.IAccount
import kotlinx.coroutines.launch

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

                // 微软账户分组
                Text(text = "微软账户", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(8.dp))
                
                // 使用MSAL进行身份验证
                MicrosoftAuthSection()

                Spacer(modifier = Modifier.height(16.dp))

                // 隐私分组
                Text(text = "隐私", style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(8.dp))
                Text(text = "这里可以放置隐私相关设置，如安全模式、备份等。")
            }
        }
    }
}

/**
 * 微软账户身份验证部分
 */
@Composable
private fun MicrosoftAuthSection() {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    
    // 跟踪当前登录的账户
    val currentAccount = remember { mutableStateOf<IAccount?>(null) }
    
    // 加载当前账户
    LaunchedEffect(Unit) {
        MsalAuthManager.getCurrentAccount {account ->
            currentAccount.value = account
        }
    }
    
    // 监听身份验证结果
    LaunchedEffect(Unit) {
        coroutineScope.launch {
            MsalAuthManager.authResultFlow.collect {result ->
                when (result) {
                    is MsalAuthManager.AuthResultWrapper.Success -> {
                        currentAccount.value = result.result.account
                    }
                    is MsalAuthManager.AuthResultWrapper.Error -> {
                        // 处理错误
                    }
                    is MsalAuthManager.AuthResultWrapper.Cancelled -> {
                        // 处理取消
                    }
                }
            }
        }
    }
    
    Column(modifier = Modifier.fillMaxWidth()) {
        if (currentAccount.value == null) {
            // 未登录状态 - 显示登录按钮
            Button(
                onClick = {
                    val activity = context as? android.app.Activity
                    if (activity != null) {
                        MsalAuthManager.signIn(activity)
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(text = "使用微软账户登录")
            }
        } else {
            // 已登录状态 - 显示账户信息和登出按钮
            val account = currentAccount.value!!
            
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(8.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(
                    modifier = Modifier
                        .padding(16.dp)
                ) {
                Text(
                    text = "已登录",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary
                )
                
                Spacer(modifier = Modifier.height(8.dp))
                
                Text(
                    text = account.username ?: "Microsoft账户",
                    style = MaterialTheme.typography.bodyLarge
                )
                
                Spacer(modifier = Modifier.height(16.dp))
                
                Button(
                    onClick = {
                        MsalAuthManager.signOut()
                        currentAccount.value = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Text(text = "登出")
                }
                }
            }
        }
    }
}
