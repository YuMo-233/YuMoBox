package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.activity.compose.BackHandler
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.SortType
import com.example.yumoflatimagemanager.data.SortDirection
import com.example.yumoflatimagemanager.ui.components.ScrollProgressBar
import com.example.yumoflatimagemanager.ui.components.SelectionBottomBar
import com.example.yumoflatimagemanager.ui.components.SelectionPageType
import com.example.yumoflatimagemanager.ui.components.SimplifiedImageCard
import com.example.yumoflatimagemanager.ui.components.PhotoViewerActivity
import com.example.yumoflatimagemanager.ui.drawer.DrawerController
import com.example.yumoflatimagemanager.ui.drawer.TagManagerDrawer
import com.example.yumoflatimagemanager.ui.selection.SelectionManagerFacade
import com.example.yumoflatimagemanager.ui.createSelectionManager
import com.example.yumoflatimagemanager.ui.selection.createSelectionManagerFacade
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch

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

    // 排序状态
    val albumId = "tag_$tagId"
    var sortConfig by remember { mutableStateOf(ConfigManager.readAlbumConfig().sortConfigs[albumId] ?: SortConfig()) }
    var showSortMenu by remember { mutableStateOf(false) }

    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current

    // 选择管理器
    val baseSelectionManager = remember { createSelectionManager() }
    val selectionManager = remember { createSelectionManagerFacade(baseSelectionManager) }
    var isSelectionMode by remember { mutableStateOf(false) }
    var selectedImages by remember { mutableStateOf<List<ImageItem>>(emptyList()) }

    // 滚动状态
    val lazyGridState = rememberLazyGridState()
    var scrollProgress by remember { mutableStateOf(0f) }
    var isNearTop by remember { mutableStateOf(true) }

    // 初始化选择模式同步
    LaunchedEffect(isSelectionMode, selectedImages) {
        if (selectionManager.isSelectionMode != isSelectionMode) {
            selectionManager.toggleSelectionMode()
        }
        val currentSelected = selectionManager.selectedImages
        if (currentSelected != selectedImages) {
            selectionManager.clearSelection()
            if (selectedImages.isNotEmpty()) {
                selectionManager.selectImages(selectedImages)
            }
        }
    }

    BackHandler(enabled = isSelectionMode) {
        isSelectionMode = false
        selectedImages = emptyList()
        selectionManager.clearSelection()
        selectionManager.toggleSelectionMode()
    }

    // 更新排序
    val updateSort: (SortConfig) -> Unit = { newConfig ->
        sortConfig = newConfig
        val albumConfig = ConfigManager.readAlbumConfig()
        albumConfig.sortConfigs[albumId] = newConfig
        ConfigManager.writeAlbumConfig(albumConfig)
        showSortMenu = false
    }

    // 加载数据
    LaunchedEffect(tagId, sortConfig) {
        isLoading = true
        val result = viewModel.getTagAlbumImages(tagId, sortConfig)
        images = result
        isLoading = false
    }

    // 图片点击
    val onImageClick: (ImageItem) -> Unit = { image ->
        if (isSelectionMode) {
            selectionManager.selectImage(image)
            selectedImages = selectionManager.selectedImages
            if (selectedImages.isEmpty()) {
                isSelectionMode = false
            }
        } else {
            val position = images.indexOf(image)
            if (position >= 0) {
                val uris = images.map { it.uri }
                val activity = context as? android.app.Activity
                if (activity != null) {
                    PhotoViewerActivity.start(activity, uris, position)
                }
            }
        }
    }

    val onImageLongClick: (ImageItem) -> Unit = { image ->
        if (!isSelectionMode) {
            isSelectionMode = true
            selectionManager.toggleSelectionMode()
            selectionManager.selectImage(image)
            selectedImages = selectionManager.selectedImages
        }
    }

    val onImageDragSelect: (List<ImageItem>) -> Unit = { draggedImages ->
        selectedImages = draggedImages
    }

    // 滚动进度更新
    LaunchedEffect(lazyGridState.firstVisibleItemIndex, lazyGridState.firstVisibleItemScrollOffset) {
        val newIsNearTop = lazyGridState.firstVisibleItemIndex == 0 &&
                lazyGridState.firstVisibleItemScrollOffset < 100
        if (newIsNearTop != isNearTop) {
            isNearTop = newIsNearTop
        }
        val totalItems = images.size
        val visibleItems = lazyGridState.layoutInfo.visibleItemsInfo.size
        if (totalItems > 0) {
            scrollProgress = (lazyGridState.firstVisibleItemIndex + visibleItems / 2f) / totalItems
        }
    }

    // 获取列数
    val gridColumnCount = if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) 5 else 3

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "关闭")
                    }
                },
                title = {
                    Text(
                        text = tagName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                actions = {
                    IconButton(onClick = { isTagDrawerOpen = true }) {
                        Icon(Icons.Default.Menu, contentDescription = "标签抽屉")
                    }
                    IconButton(onClick = { showSortMenu = true }) {
                        Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "排序")
                    }
                    DropdownMenu(
                        expanded = showSortMenu,
                        onDismissRequest = { showSortMenu = false }
                    ) {
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("按拍摄时间")
                                    if (sortConfig.type == SortType.CAPTURE_TIME) {
                                        Icon(Icons.Filled.Check, contentDescription = "当前排序", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                    }
                                }
                            },
                            onClick = { updateSort(SortConfig(SortType.CAPTURE_TIME, sortConfig.direction)) }
                        )
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("按修改时间")
                                    if (sortConfig.type == SortType.MODIFY_TIME) {
                                        Icon(Icons.Filled.Check, contentDescription = "当前排序", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                    }
                                }
                            },
                            onClick = { updateSort(SortConfig(SortType.MODIFY_TIME, sortConfig.direction)) }
                        )
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("按创建时间")
                                    if (sortConfig.type == SortType.CREATE_TIME) {
                                        Icon(Icons.Filled.Check, contentDescription = "当前排序", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                    }
                                }
                            },
                            onClick = { updateSort(SortConfig(SortType.CREATE_TIME, sortConfig.direction)) }
                        )
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("按名称")
                                    if (sortConfig.type == SortType.NAME) {
                                        Icon(Icons.Filled.Check, contentDescription = "当前排序", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                    }
                                }
                            },
                            onClick = { updateSort(SortConfig(SortType.NAME, sortConfig.direction)) }
                        )
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("按大小")
                                    if (sortConfig.type == SortType.SIZE) {
                                        Icon(Icons.Filled.Check, contentDescription = "当前排序", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                    }
                                }
                            },
                            onClick = { updateSort(SortConfig(SortType.SIZE, sortConfig.direction)) }
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("排序方向")
                                    Icon(
                                        if (sortConfig.direction == SortDirection.ASCENDING) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                                        contentDescription = "当前排序方向",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            },
                            onClick = {
                                val newDirection = if (sortConfig.direction == SortDirection.ASCENDING) SortDirection.DESCENDING else SortDirection.ASCENDING
                                updateSort(SortConfig(sortConfig.type, newDirection))
                            }
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        bottomBar = {
            AnimatedVisibility(
                visible = isSelectionMode,
                enter = slideInVertically(
                    initialOffsetY = { it },
                    animationSpec = tween(durationMillis = 300)
                ) + fadeIn(animationSpec = tween(durationMillis = 200)),
                exit = slideOutVertically(
                    targetOffsetY = { it },
                    animationSpec = tween(durationMillis = 300)
                ) + fadeOut(animationSpec = tween(durationMillis = 150))
            ) {
                SelectionBottomBar(
                    onShare = { viewModel.shareSelectedImages() },
                    onAddTo = { viewModel.showAlbumSelection() },
                    onDelete = { viewModel.deleteSelectedImages() },
                    onTag = { viewModel.showTagSelectionDialog() },
                    onMore = {},
                    pageType = SelectionPageType.ALBUM_DETAIL,
                    viewModel = viewModel
                )
            }
        }
    ) { paddingValues ->
        Box(modifier = Modifier.fillMaxSize()) {
            ScrollProgressBar(
                scrollProgress = scrollProgress,
                enabled = images.isNotEmpty()
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
            ) {
                if (isLoading) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                } else if (images.isEmpty()) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "暂无图片",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(gridColumnCount),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                        state = lazyGridState,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 3.dp, end = 3.dp, bottom = 3.dp),
                        content = {
                            items(images, key = { it.uri.toString() }) { image ->
                                SimplifiedImageCard(
                                    image = image,
                                    onImageClick = { onImageClick(image) },
                                    onImageLongClick = { onImageLongClick(image) },
                                    isSelected = selectionManager.isImageSelected(image),
                                    isSelectionMode = isSelectionMode,
                                    columnCount = gridColumnCount,
                                    shouldLoadImage = true,
                                    modifier = Modifier
                                        .aspectRatio(1f)
                                        .fillMaxWidth()
                                )
                            }
                        }
                    )
                }
            }
        }
    }

    // 内部标签抽屉（独立实例，无"打开标签相册"按钮，无全屏遮罩）
    TagManagerDrawer(
        viewModel = viewModel,
        drawerController = drawerController,
        isOpen = isTagDrawerOpen,
        onClose = { isTagDrawerOpen = false },
        showSubTagAlbumButton = false,
        showScrim = false,
        modifier = Modifier.zIndex(10f)
    )
}
