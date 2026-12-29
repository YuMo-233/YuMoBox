package com.example.yumoflatimagemanager.ui.screens

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.ui.theme.StatusColors
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.SortDirection
import com.example.yumoflatimagemanager.data.SortType
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.ui.components.CustomIcons
import com.example.yumoflatimagemanager.ui.components.PixelArtAsyncImage
import com.example.yumoflatimagemanager.ui.components.progress.CircularProgressIndeterminate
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
    // 详情（虚拟相册）是否已打开：打开时本层 BackHandler 让位，返回键先关闭详情再回网格，
    // 避免"后注册优先"机制下本层恒启的 BackHandler 抢先关掉网格、导致返回跳层
    detailOpen: Boolean = false,
    modifier: Modifier = Modifier
) {
    var childTags by remember(parentTagId) { mutableStateOf<List<TagWithChildren>>(emptyList()) }
    var isLoading by remember(parentTagId) { mutableStateOf(true) }
    val parentStats = viewModel.tagViewModel.tagStatistics[parentTagId]

    // 系统返回键：回到树形列表（覆盖层已由外层 TabSelectionScreen 整体管理，这里只负责回退）。
    // 详情打开时禁用——详情由外层 BackHandler 关闭，避免本层抢先关闭导致返回跳层
    BackHandler(enabled = !detailOpen) {
        onBack()
    }

    // 加载该父标签的所有子标签（直接子标签 + 引用标签合并去重）
    // 由 ViewModel.getTagGridChildren 完成并行 + 内存缓存，避免每次打开都串行 N 次 DB 查询
    LaunchedEffect(parentTagId) {
        isLoading = true
        childTags = viewModel.getTagGridChildren(parentTagId)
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
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface
            )
        )

        // 网格内容区
        when {
            isLoading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndeterminate(
                        size = 40.dp,
                        strokeWidth = 4.dp
                    )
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
                        fontSize = MaterialTheme.typography.bodyMedium.fontSize
                    )
                }
            }
            else -> {
                // 与抽屉子标签相册一致：列数跟随相册设置、横纵 12dp 间距、边距 16/12，
                // 保持两处列表排版完全一致（此前固定 3 列且无水平间距导致卡片紧密挨着）
                LazyVerticalGrid(
                    columns = GridCells.Fixed(viewModel.albumsGridColumnCount),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    state = rememberLazyGridState()
                ) {
                    items(childTags, key = { it.tag.id }, contentType = { "tag" }) { tagWithChildren ->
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
            // 手势导航条会遮住底部按钮，补 nav inset（边到边后必需）
            modifier = Modifier
                .height(72.dp)
                .navigationBarsPadding(),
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
        // 持久化封面须先经媒体池成员校验：安全模式改名/媒体库逐出后旧 URI 失效（白封面），失效则重算
        val persistedValid = withContext(Dispatchers.IO) {
            persistedUri != null && viewModel.isTagCoverUriValid(persistedUri)
        }
        if (persistedValid) return@LaunchedEffect
        // 与虚拟相册网格同源：保存值 ?: defaultSortConfigFor（MODIFY DESC），不再写死 NAME ASC，
        // 否则"按修改时间排序"时封面取的不是第一张（真机缺陷）。
        val tagSortConfig = com.example.yumoflatimagemanager.data.effectiveSortConfigFor(
            ConfigManager.readAlbumConfig().sortConfigs, tagAlbumKey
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

    // 封面一旦确定即写回持久化缓存（ViewModel 内做去抖合并落盘），下次打开直接命中，免重复现算
    LaunchedEffect(tagId, coverUri) {
        if (coverUri != null) {
            viewModel.queueTagCoverPersist(tagId, coverUri)
        }
    }

    // 统计：总数（与抽屉子标签相册卡片一致显示"N 个项目"）
    val stats = viewModel.tagViewModel.tagStatistics[tagId]
    val totalCount = stats?.totalImageCount ?: 0

    // 与抽屉子标签相册卡片一致的入场动画：淡入 + 轻微放大
    var cardVisible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        cardVisible = true
    }
    val cardAlpha by animateFloatAsState(
        targetValue = if (cardVisible) 1f else 0f,
        animationSpec = tween(300)
    )
    val cardScale by animateFloatAsState(
        targetValue = if (cardVisible) 1f else 0.95f,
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
            .clickable(onClick = onSelect),
        shape = RoundedCornerShape(20.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 封面区域（与抽屉卡片一致：上 65% 高）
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
                    // 无封面：用主题色占位 + 仪表图标（与抽屉卡片一致）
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
                            .padding(Spacing.xs)
                            .size(24.dp)
                            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(50)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = "已选中",
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                // 右下角「进入虚拟相册」按钮：圆角正方形白底 + 匹配的 16dp 图标（对角展开箭头）。
                // 用 Box 而非 IconButton：IconButton 强制 48dp 最小触摸圈，会让小白底与图标比例失衡且出边界被裁。
                // clickable 消费点击事件，阻止冒泡到卡片选中；放在选中覆盖层之后保证清晰可见。
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(4.dp)
                        .size(24.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.9f))
                        .clickable(onClick = onOpenDetail),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = CustomIcons.Preview,
                        contentDescription = "进入虚拟相册",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            // 底部：名称 + 统计（居中，与抽屉子标签相册卡片一致）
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
                    Text(
                        text = tagWithChildren.tag.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${totalCount} 个项目",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}