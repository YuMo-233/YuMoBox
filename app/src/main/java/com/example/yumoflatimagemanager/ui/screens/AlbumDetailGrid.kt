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
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.ui.components.SimplifiedImageCard
import com.example.yumoflatimagemanager.ui.components.gridReleaseStaggerMs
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
import coil.request.ImageRequest
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.runtime.snapshotFlow
import com.example.yumoflatimagemanager.media.SimpleImageEngine
import com.example.yumoflatimagemanager.media.ThumbnailCache
import com.example.yumoflatimagemanager.ui.performance.ScrollLoadMode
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
    tagFlashGreen: Set<String> = emptySet(), // 绿闪（新增）
    tagFlashRed: Set<String> = emptySet() // 红闪（已存在重复）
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
        spanCount = gridColumnCount
    )

    // 进页/静止预加载（ADR 0001）：可视区上下各 2 屏小图批量生成 + 静止时预取清晰图，
    // 让"正在滚向/滚回的地方"提前就绪——进页首屏秒出、回滚不闪白、快速甩动即时可用
    AlbumGridPreloader(
        gridState = lazyGridState,
        images = images,
        columnCount = gridColumnCount,
        loadMode = scrollLoadMode,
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
                contentPadding = PaddingValues(top = 120.dp, bottom = extraBottomScroll),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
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
                                    position
                                )
                            }
                        }
                    },
                    showMovedBadge = movedImageNames.contains(image.name),
                    flashColor = when {
                        tagFlashGreen.contains(image.uri.toString()) -> Color(0xFF4CAF50)
                        tagFlashRed.contains(image.uri.toString()) -> Color(0xFFF44336)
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
        contentPadding = PaddingValues(top = 120.dp, bottom = extraBottomScroll),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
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
                                position
                            )
                        }
                    }
                },
                showMovedBadge = movedImageNames.contains(image.name),
                flashColor = when {
                    tagFlashGreen.contains(image.uri.toString()) -> Color(0xFF4CAF50)
                    tagFlashRed.contains(image.uri.toString()) -> Color(0xFFF44336)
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
 * 网格预加载器（ADR 0001）：两层预加载，进页 + 滚动期间持续生效。
 *
 * 1) 缩略图 ensure：可视 index 向上下各扩展 2 屏批量生成小图（受限并发+防重入），
 *    首屏进入时当前屏秒出；滚动到新区域时新的可视范围会继续补。已存在的直接跳过。
 * 2) 清晰图预取：滚动档位回落到 [ScrollLoadMode.LOAD]（停稳/静止，复用 ScrollPerformanceManager
 *    的顶门）时，把可视区上下各 2 屏的清晰图用 Coil WRITE_ONLY 预取进缓存——只写缓存不触发
 *    UI 回调，滚到那里时内存命中直接出图，滚回来不闪白。预取本身不丢滚动，因为 Coil 并发
 *    受限且 preload 请求与格子加载共用同一套缓存 key（同 uri+size）。
 */
@Composable
private fun AlbumGridPreloader(
    gridState: LazyGridState,
    images: List<ImageItem>,
    columnCount: Int,
    loadMode: ScrollLoadMode,
    context: Context
) {
    // ---- 1) 缩略图批量 ensure：可视区变化时，把可视 + 上下各 2 屏的小图补进缓存 ----
    LaunchedEffect(gridState, images, columnCount) {
        snapshotFlow {
            gridState.layoutInfo.visibleItemsInfo.firstOrNull()?.index ?: 0
        }.collect { firstIndex ->
            val visible = gridState.layoutInfo.visibleItemsInfo
            val lastIndex = visible.lastOrNull()?.index ?: firstIndex
            val visibleCount = (lastIndex - firstIndex + 1).coerceAtLeast(columnCount * 4)
            val start = (firstIndex - visibleCount * 2).coerceAtLeast(0)
            val end = (lastIndex + visibleCount * 2).coerceAtMost(images.size)
            if (end > start) {
                val items = (start until end).mapNotNull { idx ->
                    images.getOrNull(idx)?.let { it.uri.toString() to it.isVideo }
                }
                ThumbnailCache.ensure(context, items)
            }
        }
    }

    // ---- 2) 清晰图预取：档位回落到 LOAD（停稳/慢速）时取上下 2 屏，WRITE_ONLY 写缓存 ----
    LaunchedEffect(loadMode) {
        if (loadMode != ScrollLoadMode.LOAD) return@LaunchedEffect
        val visible = gridState.layoutInfo.visibleItemsInfo
        val firstIndex = visible.firstOrNull()?.index ?: 0
        val lastIndex = visible.lastOrNull()?.index ?: firstIndex
        val visibleCount = (lastIndex - firstIndex + 1).coerceAtLeast(columnCount * 4)
        val start = (firstIndex - visibleCount * 2).coerceAtLeast(0)
        val end = (lastIndex + visibleCount * 2).coerceAtMost(images.size)
        val size = SimpleImageEngine.getGridImageSize(columnCount)
        for (idx in start until end) {
            val image = images.getOrNull(idx) ?: continue
            if (image.isVideo) continue // 视频清晰图 decode 重，不预取（缩略图已由 ThumbnailCache 覆盖）
            val request = ImageRequest.Builder(context)
                .data(image.uri)
                .size(size)
                // 与格子加载一致的采样方式，保证缓存 key 命中同一份
                .precision(coil.size.Precision.INEXACT)
                // 只写缓存不回调 UI：预取不干扰可见格子的加载/显示
                .memoryCachePolicy(CachePolicy.WRITE_ONLY)
                .diskCachePolicy(CachePolicy.ENABLED)
                .build()
            context.imageLoader.enqueue(request)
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
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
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