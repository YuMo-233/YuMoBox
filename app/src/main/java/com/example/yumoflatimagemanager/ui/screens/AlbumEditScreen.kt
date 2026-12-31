package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.animation.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.ui.components.PixelArtAsyncImage
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType

private val DEFAULT_NAMES = listOf(
    "QQ", "bili", "bilibili", "Download", "DCIM", "WeiXin", "Wechat", "微信"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumEditScreen(
    viewModel: MainViewModel,
    onNavigateBack: () -> Unit,
    onSave: (List<String>) -> Unit
) {
    val configuration = LocalConfiguration.current
    LaunchedEffect(configuration.orientation) {
        viewModel.updateAlbumsGridColumnCountForOrientation()
    }

    val allAlbums by remember {
        derivedStateOf {
            viewModel.mainAlbums.filter { it.type != AlbumType.GROUPED } +
                viewModel.customAlbums
        }
    }

    val existingIds = remember { viewModel.getGroupedAlbumChildIds().toSet() }
    val isFirstTime = existingIds.isEmpty()

    var selectedIds by remember {
        mutableStateOf(
            if (isFirstTime) {
                val preselected = allAlbums.filter { album ->
                    DEFAULT_NAMES.any { it.equals(album.name, ignoreCase = true) }
                }.map { it.id }.toSet()
                if (preselected.isEmpty() && allAlbums.isNotEmpty()) {
                    setOf(allAlbums.first().id)
                } else {
                    preselected
                }
            } else {
                existingIds
            }
        )
    }

    var showConfirmDialog by remember { mutableStateOf(false) }

    Scaffold(
        // 内层 Scaffold：inset 已由外层（MainActivity 的 Scaffold + innerPadding）消费，
        // 这里置零，避免 edge-to-edge 下状态栏/导航栏留白被算两遍（顶部大空白）。
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text("编辑分类相册") },
                navigationIcon = {
                    IconButton(onClick = {
                        if (selectedIds != existingIds) {
                            showConfirmDialog = true
                        } else {
                            onNavigateBack()
                        }
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    TextButton(
                        onClick = {
                            onSave(selectedIds.toList())
                            onNavigateBack()
                        }
                    ) {
                        Text(
                            "保存",
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            )
        }
    ) { paddingValues ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(viewModel.albumsGridColumnCount),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            items(allAlbums, key = { it.id }, contentType = { "album" }) { album ->
                AlbumEditCard(
                    album = album,
                    isSelected = album.id in selectedIds,
                    onClick = {
                        selectedIds = if (album.id in selectedIds) {
                            selectedIds - album.id
                        } else {
                            selectedIds + album.id
                        }
                    }
                )
            }

            if (allAlbums.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            "没有可选择的相册",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    if (showConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showConfirmDialog = false },
            title = { Text("放弃更改？") },
            text = { Text("已修改的选项将被丢弃。") },
            confirmButton = {
                TextButton(onClick = {
                    showConfirmDialog = false
                    onNavigateBack()
                }) {
                    Text("放弃")
                }
            },
            dismissButton = {
                TextButton(onClick = { showConfirmDialog = false }) {
                    Text("继续编辑")
                }
            }
        )
    }
}

@Composable
private fun AlbumEditCard(
    album: Album,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    var imageLoadError by remember { mutableStateOf(false) }

    val baseStrokeColor = if (album.type == AlbumType.MAIN) {
        MaterialTheme.colorScheme.secondary
    } else {
        MaterialTheme.colorScheme.tertiary
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(150.dp)
            .clickable(onClick = onClick)
            .border(
                width = 2.dp,
                color = baseStrokeColor,
                shape = RoundedCornerShape(16.dp)
            ),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.6f)
                ) {
                    if (imageLoadError || album.coverUri == null) {
                        Image(
                            painter = painterResource(id = album.coverImage),
                            contentDescription = album.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        PixelArtAsyncImage(
                            model = album.coverUri,
                            contentDescription = album.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(0.4f),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = album.name,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = album.locationLabel?.let { "${album.count} 张 · $it" } ?: "${album.count} 张",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (isSelected) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(Spacing.xs)
                        .size(24.dp)
                        .background(
                            color = MaterialTheme.colorScheme.primary,
                            shape = RoundedCornerShape(12.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Filled.Check,
                        contentDescription = "已选中",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}
