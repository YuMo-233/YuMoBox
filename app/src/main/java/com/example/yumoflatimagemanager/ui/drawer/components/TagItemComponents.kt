package com.example.yumoflatimagemanager.ui.drawer.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.local.TagReferenceEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.ui.components.progress.CircularProgressIndeterminate
import com.example.yumoflatimagemanager.ui.components.progress.ProgressColors
import com.example.yumoflatimagemanager.ui.components.rememberReduceMotion
import com.example.yumoflatimagemanager.ui.theme.FontSizes
import com.example.yumoflatimagemanager.ui.theme.MotionMillis
import com.example.yumoflatimagemanager.ui.theme.Sizes
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.ui.theme.StatusColors
import sh.calvin.reorderable.ReorderableCollectionItemScope
import sh.calvin.reorderable.ReorderableColumn
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.ReorderableListItemScope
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
    androidx.compose.runtime.staticCompositionLocalOf<VirtualAlbumTagFilterScope?> { null }

/**
 * 标签行（56dp）。
 *
 * 行内从左到右：
 * ① 点击区（勾选圈 20dp + 标签名 16sp 单行省略）——筛选/排除的唯一点击入口；
 * ② 计数列（48dp）：有引用标签时 = 展开/收起引用树（带方向指示），否则 = 进入相册（子标签相册/标签相册）；
 * ③ 铅笔（40dp 触控，图标 24dp）= 重命名；
 * ④ 加号（40dp 触控，图标 24dp）= 添加引用。
 *
 * 为什么把"相册入口"和"展开"合并到计数列：设计规范给定的一行只有这四个位置，
 * 而 320dp 抽屉扣掉左右内边距后，每多一个 40dp 按钮就吃掉 2.5 个汉字的名字宽度。
 * 合并规则按"这一列表达这个标签包含什么"来定——有引用的标签点开看引用树（引用树里每个
 * 子标签照样能进自己的相册），没有引用的标签点开就是它的相册；语义一致，且仍然只有一个可点控件。
 *
 * 可点控件一律是兄弟节点（点击区 / 计数列 / 铅笔 / 加号），不嵌套，故矩形天然不相交。
 */
