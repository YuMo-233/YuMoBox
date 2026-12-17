package com.example.yumoflatimagemanager.ui.drawer.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.model.TagGroupData
import com.example.yumoflatimagemanager.feature.tag.TagViewModelNew
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.ui.components.rememberReduceMotion
import com.example.yumoflatimagemanager.ui.theme.Elevation
import com.example.yumoflatimagemanager.ui.theme.FontSizes
import com.example.yumoflatimagemanager.ui.theme.MotionMillis
import com.example.yumoflatimagemanager.ui.theme.Radius
import com.example.yumoflatimagemanager.ui.theme.Sizes
import com.example.yumoflatimagemanager.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import sh.calvin.reorderable.ReorderableCollectionItemScope
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/** 标签组的识别色（每个组一个，用于管理列表左侧的色条）。 */
private val tagGroupColors = listOf(
    0xFF5B8DEF, 0xFF34C759, 0xFFFF9500, 0xFFAF5DE8, 0xFFFF2D55,
    0xFF00C7BE, 0xFFFF6480, 0xFF5856D6, 0xFF007AFF, 0xFFE86D1A
)

private fun tagGroupColor(index: Int): Color = Color(tagGroupColors[index % tagGroupColors.size])

/**
 * 标签组导航：一行可横滑的组胶囊（44dp）+ 固定在右侧的「＋ 新建组 / ▾ 组管理」两个 40dp 按钮。
 *
 * 布局上把胶囊列和按钮列做成 Row 里的兄弟节点：胶囊列 `weight(1f)` 只吃剩余宽度，
 * 按钮列固定宽度贴右——所以无论组有多少个、名字多长，两个按钮都**不可能**压到胶囊上
 * （旧实现用 IconButton 的 32dp 圆 + min-touch 扩展，视觉上互相叠、还压住最后一个胶囊）。
 */
