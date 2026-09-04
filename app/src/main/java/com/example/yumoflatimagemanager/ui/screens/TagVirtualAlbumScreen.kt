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
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.ui.components.AppBarMenuHelper
import com.example.yumoflatimagemanager.ui.components.PhotoViewerActivity
import com.example.yumoflatimagemanager.ui.drawer.DrawerController
import com.example.yumoflatimagemanager.ui.drawer.TagDrawerHost
import com.example.yumoflatimagemanager.ui.selection.createSelectionManagerFacade
import com.example.yumoflatimagemanager.ui.selection.SlideSelectionHandler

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
    var gridColumns by remember { mutableIntStateOf(if (orientation == Configuration.ORIENTATION_LANDSCAPE) 5 else 4) }
    var isSecureMode by remember { mutableStateOf(SecureModeManager.isSecureModeEnabled(context)) }

    val selectionManager = remember { createSelectionManagerFacade(viewModel.selectionManager) }
    val lazyGridState = rememberLazyGridState()
    val slideSelectionHandler = remember(selectionManager, lazyGridState, context) {
        SlideSelectionHandler(
            selectionManager = selectionManager,
            gridState = lazyGridState,
            context = context,
            onSelectionChange = { }
        )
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
        viewModel.updateVirtualAlbumCover(tagId, newConfig)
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

    // 快拖气泡文案：按时间类排序时给日期，其余（名称/大小/随机）给 null → 组件显示百分比
    val tagThumbLabel: (Int) -> String? = remember(images, sortConfig.type, gridColumns) {
        val cols = gridColumns.coerceAtLeast(1)
        val fmt = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
        val provider: (Int) -> String? = { row: Int ->
            val idx = row * cols
            if (idx >= images.size) {
                null
            } else {
                val item = images[idx]
                val millis = when (sortConfig.type) {
                    com.example.yumoflatimagemanager.data.SortType.CAPTURE_TIME -> item.captureTime
                    com.example.yumoflatimagemanager.data.SortType.MODIFY_TIME -> item.modifyTime
                    com.example.yumoflatimagemanager.data.SortType.CREATE_TIME -> item.createTime
                    else -> 0L
                }
                if (millis > 0L) fmt.format(java.util.Date(millis)) else null
            }
        }
        provider
    }

    Box(modifier = Modifier.fillMaxSize()) {
        TagDrawerHost(
            viewModel = viewModel,
            drawerController = drawerController,
            isOpen = isTagDrawerOpen,
            onOpen = { isTagDrawerOpen = true },
            onClose = { isTagDrawerOpen = false },
            showSubTagAlbumButton = false,
            showFab = !selectionManager.isSelectionMode
        ) {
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
                    slideSelectionHandler = slideSelectionHandler,
                    dragThumbLabel = tagThumbLabel,
                    modifier = Modifier.weight(1f)
                )
            }
        }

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
