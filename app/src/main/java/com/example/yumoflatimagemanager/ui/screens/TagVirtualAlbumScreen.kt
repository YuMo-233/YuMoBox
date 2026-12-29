package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Help
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.example.yumoflatimagemanager.ui.drawer.components.LocalVirtualAlbumTagFilterScope
import com.example.yumoflatimagemanager.ui.drawer.components.VirtualAlbumTagFilterScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import com.example.yumoflatimagemanager.ui.components.AppGridColumnsDialog
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.defaultSortConfigFor
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.ui.components.AppBarMenuHelper
import com.example.yumoflatimagemanager.ui.components.PhotoViewerActivity
import com.example.yumoflatimagemanager.ui.drawer.DrawerController
import com.example.yumoflatimagemanager.ui.drawer.TagDrawerHost
import com.example.yumoflatimagemanager.ui.createSelectionManager
import com.example.yumoflatimagemanager.ui.selection.createSelectionManagerFacade
import com.example.yumoflatimagemanager.ui.selection.SlideSelectionHandler

/**
 * 标签虚拟相册详情页。
 *
 * 视觉/交互与普通相册详情页（AlbumDetailLayout）统一：
 * - 透明顶栏 + 滚动变色（近顶黑色内容 / 滚下后白色内容 + 压顶渐变）
 * - 标题在选择模式下淡入淡出切换
 *
 * readOnly = true 时用于「编辑标签的临时预览」：
 * 只包含普通浏览图片功能 —— 顶栏仅 返回+标题+排序+网格列数，
 * 无多选/选择模式、无底部工具栏、无标签抽屉、无安全模式，点图直接看大图。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TagVirtualAlbumScreen(
    viewModel: MainViewModel,
    drawerController: DrawerController,
    tagId: Long,
    tagName: String,
    onDismiss: () -> Unit,
    readOnly: Boolean = false,
    modifier: Modifier = Modifier
) {
    var images by remember { mutableStateOf<List<ImageItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var isTagDrawerOpen by remember { mutableStateOf(false) }
    // 滚动压顶状态：与普通相册详情页一致地驱动顶栏变色与渐变层显隐
    var isNearTop by remember { mutableStateOf(true) }

    val albumId = "tag_$tagId"
    var sortConfig by remember {
        mutableStateOf(ConfigManager.readAlbumConfig().sortConfigs[albumId] ?: defaultSortConfigFor(albumId))
    }

    val context = LocalContext.current
    val orientation = LocalConfiguration.current.orientation
    var showMoreMenu by remember { mutableStateOf(false) }
    var showGridDialog by remember { mutableStateOf(false) }
    // 以 orientation 为 key：主界面已声明 configChanges（转屏不重建 Activity），
    // 无 key 的 remember 不会重算 → 横竖屏列数会停在上一次的档位。加 key 使转屏时
    // 与"重建后重算"行为等价。
    var gridColumns by remember(orientation) { mutableIntStateOf(if (orientation == Configuration.ORIENTATION_LANDSCAPE) 5 else 4) }
    var isSecureMode by remember { mutableStateOf(SecureModeManager.isSecureModeEnabled(context)) }

    // 只读模式：使用独立选择管理器，与外层相册/标签选择完全隔离（没有选中项、不进入选择模式、不显示底部工具栏）；
    // 完整模式：保持与全局 SelectionManager 共享（分享/删除/打标等底部操作绑定全局选中）
    val selectionManager = remember {
        createSelectionManagerFacade(
            if (readOnly) createSelectionManager() else viewModel.selectionManager
        )
    }
    val lazyGridState = rememberLazyGridState()
    val slideSelectionHandler = if (readOnly) null else remember(selectionManager, lazyGridState, context) {
        SlideSelectionHandler(
            selectionManager = selectionManager,
            gridState = lazyGridState,
            context = context,
            onSelectionChange = { }
        )
    }

    // 只读模式没有选择概念，返回键交给外层覆盖层（TagSelectionScreen）处理
    if (!readOnly) {
        BackHandler(enabled = selectionManager.isSelectionMode) {
            selectionManager.clearSelection()
            selectionManager.toggleSelectionMode()
        }
    }

    val updateSort: (SortConfig) -> Unit = { newConfig ->
        sortConfig = newConfig
        val albumConfig = ConfigManager.readAlbumConfig()
        albumConfig.sortConfigs[albumId] = newConfig
        ConfigManager.writeAlbumConfig(albumConfig)
        viewModel.updateVirtualAlbumCover(tagId, newConfig)
    }

    // 打开虚拟相册时：把外部当前选择复制一份到临时集合（外部与临时互不影响）
    val virtualAlbumActive = viewModel.tagViewModel.virtualAlbumActiveTagFilterIds
    val virtualAlbumExcluded = viewModel.tagViewModel.virtualAlbumExcludedTagIds
    LaunchedEffect(tagId) {
        viewModel.beginVirtualAlbumTagSelection()
    }
    // 退出虚拟相册时：清空临时集合，外部 activeTagFilterIds/excludedTagIds 保持不动
    DisposableEffect(tagId) {
        onDispose { viewModel.clearVirtualAlbumTagSelection() }
    }
    // 加载图片（监听 tagId、排序方式与临时标签选择变化：任一变化即重取图）
    LaunchedEffect(tagId, sortConfig, virtualAlbumActive, virtualAlbumExcluded) {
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
                PhotoViewerActivity.start(activity, uris, position, sortConfig.type)
            }
        }
    }

    // 顶栏内容色：近顶黑、滚下后白，与普通相册详情页一致（220ms 过渡）
    val contentColor by animateColorAsState(
        targetValue = if (isNearTop) Color.Black else Color.White,
        animationSpec = tween(durationMillis = 220),
        label = "virtualAlbumContentColor"
    )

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

    // 标题在选择模式与正常模式间切换（淡入淡出，与普通相册一致）
    val titleAnimationState = remember { mutableStateOf(false) }
    LaunchedEffect(selectionManager.isSelectionMode) {
        titleAnimationState.value = selectionManager.isSelectionMode
    }

    Box(modifier = modifier.fillMaxSize()) {
        // 网格内容 + 压顶渐变 + 透明顶栏（这三个都叠放在同一 Box 内，按顺序绘制）
        val gridAndChrome: @Composable () -> Unit = {
            AlbumGridScreen(
                viewModel = viewModel,
                images = images,
                isLoading = isLoading,
                gridColumnCount = gridColumns,
                selectionManager = selectionManager,
                onSelectionModeChange = { },
                onImageClick = onImageClick,
                onImageLongClick = { },
                onScrollPositionChange = { isNearTop = it },
                slideSelectionHandler = slideSelectionHandler,
                dragThumbLabel = tagThumbLabel,
                // 与普通相册详情页一致的顶部占位：首行图片不顶入透明标题栏
                topContentPadding = 120.dp,
                sortType = sortConfig.type,
                modifier = Modifier.fillMaxSize()
            )

            // 压顶渐变：滚动离开顶部时从黑色渐隐，为白色顶栏文字提供对比（与普通相册一致）
            val isFirstLoad = remember { mutableStateOf(true) }
            AnimatedVisibility(
                visible = !isNearTop,
                enter = if (isFirstLoad.value) {
                    fadeIn(animationSpec = tween(durationMillis = 0))
                } else {
                    fadeIn(animationSpec = tween(durationMillis = 300))
                },
                exit = fadeOut(animationSpec = tween(durationMillis = 300))
            ) {
                LaunchedEffect(Unit) {
                    isFirstLoad.value = false
                }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    Color.Black.copy(alpha = 0.6f),
                                    Color.Transparent
                                ),
                                startY = 0f,
                                endY = 800f
                            )
                        )
                ) {}
            }

            // 透明顶栏（悬停在网格之上，颜色随滚动变化）
            TopAppBar(
                navigationIcon = {
                    if (!readOnly && selectionManager.isSelectionMode) {
                        TextButton(onClick = {
                            selectionManager.clearSelection()
                            selectionManager.toggleSelectionMode()
                        }) {
                            Text("取消", color = contentColor, style = MaterialTheme.typography.titleMedium)
                        }
                    } else {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回", tint = contentColor)
                        }
                    }
                },
                title = {
                    // 单个 AnimatedContent：titleAnimationState 变化时在选择/正常标题间淡入淡出
                    AnimatedContent(
                        targetState = !readOnly && titleAnimationState.value,
                        transitionSpec = { fadeIn(tween(200)).togetherWith(fadeOut(tween(150))) },
                        label = "virtualAlbumTopBarTitle"
                    ) { selection ->
                        if (selection) {
                            Text(
                                text = "已选择 ${selectionManager.selectedImages.size} 项",
                                color = contentColor,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth(),
                                textAlign = TextAlign.Center
                            )
                        } else {
                            Text(
                                text = tagName,
                                color = contentColor,
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    if (!readOnly && selectionManager.isSelectionMode) {
                        TextButton(onClick = {
                            if (selectionManager.selectedImages.size == images.size) {
                                selectionManager.clearSelection()
                            } else {
                                images.forEach { selectionManager.selectImage(it) }
                            }
                        }) {
                            Text("全选", color = contentColor, style = MaterialTheme.typography.titleMedium)
                        }
                    } else {
                        // 非只读且非选择模式：选择入口
                        if (!readOnly) {
                            IconButton(onClick = { selectionManager.toggleSelectionMode() }) {
                                Icon(Icons.Filled.Check, contentDescription = "选择", tint = contentColor)
                            }
                        }
                        AppBarMenuHelper.SortMenuButton(
                            viewModel = viewModel,
                            contentColor = contentColor,
                            sortConfig = sortConfig,
                            onSortChange = updateSort
                        )
                        Box {
                            IconButton(onClick = { showMoreMenu = true }) {
                                Icon(Icons.Filled.MoreVert, contentDescription = "更多", tint = contentColor)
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
                                // 安全模式仅完整模式提供（只读预览不暴露全局开关）
                                if (!readOnly) {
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
                                                        Icons.Filled.Help,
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
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                    titleContentColor = contentColor,
                    actionIconContentColor = contentColor,
                    navigationIconContentColor = contentColor
                )
            )
        }

        // 只读模式：纯浏览，无标签抽屉；完整模式保留标签抽屉（含 FAB）
        if (readOnly) {
            Box(modifier = Modifier.fillMaxSize()) { gridAndChrome() }
        } else {
            // 虚拟相册抽屉里的标签选择走临时作用域：只改内存临时集合，退出即清空，绝不回写外部
            val virtualAlbumScope = remember(virtualAlbumActive, virtualAlbumExcluded) {
                VirtualAlbumTagFilterScope(
                    activeTagIds = virtualAlbumActive,
                    excludedTagIds = virtualAlbumExcluded,
                    onToggleActive = { viewModel.toggleVirtualAlbumTagFilter(it) },
                    onToggleExclusion = { viewModel.toggleVirtualAlbumTagExclusion(it) },
                    onClearAll = { viewModel.clearVirtualAlbumTagFilters() }
                )
            }
            CompositionLocalProvider(LocalVirtualAlbumTagFilterScope provides virtualAlbumScope) {
                TagDrawerHost(
                    viewModel = viewModel,
                    drawerController = drawerController,
                    isOpen = isTagDrawerOpen,
                    onOpen = { isTagDrawerOpen = true },
                    onClose = { isTagDrawerOpen = false },
                    showSubTagAlbumButton = false,
                    showFab = !selectionManager.isSelectionMode
                ) {
                    Box(modifier = Modifier.fillMaxSize()) { gridAndChrome() }
                }
            }
        }

        if (showGridDialog) {
            // 收敛到 AppGridColumnsDialog（唯一网格列数实现）
            AppGridColumnsDialog(
                currentColumns = gridColumns,
                onConfirm = { columns ->
                    gridColumns = columns
                    val config = ConfigManager.readAlbumConfig()
                    val orientationColumns = config.gridColumns.getOrPut(albumId) {
                        com.example.yumoflatimagemanager.data.OrientationGridColumns()
                    }
                    if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
                        orientationColumns.landscape = columns
                    } else {
                        orientationColumns.portrait = columns
                    }
                    config.gridColumns[albumId] = orientationColumns
                    ConfigManager.writeAlbumConfig(config)
                    showGridDialog = false
                },
                onCancel = { showGridDialog = false }
            )
        }
    }
}