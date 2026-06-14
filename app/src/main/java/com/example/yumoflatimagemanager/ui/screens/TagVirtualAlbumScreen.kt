package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Help
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.ui.platform.LocalContext
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.ui.components.AppBarMenuHelper
import com.example.yumoflatimagemanager.ui.components.PhotoViewerActivity
import com.example.yumoflatimagemanager.ui.drawer.DrawerController
import com.example.yumoflatimagemanager.ui.drawer.TagManagerDrawer
import com.example.yumoflatimagemanager.ui.createSelectionManager
import com.example.yumoflatimagemanager.ui.selection.createSelectionManagerFacade

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TagVirtualAlbumScreen(
    viewModel: MainViewModel,
    drawerController: DrawerController,
    tagId: Long,
    tagName: String,
    onDismiss: () -> Unit
) {
    var images by remember { mutableStateOf<List<ImageItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var isTagDrawerOpen by remember { mutableStateOf(false) }

    val albumId = "tag_$tagId"
    var sortConfig by remember { mutableStateOf(ConfigManager.readAlbumConfig().sortConfigs[albumId] ?: SortConfig()) }

    val context = LocalContext.current
    val orientation = LocalConfiguration.current.orientation
    var showMoreMenu by remember { mutableStateOf(false) }
    var showGridDialog by remember { mutableStateOf(false) }
    var gridColumns by remember { mutableIntStateOf(if (orientation == Configuration.ORIENTATION_LANDSCAPE) 5 else 3) }
    var isSecureMode by remember { mutableStateOf(SecureModeManager.isSecureModeEnabled(context)) }

    val baseSelectionManager = remember { createSelectionManager() }
    val selectionManager = remember { createSelectionManagerFacade(baseSelectionManager) }

    // 抽屉返回键优先
    BackHandler(enabled = isTagDrawerOpen) {
        isTagDrawerOpen = false
    }

    BackHandler(enabled = selectionManager.isSelectionMode) {
        selectionManager.clearSelection()
        selectionManager.toggleSelectionMode()
    }

    val updateSort: (SortConfig) -> Unit = { newConfig ->
        sortConfig = newConfig
        val albumConfig = ConfigManager.readAlbumConfig()
        albumConfig.sortConfigs[albumId] = newConfig
        ConfigManager.writeAlbumConfig(albumConfig)
    }

    LaunchedEffect(tagId, sortConfig) {
        isLoading = true
        val result = viewModel.getTagAlbumImages(tagId, sortConfig)
        images = result
        isLoading = false
    }

    val onImageClick: (ImageItem) -> Unit = { image ->
        val position = images.indexOf(image)
        if (position >= 0) {
            val uris = images.map { it.uri }
            val activity = context as? android.app.Activity
            if (activity != null) {
                PhotoViewerActivity.start(activity, uris, position)
            }
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            TopAppBar(
                navigationIcon = {
                    if (selectionManager.isSelectionMode) {
                        TextButton(onClick = {
                            selectionManager.clearSelection()
                            selectionManager.toggleSelectionMode()
                        }) {
                            Text("取消", color = MaterialTheme.colorScheme.onSurface)
                        }
                    } else {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "关闭")
                        }
                    }
                },
                title = {
                    Text(
                        text = if (selectionManager.isSelectionMode) {
                            "已选择 ${selectionManager.selectedImages.size} 项"
                        } else {
                            tagName
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                actions = {
                    if (selectionManager.isSelectionMode) {
                        TextButton(onClick = {
                            if (selectionManager.selectedImages.size == images.size) {
                                selectionManager.clearSelection()
                            } else {
                                images.forEach { selectionManager.selectImage(it) }
                            }
                        }) {
                            Text("全选", color = MaterialTheme.colorScheme.onSurface)
                        }
                    } else {
                        IconButton(onClick = {
                            selectionManager.toggleSelectionMode()
                        }) {
                            Icon(Icons.Default.Check, contentDescription = "选择")
                        }
                    }
                    AppBarMenuHelper.SortMenuButton(
                        viewModel = viewModel,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        sortConfig = sortConfig,
                        onSortChange = updateSort
                    )
                    // 更多按钮
                    Box {
                        IconButton(onClick = { showMoreMenu = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "更多")
                        }
                        DropdownMenu(
                            expanded = showMoreMenu,
                            onDismissRequest = { showMoreMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("网格列数") },
                                onClick = {
                                    showMoreMenu = false
                                    showGridDialog = true
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("安全模式")
                                        IconButton(
                                            onClick = { /* 显示说明 */ },
                                            modifier = Modifier.size(20.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Help,
                                                contentDescription = "安全模式说明",
                                                modifier = Modifier.size(16.dp),
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                },
                                trailingIcon = {
                                    Switch(
                                        checked = isSecureMode,
                                        onCheckedChange = { newValue ->
                                            SecureModeManager.toggleSecureModeAsync(context, newValue) { success ->
                                                if (success) {
                                                    isSecureMode = newValue
                                                    viewModel.refreshMedia()
                                                }
                                            }
                                        },
                                        enabled = !SecureModeManager.isProcessing()
                                    )
                                },
                                onClick = { }
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )

            AlbumGridScreen(
                viewModel = viewModel,
                images = images,
                isLoading = isLoading,
                gridColumnCount = gridColumns,
                selectionManager = selectionManager,
                onSelectionModeChange = { },
                onImageClick = onImageClick,
                onImageLongClick = { },
                modifier = Modifier.weight(1f)
            )
        }

        // FAB 标签抽屉按钮 - 和外部样式一致
        if (!selectionManager.isSelectionMode) {
            FloatingActionButton(
                onClick = { isTagDrawerOpen = true },
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(16.dp),
                shape = RoundedCornerShape(12.dp),
                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                contentColor = MaterialTheme.colorScheme.onSurface
            ) {
                Icon(
                    imageVector = Icons.Default.Menu,
                    contentDescription = "标签抽屉",
                    modifier = Modifier.size(24.dp)
                )
            }
        }

        // 局部遮罩（供抽屉关闭用）
        AnimatedVisibility(
            visible = isTagDrawerOpen,
            enter = fadeIn(animationSpec = tween(200)),
            exit = fadeOut(animationSpec = tween(200))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.3f))
                    .clickable { isTagDrawerOpen = false }
                    .zIndex(9f)
            )
        }

        TagManagerDrawer(
            viewModel = viewModel,
            drawerController = drawerController,
            isOpen = isTagDrawerOpen,
            onClose = { isTagDrawerOpen = false },
            showSubTagAlbumButton = false,
            showScrim = false,
            modifier = Modifier.zIndex(10f)
        )

        // 网格列数设置对话框
        if (showGridDialog) {
            AlertDialog(
                onDismissRequest = { showGridDialog = false },
                title = {
                    Text(
                        if (orientation == Configuration.ORIENTATION_LANDSCAPE) "调整网格列数（横屏）" else "调整网格列数（竖屏）"
                    )
                },
                text = {
                    Column {
                        Text("当前列数: $gridColumns")
                        Slider(
                            value = gridColumns.toFloat(),
                            onValueChange = { gridColumns = it.toInt() },
                            valueRange = 2f..8f,
                            steps = 6
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        // 保存列数到通用配置
                        val config = ConfigManager.readAlbumConfig()
                        val orientationColumns = config.gridColumns.getOrPut(albumId) {
                            com.example.yumoflatimagemanager.data.OrientationGridColumns()
                        }
                        if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
                            orientationColumns.landscape = gridColumns
                        } else {
                            orientationColumns.portrait = gridColumns
                        }
                        config.gridColumns[albumId] = orientationColumns
                        ConfigManager.writeAlbumConfig(config)
                        showGridDialog = false
                    }) {
                        Text("确定")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showGridDialog = false }) {
                        Text("取消")
                    }
                }
            )
        }
    }
}
