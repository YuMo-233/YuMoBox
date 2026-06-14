package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Help
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.RandomConfig
import com.example.yumoflatimagemanager.data.RandomMode
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.SortDirection
import com.example.yumoflatimagemanager.data.SortType
import com.example.yumoflatimagemanager.secure.SecureModeManager
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import com.example.yumoflatimagemanager.ui.screens.Screen
import kotlinx.coroutines.delay

/**
 * AppBar菜单辅助工具类，提供统一的菜单实现，便于在不同组件中复用
 */
object AppBarMenuHelper {
    
    /**
     * 排序按钮及其下拉菜单组件
     * @param viewModel 主视图模型
     * @param contentColor 内容颜色
     * @param sortConfig 外部传入的排序配置（为 null 时从 viewModel.selectedAlbum 读取）
     * @param onSortChange 外部排序变更回调（为 null 时调用 viewModel.updateAlbumSortConfig）
     */
    @Composable
    fun SortMenuButton(
        viewModel: MainViewModel,
        contentColor: Color,
        sortConfig: SortConfig? = null,
        onSortChange: ((SortConfig) -> Unit)? = null
    ) {
        var showSortSubMenu by remember { mutableStateOf(false) }
        var showRandomSubMenu by remember { mutableStateOf(false) }
        val selectedAlbum = viewModel.selectedAlbum

        val currentSortConfig = sortConfig ?: selectedAlbum?.sortConfig ?: return
        val currentAlbum = selectedAlbum
        val context = LocalContext.current

        Box {
            IconButton(onClick = {
                showSortSubMenu = true
                showRandomSubMenu = false
            }) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Sort,
                    contentDescription = "排序",
                    tint = contentColor
                )
            }

