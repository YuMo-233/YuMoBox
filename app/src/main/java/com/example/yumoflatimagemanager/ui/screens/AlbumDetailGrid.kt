package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material3.*
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.ui.theme.StatusColors
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.ui.components.SimplifiedImageCard
import com.example.yumoflatimagemanager.ui.components.gridReleaseStaggerMs
import com.example.yumoflatimagemanager.ui.components.preloadLowResThumbnail
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import com.example.yumoflatimagemanager.ui.selection.*
import com.example.yumoflatimagemanager.ui.selection.detectSlideSelection
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.ExperimentalFoundationApi
import android.app.Activity
import android.content.Context
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.Disposable
import coil.request.ImageRequest
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.example.yumoflatimagemanager.media.SimpleImageEngine
import com.example.yumoflatimagemanager.ui.performance.ScrollLoadMode
import com.example.yumoflatimagemanager.ui.performance.rememberTruncatingFlingBehavior
import com.example.yumoflatimagemanager.ui.performance.ScrollPerformanceManager
import kotlinx.coroutines.delay

/**
 * 相册详情网格组件
 * 负责显示图片网格和处理交互事件
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AlbumDetailGrid(
    images: List<ImageItem>,
    selectionManager: SelectionManagerFacade,
    lazyGridState: LazyGridState,
    gridColumnCount: Int,
    /**
     * 外部持有的滚动档位状态（由宿主 Screen 创建，供预取策略与格子门控共用同一份）。
     * 为空时本组件自建（保持其他调用方行为不变）。
     */
    externalScrollModeState: MutableState<ScrollLoadMode>? = null,
    spacingPx: Float,
    topBarHeightPx: Float,
    onImageClick: (ImageItem) -> Unit,
    onImageLongClick: (ImageItem) -> Unit,
    onImageDragSelect: (List<ImageItem>) -> Unit,
    isAlbumEmpty: Boolean = false,
    showFilterEmptyHint: Boolean = false,
    onClearTagFilters: () -> Unit = {},
    onShowResetConfirmation: () -> Unit = {}, // 显示重置确认对话框回调
    movedImageNames: Set<String> = emptySet(), // 已移动图片的文件名集合
    movingInPlaceImageIds: Set<String> = emptySet(), // 原地移动中的图片 id（显示旋转圈）
    tagFlashGreen: Set<String> = emptySet(), // 绿闪（新增）
    tagFlashRed: Set<String> = emptySet(), // 红闪（已存在重复）
    cloudBadgeProvider: (ImageItem) -> com.example.yumoflatimagemanager.ui.components.MediaCloudBadge? = { null },
    // 当前相册排序类型：打开大图查看器时传下去，供信息面板"时间"行跟随排序口径显示
    sortType: com.example.yumoflatimagemanager.data.SortType? = null
) {
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    val density = LocalDensity.current.density

    // 底部额外滚动空间 ≈ 一行网格高度，使滚动到最下面还能再滚一行
    val screenWidthDp = LocalConfiguration.current.screenWidthDp.toFloat()
    val extraBottomScroll = remember(gridColumnCount, screenWidthDp) {
        val spacingDp = 2f
        val cellWidthDp = (screenWidthDp - (gridColumnCount - 1) * spacingDp) / gridColumnCount
        // 一行高度 = 单元格(正方形) + 垂直间距
        (cellWidthDp + spacingDp).coerceAtLeast(80f).dp
    }

    
    // 滑动选择处理器（参考 PictureSelector 的实现）
    val slideSelectionHandler = remember(selectionManager, lazyGridState, context) {
        SlideSelectionHandler(
            selectionManager = selectionManager,
            gridState = lazyGridState,
            context = context,
            onSelectionChange = { onImageDragSelect(selectionManager.selectedImages) }
        )
    }
    // 当网格数据(images)因过滤/标签变化而更新时，终止当前拖动选择，避免使用过期索引
    LaunchedEffect(images) {
        if (slideSelectionHandler.isActive) {
            slideSelectionHandler.end()
        }
    }
    
    // 滚动加载档位检测：停稳/慢速 LOAD 正常加载、稍快 DEFERRED 驻留后才加载、极快 HOLD 不加载
    val scrollLoadMode by ScrollPerformanceManager.rememberScrollLoadMode(
        lazyGridState = lazyGridState,
        spanCount = gridColumnCount,
        modeState = externalScrollModeState
    )

    if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
        // 色度验收：注册详情网格（后注册者覆盖，探针始终跟随前台页面）。
        com.example.yumoflatimagemanager.ui.performance.ChromaProbe.registerGrid(
            lazyGridState,
            gridColumnCount,
        )
    }

    // 【已移除方向预取器】曾在滚动时按方向 enqueue 预取进内存缓存，但 Coil 2.5 的 enqueue 没有请求
    // 优先级：每滚一次发 24 个、快滑数千个，占满解码线程池把可见格子自己的加载饿死 → 永久占位。
    // 结论：在 Coil 2.5 上无法安全做"低优先级预取"，已删除（详见 ADR 0046 的取舍）。
    // 现在靠：格子自加载（DEFERRED 16ms）+ 下面"停稳写磁盘"预取 + 25% 内存缓存。

    // 静止/慢速时用闲置算力把可视区外上下各 1 屏预取进磁盘缓存：滚到/滚回时避免重新全量解码大原图。
    // 先让首屏、不占内存缓存、滚动即取消——详情见 AlbumGridClearImagePreloader 注释。
    AlbumGridClearImagePreloader(
        gridState = lazyGridState,
        images = images,
        columnCount = gridColumnCount,
        loadMode = scrollLoadMode,
        context = context
    )

    // 视口前方一屏的低清缩略图预取：慢速滚动时新行进视口首帧即可画出模糊真图，
    // 不再闪浅色占位块。走系统 loadThumbnail，不占 Coil 解码线程池（与已删除的方向预取本质不同）。
    AlbumGridLowResPreloader(
        gridState = lazyGridState,
        images = images,
        columnCount = gridColumnCount,
        context = context
    )
    
    // 滑动性能优化：使用稳定的key避免重组
    val optimizedImages = remember(images) {
        images // 直接使用原始列表，避免不必要的副本创建
    }
    
    // 参考PictureSelector的进场动画延迟策略，避免与数据加载冲突
    var shouldShowContent by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        // 延迟显示内容，避免进场动画与数据加载冲突
        delay(50L) // 参考PictureSelector的延迟策略
        shouldShowContent = true
    }
    
    // 调试日志：检查点击事件处理状态
    LaunchedEffect(Unit) {
        println("AlbumDetailGrid初始化 - 使用新的滑动选择系统")
    }
    
    // 使用自定义的嵌套滚动连接来处理滚动冲突
    val nestedScrollConnection = remember {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPreScroll(available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                // 选择模式下允许滚动，不阻止页面滚动
                return androidx.compose.ui.geometry.Offset.Zero // 不消费，允许正常滚动
            }
            
            override fun onPostScroll(consumed: androidx.compose.ui.geometry.Offset, available: androidx.compose.ui.geometry.Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): androidx.compose.ui.geometry.Offset {
                // 不消费剩余滚动事件
                return androidx.compose.ui.geometry.Offset.Zero
            }
        }
    }
    
    Box(
        modifier = Modifier
            .fillMaxSize()
            // 始终监听滑动选择事件，确保长按后能立即衔接拖拽
            // detectSlideSelection 内部会根据 handler.isActive 判断是否处理
            .pointerInput(images) {
                detectSlideSelection(
                    handler = slideSelectionHandler,
                    images = { optimizedImages },
                    findItemAtPosition = { position: Offset ->
                        findItemAtPosition(
                            position = position,
                            spanCount = gridColumnCount,
                            images = optimizedImages,
                            spacing = spacingPx,
                            topBarHeight = topBarHeightPx,
                            gridState = lazyGridState
                        )
                    },
                    density = density
                )
            }
    ) {
        // 情况 1：相册本身是空的
        if (isAlbumEmpty) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "这里空荡荡的",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "(˘•ω•˘)~",
                        style = MaterialTheme.typography.displaySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        } 
        // 情况 2：相册有图片但过滤为空
        else if (showFilterEmptyHint) {
            LazyVerticalGrid(
                state = lazyGridState,
                columns = GridCells.Fixed(gridColumnCount),
                contentPadding = PaddingValues(top = GridTopContentInset, bottom = extraBottomScroll),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                modifier = Modifier
                    .fillMaxSize()
                    .nestedScroll(nestedScrollConnection)
            ) {
                // 添加提示项作为第一个元素，横跨整行
                item(
                    key = "filter_empty_hint",
                    span = { GridItemSpan(this.maxLineSpan) }
                ) {
                    FilterEmptyHintItem(
                        onClearTagFilters = onClearTagFilters,
                        modifier = Modifier.offset(y = (-40).dp) // 向上偏移 40dp，更接近顶部留空
                    )
                }
                
                // 正常显示所有图片
                itemsIndexed(
                    items = optimizedImages,
                    key = { index, image -> 
                        image.uri.toString()
                    },
                    contentType = { _, image -> 
                        if (image.isVideo) "video" else "image"
                    }
                ) { index, image ->
                SimplifiedImageCard(
                    image = image,
                    onImageClick = {
                        if (selectionManager.isSelectionMode) {
                            selectionManager.selectImage(image)
                            onImageDragSelect(selectionManager.selectedImages)
                        } else {
                            onImageClick(image)
                        }
                    },
                    onImageLongClick = {
                        onImageLongClick(image)
                        slideSelectionHandler.start(index, optimizedImages, triggerHaptic = false)
                    },
                    isSelected = selectionManager.isImageSelected(image),
                    isSelectionMode = selectionManager.isSelectionMode,
                    columnCount = gridColumnCount,
                    loadMode = scrollLoadMode,
                    releaseStaggerMs = gridReleaseStaggerMs(index),
                    onPreviewClick = { previewImage ->
                        val activity = context as? Activity
                        if (activity != null) {
                            val position = optimizedImages.indexOf(previewImage)
                            if (position >= 0) {
                                val uris = optimizedImages.map { it.uri }
                                com.example.yumoflatimagemanager.ui.components.PhotoViewerActivity.start(
                                    activity,
                                    uris,
                                    position,
                                    sortType
                                )
                            }
                        }
                    },
                    showMovedBadge = movedImageNames.contains(image.name),
                    showMovingSpinner = movingInPlaceImageIds.contains(image.id),
                    cloudBadge = cloudBadgeProvider(image),
                    flashColor = when {
                        tagFlashGreen.contains(image.uri.toString()) -> StatusColors.Success
                        tagFlashRed.contains(image.uri.toString()) -> StatusColors.Danger
                        else -> null
                    },
                    modifier = Modifier
                        .animateItem()
                )
            }
        }
    }
    // 情况 3：正常显示
    else {
            LazyVerticalGrid(
        state = lazyGridState,
        columns = GridCells.Fixed(gridColumnCount),
        contentPadding = PaddingValues(top = GridTopContentInset, bottom = extraBottomScroll),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        // 惯性收尾截断：砍掉甩动后"低速爬行"的长尾，
        // 长尾期间画面几乎不动却持续触发组合/解码，是快滑结束后仍掉帧的来源之一。
        flingBehavior = rememberTruncatingFlingBehavior(),
        // 性能优化配置 - 参考 PictureSelector
        userScrollEnabled = true,
        // 减少预加载页数，提高滑动性能
        modifier = Modifier.nestedScroll(nestedScrollConnection)
    ) {
        // 使用 itemsIndexed 优化性能，添加稳定的 key 避免重组
        itemsIndexed(
            items = optimizedImages,
            key = { index, image -> 
                // 使用稳定的key，避免不必要的重组
                image.uri.toString()
            },
            contentType = { _, image -> 
                // 添加 contentType 以优化重组，确保删除后正确更新
                if (image.isVideo) "video" else "image"
            }
        ) { index, image ->
            // 移除不必要的计算，参考PictureSelector的简洁实现
            SimplifiedImageCard(
                image = image,
                onImageClick = {
                    if (selectionManager.isSelectionMode) {
                        selectionManager.selectImage(image)
                        onImageDragSelect(selectionManager.selectedImages)
                    } else {
                        onImageClick(image)
                    }
                },
                onImageLongClick = {
                    // 始终委托给外部逻辑：确保全局选择模式与上端菜单状态一致更新
                    onImageLongClick(image)
                    // 然后在本地启动滑动选择（锚点保护逻辑在 handler 内部处理）
                    slideSelectionHandler.start(index, optimizedImages, triggerHaptic = false)
                },
                isSelected = selectionManager.isImageSelected(image),
                isSelectionMode = selectionManager.isSelectionMode,
                columnCount = gridColumnCount,
                loadMode = scrollLoadMode, // LOAD 正常 / DEFERRED 驻留后加载 / HOLD 极快不加载
                releaseStaggerMs = gridReleaseStaggerMs(index),
                onPreviewClick = { previewImage ->
                    // 多选模式下的预览功能：打开大图查看器
                    val activity = context as? Activity
                    if (activity != null) {
                        // 获取当前图片在列表中的位置
                        val position = optimizedImages.indexOf(previewImage)
                        if (position >= 0) {
                            // 转换为 Uri 列表
                            val uris = optimizedImages.map { it.uri }
                            // 启动图片查看器
                            com.example.yumoflatimagemanager.ui.components.PhotoViewerActivity.start(
                                activity,
                                uris,
                                position,
                                sortType
                            )
                        }
                    }
                },
                showMovedBadge = movedImageNames.contains(image.name),
                showMovingSpinner = movingInPlaceImageIds.contains(image.id),
                cloudBadge = cloudBadgeProvider(image),
                flashColor = when {
                    tagFlashGreen.contains(image.uri.toString()) -> StatusColors.Success
                    tagFlashRed.contains(image.uri.toString()) -> StatusColors.Danger
                    else -> null
                },
                modifier = Modifier
                    .animateItem()
            )
            }
        }
        
        }
    }
}

