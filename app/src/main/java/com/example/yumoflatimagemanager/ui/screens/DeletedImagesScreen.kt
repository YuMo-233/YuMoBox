package com.example.yumoflatimagemanager.ui.screens

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImagePainter
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import com.example.yumoflatimagemanager.data.local.DeletedImageEntity
import com.example.yumoflatimagemanager.ui.viewmodel.DeletedImagesViewModel
import java.io.File

@Composable
fun DeletedImagesScreen(
    onBack: () -> Unit,
    viewModel: DeletedImagesViewModel = viewModel()
) {
    val deletedImages by viewModel.deletedImages.collectAsState()
    val selectedIds by viewModel.selectedIds.collectAsState()
    val isSelectionMode by viewModel.isSelectionMode.collectAsState()
    val cacheSizeBytes by viewModel.cacheSizeBytes.collectAsState()
    val cacheItemCount by viewModel.cacheItemCount.collectAsState()
    val currentTags by viewModel.currentTags.collectAsState()

    val gridState = rememberLazyGridState()
    var showClearAllDialog by remember { mutableStateOf(false) }
    var showDeleteSelectedDialog by remember { mutableStateOf(false) }

    val firstVisibleItemIndex = gridState.firstVisibleItemIndex
    val firstVisibleItemScrollOffset = gridState.firstVisibleItemScrollOffset
    val scrollOffset = remember(firstVisibleItemIndex, firstVisibleItemScrollOffset) {
        if (firstVisibleItemIndex == 0) firstVisibleItemScrollOffset else Int.MAX_VALUE
    }
    val isNearTop = scrollOffset < 150

    val contentColor = if (isNearTop) Color.Black else Color.White

    LaunchedEffect(Unit) {
        viewModel.updateCacheStats()
    }

    Scaffold(
        topBar = {
            DeletedImagesTopAppBar(
                isNearTop = isNearTop,
                contentColor = contentColor,
                isSelectionMode = isSelectionMode,
                selectedCount = selectedIds.size,
                cacheItemCount = cacheItemCount,
                onBack = onBack,
                onSelectAll = { viewModel.selectAll() },
                onClearSelection = { viewModel.clearSelection() },
                onDeleteSelected = { showDeleteSelectedDialog = true },
                onClearAll = { showClearAllDialog = true }
            )
        }
    ) { innerPadding ->
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (deletedImages.isEmpty()) {
                EmptyDeletedImagesView()
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    if (!isSelectionMode) {
                        CacheStatusBar(
                            itemCount = cacheItemCount,
                            cacheSizeBytes = cacheSizeBytes,
                            formatSize = viewModel::formatCacheSize
                        )
                    }

                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        state = gridState,
                        contentPadding = PaddingValues(8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        items(deletedImages, key = { it.id }) { item ->
                            val isSelected = selectedIds.contains(item.id)
                            val tags = currentTags[item.sha256Hash] ?: emptyList()
                            DeletedImageCard(
                                item = item,
                                isSelected = isSelected,
                                isSelectionMode = isSelectionMode,
                                tags = tags,
                                viewModel = viewModel,
                                onClick = {
                                    if (isSelectionMode) {
                                        viewModel.toggleSelection(item.id)
                                    }
                                },
                                onLongClick = {
                                    viewModel.toggleSelection(item.id)
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showDeleteSelectedDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteSelectedDialog = false },
            title = { Text("删除选中") },
            text = { Text("确定要永久删除选中的 ${selectedIds.size} 项吗？此操作将同时从所有标签中移除对应图片。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.deleteSelected()
                        showDeleteSelectedDialog = false
                    }
                ) {
                    Text("确认删除", color = Color.Red)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteSelectedDialog = false }) {
                    Text("取消")
                }
            }
        )
    }

    if (showClearAllDialog) {
        AlertDialog(
            onDismissRequest = { showClearAllDialog = false },
            title = { Text("清空全部") },
            text = { Text("确定要清空所有删除归档吗？此操作将同时从所有标签中移除对应图片。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        viewModel.clearAll()
                        showClearAllDialog = false
                    }
                ) {
                    Text("确认清空", color = Color.Red)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllDialog = false }) {
                    Text("取消")
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeletedImagesTopAppBar(
    isNearTop: Boolean,
    contentColor: Color,
    isSelectionMode: Boolean,
    selectedCount: Int,
    cacheItemCount: Int,
    onBack: () -> Unit,
    onSelectAll: () -> Unit,
    onClearSelection: () -> Unit,
    onDeleteSelected: () -> Unit,
    onClearAll: () -> Unit
) {
    val titleAnimationState = remember { mutableStateOf(isSelectionMode) }
    LaunchedEffect(isSelectionMode) {
        titleAnimationState.value = isSelectionMode
    }

    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = Color.Transparent,
            titleContentColor = contentColor,
            actionIconContentColor = contentColor,
            navigationIconContentColor = contentColor
        ),
        title = {
            androidx.compose.animation.AnimatedContent(
                targetState = titleAnimationState.value,
                transitionSpec = {
                    androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(200))
                        .togetherWith(androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(150)))
                },
                label = "deletedImagesTopBarTitle"
            ) { isSelection ->
                if (isSelection) {
                    Text(
                        text = "已选择 $selectedCount 项",
                        color = contentColor,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center
                    )
                } else {
                    Text(
                        text = "删除归档",
                        color = contentColor
                    )
                }
            }
        },
        navigationIcon = {
            if (isSelectionMode) {
                TextButton(onClick = onClearSelection) {
                    Text(
                        "取消",
                        color = contentColor,
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            } else {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Default.ArrowBack,
                        contentDescription = "返回",
                        tint = contentColor
                    )
                }
            }
        },
        actions = {
            if (isSelectionMode) {
                TextButton(onClick = onSelectAll) {
                    Text(
                        "全选",
                        color = contentColor,
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                if (selectedCount > 0) {
                    IconButton(onClick = onDeleteSelected) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "删除选中",
                            tint = contentColor
                        )
                    }
                }
            } else {
                if (cacheItemCount > 0) {
                    IconButton(onClick = onClearAll) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "清空全部",
                            tint = contentColor
                        )
                    }
                }
            }
        }
    )
}

