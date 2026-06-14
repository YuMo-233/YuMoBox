package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.ui.components.ScrollProgressBar
import com.example.yumoflatimagemanager.ui.components.SelectionBottomBar
import com.example.yumoflatimagemanager.ui.components.PrivacyButtonState
import com.example.yumoflatimagemanager.ui.components.SelectionPageType
import com.example.yumoflatimagemanager.ui.components.SimplifiedImageCard
import com.example.yumoflatimagemanager.ui.selection.SelectionManagerFacade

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
    privacyButtonState: PrivacyButtonState = PrivacyButtonState.HIDDEN,
    floatingActionButton: @Composable () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val scrollProgress = remember { mutableFloatStateOf(0f) }
    val lazyGridState = rememberLazyGridState()

    LaunchedEffect(lazyGridState.firstVisibleItemIndex, lazyGridState.firstVisibleItemScrollOffset) {
        val newIsNearTop = lazyGridState.firstVisibleItemIndex == 0 &&
                lazyGridState.firstVisibleItemScrollOffset < 100
        onScrollPositionChange(newIsNearTop)
        val totalItems = images.size
        val visibleItems = lazyGridState.layoutInfo.visibleItemsInfo.size
        if (totalItems > 0) {
            scrollProgress.floatValue = (lazyGridState.firstVisibleItemIndex + visibleItems / 2f) / totalItems
        }
    }

    LaunchedEffect(selectionManager.isSelectionMode) {
        onSelectionModeChange(selectionManager.isSelectionMode)
    }

    Scaffold(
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
                SelectionBottomBar(
                    onShare = { viewModel.shareSelectedImages() },
                    onAddTo = { viewModel.showAlbumSelection() },
                    onDelete = { viewModel.deleteSelectedImages() },
                    onTag = { viewModel.showTagSelectionDialog() },
                    onMore = { },
                    privacyButtonState = privacyButtonState,
                    pageType = SelectionPageType.ALBUM_DETAIL,
                    viewModel = viewModel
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
                            CircularProgressIndicator()
                        }
                    } else if (images.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("暂无图片", style = MaterialTheme.typography.bodyLarge)
                        }
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(gridColumnCount),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                            state = lazyGridState,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(start = 3.dp, end = 3.dp, bottom = 3.dp)
                        ) {
                            items(images, key = { it.uri.toString() }) { image ->
                                SimplifiedImageCard(
                                    image = image,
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
                                        }
                                    },
                                    isSelected = selectionManager.selectedImages.contains(image),
                                    isSelectionMode = selectionManager.isSelectionMode,
                                    columnCount = gridColumnCount,
                                    shouldLoadImage = true
                                )
                            }
                        }
                    }
                }
            }

            floatingActionButton()
        }
    }
}