            DropdownMenu(
                expanded = showSortSubMenu,
                onDismissRequest = {
                    showSortSubMenu = false
                    showRandomSubMenu = false
                }
            ) {
                if (showRandomSubMenu) {
                    // 随机排序子菜单
                    val currentRandomMode = currentSortConfig.randomConfig?.mode ?: RandomMode.FULL_RANDOM

                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "返回",
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("随机排序", fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                            }
                        },
                        onClick = {
                            showRandomSubMenu = false
                        }
                    )
                    HorizontalDivider()

                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("完全随机")
                                if (currentRandomMode == RandomMode.FULL_RANDOM && currentSortConfig.type == SortType.RANDOM) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = "当前模式",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        },
                        onClick = {
                            val globalRandomConfig = com.example.yumoflatimagemanager.data.ConfigManager.readAlbumConfig().randomConfig ?: RandomConfig()
                            val newRandomConfig = globalRandomConfig.copy(mode = RandomMode.FULL_RANDOM)
                            val newConfig = SortConfig(SortType.RANDOM, currentSortConfig.direction, newRandomConfig)
                            if (onSortChange != null) onSortChange(newConfig) else currentAlbum?.let { viewModel.updateAlbumSortConfig(it, newConfig) }
                            android.widget.Toast.makeText(context, "完全随机", android.widget.Toast.LENGTH_SHORT).show()
                            showSortSubMenu = false
                            showRandomSubMenu = false
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("时间相关性随机")
                                if (currentRandomMode == RandomMode.RELEVANCE_RANDOM && currentSortConfig.type == SortType.RANDOM) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = "当前模式",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        },
                        onClick = {
                            val globalRandomConfig = com.example.yumoflatimagemanager.data.ConfigManager.readAlbumConfig().randomConfig ?: RandomConfig()
                            val newRandomConfig = globalRandomConfig.copy(mode = RandomMode.RELEVANCE_RANDOM)
                            val newConfig = SortConfig(SortType.RANDOM, currentSortConfig.direction, newRandomConfig)
                            if (onSortChange != null) onSortChange(newConfig) else currentAlbum?.let { viewModel.updateAlbumSortConfig(it, newConfig) }
                            android.widget.Toast.makeText(context, "时间相关性随机", android.widget.Toast.LENGTH_SHORT).show()
                            showSortSubMenu = false
                            showRandomSubMenu = false
                        }
                    )
                    HorizontalDivider()
                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    Icons.Default.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("重新随机排序")
                            }
                        },
                        onClick = {
                            // 先确保当前排序是随机排序
                            if (currentSortConfig.type != SortType.RANDOM) {
                                val globalRandomConfig = com.example.yumoflatimagemanager.data.ConfigManager.readAlbumConfig().randomConfig
                                val newConfig = SortConfig(SortType.RANDOM, currentSortConfig.direction, globalRandomConfig)
                                if (onSortChange != null) onSortChange(newConfig) else currentAlbum?.let { viewModel.updateAlbumSortConfig(it, newConfig) }
                            }
                            viewModel.triggerRandomRefresh()
                            android.widget.Toast.makeText(context, "重新随机排序", android.widget.Toast.LENGTH_SHORT).show()
                            showSortSubMenu = false
                            showRandomSubMenu = false
                        }
                    )
                } else {
                    // 主菜单
                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("按拍摄时间")
                                if (currentSortConfig.type == SortType.CAPTURE_TIME) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = "当前排序",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        },
                        onClick = {
                            val newConfig = SortConfig(SortType.CAPTURE_TIME, currentSortConfig.direction)
                            if (onSortChange != null) onSortChange(newConfig) else currentAlbum?.let { viewModel.updateAlbumSortConfig(it, newConfig) }
                            android.widget.Toast.makeText(context, "按拍摄时间", android.widget.Toast.LENGTH_SHORT).show()
                            showSortSubMenu = false
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("按修改时间")
                                if (currentSortConfig.type == SortType.MODIFY_TIME) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = "当前排序",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        },
                        onClick = {
                            val newConfig = SortConfig(SortType.MODIFY_TIME, currentSortConfig.direction)
                            if (onSortChange != null) onSortChange(newConfig) else currentAlbum?.let { viewModel.updateAlbumSortConfig(it, newConfig) }
                            android.widget.Toast.makeText(context, "按修改时间", android.widget.Toast.LENGTH_SHORT).show()
                            showSortSubMenu = false
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("按创建时间")
                                if (currentSortConfig.type == SortType.CREATE_TIME) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = "当前排序",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        },
                        onClick = {
                            val newConfig = SortConfig(SortType.CREATE_TIME, currentSortConfig.direction)
                            if (onSortChange != null) onSortChange(newConfig) else currentAlbum?.let { viewModel.updateAlbumSortConfig(it, newConfig) }
                            android.widget.Toast.makeText(context, "按创建时间", android.widget.Toast.LENGTH_SHORT).show()
                            showSortSubMenu = false
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("按名称")
                                if (currentSortConfig.type == SortType.NAME) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = "当前排序",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        },
                        onClick = {
                            val newConfig = SortConfig(SortType.NAME, currentSortConfig.direction)
                            if (onSortChange != null) onSortChange(newConfig) else currentAlbum?.let { viewModel.updateAlbumSortConfig(it, newConfig) }
                            android.widget.Toast.makeText(context, "按名称", android.widget.Toast.LENGTH_SHORT).show()
                            showSortSubMenu = false
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("按大小")
                                if (currentSortConfig.type == SortType.SIZE) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = "当前排序",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        },
                        onClick = {
                            val newConfig = SortConfig(SortType.SIZE, currentSortConfig.direction)
                            if (onSortChange != null) onSortChange(newConfig) else currentAlbum?.let { viewModel.updateAlbumSortConfig(it, newConfig) }
                            android.widget.Toast.makeText(context, "按大小", android.widget.Toast.LENGTH_SHORT).show()
                            showSortSubMenu = false
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    if (currentSortConfig.type == SortType.RANDOM) {
                                        val mode = currentSortConfig.randomConfig?.mode ?: RandomMode.FULL_RANDOM
                                        "随机排序 (${if (mode == RandomMode.FULL_RANDOM) "完全" else "相关性"})"
                                    } else {
                                        "随机排序"
                                    }
                                )
                                Icon(
                                    Icons.Filled.KeyboardArrowRight,
                                    contentDescription = "展开",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        },
                        onClick = {
                            showRandomSubMenu = true
                        }
                    )
                    // 排序方向
                    DropdownMenuItem(
                        text = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("排序方向")
                                Icon(
                                    if (currentSortConfig.direction == SortDirection.ASCENDING) {
                                        Icons.Filled.KeyboardArrowUp
                                    } else {
                                        Icons.Filled.KeyboardArrowDown
                                    },
                                    contentDescription = "当前排序方向",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        },
                        onClick = {
                            val newDirection = if (currentSortConfig.direction == SortDirection.ASCENDING) SortDirection.DESCENDING else SortDirection.ASCENDING
                            val newConfig = SortConfig(currentSortConfig.type, newDirection)
                            if (onSortChange != null) onSortChange(newConfig) else currentAlbum?.let { viewModel.updateAlbumSortConfig(it, newConfig) }
                            val directionText = if (newDirection == SortDirection.ASCENDING) "正序 ↑" else "倒序 ↓"
                            android.widget.Toast.makeText(context, directionText, android.widget.Toast.LENGTH_SHORT).show()
                            showSortSubMenu = false
                        }
                    )
                }
            }
        }
    }
    
    /**
     * 更多菜单按钮及其下拉菜单组件
     * @param viewModel 主视图模型
     * @param contentColor 内容颜色
     * @param customMenuItems 自定义菜单项列表
     */
    @Composable
    fun MoreMenuButton(
        viewModel: MainViewModel,
        contentColor: Color,
        vararg customMenuItems: MenuItem
    ) {
        var showMoreMenu by remember { mutableStateOf(false) }
        var showGridColumnsDialog by remember { mutableStateOf(false) }
        var currentGridColumns by remember { mutableStateOf(4) }
        var showSecureModeInfoDialog by remember { mutableStateOf(false) }
        val context = LocalContext.current
        val configuration = LocalConfiguration.current
        val orientation = configuration.orientation
        // 通过当前屏幕判断是否在相册详情页，避免 selectedAlbum 残留导致主页面使用相册配置
        val isInAlbumDetail = viewModel.currentScreen is Screen.AlbumDetail
        val isSecureModeEnabled = remember {
            mutableStateOf(SecureModeManager.isSecureModeEnabled(context))
        }
        
        // 根据是否在相册详情页选择当前值
        LaunchedEffect(isInAlbumDetail, orientation) {
            currentGridColumns = if (isInAlbumDetail) {
                viewModel.gridColumnCount
            } else {
                viewModel.albumsGridColumnCount
            }
        }
        
        Box {
            IconButton(onClick = { showMoreMenu = true }) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = "更多",
                    tint = contentColor
                )
            }
            
            // 更多菜单
            DropdownMenu(
                expanded = showMoreMenu,
                onDismissRequest = { showMoreMenu = false }
            ) {
                // 添加网格列数菜单项
                DropdownMenuItem(
                    text = { Text("网格列数") },
                    onClick = {
                        currentGridColumns = if (isInAlbumDetail) viewModel.gridColumnCount else viewModel.albumsGridColumnCount
                        showMoreMenu = false
                        showGridColumnsDialog = true
                    }
                )
                
                // 添加安全模式开关菜单项
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("安全模式")
                            Icon(
                                imageVector = Icons.Default.Help,
                                contentDescription = "安全模式说明",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp).padding(start = 4.dp)
                            )
                        }
                    },
                    trailingIcon = {
                        // 使用SecureModeManager的全局处理状态，确保状态持久化
                        var isProcessing by remember {
                            mutableStateOf(SecureModeManager.isProcessing())
                        }

                        // 监听处理状态变化
                        LaunchedEffect(key1 = Unit) {
                            while (true) {
                                delay(100)
                                isProcessing = SecureModeManager.isProcessing()
                            }
                        }

                        Switch(
                            checked = isSecureModeEnabled.value,
                            enabled = !isProcessing,
                            onCheckedChange = { newValue ->
                                SecureModeManager.toggleSecureModeAsync(context, newValue) { success ->
                                    // 回到主线程后更新UI状态
                                    if (success) {
                                        isSecureModeEnabled.value = newValue
                                        viewModel.refreshMedia()
                                    } else {
                                        // 失败时给用户提示
                                        android.widget.Toast.makeText(context, "切换安全模式失败", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        )
                    },
                    onClick = {
                        showMoreMenu = false
                        showSecureModeInfoDialog = true
                    }
                )
                
                // 添加自定义菜单项；在遇到“关于”时，先插入“设置”项以保证设置位于关于上方
                for (item in customMenuItems) {
                    if (item.label == "关于") {
                        DropdownMenuItem(
                            text = { Text("设置") },
                            onClick = {
                                viewModel.navigateToSettings()
                                showMoreMenu = false
                            }
                        )
                    }

                    DropdownMenuItem(
                        text = { Text(item.label) },
                        onClick = {
                            item.onClick()
                            showMoreMenu = false
                        }
                    )
                }
            }
        }
        
        // 网格列数调整对话框（主页面和相册详情页都支持）
        if (showGridColumnsDialog) {
            val orientationText = when (orientation) {
                Configuration.ORIENTATION_LANDSCAPE -> "横屏"
                else -> "竖屏"
            }
            val dialogTitle = if (isInAlbumDetail) {
                "调整网格列数（$orientationText）"
            } else {
                "调整相册列表网格列数（$orientationText）"
            }
            
            AlertDialog(
                onDismissRequest = { showGridColumnsDialog = false },
                title = { Text(dialogTitle) },
                text = {
                    Column(
                        modifier = Modifier.padding(vertical = 8.dp)
                    ) {
                        Text(
                            text = "当前选择: $currentGridColumns 列",
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier.padding(bottom = 16.dp)
                        )
                        
                        // 使用真正的Slider组件
                        Slider(
                            value = currentGridColumns.toFloat(),
                            onValueChange = { newValue ->
                                currentGridColumns = newValue.toInt().coerceIn(2, 8)
                            },
                            valueRange = 2f..8f,
                            steps = 5, // 2,3,4,5,6,7,8 共6个值，5个间隔
                            modifier = Modifier.padding(horizontal = 8.dp)
                        )
                        
                        // 显示数值标签
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("2", style = MaterialTheme.typography.bodySmall)
                            Text("8", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            if (isInAlbumDetail) {
                                viewModel.selectedAlbum?.let { album ->
                                    viewModel.updateAlbumGridColumns(album, currentGridColumns)
                                }
                            } else {
                                viewModel.updateAlbumsGridColumns(currentGridColumns)
                            }
                            showGridColumnsDialog = false
                        }
                    ) {
                        Text("确定")
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = { showGridColumnsDialog = false }
                    ) {
                        Text("取消")
                    }
                },
                properties = DialogProperties()
            )
        }

        if (showSecureModeInfoDialog) {
            AlertDialog(
                onDismissRequest = { showSecureModeInfoDialog = false },
                title = { Text("说明") },
                text = { Text("开启安全模式后隐藏设为私密的相册，并且使其他媒体也无法搜索到其中内容") },
                confirmButton = {
                    TextButton(onClick = { showSecureModeInfoDialog = false }) {
                        Text("我知道了")
                    }
                }
            )
        }
    }
    
    /**
     * 菜单项数据类，用于定义自定义菜单项
     * @param label 菜单项文本
     * @param onClick 点击事件处理函数
     */
    data class MenuItem(
        val label: String,
        val onClick: () -> Unit
    )
}