/**
 * 在指定位置查找对应的网格项
 * 改进：增加容错，支持边界外的触摸点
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
    
    // 扩大容差，特别是对于边界情况
    val tolerance = spacing * 2f
    
    // 1. 首先尝试精确匹配
    for (itemInfo in visibleItems) {
        val itemLeft = itemInfo.offset.x.toFloat()
        val itemTop = itemInfo.offset.y.toFloat()
        val itemRight = itemLeft + itemInfo.size.width
        val itemBottom = itemTop + itemInfo.size.height
        
        if (position.x >= itemLeft && position.x <= itemRight && 
            adjustedY >= itemTop && adjustedY <= itemBottom) {
            return itemInfo.index
        }
    }
    
    // 2. 如果未精确匹配，使用最近邻算法（带容差）
    val nearestItem = visibleItems.minByOrNull { itemInfo ->
        val itemCenterX = itemInfo.offset.x + itemInfo.size.width / 2f
        val itemCenterY = itemInfo.offset.y + itemInfo.size.height / 2f
        
        val dx = position.x - itemCenterX
        val dy = adjustedY - itemCenterY
        
        // 计算加权距离（水平方向权重更高，改善水平滑动）
        val weightedDistance = kotlin.math.sqrt(dx * dx * 0.5f + dy * dy * 1.5f)
        weightedDistance
    }
    
    // 3. 检查最近的项目是否在合理范围内
    if (nearestItem != null) {
        val itemCenterX = nearestItem.offset.x + nearestItem.size.width / 2f
        val itemCenterY = nearestItem.offset.y + nearestItem.size.height / 2f
        val dx = kotlin.math.abs(position.x - itemCenterX)
        val dy = kotlin.math.abs(adjustedY - itemCenterY)
        
        // 如果距离在合理范围内（一个半单元格的距离），则返回
        val maxDistance = kotlin.math.max(nearestItem.size.width, nearestItem.size.height) * 1.5f
        if (dx <= maxDistance && dy <= maxDistance) {
            return nearestItem.index
        }
    }
    
    // 4. 如果还是找不到，根据位置估算（容错处理）
    return estimateItemIndex(position, adjustedY, spanCount, visibleItems, images)
}

/**
 * 根据位置估算项目索引（容错处理）
 */