@Composable
private fun CacheStatusBar(
    itemCount: Int,
    cacheSizeBytes: Long,
    formatSize: (Long) -> String
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = "已缓存 $itemCount 项",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = "占用 ${formatSize(cacheSizeBytes)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun DeletedImageCard(
    item: DeletedImageEntity,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    tags: List<String>,
    viewModel: DeletedImagesViewModel,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val thumbnailFile = remember(item.id) { File(item.thumbnailPath) }

    Card(
        modifier = Modifier
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick
            )
            .then(
                if (isSelected) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp))
                else Modifier
            ),
        shape = RoundedCornerShape(8.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected)
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
            else
                MaterialTheme.colorScheme.surface
        )
    ) {
        Box {
            if (thumbnailFile.exists()) {
                val bitmap = remember(thumbnailFile.lastModified()) {
                    try {
                        android.graphics.BitmapFactory.decodeFile(thumbnailFile.absolutePath)
                    } catch (e: Exception) {
                        null
                    }
                }
                if (bitmap != null) {
                    val isPixel = com.example.yumoflatimagemanager.ui.components.isPixelArt(minOf(bitmap.width, bitmap.height))
                    if (isPixel) {
                        val bmp = bitmap.asImageBitmap()
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(100.dp)
                                .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                        ) {
                            val s = minOf(size.width / bmp.width, size.height / bmp.height)
                            val sw = (bmp.width * s).toInt()
                            val sh = (bmp.height * s).toInt()
                            val dx = ((size.width - sw) / 2f).toInt()
                            val dy = ((size.height - sh) / 2f).toInt()
                            drawImage(bmp, dstOffset = IntOffset(dx, dy), dstSize = IntSize(sw, sh), filterQuality = FilterQuality.None)
                        }
                    } else {
                        Image(
                            bitmap = bitmap.asImageBitmap(),
                            contentDescription = null,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(100.dp)
                                .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp)),
                            alignment = Alignment.Center
                        )
                    }
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(100.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.3f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text("无预览", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            if (isSelectionMode) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(4.dp)
                        .size(20.dp)
                        .background(
                            if (isSelected) MaterialTheme.colorScheme.primary
                            else Color.Black.copy(alpha = 0.3f),
                            CircleShape
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (isSelected) {
                        Text("✓", color = Color.White, fontSize = androidx.compose.ui.unit.TextUnit(10f, androidx.compose.ui.unit.TextUnitType.Sp))
                    }
                }
            }
        }

        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
        ) {
            Text(
                text = viewModel.formatDeletedTime(item.deletedAtMillis),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            if (tags.isNotEmpty()) {
                Spacer(modifier = Modifier.height(3.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    tags.forEach { tagName ->
                        TagChip(text = tagName)
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                horizontalArrangement = Arrangement.End
            ) {
                IconButton(
                    onClick = { viewModel.deleteSingle(item.id) },
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "彻底删除",
                        tint = Color.Red.copy(alpha = 0.7f),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun TagChip(text: String) {
    Box(
        modifier = Modifier
            .background(
                MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                RoundedCornerShape(12.dp)
            )
            .padding(horizontal = 6.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun EmptyDeletedImagesView() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Default.Delete,
            contentDescription = null,
            modifier = Modifier.size(64.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "暂无删除归档",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
