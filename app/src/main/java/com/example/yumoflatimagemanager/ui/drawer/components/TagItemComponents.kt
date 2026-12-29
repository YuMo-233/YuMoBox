package com.example.yumoflatimagemanager.ui.drawer.components

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.ui.theme.StatusColors
import com.example.yumoflatimagemanager.ui.components.progress.CircularProgressIndeterminate
import com.example.yumoflatimagemanager.ui.components.progress.ProgressColors
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.local.TagReferenceEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import sh.calvin.reorderable.ReorderableCollectionItemScope
import sh.calvin.reorderable.ReorderableListItemScope
import sh.calvin.reorderable.ReorderableColumn
import sh.calvin.reorderable.ReorderableItem
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 标签虚拟相册抽屉里的临时标签选择作用域。
 *
 * `null` 表示外部选择（网格 / 相册详情）：读写全局 activeTagFilterIds / excludedTagIds；
 * 非 `null` 表示正处在标签虚拟相册的抽屉里：读写仅存内存的临时集合，退出虚拟相册即清空，
 * 与外部集合互不影响。抽屉树由 [androidx.compose.runtime.CompositionLocalProvider] 注入。
 */
internal data class VirtualAlbumTagFilterScope(
    val activeTagIds: Set<Long>,
    val excludedTagIds: Set<Long>,
    val onToggleActive: (Long) -> Unit,
    val onToggleExclusion: (Long) -> Unit,
    val onClearAll: () -> Unit
)

internal val LocalVirtualAlbumTagFilterScope =
    staticCompositionLocalOf<VirtualAlbumTagFilterScope?> { null }

/**
 * 标签项组件
 */