private fun estimateItemIndex(
    position: Offset,
    adjustedY: Float,
    spanCount: Int,
    visibleItems: List<androidx.compose.foundation.lazy.grid.LazyGridItemInfo>,
    images: List<ImageItem>
): Int? {
    if (visibleItems.isEmpty()) return null
    
    // 找到最靠近的行
    val rowToItems = visibleItems.groupBy { it.index / spanCount }
    val rows = rowToItems.keys.sorted()
    
    val targetRow = when {
        adjustedY < (rowToItems[rows.first()]?.first()?.offset?.y ?: return null) -> rows.first()
        adjustedY > (rowToItems[rows.last()]?.last()?.let { it.offset.y + it.size.height } ?: return null) -> rows.last()
        else -> rows.minByOrNull { row ->
            val rowItems = rowToItems[row] ?: return@minByOrNull Float.MAX_VALUE
            val rowTop = rowItems.minOf { it.offset.y }
            val rowBottom = rowItems.maxOf { it.offset.y + it.size.height }
            val rowCenter = (rowTop + rowBottom) / 2f
            kotlin.math.abs(adjustedY - rowCenter)
        } ?: return null
    }
    
    // 在该行中找到最靠近的列
    val rowItems = rowToItems[targetRow]?.sortedBy { it.offset.x } ?: return null
    val targetItem = when {
        position.x < rowItems.first().offset.x -> rowItems.first()
        position.x > rowItems.last().let { it.offset.x + it.size.width } -> rowItems.last()
        else -> rowItems.minByOrNull { info ->
            val centerX = info.offset.x + info.size.width / 2f
            kotlin.math.abs(position.x - centerX)
        } ?: rowItems.first()
    }
    
    val idx = targetItem.index
    return if (idx in 0 until images.size) idx else null
}

