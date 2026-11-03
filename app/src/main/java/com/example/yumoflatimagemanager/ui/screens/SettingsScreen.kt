package com.example.yumoflatimagemanager.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.NewImagePosition
import com.example.yumoflatimagemanager.data.RandomConfig
import com.example.yumoflatimagemanager.data.RandomMode
import com.example.yumoflatimagemanager.data.ThemePresets
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.DriveQuotaInfo
import com.example.yumoflatimagemanager.sync.CloudUploader
import com.microsoft.identity.client.IAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import android.graphics.BitmapFactory

@Composable
fun SettingsScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    BackHandler {
        viewModel.navigateToAlbums()
    }

    Surface(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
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

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
            ) {
                MicrosoftAuthSection()

                CloudSyncSection()

                ThemeSection(viewModel)

                RandomSortConfigSection(viewModel)

                PixelArtConfigSection()

                DeletionTtlSection()

                Spacer(modifier = Modifier.height(32.dp))
            }
        }
    }
}

@Composable
private fun RandomSortConfigSection(viewModel: MainViewModel) {
    var config by remember { mutableStateOf(ConfigManager.readAlbumConfig().randomConfig) }
    var expanded by remember { mutableStateOf(false) }

    Column(modifier = Modifier.padding(16.dp).animateContentSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "随机排序",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = if (expanded) "收起" else "展开"
            )
        }

        if (expanded) {
            Spacer(modifier = Modifier.height(12.dp))

            // 随机模式已从相册排序二级菜单移到此处（全局配置），相册单击「随机排序」时采用当前模式
            Text(
                text = "随机模式",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SortModeChip(
                    label = "完全随机",
                    selected = config.mode == RandomMode.FULL_RANDOM,
                    onClick = {
                        config = config.copy(mode = RandomMode.FULL_RANDOM)
                        saveConfig(config)
                    }
                )
                SortModeChip(
                    label = "时间相关性随机",
                    selected = config.mode == RandomMode.RELEVANCE_RANDOM,
                    onClick = {
                        config = config.copy(mode = RandomMode.RELEVANCE_RANDOM)
                        saveConfig(config)
                    }
                )
            }

            // 时间窗口仅对「时间相关性随机」有意义，完全随机模式下隐藏
            if (config.mode == RandomMode.RELEVANCE_RANDOM) {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "时间窗口（小时）",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedTextField(
                    value = config.timeWindowHours.toString(),
                    onValueChange = { value ->
                        val hours = value.toIntOrNull()
                        if (hours != null && hours > 0) {
                            config = config.copy(timeWindowHours = hours)
                            saveConfig(config)
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.width(120.dp)
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "新增图片位置",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SortModeChip(
                    label = "顶部",
                    selected = config.newImagePosition == NewImagePosition.TOP,
                    onClick = {
                        config = config.copy(newImagePosition = NewImagePosition.TOP)
                        saveConfig(config)
                    }
                )
                SortModeChip(
                    label = "底部",
                    selected = config.newImagePosition == NewImagePosition.BOTTOM,
                    onClick = {
                        config = config.copy(newImagePosition = NewImagePosition.BOTTOM)
                        saveConfig(config)
                    }
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Button(
                onClick = {
                    viewModel.triggerRandomRefresh()
                },
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium
            ) {
                Icon(
                    Icons.Default.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("重新随机排序")
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun DeletionTtlSection() {
    var config by remember {
        mutableStateOf(ConfigManager.readTagConfig())
    }
    val ttlDays = config.deletionRecordTtlDays
    val debugMinutes = config.deletionRecordTtlDebugMinutes
    val dayOptions = listOf(0 to "立即", 1 to "1天", 3 to "3天", 7 to "7天", 30 to "30天")
    val minuteOptions = listOf(1 to "1分", 5 to "5分", 10 to "10分", 30 to "30分")

    Column(modifier = Modifier.padding(16.dp)) {
        Text(
            text = "标签回收站",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "删除图片后，其标签关联会保留一段时间：期间图片重新出现（重新导入/复制品/云同步恢复）标签自动恢复，超过时间仍不存在则自动从标签移除。设为\"立即\"则删除图片时直接解绑标签。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = "图片哈希失效时间",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(8.dp))
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            dayOptions.forEach { (days, label) ->
                FilterChip(
                    // 天级选中：未启用分钟调试档且天数匹配
                    selected = debugMinutes == 0 && ttlDays == days,
                    onClick = {
                        config = config.copy(deletionRecordTtlDays = days, deletionRecordTtlDebugMinutes = 0)
                        ConfigManager.writeTagConfig(config)
                    },
                    label = { Text(label) }
                )
            }
        }

        // debug 调试：分钟级档位，用于快速验证时间窗口逻辑（分钟档优先于天档）
        if (com.example.yumoflatimagemanager.DebugEnv.isDebug) {
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "调试：失效时间（分钟，优先于天）",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                minuteOptions.forEach { (minutes, label) ->
                    FilterChip(
                        selected = debugMinutes == minutes,
                        onClick = {
                            config = config.copy(deletionRecordTtlDebugMinutes = minutes)
                            ConfigManager.writeTagConfig(config)
                        },
                        label = { Text(label) }
                    )
                }
            }
        }
    }
}

@Composable
private fun SortModeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) }
    )
}

private fun saveConfig(config: RandomConfig) {
    val albumConfig = ConfigManager.readAlbumConfig()
    albumConfig.randomConfig = config
    ConfigManager.writeAlbumConfig(albumConfig)
}

@Composable
private fun PixelArtConfigSection() {
    var threshold by remember { mutableStateOf(ConfigManager.readAlbumConfig().pixelArtThreshold) }

    Column(modifier = Modifier.padding(16.dp)) {
        Text(
            text = "像素画兼容",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "设置负数则全部保留抗锯齿，设为0则全部取消抗锯齿，设为正数则最短边小于等于该值的图片禁用抗锯齿",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(12.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "像素画判断阈值",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = threshold.toString(),
                onValueChange = { value ->
                    val v = value.toIntOrNull()
                    if (v != null) {
                        threshold = v
                        val config = ConfigManager.readAlbumConfig()
                        config.pixelArtThreshold = v
                        ConfigManager.writeAlbumConfig(config)
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.width(100.dp),
                suffix = { Text("px") }
            )
        }
    }
}

@Composable
private fun ThemeSection(viewModel: MainViewModel) {
    Column(modifier = Modifier.padding(16.dp)) {
        Text(
            text = "外观主题",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(12.dp))

        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.heightIn(max = 360.dp)
        ) {
            items(ThemePresets.allPresets) { preset ->
                val isSelected = viewModel.selectedThemePresetId == preset.id

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.changeThemePreset(preset.id) },
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSelected) {
                            preset.backgroundColor
                        } else {
                            MaterialTheme.colorScheme.surface
                        }
                    ),
                    border = if (isSelected) {
                        CardDefaults.outlinedCardBorder()
                    } else {
                        null
                    },
                    elevation = CardDefaults.cardElevation(
                        defaultElevation = if (isSelected) 4.dp else 0.dp
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(24.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(preset.primaryStrokeColor)
                            )
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(24.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(preset.secondaryStrokeColor)
                            )
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(24.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(preset.accentColor)
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = preset.name,
                            style = MaterialTheme.typography.labelMedium,
                            color = preset.textColor,
                            maxLines = 1
                        )
                        if (isSelected) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = "当前主题",
                                tint = preset.accentColor,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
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
    
    val currentAccount = remember { mutableStateOf<IAccount?>(null) }
    val accessToken = remember { mutableStateOf<String?>(null) }
    val driveQuota = remember { mutableStateOf<DriveQuotaInfo?>(null) }
    val userPhoto = remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    val isLoadingData = remember { mutableStateOf(false) }
    val quotaError = remember { mutableStateOf<String?>(null) }
    val shouldRefreshData = remember { mutableStateOf(true) }
    
    LaunchedEffect(Unit) {
        println("设置页面打开，自动触发数据刷新")
        shouldRefreshData.value = true
    }
    
    LaunchedEffect(Unit) {
        MsalAuthManager.getCurrentAccount { account ->
            println("获取到当前账户: $account")
            currentAccount.value = account
            if (account != null) {
                println("已有登录账户，尝试获取accessToken")
                MsalAuthManager.acquireTokenSilent {
                    println("静默获取令牌结果: ${it?.take(20)}...")
                    if (it != null) {
                        accessToken.value = it
                        shouldRefreshData.value = true
                    }
                }
            }
        }
    }
    
    LaunchedEffect(Unit) {
        coroutineScope.launch {
            MsalAuthManager.authResultFlow.collect { result ->
                when (result) {
                    is MsalAuthManager.AuthResultWrapper.Success -> {
                        println("身份验证成功，获取到访问令牌")
                        currentAccount.value = result.result.account
                        accessToken.value = result.result.accessToken
                        println("设置accessToken.value: ${result.result.accessToken?.take(20)}...")
                        shouldRefreshData.value = true
                        println("设置shouldRefreshData.value = true")
                    }
                    is MsalAuthManager.AuthResultWrapper.Error -> {
                        println("身份验证失败: ${result.exception.message}")
                    }
                    is MsalAuthManager.AuthResultWrapper.Cancelled -> {
                        println("身份验证已取消")
                    }
                }
            }
        }
    }
    
    LaunchedEffect(accessToken.value, shouldRefreshData.value) {
        println("LaunchedEffect触发，accessToken.value: ${accessToken.value?.take(20)}..., shouldRefreshData.value: ${shouldRefreshData.value}")
        if (accessToken.value != null && shouldRefreshData.value) {
            println("开始获取用户数据...")
            isLoadingData.value = true
            quotaError.value = null
            
            try {
                val quota = GraphClientManager.getDriveQuota(accessToken.value!!)
                println("获取存储容量完成: $quota")
                
                val photoBytes = GraphClientManager.getUserPhoto(accessToken.value!!)
                println("获取头像字节数组完成: ${photoBytes?.size} 字节")
                
                driveQuota.value = quota
                
                if (photoBytes != null) {
                    println("成功获取头像字节数组，大小: ${photoBytes.size} 字节")
                    val bitmap = BitmapFactory.decodeByteArray(photoBytes, 0, photoBytes.size)
                    if (bitmap != null) {
                        println("成功解码头像为Bitmap，宽度: ${bitmap.width}, 高度: ${bitmap.height}")
                        userPhoto.value = bitmap
                        println("设置userPhoto.value = $bitmap")
                    } else {
                        println("解码头像失败，Bitmap为null")
                    }
                } else {
                    println("获取头像失败，photoBytes为null")
                }
                
                shouldRefreshData.value = false
                println("设置shouldRefreshData.value = false")
            } catch (e: Exception) {
                quotaError.value = "获取数据失败"
                println("获取数据失败: ${e.message}")
                e.printStackTrace()
            } finally {
                isLoadingData.value = false
                println("设置isLoadingData.value = false")
            }
        }
    }
    
    Column(modifier = Modifier.fillMaxWidth()) {
        if (currentAccount.value == null) {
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                val photoValue = userPhoto.value
                                println("渲染头像时，userPhoto.value: $photoValue")
                                if (photoValue != null) {
                                    println("渲染真实头像，Bitmap: 宽度=${photoValue.width}, 高度=${photoValue.height}")
                                    Image(
                                        bitmap = photoValue.asImageBitmap(),
                                        contentDescription = "用户头像",
                                        modifier = Modifier
                                            .size(64.dp)
                                            .clip(CircleShape)
                                            .fillMaxSize()
                                    )
                                } else {
                                    println("渲染首字母占位符，用户名: $username")
                                    Text(
                                        text = username.first().uppercase(),
                                        style = MaterialTheme.typography.headlineLarge,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            
                            Spacer(modifier = Modifier.width(16.dp))
                            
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
                        
                        IconButton(
                            onClick = {
                                shouldRefreshData.value = true
                                if (currentAccount.value != null) {
                                    println("手动触发数据刷新")
                                }
                            },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = "刷新",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    
                    Spacer(modifier = Modifier.height(24.dp))
                    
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
                            if (isLoadingData.value) {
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
                        
                        LinearProgressIndicator(
                            progress = driveQuota.value?.usagePercentage ?: 0.42f,
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surface
                        )
                    }
                    
                    Spacer(modifier = Modifier.height(24.dp))
                    
                    Button(
                        onClick = {
                            MsalAuthManager.signOut()
                            currentAccount.value = null
                            accessToken.value = null
                            driveQuota.value = null
                            userPhoto.value = null
                            shouldRefreshData.value = true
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

/**
 * 设置云端镜像（ADR 0027）：把本地标签、标签组、回收站、水印、核心配置
 * 手动、单向上传到 OneDrive 的 YuMoBox/。
 * 状态订阅 Uploader 的 StateFlow，不放在本页的 remember 里——上传长于页面停留，
 * rememberCoroutineScope 会在离开设置页时取消任务，与断点续传矛盾。
 */
@Composable
private fun CloudSyncSection() {
    val state by CloudUploader.state.collectAsState()
    val isBusy = state is CloudUploader.UploadState.Running || state is CloudUploader.UploadState.Preparing

    Column(modifier = Modifier.padding(16.dp).fillMaxWidth()) {
        Text(
            text = "设置云端镜像",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "把本地标签、标签组、回收站、水印、核心配置上传到 OneDrive 的 YuMoBox/。本地始终是权威，云端只做镜像。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(12.dp))

        Button(
            onClick = { CloudUploader.start(force = false) },
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium
        ) {
            val label = when (state) {
                is CloudUploader.UploadState.Preparing -> "准备中…"
                is CloudUploader.UploadState.Running -> "上传中…"
                else -> "上传设置到云端"
            }
            Text(text = label)
        }

        when (val s = state) {
            is CloudUploader.UploadState.Preparing -> {
                Spacer(modifier = Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "正在连接 OneDrive…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            is CloudUploader.UploadState.Running -> {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "第 ${s.done}/${s.total}，${s.currentFile ?: ""}（跳过 ${s.skipped}，失败 ${s.failed}）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = if (s.total > 0) s.done.toFloat() / s.total else 0f,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            is CloudUploader.UploadState.Finished -> {
                Spacer(modifier = Modifier.height(8.dp))
                val r = s.result
                Text(
                    text = "完成：本地 ${r.localCount} / 云端 ${r.remoteCount}，" +
                        "缺失 ${r.missingOnRemote.size}，大小不符 ${r.sizeMismatch.size}；" +
                        "本次跳过 ${s.skipped}，失败 ${s.failed}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
                if (s.oversize.isNotEmpty()) {
                    Text(
                        text = "${s.oversize.size} 个文件超过 4MB 未上传：${s.oversize.take(3).joinToString("、")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (s.targetErrors.isNotEmpty()) {
                    Text(
                        text = "${s.targetErrors.size} 个目录出错：${s.targetErrors.take(3).joinToString("；")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
            is CloudUploader.UploadState.Failed -> {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = s.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
            CloudUploader.UploadState.Idle -> Unit
        }
    }
}
