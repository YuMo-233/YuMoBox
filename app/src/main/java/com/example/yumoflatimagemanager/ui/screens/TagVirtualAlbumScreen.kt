package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.zIndex
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.ui.drawer.DrawerController
import com.example.yumoflatimagemanager.ui.drawer.TagManagerDrawer
import com.example.yumoflatimagemanager.ui.components.PhotoViewerActivity
import com.example.yumoflatimagemanager.ui.components.SimplifiedImageCard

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
    val context = LocalContext.current

    LaunchedEffect(tagId) {
        isLoading = true
        val result = viewModel.getTagAlbumImages(tagId)
        images = result
        isLoading = false
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "关闭"
                            )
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
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )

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
                        columns = GridCells.Fixed(3),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(4.dp),
                        content = {
                            items(images, key = { it.uri.toString() }) { image ->
                                SimplifiedImageCard(
                                    image = image,
                                    onImageClick = {
                                        val activity = context as? android.app.Activity
                                        if (activity != null) {
                                            PhotoViewerActivity.start(
                                                activity,
                                                listOf(image.uri),
                                                0
                                            )
                                        }
                                    },
                                    onImageLongClick = {},
                                    isSelected = false,
                                    isSelectionMode = false,
                                    columnCount = 3,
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

        // 内部标签抽屉（独立实例，无"打开标签相册"按钮）
        TagManagerDrawer(
            viewModel = viewModel,
            drawerController = drawerController,
            isOpen = isTagDrawerOpen,
            onClose = { isTagDrawerOpen = false },
            showSubTagAlbumButton = false,
            modifier = Modifier.zIndex(10f)
        )
    }
}
