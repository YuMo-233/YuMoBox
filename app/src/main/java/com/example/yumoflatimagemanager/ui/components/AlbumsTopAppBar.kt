package com.example.yumoflatimagemanager.ui.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.with
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.ExperimentalAnimationApi

import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.SortType
import com.example.yumoflatimagemanager.data.SortDirection

@OptIn(ExperimentalMaterial3Api::class, ExperimentalAnimationApi::class)
@Composable
fun AlbumsTopAppBar(
    viewModel: MainViewModel,
    // 与相册详情页同款：接近顶部时容器透明、文字随滚动切换，形成"内容从栏下穿过"的观感
    isAlbumsNearTop: Boolean = true
) {
    var showSortMenu by remember { mutableStateOf(false) }
    val isSelectionMode = viewModel.isSelectionMode
    // 选择模式用固定白字；普通模式按 nearTop 在 白/深色 间过渡（与详情页一致）
    val animatedContentColor by animateColorAsState(
        targetValue = when {
            isSelectionMode -> Color.White
            isAlbumsNearTop -> MaterialTheme.colorScheme.onSurface
            else -> MaterialTheme.colorScheme.onSurface
        },
        animationSpec = tween(durationMillis = 220),
        label = "albumsTopBarContentColor"
    )

    TopAppBar(
        navigationIcon = {
            if (isSelectionMode) {
                TextButton(onClick = { viewModel.toggleSelectionMode() }) {
                    Text(
                        "取消",
                        color = animatedContentColor,
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }
        },
        title = {
            AnimatedContent(
                targetState = isSelectionMode,
                transitionSpec = { fadeIn(tween(200)) with fadeOut(tween(150)) },
                label = "albumsTopBarTitle"
            ) { selection ->
                if (selection) {
                    Text(
                        text = "已选择 ${viewModel.selectedAlbums.size} 项",
                        color = animatedContentColor,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Center
                    )
                } else {
                    Text(
                        "YuMoBox",
                        color = animatedContentColor,
                        style = MaterialTheme.typography.headlineSmall
                    )
                }
            }
        },
        actions = {
            if (isSelectionMode) {
                TextButton(onClick = { viewModel.selectAllAlbums() }) {
                    Text(
                        "全选",
                        color = animatedContentColor,
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            } else {
                IconButton(onClick = { viewModel.toggleSelectionMode() }) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = "选择",
                        tint = animatedContentColor
                    )
                }
                
                IconButton(
                    onClick = { showSortMenu = true },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "排序", tint = animatedContentColor)
                }
                
                DropdownMenu(
                    expanded = showSortMenu,
                    onDismissRequest = { showSortMenu = false }
                ) {
                    val albumsSortConfig = com.example.yumoflatimagemanager.data.ConfigManager.readAlbumConfig().albumsSortConfig
                    val mainAlbumsSortConfig = com.example.yumoflatimagemanager.data.ConfigManager.readAlbumConfig().mainAlbumsSortConfig
                    
                    Text(
                        text = "主要相册",
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        fontWeight = FontWeight.Bold
                    )
                    
                    DropdownMenuItem(
                        text = {
                            androidx.compose.foundation.layout.Row(
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("按名称排序")
                                if (mainAlbumsSortConfig.type == SortType.NAME) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = "当前排序",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        },
                        onClick = { 
                            viewModel.updateMainAlbumsSortConfig(SortConfig(SortType.NAME, mainAlbumsSortConfig.direction))
                            showSortMenu = false 
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            androidx.compose.foundation.layout.Row(
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("按修改时间排序")
                                if (mainAlbumsSortConfig.type == SortType.MODIFY_TIME) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = "当前排序",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        },
                        onClick = { 
                            viewModel.updateMainAlbumsSortConfig(SortConfig(SortType.MODIFY_TIME, mainAlbumsSortConfig.direction))
                            showSortMenu = false 
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            androidx.compose.foundation.layout.Row(
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("按图片数量排序")
                                if (mainAlbumsSortConfig.type == SortType.IMAGE_COUNT) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = "当前排序",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        },
                        onClick = { 
                            viewModel.updateMainAlbumsSortConfig(SortConfig(SortType.IMAGE_COUNT, mainAlbumsSortConfig.direction))
                            showSortMenu = false 
                        }
                    )
                    
                    DropdownMenuItem(
                        text = {
                            androidx.compose.foundation.layout.Row(
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("排序方向")
                                Icon(
                                    if (mainAlbumsSortConfig.direction == SortDirection.ASCENDING) {
                                        Icons.Filled.KeyboardArrowUp
                                    } else {
                                        Icons.Filled.KeyboardArrowDown
                                    },
                                    contentDescription = "当前排序方向",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        },
                        onClick = { 
                            val newDirection = if (mainAlbumsSortConfig.direction == SortDirection.ASCENDING) {
                                SortDirection.DESCENDING
                            } else {
                                SortDirection.ASCENDING
                            }
                            viewModel.updateMainAlbumsSortConfig(SortConfig(mainAlbumsSortConfig.type, newDirection))
                            showSortMenu = false 
                        }
                    )
                    
                    HorizontalDivider()
                    
                    Text(
                        text = "我的相册",
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        fontWeight = FontWeight.Bold
                    )
                    
                    DropdownMenuItem(
                        text = {
                            androidx.compose.foundation.layout.Row(
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("按名称排序")
                                if (albumsSortConfig.type == SortType.NAME) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = "当前排序",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        },
                        onClick = { 
                            viewModel.updateAlbumsSortConfig(SortConfig(SortType.NAME, albumsSortConfig.direction))
                            showSortMenu = false 
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            androidx.compose.foundation.layout.Row(
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("按修改时间排序")
                                if (albumsSortConfig.type == SortType.MODIFY_TIME) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = "当前排序",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        },
                        onClick = { 
                            viewModel.updateAlbumsSortConfig(SortConfig(SortType.MODIFY_TIME, albumsSortConfig.direction))
                            showSortMenu = false 
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            androidx.compose.foundation.layout.Row(
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("按图片数量排序")
                                if (albumsSortConfig.type == SortType.IMAGE_COUNT) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = "当前排序",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        },
                        onClick = { 
                            viewModel.updateAlbumsSortConfig(SortConfig(SortType.IMAGE_COUNT, albumsSortConfig.direction))
                            showSortMenu = false 
                        }
                    )
                    
                    DropdownMenuItem(
                        text = {
                            androidx.compose.foundation.layout.Row(
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("排序方向")
                                Icon(
                                    if (albumsSortConfig.direction == SortDirection.ASCENDING) {
                                        Icons.Filled.KeyboardArrowUp
                                    } else {
                                        Icons.Filled.KeyboardArrowDown
                                    },
                                    contentDescription = "当前排序方向",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        },
                        onClick = { 
                            val newDirection = if (albumsSortConfig.direction == SortDirection.ASCENDING) {
                                SortDirection.DESCENDING
                            } else {
                                SortDirection.ASCENDING
                            }
                            viewModel.updateAlbumsSortConfig(SortConfig(albumsSortConfig.type, newDirection))
                            showSortMenu = false 
                        }
                    )
                }
                
                AppBarMenuHelper.MoreMenuButton(
                    viewModel = viewModel,
                    contentColor = animatedContentColor,
                    AppBarMenuHelper.MenuItem(
                        label = "刷新",
                        onClick = { viewModel.refreshMedia() }
                    ),
                    AppBarMenuHelper.MenuItem(
                        label = "关于",
                        onClick = { viewModel.navigateToAbout() }
                    )
                )
            }
        },
        colors = TopAppBarDefaults.topAppBarColors(
            // 与详情页一致：容器**常透明**，滚动后由页面叠的黑色渐变遮罩保证可读
            containerColor = Color.Transparent,
            titleContentColor = animatedContentColor,
            actionIconContentColor = animatedContentColor,
            navigationIconContentColor = animatedContentColor
        )
    )
}
