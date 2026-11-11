package com.example.yumoflatimagemanager.ui.screens

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Sort

import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.ui.theme.StatusColors
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.ui.components.PixelArtAsyncImage
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.SortDirection
import com.example.yumoflatimagemanager.data.SortType
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.ui.drawer.DrawerController
import com.example.yumoflatimagemanager.ui.drawer.TagDrawerHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubTagAlbumScreen(
    viewModel: MainViewModel,
    drawerController: DrawerController,
    initialParentTagId: Long,
    initialParentTagName: String = "",
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val navStack = remember { mutableStateListOf(initialParentTagId) }
    val currentTagId = navStack.last()
    var isNavigatingForward by remember { mutableStateOf(true) }
    var isTagDrawerOpen by remember { mutableStateOf(false) }

    var currentTag by remember(currentTagId) { mutableStateOf<TagEntity?>(null) }
    var currentTagName by remember(currentTagId) {
        mutableStateOf(if (navStack.size == 1 && initialParentTagName.isNotBlank()) initialParentTagName else "")
    }
    var childTags by remember(currentTagId) { mutableStateOf<List<TagWithChildren>>(emptyList()) }
    var currentTagStats by remember(currentTagId) { mutableStateOf<Pair<Int, Int>?>(null) }
    var sortConfig by remember(currentTagId) {
        mutableStateOf(
            ConfigManager.readAlbumConfig().sortConfigs["subtag_$currentTagId"]
                ?: SortConfig(SortType.NAME, SortDirection.ASCENDING)
        )
    }
    var sortedChildTags by remember { mutableStateOf<List<TagWithChildren>>(emptyList()) }
    var showSortMenu by remember { mutableStateOf(false) }

    val gridState = rememberLazyGridState()

    LaunchedEffect(currentTagId) {
        val parentData = viewModel.getTagWithChildrenForUi(currentTagId)
        if (parentData == null) {
            currentTag = null
            currentTagName = ""
            childTags = emptyList()
            currentTagStats = null
            return@LaunchedEffect
        }
        // 子项并行取：串行写法下 K 个子标签要排队等 K 次取数，卡片越多越像"卡住"
        val childWithChildren = coroutineScope {
            val refChildTags = parentData.referencedTags
                .map { ref -> async { viewModel.getTagWithChildrenForUi(ref.childTagId)?.tag } }
                .awaitAll()
                .filterNotNull()
            val allChildren = (parentData.children + refChildTags).distinctBy { it.id }
            allChildren
                .map { child -> child to async { viewModel.getTagWithChildrenForUi(child.id) } }
                .map { (child, deferred) ->
                    deferred.await() ?: TagWithChildren(
                        tag = child,
                        children = emptyList(),
                        referencedTags = emptyList()
                    )
                }
        }
        val stats = viewModel.tagViewModel.tagStatistics[currentTagId]
        val directCount = stats?.directImageCount ?: 0
        val totalCount = stats?.totalImageCount ?: 0
        currentTag = parentData.tag
        currentTagName = parentData.tag.name
        childTags = childWithChildren
        currentTagStats = directCount to totalCount
    }

    val updateSort: (SortConfig) -> Unit = { newConfig ->
        sortConfig = newConfig
        val albumConfig = ConfigManager.readAlbumConfig()
        albumConfig.sortConfigs["subtag_$currentTagId"] = newConfig
        ConfigManager.writeAlbumConfig(albumConfig)
    }

    LaunchedEffect(childTags, sortConfig) {
        sortedChildTags = when (sortConfig.type) {
            SortType.NAME -> {
                if (sortConfig.direction == SortDirection.ASCENDING) {
                    childTags.sortedBy { it.tag.name }
                } else {
                    childTags.sortedByDescending { it.tag.name }
                }
            }
            SortType.IMAGE_COUNT -> {
                if (sortConfig.direction == SortDirection.ASCENDING) {
                    childTags.sortedBy { viewModel.tagViewModel.tagStatistics[it.tag.id]?.totalImageCount ?: 0 }
                } else {
                    childTags.sortedByDescending { viewModel.tagViewModel.tagStatistics[it.tag.id]?.totalImageCount ?: 0 }
                }
            }
            else -> childTags
        }
    }

    BackHandler(enabled = navStack.size > 1 && !isTagDrawerOpen) {
        isNavigatingForward = false
        navStack.removeAt(navStack.lastIndex)
    }

    Box(modifier = Modifier.fillMaxSize()) {
        TagDrawerHost(
            viewModel = viewModel,
            drawerController = drawerController,
            isOpen = isTagDrawerOpen,
            onOpen = { isTagDrawerOpen = true },
            onClose = { isTagDrawerOpen = false },
            showSubTagAlbumButton = false
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    TopAppBar(
                        navigationIcon = {
                            IconButton(onClick = onDismiss) {
                                // 全屏覆盖层统一「返回箭头」（符合返回手势惯例）
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "返回"
                                )
                            }
                        },
                        title = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Filled.Dashboard,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = currentTagName.ifBlank { "标签相册" },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val (direct, total) = currentTagStats ?: (0 to 0)
                                if (direct > 0) {
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "($direct)",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = StatusColors.Gold,
                                        fontWeight = FontWeight.Medium
                                    )
                                }
                                if (total > 0) {
                                    Spacer(modifier = Modifier.width(2.dp))
                                    Text(
                                        text = "($total)",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                    )
                                }
                            }
                        },
                        actions = {
                            Box {
                                IconButton(onClick = { showSortMenu = true }) {
                                    Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "排序")
                                }
                                DropdownMenu(
                                    expanded = showSortMenu,
                                    onDismissRequest = { showSortMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Text("按名称")
                                                if (sortConfig.type == SortType.NAME) {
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
                                            updateSort(SortConfig(SortType.NAME, sortConfig.direction))
                                            showSortMenu = false
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Text("按图片数量")
                                                if (sortConfig.type == SortType.IMAGE_COUNT) {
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
                                            updateSort(SortConfig(SortType.IMAGE_COUNT, sortConfig.direction))
                                            showSortMenu = false
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                modifier = Modifier.fillMaxWidth()
                                            ) {
                                                Text("排序方向")
                                                Icon(
                                                    if (sortConfig.direction == SortDirection.ASCENDING) {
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
                                            val newDirection = if (sortConfig.direction == SortDirection.ASCENDING) SortDirection.DESCENDING else SortDirection.ASCENDING
                                            updateSort(SortConfig(sortConfig.type, newDirection))
                                            showSortMenu = false
                                        }
                                    )
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.background
                        )
                    )

                    AnimatedContent(
                        targetState = currentTagId,
                        transitionSpec = {
                            val direction = if (isNavigatingForward) 1 else -1
                            ContentTransform(
                                targetContentEnter = slideInHorizontally(
                                    animationSpec = tween(300),
                                    initialOffsetX = { fullWidth -> direction * fullWidth }
                                ) + fadeIn(animationSpec = tween(200)),
                                initialContentExit = slideOutHorizontally(
                                    animationSpec = tween(300),
                                    targetOffsetX = { fullWidth -> -direction * fullWidth }
                                ) + fadeOut(animationSpec = tween(200)),
                                sizeTransform = SizeTransform(clip = false)
                            )
                        },
                        label = "navContent"
                    ) { _ ->
                        if (childTags.isEmpty()) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "暂无子标签",
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            LazyVerticalGrid(
                                state = gridState,
                                columns = GridCells.Fixed(viewModel.albumsGridColumnCount),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                content = {
                                    items(sortedChildTags, key = { it.tag.id }, contentType = { "tag" }) { tagWithChildren ->
                                        SubTagAlbumCard(
                                            modifier = Modifier.animateItem(),
                                            tagWithChildren = tagWithChildren,
                                            hasGrandChildren = tagWithChildren.children.isNotEmpty() ||
                                                    tagWithChildren.referencedTags.isNotEmpty(),
                                            viewModel = viewModel,
                                            onCardClick = {
                                                isNavigatingForward = true
                                                drawerController.openVirtualAlbum(
                                                    tagWithChildren.tag.id,
                                                    tagWithChildren.tag.name
                                                )
                                            },
                                            onGridClick = {
                                                isNavigatingForward = true
                                                navStack.add(tagWithChildren.tag.id)
                                            }
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SubTagAlbumCard(
    modifier: Modifier = Modifier,
    tagWithChildren: TagWithChildren,
    hasGrandChildren: Boolean,
    viewModel: MainViewModel,
    onCardClick: () -> Unit,
    onGridClick: () -> Unit
) {
    val context = LocalContext.current
    val tagId = tagWithChildren.tag.id
    val tagAlbumKey = "tag_$tagId"

    // 优先：从持久化配置读取已计算的封面URI
    val persistedUri = remember(tagId) {
        ConfigManager.readAlbumConfig().tagCoverUris[tagAlbumKey]?.let { Uri.parse(it) }
    }
    var coverUri by remember { mutableStateOf(persistedUri) }

    val vmCoverUri = viewModel.tagCoverUris[tagId]

    LaunchedEffect(tagId) {
        // 持久化封面须先经媒体池成员校验：安全模式改名/媒体库逐出后旧 URI 失效（白封面），失效则重算
        val persistedValid = withContext(Dispatchers.IO) {
            persistedUri != null && viewModel.isTagCoverUriValid(persistedUri)
        }
        if (persistedValid) return@LaunchedEffect
        val tagSortConfig = ConfigManager.readAlbumConfig().sortConfigs[tagAlbumKey]
            ?: com.example.yumoflatimagemanager.data.SortConfig(
                com.example.yumoflatimagemanager.data.SortType.NAME,
                com.example.yumoflatimagemanager.data.SortDirection.ASCENDING
            )
        val uri = withContext(Dispatchers.IO) {
            try {
                viewModel.getFirstMediaUriForTag(tagId, tagSortConfig)
            } catch (_: Exception) { null }
        }
        coverUri = uri
    }

    LaunchedEffect(vmCoverUri) {
        if (vmCoverUri != null) {
            coverUri = vmCoverUri
        }
    }

    // 封面一旦确定即写回持久化缓存（与 TagSelectionGridScreen 一致），修复失效旧 URI 后自愈落盘
    LaunchedEffect(tagId, coverUri) {
        if (coverUri != null) {
            viewModel.queueTagCoverPersist(tagId, coverUri)
        }
    }

    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        visible = true
    }
    val cardAlpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(300)
    )
    val cardScale by animateFloatAsState(
        targetValue = if (visible) 1f else 0.95f,
        animationSpec = tween(300)
    )

    Card(
        modifier = modifier
            .fillMaxWidth()
            .height(160.dp)
            .graphicsLayer(
                alpha = cardAlpha,
                scaleX = cardScale,
                scaleY = cardScale
            )
            .clickable(onClick = onCardClick),
        shape = RoundedCornerShape(20.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.65f)
            ) {
                if (coverUri != null) {
                    PixelArtAsyncImage(
                        model = coverUri,
                        contentDescription = tagWithChildren.tag.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant,
                                RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Dashboard,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.size(32.dp)
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.35f),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        if (hasGrandChildren) {
                            IconButton(
                                onClick = onGridClick,
                                modifier = Modifier.size(20.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = "查看子标签",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                        }
                        Text(
                            text = tagWithChildren.tag.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${viewModel.tagViewModel.tagStatistics[tagWithChildren.tag.id]?.totalImageCount ?: 0} 个项目",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
