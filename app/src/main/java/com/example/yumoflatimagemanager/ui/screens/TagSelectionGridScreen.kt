package com.example.yumoflatimagemanager.ui.screens

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material.icons.filled.Visibility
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
import androidx.compose.ui.unit.sp
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.SortDirection
import com.example.yumoflatimagemanager.data.SortType
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.ui.components.PixelArtAsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 标签选择页内的「子标签网格」全屏页面
 * 与子标签相册样式一致：3列平铺子标签封面卡片。
 * 与子标签相册的区别：卡片单击用于多选标签（半透明高亮 + 左上角勾选角标），
 * 左下角「查看」按钮点击进入该子标签的虚拟相册详情页。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun TagSelectionGridScreen(
    viewModel: MainViewModel,
    parentTagId: Long,
    parentTagName: String,
    selectedTagIds: Set<Long>,
    onToggleTag: (Long) -> Unit,
    onBack: () -> Unit,
    onConfirm: () -> Unit,
    onRemove: () -> Unit,
    onCancel: () -> Unit,
    onOpenVirtualAlbum: (Long, String) -> Unit,
    modifier: Modifier = Modifier
) {
    var childTags by remember(parentTagId) { mutableStateOf<List<TagWithChildren>>(emptyList()) }
    var isLoading by remember(parentTagId) { mutableStateOf(true) }
    val parentStats = viewModel.tagStatistics[parentTagId]

    // 系统返回键：回到树形列表（覆盖层已由外层 TabSelectionScreen 整体管理，这里只负责回退）
    BackHandler {
        onBack()
    }

    // 加载该父标签的所有子标签（直接子标签 + 引用标签合并去重，与子标签相册一致）
    LaunchedEffect(parentTagId) {
        isLoading = true
        val parentData = viewModel.getTagWithChildrenForUi(parentTagId)
        if (parentData == null) {
            childTags = emptyList()
        } else {
            val refChildTags = parentData.referencedTags.mapNotNull { ref ->
                viewModel.getTagWithChildrenForUi(ref.childTagId)?.tag
            }
            val allChildren = (parentData.children + refChildTags).distinctBy { it.id }
            childTags = allChildren.map { child ->
                viewModel.getTagWithChildrenForUi(child.id) ?: TagWithChildren(
                    tag = child,
                    children = emptyList(),
                    referencedTags = emptyList()
                )
            }
        }
        isLoading = false
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background) // 跟随主题背景色
    ) {
        TopAppBar(
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                        contentDescription = "返回标签列表"
                    )
                }
            },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = parentTagName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    // 与子标签相册一致的统计显示：金黄=直接、灰=总数
                    val direct = parentStats?.directImageCount ?: 0
                    val total = parentStats?.totalImageCount ?: 0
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
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        )

        // 网格内容区
        when {
            isLoading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            childTags.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "暂无子标签",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 14.sp
                    )
                }
            }
            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(3), // 需求指定 3 列平铺
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(16.dp),
                    state = rememberLazyGridState()
                ) {
                    items(childTags, key = { it.tag.id }) { tagWithChildren ->
                        TagSelectionGridCard(
                            tagWithChildren = tagWithChildren,
                            isSelected = tagWithChildren.tag.id in selectedTagIds,
                            onSelect = { onToggleTag(tagWithChildren.tag.id) },
                            onOpenDetail = {
                                onOpenVirtualAlbum(tagWithChildren.tag.id, tagWithChildren.tag.name)
                            },
                            viewModel = viewModel,
                            modifier = Modifier.animateItem()
                        )
                    }
                }
            }
        }

        // 底部操作栏：与树形列表选择页完全一致的「移除/取消/确定」
        BottomAppBar(
            modifier = Modifier.height(72.dp),
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onRemove,
                    enabled = selectedTagIds.isNotEmpty()
                ) {
                    Text("移除")
                }
                Spacer(modifier = Modifier.weight(1f))
                TextButton(onClick = onCancel) {
                    Text("取消")
                }
                TextButton(
                    onClick = onConfirm,
                    enabled = selectedTagIds.isNotEmpty()
                ) {
                    Text("确定")
                }
            }
        }
    }
}

/**
 * 网格中的子标签卡片：
 * 顶部封面缩略图 + 底部名称/统计；单击整卡切换选中；
 * 选中时覆盖半透明主题色层并在左上角显示勾选角标；
 * 封面左下角「查看」按钮进入该标签的虚拟相册详情（与卡片对应）。
 */
@Composable
private fun TagSelectionGridCard(
    tagWithChildren: TagWithChildren,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onOpenDetail: () -> Unit,
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val tagId = tagWithChildren.tag.id
    val tagAlbumKey = "tag_$tagId"

    // 与子标签相册一致：优先持久化封面URI，其次算一次，最后跟随 ViewModel 的封面更新
    val persistedUri = remember(tagId) {
        ConfigManager.readAlbumConfig().tagCoverUris[tagAlbumKey]?.let { Uri.parse(it) }
    }
    var coverUri by remember { mutableStateOf(persistedUri) }

    val vmCoverUri = viewModel.tagCoverUris[tagId]

    LaunchedEffect(tagId) {
        if (persistedUri != null) return@LaunchedEffect
        val tagSortConfig = ConfigManager.readAlbumConfig().sortConfigs[tagAlbumKey]
            ?: SortConfig(SortType.NAME, SortDirection.ASCENDING)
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

    // 统计：金黄=直接图片数，灰=总图片数（与树形列表一致）
    val stats = viewModel.tagStatistics[tagId]
    val directCount = stats?.directImageCount ?: 0
    val totalCount = stats?.totalImageCount ?: 0

    Card(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // 封面区域（约 80% 高度）
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(1f / 0.85f)
            ) {
                if (coverUri != null) {
                    PixelArtAsyncImage(
                        model = coverUri,
                        contentDescription = tagWithChildren.tag.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    // 无封面：用主题色占位 + 标签图标
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.surfaceVariant),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tag,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
                            modifier = Modifier.size(32.dp)
                        )
                    }
                }

                // 选中态：半透明主题色覆盖层 + 左上角勾选角标
                if (isSelected) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.35f))
                    )
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(6.dp)
                            .size(24.dp)
                            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(50)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = "已选中",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }

                // 左下角「查看详情」按钮：放在选中覆盖层之后，选中时也保持清晰可见；阻止冒泡，进入该标签的虚拟相册（只读预览）
                IconButton(
                    onClick = onOpenDetail,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(4.dp)
                        .size(28.dp)
                        .background(
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.85f),
                            RoundedCornerShape(50)
                        )
                ) {
                    Icon(
                        imageVector = Icons.Default.Visibility,
                        contentDescription = "进入虚拟相册",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            // 名称 + 统计
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = tagWithChildren.tag.name,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (directCount > 0) {
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "($directCount)",
                        fontSize = 11.sp,
                        color = Color(0xFFFFC107)
                    )
                }
                if (totalCount > 0) {
                    Text(
                        text = "($totalCount)",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}