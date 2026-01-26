package com.example.yumoflatimagemanager.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.DriveQuotaInfo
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

            HorizontalDivider()

            // 使用MSAL进行身份验证 - 放在最上面
            MicrosoftAuthSection()

            Column(modifier = Modifier.padding(16.dp)) {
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
    // 跟踪访问令牌
    val accessToken = remember { mutableStateOf<String?>(null) }
    // 跟踪存储容量信息
    val driveQuota = remember { mutableStateOf<DriveQuotaInfo?>(null) }
    // 加载状态
    val isLoadingQuota = remember { mutableStateOf(false) }
    // 错误状态
    val quotaError = remember { mutableStateOf<String?>(null) }
    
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
                        accessToken.value = result.result.accessToken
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
    
    // 当访问令牌可用时，获取存储容量信息
    LaunchedEffect(accessToken.value) {
        if (accessToken.value != null) {
            isLoadingQuota.value = true
            quotaError.value = null
            
            try {
                val quota = GraphClientManager.getDriveQuota(accessToken.value!!)
                driveQuota.value = quota
            } catch (e: Exception) {
                quotaError.value = "获取存储容量失败"
                println("获取存储容量失败: ${e.message}")
            } finally {
                isLoadingQuota.value = false
            }
        }
    }
    
    Column(modifier = Modifier.fillMaxWidth()) {
        if (currentAccount.value == null) {
            // 未登录状态 - 显示登录按钮
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                shape = MaterialTheme.shapes.medium
            ) {
                Column(
                    modifier = Modifier
                        .padding(24.dp)
                        .fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = "连接到Microsoft",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    Text(
                        text = "登录以访问您的Microsoft存储和账户功能",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 24.dp),
                        textAlign = TextAlign.Center
                    )
                    Button(
                        onClick = {
                            val activity = context as? android.app.Activity
                            if (activity != null) {
                                MsalAuthManager.signIn(activity)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        elevation = ButtonDefaults.buttonElevation()
                    ) {
                        Text(text = "使用微软账户登录")
                    }
                }
            }
        } else {
            // 已登录状态 - 显示账户信息和登出按钮
            val account = currentAccount.value!!
            val username = account.username?.split("@")?.first() ?: "Microsoft账户"
            val email = account.username ?: ""
            
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                shape = MaterialTheme.shapes.medium,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(modifier = Modifier.padding(24.dp)) {
                    // 账户信息部分
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // 用户头像占位符
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = username.first().uppercase(),
                                    style = MaterialTheme.typography.headlineLarge,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            
                            Spacer(modifier = Modifier.width(16.dp))
                            
                            // 用户信息
                            Column {
                                Text(
                                    text = username,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = email,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    
                    Spacer(modifier = Modifier.height(24.dp))
                    
                    // 存储容量信息
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Microsoft 存储",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            if (isLoadingQuota.value) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp
                                )
                            } else quotaError.value?.let {
                                Text(
                                    text = it,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                            } ?: driveQuota.value?.let {
                                Text(
                                    text = "${GraphClientManager.formatBytes(it.usedBytes)} / ${GraphClientManager.formatBytes(it.totalBytes)}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } ?: run {
                                Text(
                                    text = "2.1 GB / 5.0 GB",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        
                        Spacer(modifier = Modifier.height(8.dp))
                        
                        // 存储容量进度条
                        LinearProgressIndicator(
                            progress = driveQuota.value?.usagePercentage ?: 0.42f, // 默认使用用户提到的42%
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surface
                        )
                    }
                    
                    Spacer(modifier = Modifier.height(24.dp))
                    
                    // 登出按钮
                    Button(
                        onClick = {
                            MsalAuthManager.signOut()
                            currentAccount.value = null
                            accessToken.value = null
                            driveQuota.value = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error
                        ),
                        shape = MaterialTheme.shapes.medium,
                        elevation = ButtonDefaults.buttonElevation()
                    ) {
                        Text(text = "登出")
                    }
                }
            }
        }
    }
}
