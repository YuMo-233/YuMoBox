package com.example.yumoflatimagemanager.ui.screens

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.ui.components.DragScrollThumb
import com.example.yumoflatimagemanager.ui.components.prewarmRowsBlocking
import com.example.yumoflatimagemanager.ui.components.GridLowResPreloader
import com.example.yumoflatimagemanager.ui.components.GridPrefetchHint
import com.example.yumoflatimagemanager.ui.components.ScrollProgressBar
import com.example.yumoflatimagemanager.ui.components.progress.CircularProgressIndeterminate
import com.example.yumoflatimagemanager.ui.components.MenuEntry
import com.example.yumoflatimagemanager.ui.components.SelectionActionGrid
import com.example.yumoflatimagemanager.ui.components.SelectionSetTimeConfirmDialog
import com.example.yumoflatimagemanager.ui.components.rememberMenuOrderState
import com.example.yumoflatimagemanager.ui.components.rememberSelectionDrawerEntries
import com.example.yumoflatimagemanager.ui.components.sortByIds
import com.example.yumoflatimagemanager.data.MenuOrderLogic
import com.example.yumoflatimagemanager.data.PrefKeys
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.Tag
import com.example.yumoflatimagemanager.ui.components.SimplifiedImageCard
import com.example.yumoflatimagemanager.ui.components.badgeForImage
import com.example.yumoflatimagemanager.ui.components.isSyncingTarget
import com.example.yumoflatimagemanager.ui.components.gridReleaseStaggerMs
import com.example.yumoflatimagemanager.ui.components.PhotoViewerActivity
import com.example.yumoflatimagemanager.ui.selection.SelectionManagerFacade
import com.example.yumoflatimagemanager.ui.selection.SlideSelectionHandler
import com.example.yumoflatimagemanager.ui.selection.detectSlideSelection
import com.example.yumoflatimagemanager.ui.performance.ScrollLoadMode
import com.example.yumoflatimagemanager.ui.performance.rememberTruncatingFlingBehavior
import com.example.yumoflatimagemanager.ui.performance.ScrollPerformanceManager
import com.example.yumoflatimagemanager.ui.performance.rememberScrollAwarePrefetchStrategy
import androidx.compose.ui.unit.Dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun AlbumGridScreen(
    viewModel: MainViewModel,
    images: List<ImageItem>,
    isLoading: Boolean = false,
    gridColumnCount: Int = 3,
    selectionManager: SelectionManagerFacade,
    onSelectionModeChange: (Boolean) -> Unit,
    onImageClick: (ImageItem) -> Unit,
    onImageLongClick: (ImageItem) -> Unit,
    onScrollPositionChange: (Boolean) -> Unit = {},
    floatingActionButton: @Composable () -> Unit = {},
    modifier: Modifier = Modifier,
    slideSelectionHandler: SlideSelectionHandler? = null,
    dragThumbLabel: ((Int) -> String?)? = null,
    // 顶部占位：让首行图片不顶入透明标题栏（与普通相册详情页 120dp 一致）；默认 0 保持原行为
    topContentPadding: Dp = 0.dp,
    // 当前相册/虚拟相册排序类型（供打开大图时传下去，信息面板时间行跟随排序口径）
    sortType: com.example.yumoflatimagemanager.data.SortType? = null
) {
    // 云角标：本地有文件的图不画；纯云图显示蓝云；下载中**只对真正的下载目标**显示"同步中"。
    // 用下载器持有的权威目标集合（不再从当前选区推算——切相册/改选区时不会漂移）。
    val downloadingIds by viewModel.cloudDownloadingIds.collectAsState()
    val scrollProgress = remember { mutableFloatStateOf(0f) }
    // 档位状态先建：LazyGridState 创建时预取策略就要读它（见 ScrollAwareGridPrefetchStrategy）。
    val scrollModeState = remember { mutableStateOf(ScrollLoadMode.LOAD) }
    val gridPrefetchStrategy = rememberScrollAwarePrefetchStrategy { scrollModeState.value }
    val lazyGridState = rememberLazyGridState(prefetchStrategy = gridPrefetchStrategy)
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val spacingPx = with(LocalDensity.current) { 3.dp.toPx() }
    val coroutineScope = rememberCoroutineScope()
    // 顶部占位像素值：供滑动选择命中换算使用（需在组合上下文取 LocalDensity）
    val topChromePx = with(LocalDensity.current) { topContentPadding.toPx() }

    // 胶囊滚动命令 job：瞬跳(scrollToItem) 与松手惯性(animateScrollToItem) 共用，
    // 新命令先取消上一个，避免"惯性动画未结束又拖胶囊"两路争抢 LazyState
    val capsuleScrollJob = remember { mutableStateOf<Job?>(null) }

    // 滚动加载档位检测：停稳/慢速 LOAD 正常加载、稍快 DEFERRED 驻留后才加载、极快 HOLD 不加载
    val scrollLoadMode by ScrollPerformanceManager.rememberScrollLoadMode(
        lazyGridState = lazyGridState,
        spanCount = gridColumnCount.coerceAtLeast(1),
        modeState = scrollModeState
    )

    if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
        com.example.yumoflatimagemanager.ui.performance.ChromaProbe.log("ev=page grid n=${images.size} ld=$isLoading")
        // 色度验收：注册相册详情网格（后注册者覆盖，与前台页面一致）。
        com.example.yumoflatimagemanager.ui.performance.ChromaProbe.registerGrid(
            lazyGridState,
            gridColumnCount.coerceAtLeast(1),
        )
    }

    // 「更多」抽屉展开状态
    var moreExpanded by remember { mutableStateOf(false) }
    // 「设为当前时间」二次确认框
    var showSetTimeConfirm by remember { mutableStateOf(false) }

    // 菜单顺序（外层 4 项 + 抽屉），按页持久化；长按底栏任一按钮进入整理态。
    // 本屏（标签虚拟相册）与相册详情页共用同一套按钮语义，故共用 ALBUM_DETAIL 的排序。
    val menuOrder = rememberMenuOrderState(PrefKeys.MENU_ORDER_ALBUM_DETAIL)

    val drawerEntriesForEdit = rememberSelectionDrawerEntries(
        viewModel = viewModel,
        orderedImages = images,
        onDismiss = { moreExpanded = false },
        onRequestSetTime = { showSetTimeConfirm = true }
    )

    // 低清缩略图预取器：本网格（「所有」/虚拟相册）此前没有任何预取，滚入的新格
    // 只能等格子自己取低清 → 首帧恒为洋红。共享 GridLowResPreloader 消费 GridPrefetchHint
    // 落点提示，把可视区前方按速度自适应 + 胶囊落点行一起提前入队。
    if (!isLoading && images.isNotEmpty()) {
        GridLowResPreloader(
            gridState = lazyGridState,
            images = images,
            columnCount = gridColumnCount.coerceAtLeast(1)
        )
    }

    LaunchedEffect(lazyGridState.firstVisibleItemIndex, lazyGridState.firstVisibleItemScrollOffset) {
        val newIsNearTop = lazyGridState.firstVisibleItemIndex == 0 &&
                lazyGridState.firstVisibleItemScrollOffset < 100
        onScrollPositionChange(newIsNearTop)
        val totalItems = images.size
        val visibleItems = lazyGridState.layoutInfo.visibleItemsInfo.size
        if (totalItems > 0) {
            // 真实滚动比例：用「已滚过项数 + 当前项内偏移」占「可滚动的总项数」比，
            // 不再用「可见项数/2」这种近似（会领先真实位置）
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
            scrollProgress.floatValue = (scrolledItems / maxFirstIndex).coerceIn(0f, 1f)
        }
    }

    LaunchedEffect(selectionManager.isSelectionMode) {
        onSelectionModeChange(selectionManager.isSelectionMode)
        if (!selectionManager.isSelectionMode) {
            slideSelectionHandler?.end()
        }
    }

    LaunchedEffect(images) {
        if (slideSelectionHandler?.isActive == true) {
            slideSelectionHandler.end()
        }
    }

    // 外层 4 项按钮：按持久化的顺序排列（未编辑时与原先的「添加/删除/标签」完全一致）
    val outerEntries = remember(menuOrder.layout, selectionManager.selectedImages.size) {
        val all = listOf(
            MenuEntry(
                id = MenuOrderLogic.ID_ADD_TO,
                icon = Icons.Filled.DriveFileMove,
                label = "添加到",
                onClick = { viewModel.showAlbumSelection() }
            ),
            MenuEntry(
                id = MenuOrderLogic.ID_DELETE,
                icon = Icons.Filled.Delete,
                label = "删除",
                onClick = { viewModel.deleteSelectedImages() }
            ),
            MenuEntry(
                id = MenuOrderLogic.ID_TAG,
                icon = Icons.Filled.Tag,
                label = "编辑标签",
                onClick = { viewModel.tagViewModel.showTagSelectionDialog() }
            )
        )
        sortByIds(all, menuOrder.layout.outer)
    }

    Scaffold(
        // 内层 Scaffold：inset 已由外层（MainActivity 的 Scaffold + innerPadding）消费，
        // 这里置零，避免 edge-to-edge 下状态栏/导航栏留白被算两遍（顶部大空白）。
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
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
                SelectionActionGrid(
                    outerEntries = outerEntries,
                    drawerEntries = drawerEntriesForEdit,
                    menuOrder = menuOrder,
                    expanded = moreExpanded,
                    onToggleMore = { moreExpanded = !moreExpanded },
                    onExpandedChange = { moreExpanded = it },
                    // 抽屉里三项全隐藏时（如无可下载/可释放云图）「更多」置灰，避免点开一片空白
                    moreEnabled = drawerEntriesForEdit.any { it.visible }
                )
            }
        }
    ) { paddingValues ->
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = modifier.fillMaxSize()) {
                ScrollProgressBar(
                    scrollProgress = scrollProgress.floatValue,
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
                            CircularProgressIndeterminate(
                                size = 40.dp,
                                strokeWidth = 4.dp
                            )
                        }
                    } else if (images.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("暂无图片", style = MaterialTheme.typography.bodyLarge)
                        }
                    } else {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .then(
                                    if (slideSelectionHandler != null) {
                                        Modifier.pointerInput(images) {
                                            detectSlideSelection(
                                                handler = slideSelectionHandler,
                                                images = { images },
                                                findItemAtPosition = { position: Offset ->
                                                    findItemAtPosition(
                                                    position = position,
                                                    spanCount = gridColumnCount,
                                                    images = images,
                                                    spacing = spacingPx,
                                                    topBarHeight = topChromePx,
                                                    gridState = lazyGridState
                                                )
                                                },
                                                density = density
                                            )
                                        }
                                    } else Modifier
                                )
                        ) {
                            LazyVerticalGrid(
                                columns = GridCells.Fixed(gridColumnCount),
                                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                                state = lazyGridState,
                                // 惯性收尾截断：长尾低速爬行期仍在组合/解码，直接砍掉。
                                flingBehavior = rememberTruncatingFlingBehavior(),
                                contentPadding = PaddingValues(top = topContentPadding),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(start = Spacing.xs, end = Spacing.xs, bottom = Spacing.xs)
                            ) {
                                itemsIndexed(
                                    items = images,
                                    key = { _, image -> image.uri.toString() },
                                    contentType = { _, image -> if (image.isVideo) "video" else "image" }
                                ) { index, image ->
                                    // 为什么用 derivedStateOf：若在 cell 里直接读 selectionManager.selectedImages
                                    // （一个 mutableStateOf 列表），任一次选择变化都会让**所有可见 cell**订阅到
                                    // 同一个 State 而全部失效重组 = 多选每点一下整屏重排。
                                    // derivedStateOf 只订阅"本格选中与否"这一个布尔，其余格不受影响。
                                    // key 用 image.id（而非 image 对象），避免 data class 引用变化时每帧重建。
                                    val isSelected by remember(image.id, selectionManager) {
                                        derivedStateOf { selectionManager.isImageSelected(image) }
                                    }
                                    SimplifiedImageCard(
                                        image = image,
                                        cloudBadge = badgeForImage(
                                            image,
                                            syncing = isSyncingTarget(image, downloadingIds.isNotEmpty(), downloadingIds)
                                        ),
                                        onImageClick = {
                                            if (selectionManager.isSelectionMode) {
                                                selectionManager.selectImage(image)
                                            } else {
                                                onImageClick(image)
                                            }
                                        },
                                        onImageLongClick = {
                                            if (!selectionManager.isSelectionMode) {
                                                selectionManager.toggleSelectionMode()
                                                selectionManager.selectImage(image)
                                                onImageLongClick(image)
                                                val idx = images.indexOf(image)
                                                if (idx >= 0) {
                                                    slideSelectionHandler?.start(idx, images, triggerHaptic = false)
                                                }
                                            }
                                        },
                                        isSelected = isSelected,
                                        isSelectionMode = selectionManager.isSelectionMode,
                                        columnCount = gridColumnCount,
                                        loadMode = scrollLoadMode, // LOAD 正常 / DEFERRED 驻留后加载 / HOLD 极快不加载
                                        releaseStaggerMs = gridReleaseStaggerMs(index),
                                        onPreviewClick = { previewImage ->
                                            val activity = context as? Activity
                                            if (activity != null) {
                                                val position = images.indexOf(previewImage)
                                                if (position >= 0) {
                                                    val uris = images.map { it.uri }
                                                    PhotoViewerActivity.start(activity, uris, position, sortType)
                                                }
                                            }
                                        },
                                        modifier = Modifier.animateItem()
                                    )
                                }
                            }
                        }
                    }
                }
            }

            floatingActionButton()

            // 旧的「更多」浮层 / 整理浮层已并入 bottomBar 的单容器 SelectionActionGrid。
            SelectionSetTimeConfirmDialog(
                visible = showSetTimeConfirm,
                viewModel = viewModel,
                orderedImages = images,
                onDismiss = {
                    showSetTimeConfirm = false
                    moreExpanded = false
                }
            )

            // 拖拽快滚胶囊（占满内容区做命中区，实际可拖的只有右侧胶囊）
            if (images.isNotEmpty() && !isLoading) {
                val cols = gridColumnCount.coerceAtLeast(1)
                val totalRows = (images.size + cols - 1) / cols
                val usableWidth = with(LocalDensity.current) {
                    LocalConfiguration.current.screenWidthDp.toFloat().dp.toPx()
                }
                val rowH = (usableWidth - (cols - 1) * spacingPx) / cols + spacingPx
                // **仅 CHROMA 验收构建**：程序化触发胶囊各滚动路径（adb 手势接不住
                // detectDragGestures，无法把「预热是否生效」与「手势丢失」隔离排查）。
                if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
                    com.example.yumoflatimagemanager.ui.performance.ChromaProbe.log("ev=regblock n=${images.size}")
                    com.example.yumoflatimagemanager.ui.performance.CapsuleDebugBus.followToEnd = {
                        capsuleScrollJob.value?.cancel()
                        capsuleScrollJob.value = coroutineScope.launch {
                            // 跟手式逐帧推进到底：与 requestFollow 同节奏（16ms 一拍），
                            // 每帧先 prewarm 再 scrollBy，复用宿主同一路径。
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
                                    (firstIdx + 1)..(targetRow * cols + cols - 1).coerceAtMost(images.size - 1)
                                prewarmRowsBlocking(context, images, cols, targetRow, rowRange = rowRange)
                                lazyGridState.scrollBy(deltaRows * rowH.toFloat())
                                kotlinx.coroutines.delay(16L)
                            }
                            // 末拍收尾：贴底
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
                        if (vis.isNotEmpty()) {
                            val range = com.example.yumoflatimagemanager.ui.components.dragPrepareRange(
                                step = step,
                                rowH = rowH,
                                firstIdx = vis.first().index,
                                lastIdx = vis.last().index,
                                columnCount = cols
                            )
                            if (range != null) {
                                prewarmRowsBlocking(
                                    context, images, cols,
                                    targetRow = 0,
                                    rowRange = range.first.coerceAtLeast(0)..range.last.coerceAtMost(images.size - 1)
                                )
                            }
                        }
                    },
                    // 拖动直跳：scrollToItem 按行 O(1) 落位，大相册远距拖动不再逐帧大位移 scrollBy
                    scrollToFraction = { frac ->
                        capsuleScrollJob.value?.cancel()
                        capsuleScrollJob.value = coroutineScope.launch {
                            val r = (frac * (totalRows - 1)).toInt().coerceIn(0, totalRows - 1)
                            // 落点先知（阻塞版）：瞬跳是"落地即整屏替换"，一屏 40 格在同一帧全部
                            // 进入未加载态——洋红峰值恒为一屏满格就是这么来的。跳之前先把落点屏
                            // 的低清备齐（挂起、到超时上限即放行），落地首帧即真图。
                            prewarmRowsBlocking(context, images, cols, r)
                            lazyGridState.scrollToItem(r * cols)
                        }
                    },
                    // 松手惯性落位：animateScrollToItem 走 Compose 协作区，新触摸会打断它接管（不抢滚动）。
                    // 但远距落位（跨多行）的 animateScrollToItem 会逐帧组合沿途新 item，
                    // 实测 10409 张图的大相册拖到尾部再松手，单帧被占满 548~831ms。
                    // 因此按距离分档：≤6 行保留平滑动画；更远直接 O(1) 瞬跳（视觉上是
                    // 胶囊松手回吸一小段，长距离瞬跳不突兀），主线程不再被沿途组合卡死。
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
                    labelForRow = dragThumbLabel,
                    modifier = Modifier.fillMaxSize(),
                    rowHeightPx = rowH,
                    // 胶囊初始位置对齐网格首行（含顶部占位）
                    topInsetDp = topContentPadding,
                    // 用户设置「滚动条常驻」：打开后胶囊不淡出，随时可拖
                    persistent = viewModel.persistentScrollThumb
                )
            }
        }
    }
}