@Composable
fun TagGroupNavigationBar(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier
) {
    val tagGroups by viewModel.tagViewModel.tagGroupsFlow.collectAsState(initial = emptyList())
    val tagViewModel = viewModel.tagViewModel

    val selectedTagGroupId by remember {
        derivedStateOf { tagViewModel.selectedTagGroupId }
    }

    var showCreateDialog by remember { mutableStateOf(false) }
    var newGroupName by remember { mutableStateOf("") }

    var showRenameDialog by remember { mutableStateOf(false) }
    var selectedTagGroup by remember { mutableStateOf<TagGroupData?>(null) }
    var renameGroupName by remember { mutableStateOf("") }

    var allTags by remember { mutableStateOf<List<TagEntity>>(emptyList()) }
    var selectedTags by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var tagSearchQuery by remember { mutableStateOf("") }

    var isManagementExpanded by remember { mutableStateOf(false) }
    var showHelpDialog by remember { mutableStateOf(false) }

    val coroutineScope = rememberCoroutineScope()
    val colors = drawerColors()
    val reduceMotion = rememberReduceMotion()

    val expandButtonRotation by animateFloatAsState(
        targetValue = if (isManagementExpanded) 180f else 0f,
        animationSpec = tween(durationMillis = if (reduceMotion) 0 else MotionMillis.STATE),
        label = "group_manage_chevron",
    )

    /** 双击（或管理列表点击）标签组 → 打开编辑弹窗并预加载可选标签。 */
    fun openGroupEditor(group: TagGroupData) {
        selectedTagGroup = group
        renameGroupName = group.name
        coroutineScope.launch {
            try {
                val tagsWithChildren = viewModel.tagsFlow.first()
                val tagEntities = mutableListOf<TagEntity>()
                tagsWithChildren.forEach { tagWithChild -> tagEntities.add(tagWithChild.tag) }
                allTags = tagEntities.distinctBy { it.id }.sortedBy { it.name }
                val tagsInGroup = tagViewModel.getTagsByTagGroupId(group.id)
                selectedTags = tagsInGroup.map { it.id }.toSet()
            } catch (e: Exception) {
                allTags = emptyList()
                selectedTags = emptySet()
            }
        }
        showRenameDialog = true
    }

    Column(modifier = modifier) {
        // ── 组导航行（44dp）：胶囊列 weight(1f) + 右侧两个固定 40dp 按钮 ──
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(Sizes.rowNav),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val rowState = rememberLazyListState()
            var hasInitialized by remember { mutableStateOf(false) }
            LaunchedEffect(selectedTagGroupId, tagGroups) {
                if (!hasInitialized && selectedTagGroupId != null && tagGroups.isNotEmpty()) {
                    val targetIndex = tagGroups.indexOfFirst { it.id == selectedTagGroupId }
                    if (targetIndex >= 0) {
                        rowState.animateScrollToItem(targetIndex)
                        hasInitialized = true
                    }
                }
            }

            if (tagGroups.isEmpty()) {
                // 一个分组都没有时，空白一行会让人以为导航坏了——给一句指路文案占位。
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(Sizes.rowNav)
                        .padding(start = Spacing.lg),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = "点 ＋ 新建分组",
                        fontSize = FontSizes.section,
                        color = colors.secondary,
                        maxLines = 1,
                    )
                }
            } else {
                LazyRow(
                    state = rowState,
                    modifier = Modifier
                        .weight(1f)
                        .height(Sizes.rowNav),
                    horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                    verticalAlignment = Alignment.CenterVertically,
                    contentPadding = PaddingValues(start = Spacing.lg, end = Spacing.sm),
                ) {
                    items(tagGroups, key = { it.id }) { group ->
                        TagGroupChip(
                            name = group.name,
                            isSelected = group.id == selectedTagGroupId,
                            onClick = { tagViewModel.selectTagGroup(group.id) },
                            onDoubleClick = {
                                if (!group.isDefault) openGroupEditor(group)
                            },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.padding(end = Spacing.lg),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DrawerIconButton(
                    icon = Icons.Filled.Add,
                    contentDescription = "新建标签组",
                    onClick = { showCreateDialog = true },
                    size = Sizes.touchMin,
                    iconSize = Sizes.iconLg,
                    containerColor = colors.chipBg,
                    contentColor = colors.body,
                )
                DrawerIconButton(
                    icon = Icons.Filled.ExpandMore,
                    contentDescription = if (isManagementExpanded) "收起标签组管理" else "展开标签组管理",
                    onClick = { isManagementExpanded = !isManagementExpanded },
                    size = Sizes.touchMin,
                    iconSize = Sizes.iconLg,
                    containerColor = if (isManagementExpanded) colors.selectedChipBg else colors.chipBg,
                    contentColor = if (isManagementExpanded) colors.accentText else colors.body,
                    modifier = Modifier.rotate(expandButtonRotation),
                )
            }
        }

        // ── 组管理区（可折叠）：40dp 头部 + 56dp 组行列表（长按手柄拖拽排序） ──
        AnimatedVisibility(
            visible = isManagementExpanded,
            enter = if (reduceMotion) {
                fadeIn(animationSpec = tween(0))
            } else {
                expandVertically(animationSpec = tween(MotionMillis.EXPAND, easing = FastOutSlowInEasing)) +
                    fadeIn(animationSpec = tween(MotionMillis.EXPAND))
            },
            exit = if (reduceMotion) {
                fadeOut(animationSpec = tween(0))
            } else {
                shrinkVertically(animationSpec = tween(MotionMillis.EXPAND, easing = FastOutSlowInEasing)) +
                    fadeOut(animationSpec = tween(MotionMillis.EXPAND))
            },
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                // 头部 40dp：标题 13sp 次要色 weight(1f) + 帮助 40dp + 「完成」文字按钮 40dp
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(Sizes.rowGroupManageHeader)
                        .padding(start = Spacing.lg),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "标签组管理",
                        fontSize = FontSizes.section,
                        color = colors.secondary,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    DrawerIconButton(
                        icon = Icons.AutoMirrored.Filled.HelpOutline,
                        contentDescription = "标签组管理帮助",
                        onClick = { showHelpDialog = true },
                        size = Sizes.touchMin,
                        iconSize = Sizes.iconLg,
                        contentColor = colors.secondary,
                    )
                    DrawerTextButton(
                        text = "完成",
                        onClick = { isManagementExpanded = false },
                        contentColor = colors.accentText,
                        modifier = Modifier.padding(end = Spacing.sm),
                    )
                }

                ReorderableGroupList(
                    tagGroups = tagGroups,
                    tagViewModel = tagViewModel,
                    selectedTagGroupId = selectedTagGroupId,
                    onGroupClick = { group -> openGroupEditor(group) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = Sizes.groupManageListMax),
                )
            }
        }
    }

    // ── 弹窗（保持原行为不变） ──
    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text(text = "新建标签组") },
            text = {
                OutlinedTextField(
                    value = newGroupName,
                    onValueChange = { newGroupName = it },
                    label = { Text(text = "标签组名称") },
                    placeholder = { Text(text = "输入标签组名称") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (newGroupName.isNotBlank()) {
                            tagViewModel.createTagGroup(newGroupName)
                            newGroupName = ""
                            showCreateDialog = false
                        }
                    },
                    enabled = newGroupName.isNotBlank()
                ) {
                    Text(text = "创建")
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) {
                    Text(text = "取消")
                }
            }
        )
    }

    if (showRenameDialog && selectedTagGroup != null) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text(text = "编辑标签组") },
            text = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    OutlinedTextField(
                        value = renameGroupName,
                        onValueChange = { renameGroupName = it },
                        label = { Text(text = "标签组名称") },
                        placeholder = { Text(text = "输入标签组新名称") },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    Text(
                        text = "标签选择",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )

                    OutlinedTextField(
                        value = tagSearchQuery,
                        onValueChange = { tagSearchQuery = it },
                        label = { Text(text = "搜索标签") },
                        placeholder = { Text(text = "输入标签名称") },
                        modifier = Modifier.fillMaxWidth()
                    )

                    Spacer(modifier = Modifier.height(8.dp))

                    val tagScrollState = rememberScrollState()

                    val matchedTags = remember(tagSearchQuery, allTags) {
                        if (tagSearchQuery.isBlank()) {
                            allTags
                        } else {
                            allTags.mapNotNull { tag ->
                                val result = com.example.yumoflatimagemanager.utils.PinyinUtils.matchMultiTerm(listOf(tag.name), tagSearchQuery)
                                if (result.matched) tag to result.score else null
                            }.sortedByDescending { it.second }.map { it.first }
                        }
                    }

                    @OptIn(ExperimentalLayoutApi::class)
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(tagScrollState),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        matchedTags.forEach { tag ->
                            val isSelected = selectedTags.contains(tag.id)
                            val backgroundColor = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            }
                            val contentColor = if (isSelected) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }

                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = backgroundColor,
                                contentColor = contentColor,
                                tonalElevation = Elevation.Flat,
                                shadowElevation = Elevation.Flat,
                                border = if (isSelected) {
                                    BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                                } else null,
                                onClick = {
                                    selectedTags = if (isSelected) {
                                        selectedTags - tag.id
                                    } else {
                                        selectedTags + tag.id
                                    }
                                }
                            ) {
                                Text(
                                    text = tag.name,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                }
            },
            confirmButton = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            selectedTagGroup?.let { group ->
                                if (!group.isDefault) {
                                    tagViewModel.deleteTagGroupWithUndo(group)
                                    renameGroupName = ""
                                    selectedTags = emptySet()
                                    tagSearchQuery = ""
                                    showRenameDialog = false
                                }
                            }
                        },
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        )
                    ) {
                        Text(text = "删除标签组")
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            renameGroupName = ""
                            selectedTags = emptySet()
                            tagSearchQuery = ""
                            showRenameDialog = false
                        }) {
                            Text(text = "取消")
                        }

                        TextButton(
                            onClick = {
                                if (renameGroupName.isNotBlank()) {
                                    selectedTagGroup?.let {
                                        val tagGroupId = it.id
                                        coroutineScope.launch {
                                            try {
                                                tagViewModel.renameTagGroup(it, renameGroupName)
                                                val currentTagsInGroup = tagViewModel.getTagsByTagGroupId(tagGroupId)
                                                val currentTagIds = currentTagsInGroup.map { it.id }.toSet()
                                                val tagsToAdd = selectedTags - currentTagIds
                                                val tagsToRemove = currentTagIds - selectedTags
                                                tagsToAdd.forEach { tagId ->
                                                    tagViewModel.addTagToTagGroup(tagId, tagGroupId)
                                                }
                                                tagsToRemove.forEach { tagId ->
                                                    tagViewModel.removeTagFromTagGroup(tagId, tagGroupId)
                                                }
                                                withContext(Dispatchers.Main) {
                                                    renameGroupName = ""
                                                    selectedTags = emptySet()
                                                    tagSearchQuery = ""
                                                    showRenameDialog = false
                                                }
                                            } catch (e: Exception) {
                                                withContext(Dispatchers.Main) {
                                                    AppMessageBus.show("保存标签组失败: ${e.message}")
                                                }
                                                e.printStackTrace()
                                            }
                                        }
                                    }
                                }
                            },
                            enabled = renameGroupName.isNotBlank()
                        ) {
                            Text(text = "确定")
                        }
                    }
                }
            },
            dismissButton = null
        )
    }

    if (showHelpDialog) {
        AlertDialog(
            onDismissRequest = { showHelpDialog = false },
            title = {
                Text(
                    text = "标签组管理",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    HelpItem(
                        title = "筛选标签",
                        description = "单击某个标签组，抽屉只显示该组标签"
                    )
                    HelpItem(
                        title = "管理标签组",
                        description = "展开管理面板后，可拖拽排序、新建、重命名或删除"
                    )
                    HelpItem(
                        title = "编辑标签组",
                        description = "双击标签组（默认组除外），或在管理面板点一下，可分配或移除标签"
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showHelpDialog = false }) {
                    Text("知道了")
                }
            }
        )
    }
}