@Composable
fun TagItem(
    tagWithChildren: TagWithChildren,
    viewModel: MainViewModel,
    level: Int = 0,
    onClickOutside: (() -> Unit)? = null,
    useReferencedTagExpansion: Boolean = false,
    reorderableScope: Any? = null,  // 支持 ReorderableCollectionItemScope 或 ReorderableListItemScope
    onOpenSubTagAlbum: ((Long) -> Unit)? = null,
    onOpenTagAlbum: ((Long) -> Unit)? = null
) {
    
    val tag = tagWithChildren.tag
    // CompositionLocal 必须在 composable 作用域读取；clickable 等普通 lambda 里只能用这个值
    val virtualAlbumScope = LocalVirtualAlbumTagFilterScope.current
    val isExpanded = if (useReferencedTagExpansion) {
        viewModel.tagViewModel.expandedReferencedTagIds.contains(tag.id)
    } else {
        viewModel.tagViewModel.expandedTagIds.contains(tag.id)
    }
    val hasChildren = tagWithChildren.children.isNotEmpty() || tagWithChildren.referencedTags.isNotEmpty()
    
    // 双击检测状态
    var lastClickTime by remember { mutableStateOf(0L) }
    val coroutineScope = rememberCoroutineScope()
    
    // 获取标签统计信息
    val tagStats = remember(tag.id) {
        derivedStateOf {
            viewModel.tagViewModel.tagStatistics[tag.id]
        }
    }
    
    // 关键：为"本体/引用"两类同 id 标签提供不同的组合键，防止 Compose 复用状态导致两者联动
    androidx.compose.runtime.key("${if (useReferencedTagExpansion) "ref" else "base"}-${tag.id}") {
    // 状态在组合期读取：驱动行容器/文字/尾部指示的绘制，两页（主页 + 虚拟相册）共用同一套。
    val rowSelectionScope = virtualAlbumScope
    val isTagActive = rowSelectionScope?.activeTagIds?.contains(tag.id)
        ?: viewModel.tagViewModel.activeTagFilterIds.contains(tag.id)
    val isTagExcluded = rowSelectionScope?.excludedTagIds?.contains(tag.id)
        ?: viewModel.tagViewModel.excludedTagIds.contains(tag.id)
    Column(modifier = Modifier.padding(vertical = Spacing.xs)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(
                    if (isTagActive) MaterialTheme.colorScheme.primaryContainer
                    else Color.Transparent
                )
                .clickable {
                    onClickOutside?.invoke() // 先处理外部点击事件
                    
                    val currentTime = System.currentTimeMillis()
                    val isDoubleClick = currentTime - lastClickTime < 300 // 300ms内为双击
                    lastClickTime = currentTime
                    
                    val scope = virtualAlbumScope
                    val isExcluded = scope?.excludedTagIds?.contains(tag.id)
                        ?: viewModel.tagViewModel.excludedTagIds.contains(tag.id)
                    val isActive = scope?.activeTagIds?.contains(tag.id)
                        ?: viewModel.tagViewModel.activeTagFilterIds.contains(tag.id)

                    if (isDoubleClick) {
                        // 双击：切换排除模式
                        scope?.onToggleExclusion?.invoke(tag.id)
                            ?: viewModel.toggleTagExclusion(tag.id)
                    } else if (isExcluded || isActive) {
                        // 单击：如果已处于排除或激活状态，取消选择
                        scope?.onToggleActive?.invoke(tag.id)
                            ?: viewModel.toggleTagFilter(tag.id)
                    } else {
                        // 单击：未选择状态，进入激活模式
                        scope?.onToggleActive?.invoke(tag.id)
                            ?: viewModel.toggleTagFilter(tag.id)
                    }
                }
                .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                // 网格入口按钮（任意标签都可打开：有子标签进入子标签相册，无引用标签直接打开标签虚拟相册）
                if (onOpenSubTagAlbum != null) {
                    IconButton(
                        onClick = {
                            if (hasChildren) {
                                onOpenSubTagAlbum?.invoke(tag.id)
                            } else {
                                onOpenTagAlbum?.invoke(tag.id)
                            }
                        },
                        modifier = Modifier.size(20.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.GridView,
                            contentDescription = if (hasChildren) "子标签相册" else "标签相册",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.width(20.dp))
                }

                // 展开/折叠图标
                if (hasChildren) {
                    IconButton(
                        onClick = { 
                            // 阻止点击事件冒泡到父容器
                            if (useReferencedTagExpansion) {
                                viewModel.tagViewModel.toggleReferencedTagExpanded(tag.id)
                            } else {
                                viewModel.tagViewModel.toggleTagExpanded(tag.id)
                            }
                        },
                        modifier = Modifier.size(20.dp)
                    ) {
                        val rotation by animateFloatAsState(
                            targetValue = if (isExpanded) 90f else 0f,
                            animationSpec = tween(300, easing = FastOutSlowInEasing),
                            label = "arrow_rotation"
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = if (isExpanded) "折叠" else "展开",
                            modifier = Modifier
                                .size(16.dp)
                                .rotate(rotation)
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.width(20.dp))
                }
                
                // 拖拽手柄（如果有 reorderableScope）
                if (reorderableScope != null) {
                    when (reorderableScope) {
                        is ReorderableCollectionItemScope -> {
                            Icon(
                                imageVector = Icons.Filled.DragIndicator,
                                contentDescription = "拖拽排序",
                                modifier = with(reorderableScope) {
                                    Modifier
                                        .size(20.dp)
                                        .padding(end = 8.dp)
                                        .longPressDraggableHandle()
                                },
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                            )
                        }
                        is ReorderableListItemScope -> {
                            Icon(
                                imageVector = Icons.Filled.DragIndicator,
                                contentDescription = "拖拽排序",
                                modifier = with(reorderableScope) {
                                    Modifier
                                        .size(20.dp)
                                        .padding(end = 8.dp)
                                        .longPressDraggableHandle()
                                },
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                            )
                        }
                    }
                }
                
                // 标签名称
                Text(
                    text = tag.name,
                    fontSize = if (level == 0) 16.sp else 14.sp,
                    fontWeight = when {
                        isTagActive -> FontWeight.Medium
                        level == 0 -> FontWeight.Normal
                        else -> FontWeight.Light
                    },
                    color = when {
                        isTagExcluded -> MaterialTheme.colorScheme.onSurfaceVariant
                        isTagActive -> MaterialTheme.colorScheme.primary
                        level == 0 -> MaterialTheme.colorScheme.onSurface
                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    textDecoration = if (isTagExcluded) TextDecoration.LineThrough else null,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                
                // 图片数量统计
                val directImageCount = tagStats.value?.directImageCount ?: 0
                val totalImageCount = tagStats.value?.totalImageCount ?: 0
                
                // 显示直接图片数量（金黄色括号）
                if (directImageCount > 0) {
                    Text(
                        text = "($directImageCount)",
                        fontSize = MaterialTheme.typography.labelMedium.fontSize,
                        color = StatusColors.Gold, // 使用固定的金黄色
                        modifier = Modifier.padding(end = 4.dp)
                    )
                }
                
                // 显示总图片数量（灰色括号）
                if (totalImageCount > 0) {
                    Text(
                        text = "($totalImageCount)",
                        fontSize = MaterialTheme.typography.labelMedium.fontSize,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.padding(horizontal = 4.dp)
                    )
                }
            }
            
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 重命名按钮
                IconButton(
                        onClick = { viewModel.tagViewModel.showRenameTagDialog(tag.id) },
                        modifier = Modifier.size(20.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = "重命名",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                
                // 添加引用按钮（+号）
                IconButton(
                        onClick = { viewModel.tagViewModel.showAddTagReferenceDialog(tag.id) },
                        modifier = Modifier.size(20.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = "添加引用",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                
                // 激活状态图标
                if (isTagExcluded) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "已排除",
                        tint = StatusColors.Danger,
                        modifier = Modifier.size(16.dp)
                    )
                } else if (isTagActive) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = "已激活",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                
                // 引用标签展开/收起指示器

            }
        }
        
        // 引用标签列表（带动画）
        AnimatedVisibility(
            visible = isExpanded && hasChildren,
            enter = expandVertically(
                animationSpec = tween(300, easing = FastOutSlowInEasing),
                expandFrom = Alignment.Top
            ) + fadeIn(animationSpec = tween(300)),
            exit = shrinkVertically(
                animationSpec = tween(300, easing = FastOutSlowInEasing),
                shrinkTowards = Alignment.Top
            ) + fadeOut(animationSpec = tween(300))
        ) {
            // 使用 ReorderableColumn 实现引用标签的拖拽排序
            Column(modifier = Modifier.padding(start = 24.dp)) {
                val referencedTagsList = remember(tagWithChildren.referencedTags) {
                    tagWithChildren.referencedTags.sortedBy { it.sortOrder }
                }
                
                // 合并pending引用（乐观更新）
                val pendingRefs = viewModel.tagViewModel.tagState.pendingTagReferences[tagWithChildren.tag.id] ?: emptyList()
                val combinedList = remember(referencedTagsList, pendingRefs) {
                    referencedTagsList + pendingRefs.map { pending ->
                        TagReferenceEntity(
                            parentTagId = tagWithChildren.tag.id,
                            childTagId = pending.id,
                            sortOrder = Int.MAX_VALUE
                        )
                    }
                }
                
                ReorderableColumn(
                    list = combinedList,
                    onSettle = { fromIndex, toIndex ->
                        // 更新引用标签的排序
                        viewModel.moveChildTag(tagWithChildren.tag.id, fromIndex, toIndex)
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { index, ref, isDragging ->
                    key(ref.childTagId) {
                        ReorderableItem {
                            if (ref.childTagId < 0) {
                                // Pending引用：显示loading态
                                PendingReferenceItem(
                                    name = pendingRefs.find { it.id == ref.childTagId }?.name ?: "加载中...",
                                    level = level + 1
                                )
                            } else {
                                ReferencedTagTreeItem(
                                    parentTagId = tagWithChildren.tag.id,
                                    childTagId = ref.childTagId,
                                    viewModel = viewModel,
                                    level = level + 1,
                                    useReferencedTagExpansion = true,
                                    reorderableScope = this@ReorderableItem,
                                    onOpenSubTagAlbum = onOpenSubTagAlbum,
                                    onOpenTagAlbum = onOpenTagAlbum
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
fun PendingReferenceItem(name: String, level: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (level * 24).dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CircularProgressIndeterminate(
            size = 12.dp,
            strokeWidth = 1.5.dp,
            colors = ProgressColors.monochrome(MaterialTheme.colorScheme.primary.copy(alpha = 0.7f))
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = name,
            fontSize = MaterialTheme.typography.bodyMedium.fontSize,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
            fontStyle = FontStyle.Italic
        )
    }
}

@Composable
fun ReferencedTagTreeItem(
    parentTagId: Long,
    childTagId: Long,
    viewModel: MainViewModel,
    level: Int,
    useReferencedTagExpansion: Boolean = false,
    reorderableScope: ReorderableListItemScope? = null,
    onOpenSubTagAlbum: ((Long) -> Unit)? = null,
    onOpenTagAlbum: ((Long) -> Unit)? = null
) {
    var childWithChildren by remember(childTagId) { mutableStateOf<TagWithChildren?>(null) }
    // 监听标签引用刷新触发器，当添加或移除引用时重新加载数据
    LaunchedEffect(childTagId, viewModel.tagViewModel.tagReferenceRefreshTrigger) {
        childWithChildren = viewModel.getTagWithChildrenForUi(childTagId)
    }

    if (childWithChildren == null) {
        // 回退：仅展示占位文本
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Filled.Tag,
                contentDescription = null,
                modifier = Modifier.size(12.dp),
                tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "#${childTagId}",
                fontSize = MaterialTheme.typography.labelMedium.fontSize,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                fontStyle = FontStyle.Italic
            )
        }
        return
    }

    SwipeToRemoveReferenceItem(
        parentTagId = parentTagId,
        tagWithChildren = childWithChildren!!,
        viewModel = viewModel,
        useReferencedTagExpansion = useReferencedTagExpansion,
        reorderableScope = reorderableScope,
        onOpenSubTagAlbum = onOpenSubTagAlbum,
        onOpenTagAlbum = onOpenTagAlbum
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SwipeToRemoveReferenceItem(
    parentTagId: Long,
    tagWithChildren: TagWithChildren,
    viewModel: MainViewModel,
    useReferencedTagExpansion: Boolean = false,
    reorderableScope: ReorderableListItemScope? = null,
    onOpenSubTagAlbum: ((Long) -> Unit)? = null,
    onOpenTagAlbum: ((Long) -> Unit)? = null
) {
    var offsetX by remember { mutableStateOf(0f) }
    var isReveal by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val btnWidth = with(density) { 80.dp.toPx() }

    fun reset() {
        offsetX = 0f
        isReveal = false
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        if (offsetX < -btnWidth / 2) {
                            offsetX = -btnWidth
                            isReveal = true
                        } else {
                            reset()
                        }
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        val newOffset = offsetX + dragAmount
                        offsetX = newOffset.coerceIn(-btnWidth, 0f)
                    }
                )
            }
    ) {
        if (isReveal || offsetX < -10) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(StatusColors.Warning)
                    .padding(end = 16.dp),
                contentAlignment = Alignment.CenterEnd
            ) {
                IconButton(onClick = {
                    viewModel.removeTagReferenceWithUndo(parentTagId, tagWithChildren.tag.id)
                    reset()
                }) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = "移除引用",
                        tint = Color.White
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .offset { IntOffset(offsetX.roundToInt(), 0) }
                .fillMaxWidth()
                .clip(RoundedCornerShape(4.dp))
                .background(MaterialTheme.colorScheme.surface)
        ) {
            TagItem(
                tagWithChildren = tagWithChildren,
                viewModel = viewModel,
                level = 1,
                useReferencedTagExpansion = useReferencedTagExpansion,
                reorderableScope = reorderableScope,
                onOpenSubTagAlbum = onOpenSubTagAlbum,
                onOpenTagAlbum = onOpenTagAlbum
            )
        }
    }
}

