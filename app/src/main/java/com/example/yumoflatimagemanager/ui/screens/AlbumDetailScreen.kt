package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import android.content.res.Configuration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.activity.compose.BackHandler
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.SortType
import com.example.yumoflatimagemanager.ui.components.DragScrollThumb
import com.example.yumoflatimagemanager.ui.components.prewarmRowsBlocking
import kotlinx.coroutines.isActive
import com.example.yumoflatimagemanager.ui.components.ScrollProgressBar
import com.example.yumoflatimagemanager.ui.components.SelectionBottomBar
import com.example.yumoflatimagemanager.ui.components.SelectionMoreOverlay
import com.example.yumoflatimagemanager.ui.components.SelectionSecondaryBottomBar
import com.example.yumoflatimagemanager.ui.components.PrivacyButtonState
import com.example.yumoflatimagemanager.ui.components.SelectionPageType
import com.example.yumoflatimagemanager.ui.selection.SelectionManagerFacade
import com.example.yumoflatimagemanager.ui.selection.createSelectionManagerFacade
import com.example.yumoflatimagemanager.ui.drawer.DrawerController
import com.example.yumoflatimagemanager.ui.performance.ScrollLoadMode
import com.example.yumoflatimagemanager.ui.performance.rememberScrollAwarePrefetchStrategy
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * 相册详情屏幕组件
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun AlbumDetailScreen(
    viewModel: MainViewModel,
    images: List<ImageItem>,
    isAlbumEmpty: Boolean = false,
    showFilterEmptyHint: Boolean = false,
    onClearTagFilters: () -> Unit = {},
    onImageClick: (ImageItem) -> Unit,
    onImageLongClick: (ImageItem) -> Unit,
    onImageDragSelect: (List<ImageItem>) -> Unit,
    isSelectionMode: Boolean,
    selectedImages: List<ImageItem>,
    drawerController: DrawerController,
    modifier: Modifier = Modifier,
    onScrollPositionChange: (Boolean) -> Unit = {}
) {
    val selectionManager = remember { createSelectionManagerFacade(viewModel.selectionManager) }
    
    // 处理系统返回键
    // 优先关标签抽屉（Activity级OnBackPressedCallback处理），再退多选
    BackHandler(enabled = selectionManager.isSelectionMode && !drawerController.isTagManagerOpen) {
        selectionManager.clearSelection()
        selectionManager.toggleSelectionMode()
    }
    
    // 内部状态管理
    val coroutineScope = rememberCoroutineScope()
    // 落点先知预取需要 ContentResolver（读系统缩略图），组合期取一次
    val context = LocalContext.current
    val density = LocalDensity.current
    val spacingPx = with(density) { 2.dp.toPx() }
    val topBarHeightPx = with(density) { 120.dp.toPx() }

    // 胶囊滚动命令 job：瞬跳(scrollToItem) 与松手惯性(animateScrollToItem) 共用，
    // 新的命令到来先取消上一个，避免"惯性动画未结束又拖胶囊"两路争抢 LazyState
    val capsuleScrollJob = remember { mutableStateOf<Job?>(null) }

    // “更多”浮层展开状态
    var moreExpanded by remember { mutableStateOf(false) }

    // 云状态角标：本地有文件的图**一律不画**（"本地+云"是常态，见 CloudStatusBadge.badgeForImage）。
    // 只有"纯云未下载"画蓝云；下载进行中**只对真正的下载目标**临时显示"同步中"，下完变本地即消失。
    // 用下载器持有的权威目标集合（不再从当前选区推算——切相册/改选区时不会漂移）。
    val downloadingIds by viewModel.cloudDownloadingIds.collectAsState()
    
    // 滚动状态
    val scrollProgress = remember { mutableStateOf(0f) }

    // 滚动档位状态在这里先建：自定义预取策略在创建 LazyGridState 时就要读它，
    // 而档位本身要靠 state 的滚动速度算——先建空状态、后面由检测器写入，打断这个先后依赖。
    val scrollModeState = remember { mutableStateOf(ScrollLoadMode.LOAD) }
    val gridPrefetchStrategy = rememberScrollAwarePrefetchStrategy { scrollModeState.value }
    val lazyGridState = rememberLazyGridState(prefetchStrategy = gridPrefetchStrategy)
    val configuration = LocalConfiguration.current
    
    LaunchedEffect(Unit) {
        // 不再恢复滚动位置，每次都从顶部开始
        // 恢复已激活标签
        viewModel.tagViewModel.restoreTagFilters()
    }
    
    // 监听屏幕方向变化，更新相册网格列数
    LaunchedEffect(configuration.orientation, viewModel.selectedAlbum) {
        viewModel.selectedAlbum?.let { album ->
            // 重新加载相册图片以应用新的网格列数配置
            viewModel.loadAlbumImages(album)
        }
    }
    
    val isNearTop = remember { mutableStateOf(true) }
    
    // 计算隐私按钮状态
    val privacyButtonState = remember { derivedStateOf {
        if (selectionManager.selectedImages.isEmpty()) {
            PrivacyButtonState.HIDDEN
        } else {
            PrivacyButtonState.SET_TO_PRIVATE
        }
    }}
    
    // 监听滚动位置变化
    LaunchedEffect(lazyGridState.firstVisibleItemIndex, lazyGridState.firstVisibleItemScrollOffset) {
        val newIsNearTop = lazyGridState.firstVisibleItemIndex == 0 && 
                          lazyGridState.firstVisibleItemScrollOffset < 100
        // 只在状态真正改变时触发回调，避免频繁更新
        if (newIsNearTop != isNearTop.value) {
            isNearTop.value = newIsNearTop
            onScrollPositionChange(newIsNearTop)
        }
        
        // 更新滚动进度
        val totalItems = images.size
        if (totalItems > 0) {
            // 真实滚动比例：已滚过项数（含当前项内偏移）占可滚动总项数比
            val info = lazyGridState.layoutInfo
            val firstItem = info.visibleItemsInfo.firstOrNull()
            // LazyGridItemInfo.size 是 IntSize、offset 是 IntOffset：取高度/纵向偏移算项内进度
            val itemHeight = firstItem?.size?.height ?: 0
            val itemSize = if (itemHeight > 0) itemHeight else 1
            val insideFraction = firstItem?.let {
                (-it.offset.y / itemSize.toFloat()).coerceIn(0f, 1f)
            } ?: 0f
            val scrolledItems = lazyGridState.firstVisibleItemIndex + insideFraction
            val maxFirstIndex = (totalItems - info.visibleItemsInfo.size).coerceAtLeast(1)
            scrollProgress.value = (scrolledItems / maxFirstIndex).coerceIn(0f, 1f)
        }
        // 不再持久化滚动位置
    }
    
    // 页面加载时发送初始状态
    LaunchedEffect(Unit) {
        onScrollPositionChange(isNearTop.value)
    }
    
    // 快拖气泡文案：仅当按时间类排序时给“yyyy-MM-dd”，其余返回 null（组件自动回退百分比）
    val thumbTimeLabel: (Int) -> String? = remember(
        images,
        viewModel.selectedAlbum?.sortConfig?.type,
        viewModel.gridColumnCount
    ) {
        val sortType = viewModel.selectedAlbum?.sortConfig?.type
        val cols = viewModel.gridColumnCount
        val formatter = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
        val provider: (Int) -> String? = { row: Int ->
            val idx = row * cols
            if (sortType == null || idx >= images.size) {
                null
            } else {
                val item = images[idx]
                val millis = when (sortType) {
                    SortType.CAPTURE_TIME -> item.captureTime
                    SortType.MODIFY_TIME -> item.modifyTime
                    SortType.CREATE_TIME -> item.createTime
                    else -> 0L
                }
                if (millis > 0L) formatter.format(java.util.Date(millis)) else null
            }
        }
        provider
    }
    
    // 监听选择模式变化，重置拖拽状态
    LaunchedEffect(selectionManager.isSelectionMode) {
        if (!selectionManager.isSelectionMode) {
            onImageDragSelect(emptyList())
        }
    }
    
    Scaffold(
        // 内层 Scaffold：inset 已由外层（MainActivity 的 Scaffold + innerPadding）消费，
        // 这里置零，避免 edge-to-edge 下状态栏/导航栏留白被算两遍（顶部大空白）。
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            // 使用AnimatedVisibility为底部栏添加过渡动画，与主页面保持一致
            AnimatedVisibility(
                visible = selectionManager.isSelectionMode,
                enter = slideInVertically(
                    initialOffsetY = { it },
                    animationSpec = tween(durationMillis = 300)
                ) + fadeIn(
                    animationSpec = tween(durationMillis = 200)
                ),
                exit = slideOutVertically(
                    targetOffsetY = { it },
                    animationSpec = tween(durationMillis = 300)
                ) + fadeOut(
                    animationSpec = tween(durationMillis = 150)
                )
            ) {
                SelectionBottomBar(
                    onShare = { viewModel.shareSelectedImages() },
                    onAddTo = { viewModel.showAlbumSelection() },
                    onDelete = { viewModel.deleteSelectedImages() },
                    onTag = { viewModel.tagViewModel.showTagSelectionDialog() },
                    onMore = { /* 更多功能 */ },
                    privacyButtonState = privacyButtonState.value,
                    pageType = SelectionPageType.ALBUM_DETAIL,
                    moreExpanded = moreExpanded,
                    onToggleMore = { moreExpanded = !moreExpanded }
                )
            }
        }
    ) { paddingValues ->
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = modifier.fillMaxSize()) {
                // 滑动进度条
                ScrollProgressBar(
                    scrollProgress = scrollProgress.value,
                    enabled = images.isNotEmpty()
                )

                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(paddingValues)
                ) {
                    // 标签管理功能已移至侧边栏菜单

                    // 图片网格（外包裹一层 Box 以便叠加“拖拽快滚”胶囊）
                    Box(modifier = Modifier.fillMaxSize()) {
                        AlbumDetailGrid(
                            images = images,
                            selectionManager = selectionManager,
                            lazyGridState = lazyGridState,
                            gridColumnCount = viewModel.gridColumnCount,
                            externalScrollModeState = scrollModeState,
                            spacingPx = spacingPx,
                            topBarHeightPx = topBarHeightPx,
                            onImageClick = onImageClick,
                            onImageLongClick = onImageLongClick,
                            onImageDragSelect = { selectedImages ->
                                onImageDragSelect(selectedImages)
                            },
                            isAlbumEmpty = isAlbumEmpty,
                            showFilterEmptyHint = showFilterEmptyHint,
                            onClearTagFilters = onClearTagFilters,
                            onShowResetConfirmation = {
                                drawerController.openTagManager()
                                viewModel.tagViewModel.showResetConfirmationDialog()
                            },
                            movedImageNames = viewModel.movedImageNames,
                            movingInPlaceImageIds = viewModel.movingInPlaceImageIds,
                            // 云状态角标：仅"纯云未下载"画蓝云（需下载提示），本地有文件的图一律不画。
                            // 下载进行中**只对本次选中的云图**临时显示"同步中"——否则整页未下载云图
                            // 会一起变"下载中"（用户反馈的真机 bug）。下完变本地即消失。
                            cloudBadgeProvider = { img ->
                                com.example.yumoflatimagemanager.ui.components.badgeForImage(
                                    img,
                                    syncing = com.example.yumoflatimagemanager.ui.components.isSyncingTarget(
                                        img, downloadingIds.isNotEmpty(), downloadingIds
                                    )
                                )
                            },
                            tagFlashGreen = viewModel.tagFlashGreen,
                            tagFlashRed = viewModel.tagFlashRed,
                            sortType = viewModel.selectedAlbum?.sortConfig?.type
                        )

                        // 时间排序时给日期气泡，其余排序给百分比（由组件内兜底）
                        if (images.isNotEmpty() && !isAlbumEmpty && !showFilterEmptyHint) {
                            val cols = viewModel.gridColumnCount
                            val totalRows = (images.size + cols - 1) / cols
                            // 单元格约等于正方形（2dp 间距），用于判断内容是否超出一屏
                            val usableWidth = with(density) {
                                LocalConfiguration.current.screenWidthDp.toFloat().dp.toPx()
                            }
                            val rowH = (usableWidth - (cols - 1) * spacingPx) / cols + spacingPx
                            // **仅 CHROMA 验收构建**：程序化触发胶囊滚动路径（场景十实测的
                            // 「所有」页就是本页——普通相册详情，不是 TagVirtualAlbumScreen）。
                            if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
                                com.example.yumoflatimagemanager.ui.performance.ChromaProbe.log("ev=regblock detail n=${images.size}")
                                com.example.yumoflatimagemanager.ui.performance.CapsuleDebugBus.followToEnd = {
                                    capsuleScrollJob.value?.cancel()
                                    capsuleScrollJob.value = coroutineScope.launch {
                                        while (isActive) {
                                            val info = lazyGridState.layoutInfo
                                            val rowHeight = info.visibleItemsInfo.firstOrNull()?.size?.height ?: 1
                                            if (rowHeight <= 1) break
                                            val firstIdx = info.visibleItemsInfo.minOfOrNull { it.index } ?: 0
                                            val firstRow = firstIdx / cols
                                            if (firstRow >= totalRows - 1) break
                                            val deltaRows = 4
                                            val targetRow = (firstRow + deltaRows).coerceAtMost(totalRows - 1)
                                            val rowRange: IntRange =
                                                (firstIdx + 1)..((targetRow * cols + cols - 1).coerceAtMost(images.size - 1))
                                            prewarmRowsBlocking(context, images, cols, targetRow, rowRange = rowRange)
                                            lazyGridState.scrollBy(deltaRows * rowH)
                                            kotlinx.coroutines.delay(16L)
                                        }
                                        if (isActive) lazyGridState.scrollToItem((totalRows - 1) * cols)
                                    }
                                }
                                com.example.yumoflatimagemanager.ui.performance.CapsuleDebugBus.jumpWithPrewarm = {
                                    capsuleScrollJob.value?.cancel()
                                    capsuleScrollJob.value = coroutineScope.launch {
                                        val r = totalRows - 1
                                        prewarmRowsBlocking(context, images, cols, r)
                                        lazyGridState.scrollToItem(r * cols)
                                    }
                                }
                                com.example.yumoflatimagemanager.ui.performance.CapsuleDebugBus.jumpNoPrewarm = {
                                    capsuleScrollJob.value?.cancel()
                                    capsuleScrollJob.value = coroutineScope.launch {
                                        lazyGridState.scrollToItem((totalRows - 1) * cols)
                                    }
                                }
                                com.example.yumoflatimagemanager.ui.performance.CapsuleDebugBus.clearLowResCache = {
                                    com.example.yumoflatimagemanager.ui.components.clearLowResThumbnailCache()
                                }
                            }
                            DragScrollThumb(
                                scrollOffsetPxProvider = {
                                    lazyGridState.firstVisibleItemScrollOffset.toFloat() +
                                        (lazyGridState.firstVisibleItemIndex / cols) * rowH
                                },
                                totalRows = totalRows,
                                scrollByPx = { delta ->
                                    coroutineScope.launch { lazyGridState.scrollBy(delta) }
                                },
                                // **先备后滚**：拖动跟手协程每帧滚之前，先把本步即将进屏的索引段
                                // 的低清备齐（挂起，到超时即放行）。顺序保证落地帧画的是真图。
                                preparePx = { step ->
                                    val info = lazyGridState.layoutInfo
                                    val vis = info.visibleItemsInfo
                                    if (vis.isNotEmpty() && rowH > 0f && kotlin.math.abs(step) > 0.5f) {
                                        val firstIdx = vis.first().index
                                        val lastIdx = vis.last().index
                                        // 行数**背离零取整**：-4.4 行的步长若截断成 -4 行，每步欠
                                        // 0.4 行没备到，最后一步的缺口无人补，落地帧露洋红
                                        //（实测恒 3 格 = 恰好一行）。向上取整把小数行盖住。
                                        val rawRows = step / rowH
                                        val rowDelta = (if (rawRows > 0) kotlin.math.ceil(rawRows) else kotlin.math.floor(rawRows))
                                            .toInt().coerceIn(-12, 12)
                                        val rangeFrom: Int
                                        val rangeTo: Int
                                        if (rowDelta > 0) {
                                            rangeFrom = lastIdx + 1
                                            rangeTo = lastIdx + rowDelta * cols
                                        } else {
                                            rangeFrom = firstIdx + rowDelta * cols
                                            rangeTo = firstIdx - 1
                                        }
                                        if (rangeFrom <= rangeTo) {
                                            prewarmRowsBlocking(
                                                context, images, cols,
                                                targetRow = 0,
                                                rowRange = rangeFrom.coerceAtLeast(0)..rangeTo.coerceAtMost(images.size - 1)
                                            )
                                        }
                                    }
                                },
                                // 拖动直跳：scrollToItem 按行 O(1) 落位，大相册远距拖动不再逐帧大位移 scrollBy
                                scrollToFraction = { frac ->
                                    capsuleScrollJob.value?.cancel()
                                    capsuleScrollJob.value = coroutineScope.launch {
                                        val r = (frac * (totalRows - 1)).toInt().coerceIn(0, totalRows - 1)
                                        // 落点先知（阻塞版）：瞬跳落地即整屏替换，先备齐落点屏低清
                                        // 再跳，落地首帧即真图（同 AlbumGridScreen 口径）。
                                        prewarmRowsBlocking(context, images, cols, r)
                                        lazyGridState.scrollToItem(r * cols)
                                    }
                                },
                                // 松手惯性落位：animateScrollToItem 走 Compose 协作区，新触摸会打断它接管（不抢滚动）。
                                // 远距落位会逐帧组合沿途 item，大相册实测单帧 548~831ms；
                                // 同首页口径：≤6 行平滑动画，更远 O(1) 瞬跳。
                                settleToFraction = { frac ->
                                    capsuleScrollJob.value?.cancel()
                                    capsuleScrollJob.value = coroutineScope.launch {
                                        val r = (frac * (totalRows - 1)).toInt().coerceIn(0, totalRows - 1)
                                        val target = r * cols
                                        val currentRow = lazyGridState.firstVisibleItemIndex / cols
                                        if (kotlin.math.abs(r - currentRow) <= 6) {
                                            lazyGridState.animateScrollToItem(target)
                                        } else {
                                            // 同 scrollToFraction：瞬跳前备齐落点屏低清，避免整屏洋红峰值。
                                            prewarmRowsBlocking(context, images, cols, r)
                                            lazyGridState.scrollToItem(target)
                                        }
                                    }
                                },
                                labelForRow = thumbTimeLabel,
                                modifier = Modifier.fillMaxSize(),
                                // 顶部 120dp = 网格 contentPadding.top（首行实际出现位置），
                                // 底部一行 rowH = 网格 contentPadding.bottom(extraBottomScroll) 的真实额外滚程
                                topInsetDp = with(density) { topBarHeightPx.toDp() },
                                bottomContentPadDp = with(density) { rowH.toDp() },
                                rowHeightPx = rowH,
                                // 用户设置「滚动条常驻」：打开后胶囊不淡出，随时可拖
                                persistent = viewModel.persistentScrollThumb
                            )
                        }
                    }
                }
            }
            
            // 左下角的标签抽屉按钮 - 多选模式动画避让底部栏
            val fabBottomOffset by animateDpAsState(
                targetValue = if (selectionManager.isSelectionMode) 88.dp else 0.dp,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow)
            )
            FloatingActionButton(
                onClick = { drawerController.openTagManager() },
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 16.dp, bottom = 16.dp + fabBottomOffset),
                shape = RoundedCornerShape(12.dp), // 方形圆角背景
                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f), // 透明背景
                contentColor = MaterialTheme.colorScheme.onSurface
            ) {
                Icon(
                    imageVector = Icons.Filled.Menu,
                    contentDescription = "标签管理",
                    modifier = Modifier.size(24.dp)
                )
            }

            // “更多”浮层：淡遮罩 + 悬浮于底部操作栏上方的操作卡片
            SelectionMoreOverlay(
                expanded = moreExpanded,
                selectionActive = selectionManager.isSelectionMode,
                bottomBarInset = paddingValues.calculateBottomPadding(),
                onDismiss = { moreExpanded = false }
            ) { panelModifier ->
                SelectionSecondaryBottomBar(
                    viewModel = viewModel,
                    orderedImages = images,
                    onDismiss = { moreExpanded = false },
                    modifier = panelModifier
                )
            }
        }
    }
}