@Composable
fun TagItem(
    tagWithChildren: TagWithChildren,
    viewModel: MainViewModel,
    level: Int = 0,
    onClickOutside: (() -> Unit)? = null,
    useReferencedTagExpansion: Boolean = false,
    reorderableScope: Any? = null,
    onOpenSubTagAlbum: ((Long) -> Unit)? = null,
    onOpenTagAlbum: ((Long) -> Unit)? = null
) {
    val tag = tagWithChildren.tag
    val virtualAlbumScope = LocalVirtualAlbumTagFilterScope.current
    val colors = drawerColors()
    val reduceMotion = rememberReduceMotion()

    val isTagActive = virtualAlbumScope?.activeTagIds?.contains(tag.id)
        ?: viewModel.tagViewModel.activeTagFilterIds.contains(tag.id)
    val isTagExcluded = virtualAlbumScope?.excludedTagIds?.contains(tag.id)
        ?: viewModel.tagViewModel.excludedTagIds.contains(tag.id)
    val isExpanded = if (useReferencedTagExpansion) {
        viewModel.tagViewModel.expandedReferencedTagIds.contains(tag.id)
    } else {
        viewModel.tagViewModel.expandedTagIds.contains(tag.id)
    }
    val hasChildren = tagWithChildren.children.isNotEmpty() || tagWithChildren.referencedTags.isNotEmpty()
    val canExpandReferences = tagWithChildren.referencedTags.isNotEmpty()
    val stats = viewModel.tagViewModel.tagStatistics[tag.id]

    var lastClickTime by remember { mutableStateOf(0L) }

    // 关键：为"本体/引用"两类同 id 标签提供不同的组合键，防止 Compose 复用状态导致两者联动
    key("${if (useReferencedTagExpansion) "ref" else "base"}-${tag.id}") {
        val rowBackground = when {
            isTagExcluded -> colors.excludedRowBg
            isTagActive -> colors.activeRowBg
            else -> Color.Transparent
        }
        val nameColor = when {
            isTagExcluded -> colors.secondary
            isTagActive -> colors.accentText
            else -> colors.body
        }

        val dragModifier: Modifier = when (reorderableScope) {
            is ReorderableCollectionItemScope -> reorderableScope.run { Modifier.longPressDraggableHandle() }
            is ReorderableListItemScope -> reorderableScope.run { Modifier.longPressDraggableHandle() }
            else -> Modifier
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(Sizes.rowTag)
                    .background(rowBackground),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // ① 拖拽手柄：统一固定在最左（手势区，不是可点控件）
                if (reorderableScope != null) {
                    Box(
                        modifier = Modifier
                            .width(Sizes.dragHandleSlot)
                            .fillMaxHeight()
                            .then(dragModifier),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.DragIndicator,
                            contentDescription = "拖拽排序 ${tag.name}",
                            tint = colors.secondary,
                            modifier = Modifier.size(Sizes.iconXl),
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.width(Sizes.dragHandleSlot))
                }

                // ② 点击区：名称（整块可点，>=40dp）
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clickable {
                            onClickOutside?.invoke()

                            val currentTime = System.currentTimeMillis()
                            val isDoubleClick = currentTime - lastClickTime < DoubleClickWindowMillis
                            lastClickTime = currentTime

                            val scope = virtualAlbumScope
                            val excludedNow = scope?.excludedTagIds?.contains(tag.id)
                                ?: viewModel.tagViewModel.excludedTagIds.contains(tag.id)
                            if (isDoubleClick) {
                                // 双击：切换排除
                                scope?.onToggleExclusion?.invoke(tag.id)
                                    ?: viewModel.toggleTagExclusion(tag.id)
                            } else {
                                // 单击：激活/取消激活（排除态点一下也回到激活选择，与原行为一致）
                                if (excludedNow) {
                                    scope?.onToggleExclusion?.invoke(tag.id)
                                        ?: viewModel.toggleTagExclusion(tag.id)
                                }
                                scope?.onToggleActive?.invoke(tag.id)
                                    ?: viewModel.toggleTagFilter(tag.id)
                            }
                        }
                        .padding(
                            start = Spacing.xs + Spacing.md * level,
                            end = Spacing.sm,
                        )
                        .semantics {
                            contentDescription = when {
                                isTagExcluded -> "${tag.name}，已排除"
                                isTagActive -> "${tag.name}，已选中"
                                else -> tag.name
                            }
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = tag.name,
                        fontSize = FontSizes.title,
                        fontWeight = if (isTagActive) FontWeight.Medium else FontWeight.Normal,
                        color = nameColor,
                        textDecoration = if (isTagExcluded) TextDecoration.LineThrough else null,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }

                // ② 计数列：有引用 = 展开/收起引用树；否则 = 进入相册（不可用时只展示数字）
                val countsContent: @Composable () -> Unit = {
                    DrawerCountsColumn(
                        primary = stats?.referencedCount ?: 0,
                        total = stats?.totalImageCount ?: 0,
                    )
                }
                when {
                    canExpandReferences -> {
                        val rotation by animateFloatAsState(
                            targetValue = if (isExpanded) 90f else 0f,
                            animationSpec = tween(
                                durationMillis = if (reduceMotion) 0 else MotionMillis.EXPAND,
                                easing = FastOutSlowInEasing,
                            ),
                            label = "reference_arrow_rotation",
                        )
                        Box(
                            modifier = Modifier
                                .width(Sizes.countsColumn)
                                .fillMaxHeight()
                                .clickable {
                                    if (useReferencedTagExpansion) {
                                        viewModel.tagViewModel.toggleReferencedTagExpanded(tag.id)
                                    } else {
                                        viewModel.tagViewModel.toggleTagExpanded(tag.id)
                                    }
                                }
                                .padding(end = Spacing.sm),
                            contentAlignment = Alignment.CenterEnd,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                countsContent()
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = if (isExpanded) "折叠引用" else "展开引用",
                                    tint = colors.secondary,
                                    modifier = Modifier
                                        .size(Sizes.iconSm)
                                        .rotate(rotation),
                                )
                            }
                        }
                    }

                    onOpenSubTagAlbum != null -> Box(
                        modifier = Modifier
                            .width(Sizes.countsColumn)
                            .fillMaxHeight()
                            .semantics {
                                contentDescription = if (hasChildren) "子标签相册 ${tag.name}" else "标签相册 ${tag.name}"
                            }
                            .clickable {
                                if (hasChildren) onOpenSubTagAlbum.invoke(tag.id)
                                else onOpenTagAlbum?.invoke(tag.id)
                            }
                            .padding(end = Spacing.sm),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        countsContent()
                    }

                    else -> Box(
                        modifier = Modifier
                            .width(Sizes.countsColumn)
                            .fillMaxHeight()
                            .padding(end = Spacing.sm),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        countsContent()
                    }
                }

                // ③ 重命名
                DrawerIconButton(
                    icon = Icons.Filled.Edit,
                    contentDescription = "重命名标签 ${tag.name}",
                    onClick = { viewModel.tagViewModel.showRenameTagDialog(tag.id) },
                    size = Sizes.touchMin,
                    iconSize = Sizes.iconXl,
                    contentColor = colors.secondary,
                )

                // ④ 添加引用
                DrawerIconButton(
                    icon = Icons.Filled.Add,
                    contentDescription = "添加引用到 ${tag.name}",
                    onClick = { viewModel.tagViewModel.showAddTagReferenceDialog(tag.id) },
                    size = Sizes.touchMin,
                    iconSize = Sizes.iconXl,
                    contentColor = colors.accentText,
                )

                // ⑤ 最右：选中/排除确认状态（展示用，不是可点控件；全行对齐）
                Box(
                    modifier = Modifier
                        .width(Sizes.selectionSlot)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.Center,
                ) {
                    DrawerSelectionMark(active = isTagActive, excluded = isTagExcluded)
                }
            }

            // 引用标签列表（带动画；减少动效时直接出现，不做展开位移）
            AnimatedVisibility(
                visible = isExpanded && hasChildren,
                enter = if (reduceMotion) {
                    fadeIn(animationSpec = tween(0))
                } else {
                    expandVertically(
                        animationSpec = tween(MotionMillis.EXPAND, easing = FastOutSlowInEasing),
                        expandFrom = Alignment.Top,
                    ) + fadeIn(animationSpec = tween(MotionMillis.EXPAND))
                },
                exit = if (reduceMotion) {
                    fadeOut(animationSpec = tween(0))
                } else {
                    shrinkVertically(
                        animationSpec = tween(MotionMillis.EXPAND, easing = FastOutSlowInEasing),
                        shrinkTowards = Alignment.Top,
                    ) + fadeOut(animationSpec = tween(MotionMillis.EXPAND))
                },
            ) {
                if (canExpandReferences) {
                    ReferencedTagList(
                        parentTagId = tag.id,
                        tagWithChildren = tagWithChildren,
                        viewModel = viewModel,
                        level = level,
                        useReferencedTagExpansion = useReferencedTagExpansion,
                        onOpenSubTagAlbum = onOpenSubTagAlbum,
                        onOpenTagAlbum = onOpenTagAlbum,
                    )
                }
            }
        }
    }
}