/**
 * 优化的空间索引查找函数
 */
private fun findItemAtPositionOptimized(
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
    
    // 使用空间索引优化查找
    val spatialIndex = mutableMapOf<Int, MutableList<LazyGridItemInfo>>()
    visibleItems.forEach { itemInfo ->
        val row = itemInfo.index / spanCount
        spatialIndex.getOrPut(row) { mutableListOf() }.add(itemInfo)
    }
    
    // 快速查找：先按行过滤，再按列过滤
    val targetRow = findTargetRow(spatialIndex, adjustedY)
    val rowItems = spatialIndex[targetRow] ?: return null
    
    // 在该行中查找最近的列
    return findNearestColumn(rowItems, position.x)
}

/**
 * 查找目标行
 */
private fun findTargetRow(
    spatialIndex: Map<Int, MutableList<LazyGridItemInfo>>,
    adjustedY: Float
): Int {
    val rows = spatialIndex.keys.sorted()
    if (rows.isEmpty()) return 0
    
    val firstRow = rows.first()
    val lastRow = rows.last()
    
    // 获取边界信息
    val firstRowTop = spatialIndex[firstRow]?.minOf { it.offset.y } ?: return 0
    val lastRowBottom = spatialIndex[lastRow]?.maxOf { it.offset.y + it.size.height } ?: return 0
    
    return when {
        adjustedY < firstRowTop -> firstRow
        adjustedY > lastRowBottom -> lastRow
        else -> {
            // 二分查找最近的行
            rows.minByOrNull { row ->
                val rowItems = spatialIndex[row] ?: return@minByOrNull Float.MAX_VALUE
                val top = rowItems.minOf { it.offset.y }
                val bottom = rowItems.maxOf { it.offset.y + it.size.height }
                val center = (top + bottom) / 2f
                kotlin.math.abs(adjustedY - center)
            } ?: firstRow
        }
    }
}

