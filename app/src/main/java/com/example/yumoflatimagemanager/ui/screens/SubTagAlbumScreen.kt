package com.example.yumoflatimagemanager.ui.screens

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.SortDirection
import com.example.yumoflatimagemanager.data.SortType
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SubTagAlbumScreen(
    viewModel: MainViewModel,
    initialParentTagId: Long,
    initialParentTagName: String = "",
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val navStack = remember { mutableStateListOf(initialParentTagId) }
    val currentTagId = navStack.last()

    var currentTag by remember(currentTagId) { mutableStateOf<TagEntity?>(null) }
    // 顶层标签用传入的名称，避免异步加载前的空白
    var currentTagName by remember(currentTagId) {
        mutableStateOf(if (navStack.size == 1 && initialParentTagName.isNotBlank()) initialParentTagName else "")
    }
    var childTags by remember(currentTagId) { mutableStateOf<List<TagWithChildren>>(emptyList()) }
    var currentTagStats by remember(currentTagId) { mutableStateOf<Pair<Int, Int>?>(null) }
    var showSortMenu by remember { mutableStateOf(false) }

    val gridState = rememberLazyGridState()

    fun loadTagData(tagId: Long) {
        scope.launch(Dispatchers.IO) {
            val parentData = viewModel.getTagWithChildrenForUi(tagId)
            if (parentData == null) {
                withContext(Dispatchers.Main) {
                    currentTag = null
                    currentTagName = ""
                    childTags = emptyList()
                    currentTagStats = null
                }
                return@launch
            }
            val refChildTags = parentData.referencedTags.mapNotNull { ref ->
                viewModel.getTagWithChildrenForUi(ref.childTagId)?.tag
            }
            val allChildren = (parentData.children + refChildTags).distinctBy { it.id }
            val childWithChildren = allChildren.map { child ->
                viewModel.getTagWithChildrenForUi(child.id) ?: TagWithChildren(
                    tag = child,
                    children = emptyList(),
                    referencedTags = emptyList()
                )
            }
            val stats = viewModel.tagStatistics[tagId]
            val directCount = stats?.directImageCount ?: 0
            val totalCount = stats?.totalImageCount ?: 0
            withContext(Dispatchers.Main) {
                currentTag = parentData.tag
                currentTagName = parentData.tag.name
                childTags = childWithChildren
                currentTagStats = directCount to totalCount
            }
        }
    }

    LaunchedEffect(currentTagId) {
        loadTagData(currentTagId)
    }

    BackHandler(enabled = navStack.size > 1) {
        navStack.removeLast()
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
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Dashboard,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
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
                                    color = Color(0xFFFFC107),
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
                        IconButton(onClick = { showSortMenu = true }) {
                            Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "排序")
                        }
                        DropdownMenu(
                            expanded = showSortMenu,
                            onDismissRequest = { showSortMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("按名称排序") },
                                onClick = {
                                    scope.launch {
                                        childTags = childTags.sortedBy { it.tag.name }
                                    }
                                    showSortMenu = false
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("按图片数量排序") },
                                onClick = {
                                    scope.launch {
                                        val sorted = childTags.sortedByDescending { tc ->
                                            viewModel.tagStatistics[tc.tag.id]?.totalImageCount ?: 0
                                        }
                                        childTags = sorted
                                    }
                                    showSortMenu = false
                                }
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )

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
                            items(childTags, key = { it.tag.id }) { tagWithChildren ->
                                val hasGrandChildren = tagWithChildren.children.isNotEmpty() ||
                                        tagWithChildren.referencedTags.isNotEmpty()
                                val stats = viewModel.tagStatistics[tagWithChildren.tag.id]
                                val directCount = stats?.directImageCount ?: 0
                                val totalCount = stats?.totalImageCount ?: 0

                                SubTagAlbumCard(
                                    tagWithChildren = tagWithChildren,
                                    hasGrandChildren = hasGrandChildren,
                                    directCount = directCount,
                                    totalCount = totalCount,
                                    viewModel = viewModel,
                                    onCardClick = {
                                        if (hasGrandChildren) {
                                            navStack.add(tagWithChildren.tag.id)
                                        } else {
                                            viewModel.openTagAsAlbum(tagWithChildren.tag.id)
                                            onDismiss()
                                        }
                                    },
                                    onGridClick = {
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

@Composable
private fun SubTagAlbumCard(
    tagWithChildren: TagWithChildren,
    hasGrandChildren: Boolean,
    directCount: Int,
    totalCount: Int,
    viewModel: MainViewModel,
    onCardClick: () -> Unit,
    onGridClick: () -> Unit
) {
    val context = LocalContext.current
    var coverUri by remember { mutableStateOf<Uri?>(null) }

    LaunchedEffect(tagWithChildren.tag.id) {
        val paths = withContext(Dispatchers.IO) {
            try {
                val db = com.example.yumoflatimagemanager.data.local.AppDatabase.get(context)
                val dao = db.tagDao()
                val refs = dao.getMediaPathsByTagId(tagWithChildren.tag.id)
                refs.firstOrNull()?.let { Uri.parse(it.mediaPath) }
            } catch (_: Exception) { null }
        }
        coverUri = paths
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(160.dp)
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
                    Image(
                        painter = rememberAsyncImagePainter(
                            ImageRequest.Builder(context)
                                .data(coverUri)
                                .crossfade(true)
                                .build()
                        ),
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
                            imageVector = Icons.Default.Dashboard,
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
                        Text(
                            text = tagWithChildren.tag.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (hasGrandChildren) {
                            Spacer(modifier = Modifier.width(4.dp))
                            IconButton(
                                onClick = onGridClick,
                                modifier = Modifier.size(18.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = "查看子标签",
                                    modifier = Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "$totalCount 个项目",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