/** 双击判定窗口（毫秒）：与原实现一致。 */
private const val DoubleClickWindowMillis = 300L

/** 父标签展开后的引用标签列表（可长按拖拽排序）。 */
@Composable
private fun ReferencedTagList(
    parentTagId: Long,
    tagWithChildren: TagWithChildren,
    viewModel: MainViewModel,
    level: Int,
    useReferencedTagExpansion: Boolean,
    onOpenSubTagAlbum: ((Long) -> Unit)?,
    onOpenTagAlbum: ((Long) -> Unit)?,
) {
    val referencedTagsList = remember(tagWithChildren.referencedTags) {
        tagWithChildren.referencedTags.sortedBy { it.sortOrder }
    }
    // 合并 pending 引用（乐观更新）
    val pendingRefs = viewModel.tagViewModel.tagState.pendingTagReferences[parentTagId] ?: emptyList()
    val combinedList = remember(referencedTagsList, pendingRefs) {
        referencedTagsList + pendingRefs.map { pending ->
            TagReferenceEntity(
                parentTagId = parentTagId,
                childTagId = pending.id,
                sortOrder = Int.MAX_VALUE,
            )
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        ReorderableColumn(
            list = combinedList,
            onSettle = { fromIndex, toIndex -> viewModel.moveChildTag(parentTagId, fromIndex, toIndex) },
            modifier = Modifier.fillMaxWidth(),
        ) { _, ref, _ ->
            key(ref.childTagId) {
                ReorderableItem {
                    if (ref.childTagId < 0) {
                        PendingReferenceItem(
                            name = pendingRefs.firstOrNull { it.id == ref.childTagId }?.name ?: "加载中…",
                            level = level + 1,
                        )
                    } else {
                        ReferencedTagTreeItem(
                            parentTagId = parentTagId,
                            childTagId = ref.childTagId,
                            viewModel = viewModel,
                            level = level + 1,
                            useReferencedTagExpansion = useReferencedTagExpansion,
                            reorderableScope = this@ReorderableItem,
                            onOpenSubTagAlbum = onOpenSubTagAlbum,
                            onOpenTagAlbum = onOpenTagAlbum,
                        )
                    }
                }
            }
        }
    }
}

/** 引用标签仍在加载时占位（乐观更新）。 */
@Composable
fun PendingReferenceItem(name: String, level: Int) {
    val colors = drawerColors()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(Sizes.rowTag)
            .padding(start = Spacing.lg + Spacing.lg * level, end = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndeterminate(
            size = Sizes.iconSm,
            strokeWidth = 1.5.dp,
            colors = ProgressColors.monochrome(colors.accentText),
        )
        Spacer(modifier = Modifier.width(Spacing.sm))
        Text(
            text = name,
            fontSize = FontSizes.body,
            color = colors.secondary,
            fontStyle = FontStyle.Italic,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 引用标签行：先取回子标签树，取不到时降级成占位文本。 */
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
    val colors = drawerColors()
    var childWithChildren by remember(childTagId) { androidx.compose.runtime.mutableStateOf<TagWithChildren?>(null) }
    androidx.compose.runtime.LaunchedEffect(
        childTagId,
        viewModel.tagViewModel.tagReferenceRefreshTrigger,
    ) {
        childWithChildren = viewModel.getTagWithChildrenForUi(childTagId)
    }

    val loaded = childWithChildren
    if (loaded == null) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(Sizes.rowTag)
                .padding(start = Spacing.lg + Spacing.lg * level, end = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Filled.Tag,
                contentDescription = null,
                modifier = Modifier.size(Sizes.iconSm),
                tint = colors.accentText,
            )
            Spacer(modifier = Modifier.width(Spacing.sm))
            Text(
                text = "#$childTagId",
                fontSize = FontSizes.body,
                color = colors.secondary,
                fontStyle = FontStyle.Italic,
            )
        }
        return
    }

    SwipeToRemoveReferenceItem(
        parentTagId = parentTagId,
        tagWithChildren = loaded,
        viewModel = viewModel,
        useReferencedTagExpansion = useReferencedTagExpansion,
        reorderableScope = reorderableScope,
        onOpenSubTagAlbum = onOpenSubTagAlbum,
        onOpenTagAlbum = onOpenTagAlbum,
    )
}

/**
 * 引用标签行 + 左滑露出「移除引用」。
 *
 * 移除引用是引用关系上唯一的删除入口（添加引用在对话框里做，移除只能在这里），
 * 所以左滑动作要保留；露出区用警告色 + 48dp 图标按钮。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SwipeToRemoveReferenceItem(
    parentTagId: Long,
    tagWithChildren: TagWithChildren,
    viewModel: MainViewModel,
    useReferencedTagExpansion: Boolean = false,
    reorderableScope: ReorderableListItemScope? = null,
    onOpenSubTagAlbum: ((Long) -> Unit)? = null,
    onOpenTagAlbum: ((Long) -> Unit)? = null,
) {
    var offsetX by remember { mutableStateOf(0f) }
    var isReveal by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val btnWidth = with(density) { 80.dp.toPx() }
    val colors = drawerColors()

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
                        offsetX = (offsetX + dragAmount).coerceIn(-btnWidth, 0f)
                    },
                )
            },
    ) {
        if (isReveal || offsetX < -10) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(colors.dangerFill)
                    .padding(end = Spacing.lg),
                contentAlignment = Alignment.CenterEnd,
            ) {
                DrawerIconButton(
                    icon = Icons.Filled.Delete,
                    contentDescription = "移除引用 ${tagWithChildren.tag.name}",
                    onClick = {
                        viewModel.removeTagReference(parentTagId, tagWithChildren.tag.id)
                        reset()
                    },
                    size = Sizes.touchComfort,
                    iconSize = Sizes.iconXl,
                    contentColor = Color.White,
                )
            }
        }

        Box(
            modifier = Modifier
                .offset { IntOffset(offsetX.roundToInt(), 0) }
                .fillMaxWidth()
                .clip(RoundedCornerShape(0.dp))
                .background(colors.surface),
        ) {
            TagItem(
                tagWithChildren = tagWithChildren,
                viewModel = viewModel,
                level = 1,
                useReferencedTagExpansion = useReferencedTagExpansion,
                reorderableScope = reorderableScope,
                onOpenSubTagAlbum = onOpenSubTagAlbum,
                onOpenTagAlbum = onOpenTagAlbum,
            )
        }
    }
}