/**
 * 在网格中根据触摸位置查找对应的图片索引
 */
private fun findItemAtPosition(
    position: Offset,
    spanCount: Int,
    images: List<ImageItem>,
    spacing: Float,
    topBarHeight: Float,
    gridState: LazyGridState
): Int? {
    val layoutInfo = gridState.layoutInfo
    val adjustedY = position.y - topBarHeight
    val visibleItems = layoutInfo.visibleItemsInfo
    if (visibleItems.isEmpty()) return null

    val tolerance = spacing * 2f

    for (itemInfo in visibleItems) {
        val itemLeft = itemInfo.offset.x.toFloat()
        val itemTop = itemInfo.offset.y.toFloat()
        val itemRight = itemLeft + itemInfo.size.width
        val itemBottom = itemTop + itemInfo.size.height
        if (position.x >= itemLeft && position.x <= itemRight &&
            adjustedY >= itemTop && adjustedY <= itemBottom
        ) {
            return itemInfo.index
        }
    }

    val nearestItem = visibleItems.minByOrNull { itemInfo ->
        val itemCenterX = itemInfo.offset.x + itemInfo.size.width / 2f
        val itemCenterY = itemInfo.offset.y + itemInfo.size.height / 2f
        val dx = position.x - itemCenterX
        val dy = adjustedY - itemCenterY
        kotlin.math.sqrt(dx * dx * 0.5f + dy * dy * 1.5f)
    }

    if (nearestItem != null) {
        val itemCenterX = nearestItem.offset.x + nearestItem.size.width / 2f
        val itemCenterY = nearestItem.offset.y + nearestItem.size.height / 2f
        val dx = kotlin.math.abs(position.x - itemCenterX)
        val dy = kotlin.math.abs(adjustedY - itemCenterY)
        val maxDistance = kotlin.math.max(nearestItem.size.width, nearestItem.size.height) * 1.5f
        if (dx <= maxDistance && dy <= maxDistance) {
            return nearestItem.index
        }
    }
    return null
}