/**
 * 查找最近的列
 */
private fun findNearestColumn(
    rowItems: List<LazyGridItemInfo>,
    x: Float
): Int {
    return rowItems.minByOrNull { itemInfo ->
        val centerX = itemInfo.offset.x + itemInfo.size.width / 2f
        kotlin.math.abs(x - centerX)
    }?.index ?: 0
}

/**
 * 静止/慢速清晰图预取器
 *
 * 为什么存在：详情网格靠 [ScrollPerformanceManager] 的档位门控格子加载——静止(LOAD)时才发起，
 * 快速甩动(HOLD)不发请求只显示已加载图。这样快滚穿越到新区时，格子要等档位回落后才逐格解码，
 * 停下来瞬间会有"大片区域慢慢出图"的等待感。
 *
 * 这里补一层预取：档位回落到 [ScrollLoadMode.LOAD]（停稳/慢速，由档位检测器保证）时，等首屏格子把
 * 可视区解码发起后（延迟让路），把可视区外上下各 1 屏的图片用 Coil 预取解码进**磁盘**缓存——滚到
 * 那里时磁盘命中直接解码显示，避免对超大原图重新全量采样。
 *
 * 与格子加载的关系：请求参数（uri + size + Precision.INEXACT）与 PixelArtAsyncImage 完全一致，
 * 缓存 key 相同 → 预取结果就是格子后续要用的同一份，不产生双份解码。
 *
 * 三个避免干扰的设计（吸取教训，见 project_rules 2026-09-11）：
 * 1. 预取不写内存缓存（memoryCachePolicy DISABLED）：预取量再小也不驱逐当前屏格子/相册封面的常驻
 *    位图——否则退出相册回列表时封面全被 LRU 逐出、长时间白屏。
 * 2. 延迟启动 + 范围只扩 1 屏：进入相册先让首屏；只有"停稳且首屏已在加载"后才用闲置带宽铺磁盘。
 * 3. 滚动/离开即取消：档位一变(用户又开始滚/退出页面)立刻 dispose 在途预取，不在后台继续轰炸解码队列。
 *
 * 边界：仅 [ScrollLoadMode.LOAD] 触发（档位去抖已由 [ScrollPerformanceManager] 处理）；视频不预取；
 * 列表越界由 coerce 收口；空屏/无可视 item 直接跳过。
 */
