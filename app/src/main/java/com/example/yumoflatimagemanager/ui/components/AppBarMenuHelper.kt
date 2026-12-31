package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Help
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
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
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.data.RandomConfig
import com.example.yumoflatimagemanager.data.RandomMode
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.SortDirection
import com.example.yumoflatimagemanager.data.SortType
import com.example.yumoflatimagemanager.secure.SecureModeManager
import android.content.res.Configuration
import androidx.compose.ui.platform.LocalConfiguration
import com.example.yumoflatimagemanager.ui.screens.Screen

/**
 * AppBar菜单辅助工具类，提供统一的菜单实现，便于在不同组件中复用
 */
object AppBarMenuHelper {
    @Composable
    internal fun SecureModeSwitch(viewModel: MainViewModel) {
        val context = LocalContext.current
        val busy by SecureModeManager.processingState.collectAsState()
        val requested by SecureModeManager.requestedState.collectAsState()
        val pending by SecureModeManager.pendingReviews.collectAsState()
        var enabled by remember(busy) { mutableStateOf(SecureModeManager.isSecureModeEnabled(context)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (pending.isNotEmpty() && !busy) {
                TextButton(onClick = { SecureModeManager.requestReview() }) { Text("待处理 ${pending.size}") }
            }
            Switch(
                checked = requested ?: enabled,
                onCheckedChange = { target ->
                    enabled = target
                    AppMessageBus.showIndeterminate(if (target) "正在隐藏私密相册…" else "正在恢复相册…")
                    SecureModeManager.toggleFromUi(context, target) { success ->
                        if (!SecureModeManager.isProcessing()) {
                            enabled = SecureModeManager.isSecureModeEnabled(context)
                            if (enabled != target) {
                                AppMessageBus.show("安全模式未切换，请检查权限和待处理项", kind = AppMessageBus.NoticeKind.ERROR)
                                return@toggleFromUi
                            }
                            val renamed = SecureModeManager.lastRenamed
                            val suffix = if (renamed > 0) "，$renamed 个重名文件已加序号" else ""
                            if (success) {
                                val result = if (target) "本机文件已隐藏" else "已恢复原位置"
                                AppMessageBus.show("$result$suffix，系统图库更新中")
                            } else {
                                AppMessageBus.show("还有相册待处理，未覆盖原文件", kind = AppMessageBus.NoticeKind.ERROR)
                            }
                            viewModel.refreshMedia()
                        }
                    }
                }
            )
        }
    }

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
        val selectedAlbum = viewModel.selectedAlbum

        val currentSortConfig = sortConfig ?: selectedAlbum?.sortConfig ?: return
        val currentAlbum = selectedAlbum
        val context = LocalContext.current

        Box {
            IconButton(onClick = {
                showSortSubMenu = true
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
                }
            ) {
                // 主菜单。随机排序单击即应用（模式选择已移至设置页），不再有二级子菜单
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
                        AppMessageBus.show("按拍摄时间")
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
                        AppMessageBus.show("按修改时间")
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
                        AppMessageBus.show("按创建时间")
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
                        AppMessageBus.show("按名称")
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
                        AppMessageBus.show("按大小")
                        showSortSubMenu = false
                    }
                )
                // 随机排序：单击直接应用设置页里的全局随机模式；已处于随机排序时再点无动作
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
                            if (currentSortConfig.type == SortType.RANDOM) {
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
                        // 已处于随机排序时再点无动作（避免误触反复打乱）
                        // 设置页「随机排序」总开关关闭时也不再应用（Item 349 方案 B）
                        if (!viewModel.randomConfig.enabled) {
                            AppMessageBus.show("随机排序已在设置中关闭")
                        } else if (currentSortConfig.type != SortType.RANDOM) {
                            // 采用设置页的全局随机配置（含模式）作为该相册的随机快照；
                            // 由 ViewModel 读取，菜单本身不碰全局配置（见 appbar-menu-structure）
                            val globalRandomConfig = viewModel.currentRandomConfig()
                            val newConfig = SortConfig(SortType.RANDOM, currentSortConfig.direction, globalRandomConfig)
                            if (onSortChange != null) onSortChange(newConfig) else currentAlbum?.let { viewModel.updateAlbumSortConfig(it, newConfig) }
                            val modeName = if (globalRandomConfig.mode == RandomMode.RELEVANCE_RANDOM) "时间相关性随机" else "完全随机"
                            AppMessageBus.show("随机排序（$modeName）")
                        }
                        showSortSubMenu = false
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
                        AppMessageBus.show(directionText)
                        showSortSubMenu = false
                    }
                )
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
        val configuration = LocalConfiguration.current
        val orientation = configuration.orientation
        // 通过当前屏幕判断是否在相册详情页，避免 selectedAlbum 残留导致主页面使用相册配置
        val isInAlbumDetail = viewModel.currentScreen is Screen.AlbumDetail
        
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
                    imageVector = Icons.Filled.MoreVert,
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
                
                // 分组分隔：视图（网格列数）｜ 安全（安全模式）
                HorizontalDivider()

                // 添加安全模式开关菜单项
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("安全模式")
                            Icon(
                                imageVector = Icons.Filled.Help,
                                contentDescription = "安全模式说明",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp).padding(start = 4.dp)
                            )
                        }
                    },
                    trailingIcon = {
                        SecureModeSwitch(viewModel)
                    },
                    onClick = {
                        showMoreMenu = false
                        showSecureModeInfoDialog = true
                    }
                )
                
                // 分组分隔：安全（安全模式）｜ 其他（设置/关于等）
                HorizontalDivider()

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
            // 收敛到 AppGridColumnsDialog（唯一网格列数实现，已有单测与截图基线）
            AppGridColumnsDialog(
                currentColumns = currentGridColumns,
                onConfirm = { columns ->
                    if (isInAlbumDetail) {
                        viewModel.selectedAlbum?.let { album ->
                            viewModel.updateAlbumGridColumns(album, columns)
                        }
                    } else {
                        viewModel.updateAlbumsGridColumns(columns)
                    }
                    showGridColumnsDialog = false
                },
                onCancel = { showGridColumnsDialog = false }
            )
        }

        if (showSecureModeInfoDialog) {
            AlertDialog(
                onDismissRequest = { showSecureModeInfoDialog = false },
                title = { Text("说明") },
                text = { Text("安全模式只隐藏所选相册这一层的照片和视频，子相册单独设置。关闭时恢复原位置，系统图库和微信更新可能稍晚。新写入的照片在自动隐藏前可能短暂可见。已接入的相册继续同步，云盘里的照片仍可见，文件没有加密。") },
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