/**
 * 组胶囊：外层 40dp 触控区（高 40dp、宽至少 40dp），内层 32dp 高的可见药丸。
 *
 * 选中态三重表达（不只靠颜色）：品牌 12% 底 + 1dp 品牌描边 + 字重加粗；
 * 未选中：中性 6% 底 + 1dp 发丝线。文字色用 [DrawerColors.accentText]，保证在 12% 品牌底上仍 ≥4.5:1。
 * 双击（300ms 内两下）保留旧交互：非默认组 → 编辑弹窗。
 */
@Composable
private fun TagGroupChip(
    name: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    onDoubleClick: () -> Unit,
) {
    val colors = drawerColors()
    // 圆角矩形（8dp）而非全圆药丸：全圆太「胶囊」，与按钮/搜索框的圆角阶梯不统一。
    val pill = RoundedCornerShape(Radius.sm)
    var lastClickTime by remember { mutableStateOf(0L) }

    Box(
        modifier = Modifier
            .height(Sizes.chipTouch)
            .clip(pill)
            .clickable {
                val now = System.currentTimeMillis()
                val isDouble = now - lastClickTime < ChipDoubleClickWindowMillis
                lastClickTime = now
                if (isDouble) onDoubleClick() else onClick()
            }
            .semantics {
                contentDescription = "标签组 $name"
                stateDescription = if (isSelected) "已选中" else "未选中"
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .widthIn(min = Sizes.touchMin)
                .height(Sizes.chipVisual)
                .clip(pill)
                .background(if (isSelected) colors.selectedChipBg else colors.chipBg)
                .border(
                    width = 1.dp,
                    color = if (isSelected) colors.accentText else colors.hairline,
                    shape = pill,
                )
                .padding(horizontal = Spacing.md),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = name,
                fontSize = FontSizes.body,
                fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                color = if (isSelected) colors.accentText else colors.body,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private const val ChipDoubleClickWindowMillis = 300L

/**
 * 组管理列表：56dp 组行，长按右侧手柄拖拽排序（持久化或内存重排都走 [TagViewModelNew.reorderTagGroups]）。
 */
@Composable
private fun ReorderableGroupList(
    tagGroups: List<TagGroupData>,
    tagViewModel: TagViewModelNew,
    selectedTagGroupId: Long?,
    onGroupClick: (TagGroupData) -> Unit,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    var localTagGroups by remember(tagGroups) { mutableStateOf(tagGroups) }
    val listUpdatedChannel = remember { Channel<Unit>(Channel.CONFLATED) }

    val reorderableState = rememberReorderableLazyListState(listState) { from, to ->
        if (from.index in localTagGroups.indices && to.index in localTagGroups.indices) {
            val newGroups = localTagGroups.toMutableList().apply {
                add(to.index, removeAt(from.index))
            }
            localTagGroups = newGroups
            coroutineScope.launch {
                tagViewModel.reorderTagGroups(localTagGroups)
                listUpdatedChannel.send(Unit)
            }
        }
    }

    LaunchedEffect(tagGroups) {
        val localIds = localTagGroups.map { it.id }
        val newIds = tagGroups.map { it.id }
        if (localIds != newIds) {
            withTimeoutOrNull(100) { listUpdatedChannel.receive() }
            localTagGroups = tagGroups
        }
    }

    LazyColumn(state = listState, modifier = modifier) {
        items(items = localTagGroups, key = { it.id }) { group ->
            ReorderableItem(reorderableState, key = group.id) {
                TagGroupManageRow(
                    group = group,
                    index = localTagGroups.indexOf(group),
                    isSelected = group.id == selectedTagGroupId,
                    onClick = { onGroupClick(group) },
                    dragScope = this,
                )
            }
        }
    }
}

/**
 * 组管理行（56dp）：4×32dp 圆角色条 → 名称 16sp + 「N 个标签」12sp → 拖拽手柄（48dp 触控，图标 24dp）。
 *
 * 点击区与拖拽手柄是兄弟节点、互不嵌套：点整行编辑，长按手柄拖拽。
 */
@Composable
private fun TagGroupManageRow(
    group: TagGroupData,
    index: Int,
    isSelected: Boolean,
    onClick: () -> Unit,
    dragScope: ReorderableCollectionItemScope,
) {
    val colors = drawerColors()
    val bar = tagGroupColor(index)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(Sizes.rowGroup)
            .background(if (isSelected) colors.activeRowBg else Color.Transparent),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .clickable(onClick = onClick)
                .padding(start = Spacing.lg, end = Spacing.sm)
                .semantics {
                    contentDescription = "${group.name}，${group.tagIds.size} 个标签"
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(Sizes.groupSwatchWidth)
                    .height(Sizes.groupSwatchHeight)
                    .clip(RoundedCornerShape(Radius.xs))
                    .background(bar),
            )
            Spacer(modifier = Modifier.width(Spacing.md))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = group.name,
                    fontSize = FontSizes.title,
                    fontWeight = if (isSelected) FontWeight.Medium else FontWeight.Normal,
                    color = if (isSelected) colors.accentText else colors.body,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (group.isDefault) "默认标签组" else "${group.tagIds.size} 个标签",
                    fontSize = FontSizes.meta,
                    color = colors.secondary,
                    maxLines = 1,
                )
            }
        }

        Box(
            modifier = Modifier
                .size(Sizes.touchComfort)
                .then(dragScope.run { Modifier.longPressDraggableHandle() }),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Filled.DragIndicator,
                contentDescription = "拖拽排序 ${group.name}",
                tint = colors.secondary,
                modifier = Modifier.size(Sizes.iconXl),
            )
        }
        Spacer(modifier = Modifier.width(Spacing.xs))
    }
}

@Composable
private fun HelpItem(
    title: String,
    description: String
) {
    Column {
        Text(
            text = title,
            fontWeight = FontWeight.SemiBold,
            fontSize = MaterialTheme.typography.bodyMedium.fontSize,
            color = MaterialTheme.colorScheme.primary
        )
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = description,
            fontSize = MaterialTheme.typography.bodyMedium.fontSize,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