private const val PREFETCH_SETTLE_DELAY_MS = 600L // 停稳后先让首屏格子发起解码，再开始预取

// 预取最低源文件大小：≥1MB 的照片才预解成磁盘缩略图（此前是 ≥5MB，只覆盖超大图）。
// 普通小图 decode 本来就快，但停稳时预取成磁盘缓存对滚入仍有益；提升过多会放大磁盘 I/O。
private const val PREFETCH_MIN_BYTES = 1L * 1024 * 1024

/**
 * 网格顶部留白：**内容偏移，不是间距档位**。
 * 顶部导航/标题是叠加在网格上的，格子需要让出这块高度才不会被挡住。
 * 它随顶部栏高度变化，不在 4dp 间距体系内。
 */
private val GridTopContentInset = 120.dp

@Composable
private fun AlbumGridClearImagePreloader(
    gridState: LazyGridState,
    images: List<ImageItem>,
    columnCount: Int,
    loadMode: ScrollLoadMode,
    context: Context
) {
    val scope = rememberCoroutineScope()
    // 存当前在途预取请求，供档位变化/离开时统一取消
    val activeDisposables = remember { mutableListOf<Disposable>() }

    DisposableEffect(loadMode) {
        var prefetchJob: kotlinx.coroutines.Job? = null
        if (loadMode == ScrollLoadMode.LOAD) {
            prefetchJob = scope.launch {
                // 静止但先让首屏：延迟一段，等格子把可视区解码任务发出去，避免预取抢占首屏资源
                delay(PREFETCH_SETTLE_DELAY_MS)

                val visible = gridState.layoutInfo.visibleItemsInfo
                val firstIndex = visible.firstOrNull()?.index ?: return@launch
                val lastIndex = visible.lastOrNull()?.index ?: return@launch
                // 一屏 ≈ 可视 item 数；只预取可视区外上下各 1 屏（可视区由格子自己加载，不重复预取）
                val visibleCount = (lastIndex - firstIndex + 1).coerceAtLeast(columnCount * 4)
                val start = (firstIndex - visibleCount).coerceAtLeast(0)
                val end = (lastIndex + visibleCount).coerceAtMost(images.size)
                val size = SimpleImageEngine.getGridImageSize(columnCount)

                for (idx in start until end) {
                    val image = images.getOrNull(idx) ?: continue
                    if (image.isVideo) continue // 视频缩略图解码独立且较重，不在此预取
                    // 预取阈值：从「仅≥5MB 大图」放宽到「≥1MB」，让多数照片在停稳时被预解成磁盘缩略图，
                    // 滚入时磁盘直接命中 → 减少滚动出图空白。仍只写磁盘、不占内存缓存（见下方策略）。
                    // 若真机出现滚动 jank（磁盘 I/O 竞争），把阈值调回 GRID_DISK_CACHE_LARGE_IMAGE_BYTES。
                    if (image.size < PREFETCH_MIN_BYTES) continue
                    val request = ImageRequest.Builder(context)
                        .data(image.uri)
                        .size(size)
                        // 与格子加载一致的采样方式，保证缓存 key 命中同一份
                        .precision(coil.size.Precision.INEXACT)
                        // 预取只写磁盘、不占内存缓存：不驱逐当前屏/封面位图（详见上方注释）
                        .memoryCachePolicy(CachePolicy.DISABLED)
                        .diskCachePolicy(CachePolicy.WRITE_ONLY)
                        .build()
                    activeDisposables += context.imageLoader.enqueue(request)
                }
            }
        }
        onDispose {
            // 档位变化（又开始滚动/离开页面）：取消未完成的延迟与在途预取，不给解码队列留尾巴
            prefetchJob?.cancel()
            activeDisposables.forEach { it.dispose() }
            activeDisposables.clear()
        }
    }
}

