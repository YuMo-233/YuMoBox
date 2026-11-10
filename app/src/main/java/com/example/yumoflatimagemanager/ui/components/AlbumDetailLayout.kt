package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import android.app.Activity
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.ui.screens.AlbumDetailScreen
import com.example.yumoflatimagemanager.ui.components.PhotoViewerActivity
import com.example.yumoflatimagemanager.ui.drawer.DrawerController

/**
 * 相册详情页布局组件
 */
@Composable
fun AlbumDetailLayout(
    viewModel: MainViewModel,
    isAlbumDetailNearTop: Boolean,
    drawerController: DrawerController
) {
    // 获取当前Activity实例
    val activity = LocalContext.current as? Activity ?: return
    
    // 收集过滤后的图片 StateFlow
    val filteredImages by viewModel.filteredImagesFlow.collectAsState()
    val isFiltering by viewModel.isFiltering.collectAsState()
    // 疑似云图（阶段二 T6）：大小与标签候选相符但无法确认归属的云图
    val suspectedCloud by viewModel.suspectedCloudImages.collectAsState()
    
    // 判断是否有激活的过滤器
    val hasActiveFilters = viewModel.tagViewModel.activeTagFilterIds.isNotEmpty() || viewModel.tagViewModel.excludedTagIds.isNotEmpty()
    
    // 判断相册是否为空
    val isAlbumEmpty = viewModel.images.isEmpty()
    
    // 判断是否需要显示过滤空提示
    val showFilterEmptyHint = hasActiveFilters && filteredImages.isEmpty() && viewModel.images.isNotEmpty()
    
    // 根据过滤状态决定显示哪些图片
    val displayImages = if (hasActiveFilters) {
        if (filteredImages.isEmpty()) {
            viewModel.images  // 过滤结果为空时传递原始图片，用于显示提示 + 原始图片
        } else {
            filteredImages  // 过滤有结果时传递过滤后的图片
        }
    } else {
        viewModel.images  // 无过滤器时使用原始图片
    }
    
    // 使用Box容器嵌套AlbumDetailScreen和渐变背景层
    Box(modifier = Modifier.fillMaxSize()) {
        // 相册详情屏幕
        if (viewModel.selectedAlbum != null) {
                AlbumDetailScreen(
                viewModel = viewModel,
                images = displayImages,
                isAlbumEmpty = isAlbumEmpty,
                showFilterEmptyHint = showFilterEmptyHint,
                onClearTagFilters = {
                    // 触发标签抽屉的清除逻辑
                    val hasSelectedTags = viewModel.tagViewModel.activeTagFilterIds.isNotEmpty() || viewModel.tagViewModel.excludedTagIds.isNotEmpty()
                    if (hasSelectedTags) {
                        viewModel.clearTagFilters()
                    } else {
                        viewModel.tagViewModel.clearAllTagFilters()
                    }
                },
                onImageClick = { image ->
                    // 在非选择模式下，使用 PhotoViewerActivity 查看图片
                    if (!viewModel.isSelectionMode) {
                        val allImages = displayImages
                        val position = allImages.indexOf(image)
                        if (position >= 0) {
                            if (image.isCloudOnly && image.isVideo) {
                                // 云视频：取直链在线边下边播
                                viewModel.openCloudVideo(image) { streamUri ->
                                    if (streamUri != null) {
                                        val uris = allImages.map { item ->
                                            when {
                                                item.id == image.id -> streamUri
                                                item.isCloudOnly -> viewModel.cachedCloudThumbUri(item) ?: item.uri
                                                else -> item.uri
                                            }
                                        }
                                        PhotoViewerActivity.cloudOriginalResolver = null
                                        PhotoViewerActivity.start(activity, uris, position)
                                    } else {
                                        android.widget.Toast.makeText(
                                            activity, "云端视频加载失败（可能是网络或直链过期）",
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                }
                            } else if (image.isCloudOnly) {
                                // 云图（未下载）：先取大档缩略图到缓存，再以本地 uri 打开查看器。
                                // 列表内其它云图用其已缓存的缩略图（主页显示时已缓存网格档）替换，
                                // 没有缓存的保留合成 uri（滑到时留空，不崩）。
                                viewModel.openCloudImage(image, onThumb = { localUri ->
                                    if (localUri != null) {
                                        val uris = allImages.map { item ->
                                            when {
                                                item.id == image.id -> localUri
                                                item.isCloudOnly ->
                                                    viewModel.cachedCloudThumbUri(item) ?: item.uri
                                                else -> item.uri
                                            }
                                        }
                                        // 放大超档时拉原图（两档）：注入原图解析器
                                        PhotoViewerActivity.cloudOriginalResolver =
                                            { uri -> viewModel.resolveCloudOriginal(uri) }
                                        PhotoViewerActivity.start(activity, uris, position)
                                    }
                                })
                            } else {
                                val uris = allImages.map { item ->
                                    if (item.isCloudOnly) viewModel.cachedCloudThumbUri(item) ?: item.uri
                                    else item.uri
                                }
                                PhotoViewerActivity.start(activity, uris, position)
                            }
                        }
                    } else {
                        viewModel.onImageClick(image)
                    }
                },
                onImageLongClick = { image -> viewModel.onImageLongClick(image) },
                onImageDragSelect = { range -> viewModel.onImageDragSelect(range) },
                isSelectionMode = viewModel.isSelectionMode,
                selectedImages = viewModel.selectedImages,
                drawerController = drawerController,
                onScrollPositionChange = { viewModel.updateScrollPosition(it) }
            )
        }
        
        // 疑似云图提示（阶段二 T6）：列表顶部一行，告知有多少云图无法确认归属，可下载后确认。
        if (hasActiveFilters && suspectedCloud.isNotEmpty()) {
            androidx.compose.material3.Surface(
                modifier = Modifier
                    .align(androidx.compose.ui.Alignment.TopCenter)
                    .padding(top = 8.dp, start = 12.dp, end = 12.dp),
                color = androidx.compose.material3.MaterialTheme.colorScheme.secondaryContainer,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp)
            ) {
                androidx.compose.foundation.layout.Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    androidx.compose.material3.Text(
                        text = "疑似 ${suspectedCloud.size} 张云图（大小相符但无法确认，下载后可确认）",
                        style = androidx.compose.material3.MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        // 添加调试日志，跟踪isAlbumDetailNearTop状态
        LaunchedEffect(isAlbumDetailNearTop) {
            println("渐变层调试 - isAlbumDetailNearTop: $isAlbumDetailNearTop, 渐变层应显示: ${!isAlbumDetailNearTop}")
        }
        
        // 首次加载标志位
        val isFirstLoad = remember { mutableStateOf(true) }
        
        // 使用新的渐变标题组件替换原有的渐变背景层
        // 注意：这里不再需要单独的渐变层，因为 AlbumDetailTopAppBar 已经处理了颜色变化
        // 如果需要在内容区域添加渐变效果，可以在 AlbumDetailScreen 内部处理
        AnimatedVisibility(
            visible = !isAlbumDetailNearTop, // 当不在顶部时显示渐变层
            enter = if (isFirstLoad.value) {
                // 首次加载时，不使用动画
                fadeIn(animationSpec = tween(durationMillis = 0))
            } else {
                // 后续状态变化时，使用动画
                fadeIn(animationSpec = tween(durationMillis = 300))
            },
            exit = fadeOut(animationSpec = tween(durationMillis = 300)),
            modifier = Modifier
        ) {
            // 动画完成后，标记为非首次加载
            LaunchedEffect(Unit) {
                isFirstLoad.value = false
            }
            
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.6f),  // 降低透明度使渐变更明显
                                Color.Transparent
                            ),
                            startY = 0f,
                            endY = 800f  // 增加渐变范围
                        )
                    )
            ) {}
        }
    }
}