/**
 * **低清缩略图预取器**——慢速滚动"滚入即出图"的关键一环。
 *
 * 解决什么问题：新一行滚进视口时，清晰图（Coil 解码）与低清图（loadThumbnail）都是异步的，
 * 首帧两者皆空 → 画 [com.example.yumoflatimagemanager.ui.components.MediaPlaceholder] 浅色块，
 * 即用户感受到的"白一下"。本预取器在可视区前方约 1 屏提前把低清缩略图读进同步缓存，
 * 滚入瞬间首帧即可画出模糊真图，随后清晰图淡入（验收允许的"模糊→清晰"）。
 *
 * 为什么不会重演"方向预取堵队列"（见上方 AlbumGridClearImagePreloader 旁的历史注释）：
 * 低清走系统 ContentResolver.loadThumbnail，**完全不占 Coil 的解码线程池**，
 * 因此不会像 Coil.enqueue（无请求优先级）那样占满线程把可见格子的加载饿死。
 *
 * 用量控制：只预取可视区前后各约 1 屏、顺序执行、索引一变即取消（collectLatest），
 * 因此在快速甩动时每个窗口只会做极少几次读取，不会堆积。
 */
@Composable
private fun AlbumGridLowResPreloader(
    gridState: LazyGridState,
    images: List<ImageItem>,
    columnCount: Int,
    context: Context
) {
    // 与格子加载用同一目标尺寸，保证同步缓存 key 一致（key = "$model|$targetSize"）
    val targetSize = remember(columnCount) { SimpleImageEngine.getGridImageSize(columnCount) }

    // **长期驻留的预取循环**（而非"窗口一变就重启"）。
    //
    // 旧实现把 `visibleRange` 当 LaunchedEffect 的 key：甩动时可视区每帧都在变，
    // effect 每帧都被取消重启，循环一次都跑不完 —— 预取等于没有，甩动中新格子
    // 只能画占位色。改成单条常驻协程逐帧采样可视区，按**滚动方向**把窗口放在
    // 前方（相邻粗层准备），顺序读取，天然不会堆积。
    LaunchedEffect(gridState, images, targetSize) {
        withContext(Dispatchers.IO) {
            var prevFirst = -1
            while (currentCoroutineContext().isActive) {
                val info = gridState.layoutInfo.visibleItemsInfo
                if (info.isNotEmpty()) {
                    val first = info.first().index
                    val last = info.last().index
                    // 方向：首索引变大 = 向下滚。首次采样（-1）按向下处理。
                    val down = prevFirst < 0 || first >= prevFirst
                    prevFirst = first
                    // 前方 2 屏（约 4 行），后方 1 屏：前方多留是因为甩动时窗口主要在往
                    // 前滚；后方留一屏保证"回摇"也不闪。可视区自身交给格子。
                    val aheadRows = 4
                    val behindRows = 2
                    val aheadStart = if (down) last + 1 else first - columnCount * aheadRows
                    val aheadEnd = if (down) last + columnCount * aheadRows else first - 1
                    val behindStart = if (down) first - columnCount * behindRows else last + 1
                    val behindEnd = if (down) first - 1 else last + columnCount * behindRows
                    for ((s, e) in listOf(aheadStart to aheadEnd, behindStart to behindEnd)) {
                        for (idx in s..e) {
                            if (!currentCoroutineContext().isActive) return@withContext
                            if (idx in first..last) continue // 可视区交给格子自己
                            val image = images.getOrNull(idx) ?: continue
                            if (image.isVideo) continue // 视频缩略图解码较重，交给格子
                            preloadLowResThumbnail(context, image.uri, targetSize)
                        }
                    }
                }
                // 16ms ≈ 一帧：甩动时能在每帧移动后立刻把窗口推到新位置。
                // 静止时该循环只读 layoutInfo + 查缓存，命中即返回，开销可忽略。
                delay(16)
            }
        }
    }
}

/**
 * 过滤空提示项组件（现代渐变风格）
 */
@Composable
fun FilterEmptyHintItem(
    onClearTagFilters: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        onClick = onClearTagFilters,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // 顶部渐变横线
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0f),
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.8f),
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                                MaterialTheme.colorScheme.primary.copy(alpha = 0f)
                            )
                        )
                    )
            )
            
            // 内容区域
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp, horizontal = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // 主文字（带图标）
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Info,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "标签过滤没有显示内容",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center,
                        maxLines = 1
                    )
                }
                
                // 间距
                Spacer(modifier = Modifier.height(6.dp))
                
                // 副文字（灰色，小一号）
                Text(
                    text = "点击清除标签",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 1
                )
            }
            
            // 底部渐变横线
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0f),
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.8f),
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
                                MaterialTheme.colorScheme.primary.copy(alpha = 0f)
                            )
                        )
                    )
            )
        }
    }
}