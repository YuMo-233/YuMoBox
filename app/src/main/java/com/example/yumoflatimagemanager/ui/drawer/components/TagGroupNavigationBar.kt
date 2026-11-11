package com.example.yumoflatimagemanager.ui.drawer.components

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.yumoflatimagemanager.ui.theme.Elevation
import com.example.yumoflatimagemanager.ui.theme.Radius
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.model.TagGroupData
import com.example.yumoflatimagemanager.feature.tag.TagViewModelNew
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.ReorderableCollectionItemScope
import sh.calvin.reorderable.rememberReorderableLazyGridState

private val tagGroupColors = listOf(
    0xFF5B8DEF to 0xFFE8EEFF,
    0xFF34C759 to 0xFFE3F7E8,
    0xFFFF9500 to 0xFFFFF0E0,
    0xFFAF5DE8 to 0xFFF0E3FF,
    0xFFFF2D55 to 0xFFFFE3E8,
    0xFF00C7BE to 0xFFE0F7F5,
    0xFFFF6480 to 0xFFFFE8EC,
    0xFF5856D6 to 0xFFE8E8FF,
    0xFF007AFF to 0xFFE0F0FF,
    0xFFE86D1A to 0xFFFFF0E0
)

private fun tagGroupColor(index: Int): Pair<Color, Color> {
    val (accent, bg) = tagGroupColors[index % tagGroupColors.size]
    return Color(accent) to Color(bg)
}

@Composable
fun TagGroupNavigationBar(
    viewModel: MainViewModel,
    modifier: Modifier = Modifier,
    // 页面级 Snackbar 状态（由调用方提供并挂到 SnackbarHost 上）。
    // 不要在这里临时 new：没有对应 Host 时消息不会显示。
    snackbarHostState: SnackbarHostState? = null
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

    val expandButtonRotation by animateFloatAsState(
        targetValue = if (isManagementExpanded) 180f else 0f,
        animationSpec = tween(durationMillis = 300)
    )

    Column(modifier = modifier) {
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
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

            LazyRow(
                state = rowState,
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                contentPadding = PaddingValues(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp)
            ) {
                items(tagGroups, key = { it.id }) {
                    TagGroupChip(
                        tagGroup = it,
                        isSelected = it.id == selectedTagGroupId,
                        onClick = {
                            tagViewModel.selectTagGroup(it.id)
                        },
                        onDoubleClick = {
                            if (it.isDefault) return@TagGroupChip
                            selectedTagGroup = it
                            renameGroupName = it.name
                            coroutineScope.launch {
                                try {
                                    val tagsWithChildren = viewModel.tagsFlow.first()
                                    val tagEntities = mutableListOf<TagEntity>()
                                    tagsWithChildren.forEach { tagWithChild ->
                                        tagEntities.add(tagWithChild.tag)
                                    }
                                    allTags = tagEntities.distinctBy { it.id }.sortedBy { it.name }
                                    val tagsInGroup = tagViewModel.getTagsByTagGroupId(it.id)
                                    val tagIdsInGroup = tagsInGroup.map { it.id }.toSet()
                                    selectedTags = tagIdsInGroup
                                } catch (e: Exception) {
                                    allTags = emptyList()
                                    selectedTags = emptySet()
                                }
                            }
                            showRenameDialog = true
                        }
                    )
                }
            }

            Row(
                modifier = Modifier.padding(end = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = { showCreateDialog = true },
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = "新建标签组",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }

                IconButton(
                    onClick = { isManagementExpanded = !isManagementExpanded },
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer)
                ) {
                    Icon(
                        imageVector = Icons.Filled.ExpandMore,
                        contentDescription = if (isManagementExpanded) "收起管理" else "展开管理",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.rotate(expandButtonRotation)
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = isManagementExpanded,
            enter = expandVertically(animationSpec = tween(300)) + fadeIn(animationSpec = tween(200)),
            exit = shrinkVertically(animationSpec = tween(300)) + fadeOut(animationSpec = tween(200))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.xs, vertical = Spacing.sm),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "标签组管理",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { showHelpDialog = true },
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                            contentDescription = "帮助",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    TextButton(
                        onClick = { isManagementExpanded = false }
                    ) {
                        Text("完成", style = MaterialTheme.typography.labelLarge)
                    }
                }

                ReorderableTagGroupGrid(
                    tagGroups = tagGroups,
                    tagViewModel = tagViewModel,
                    selectedTagGroupId = selectedTagGroupId,
                    onTagGroupClick = { tagGroup ->
                        tagViewModel.selectTagGroup(tagGroup.id)
                    },
                    onTagGroupDoubleClick = { tagGroup ->
                        if (!tagGroup.isDefault) {
                            selectedTagGroup = tagGroup
                            renameGroupName = tagGroup.name
                            coroutineScope.launch {
                                try {
                                    val tagsWithChildren = viewModel.tagsFlow.first()
                                    val tagEntities = mutableListOf<TagEntity>()
                                    tagsWithChildren.forEach { tagWithChild ->
                                        tagEntities.add(tagWithChild.tag)
                                    }
                                    allTags = tagEntities.distinctBy { it.id }.sortedBy { it.name }
                                    val tagsInGroup = tagViewModel.getTagsByTagGroupId(tagGroup.id)
                                    val tagIdsInGroup = tagsInGroup.map { it.id }.toSet()
                                    selectedTags = tagIdsInGroup
                                } catch (e: Exception) {
                                    allTags = emptyList()
                                    selectedTags = emptySet()
                                }
                            }
                            showRenameDialog = true
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp)
                )
            }
        }
    }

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

                    // 拼音搜索匹配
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
                    verticalAlignment = Alignment.CenterVertically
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
                                                    // 复用页面级 Host（调用方 TagManagerDrawer 已挂 SnackbarHost），
                                                    // 不再临时新建 state —— 原实现无对应 Host，消息会静默丢失。
                                                    snackbarHostState?.showSnackbar(
                                                        message = "保存标签组失败: ${e.message}",
                                                        actionLabel = "关闭"
                                                    )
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
                        description = "面板中可拖拽排序、新建、重命名或删除"
                    )
                    HelpItem(
                        title = "编辑标签组",
                        description = "双击标签组（默认组除外），可分配或移除标签"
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

@Composable
private fun ReorderableTagGroupGrid(
    tagGroups: List<TagGroupData>,
    tagViewModel: TagViewModelNew,
    selectedTagGroupId: Long?,
    onTagGroupClick: (TagGroupData) -> Unit,
    onTagGroupDoubleClick: (TagGroupData) -> Unit,
    modifier: Modifier = Modifier
) {
    val gridState = rememberLazyGridState()
    val coroutineScope = rememberCoroutineScope()

    var localTagGroups by remember(tagGroups) { mutableStateOf(tagGroups) }

    val listUpdatedChannel = remember { Channel<Unit>(Channel.CONFLATED) }

    val reorderableState = rememberReorderableLazyGridState(gridState) { from, to ->
        if (from.index in localTagGroups.indices && to.index in localTagGroups.indices) {
            val newTagGroups = localTagGroups.toMutableList().apply {
                add(to.index, removeAt(from.index))
            }
            localTagGroups = newTagGroups

            coroutineScope.launch {
                tagViewModel.reorderTagGroups(localTagGroups)
                listUpdatedChannel.send(Unit)
            }
        }
    }

    LaunchedEffect(tagGroups) {
        val localTagGroupIds = localTagGroups.map { it.id }
        val newTagGroupIds = tagGroups.map { it.id }
        if (localTagGroupIds != newTagGroupIds) {
            withTimeoutOrNull(100) {
                listUpdatedChannel.receive()
            }
            localTagGroups = tagGroups
        }
    }

    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Fixed(3),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        modifier = modifier
    ) {
        items(
            items = localTagGroups,
            key = { tagGroup -> tagGroup.id }
        ) { tagGroup ->
            ReorderableItem(
                reorderableState,
                key = tagGroup.id
            ) { isDragging ->
                TagGroupCard(
                    tagGroup = tagGroup,
                    index = localTagGroups.indexOf(tagGroup),
                    isSelected = tagGroup.id == selectedTagGroupId,
                    onClick = { onTagGroupClick(tagGroup) },
                    onDoubleClick = { onTagGroupDoubleClick(tagGroup) },
                    isDragging = isDragging,
                    reorderableScope = this
                )
            }
        }
    }
}

@Composable
private fun TagGroupCard(
    tagGroup: TagGroupData,
    index: Int,
    isSelected: Boolean,
    onClick: () -> Unit,
    onDoubleClick: (() -> Unit)? = null,
    isDragging: Boolean = false,
    reorderableScope: ReorderableCollectionItemScope? = null
) {
    var lastClickTime by remember { mutableStateOf(0L) }
    val DOUBLE_CLICK_DELAY = 300L

    val (accentColor, bgColor) = remember(index) { tagGroupColor(index) }

    // 选中不再改变层级（改用边框表达）；只有拖拽时浮起，凸显"正在移动"
    val cardElevation by animateDpAsState(
        targetValue = if (isDragging) Elevation.Overlay else Elevation.Raised,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow)
    )

    val cardScale by animateFloatAsState(
        targetValue = if (isDragging) 1.05f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow)
    )

    Surface(
        modifier = Modifier
            .graphicsLayer(
                scaleX = cardScale,
                scaleY = cardScale
            )
            .shadow(
                elevation = cardElevation,
                shape = RoundedCornerShape(Radius.lg),
                ambientColor = if (isSelected) accentColor.copy(alpha = 0.3f) else Color.Black.copy(alpha = 0.15f),
                spotColor = if (isSelected) accentColor.copy(alpha = 0.3f) else Color.Black.copy(alpha = 0.15f)
            ),
        shape = RoundedCornerShape(Radius.lg),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = Elevation.Flat,
        shadowElevation = Elevation.Flat,
        border = if (isSelected) {
            BorderStroke(1.dp, accentColor)
        } else null
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(Radius.lg))
                .then(
                    if (reorderableScope != null) {
                        with(reorderableScope) {
                            Modifier.longPressDraggableHandle()
                        }
                    } else Modifier
                )
                .clickable {
                    val currentTime = System.currentTimeMillis()
                    if (currentTime - lastClickTime < DOUBLE_CLICK_DELAY && onDoubleClick != null) {
                        onDoubleClick()
                    } else {
                        onClick()
                    }
                    lastClickTime = currentTime
                }
        ) {
            Column {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(accentColor)
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = tagGroup.name,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = TextAlign.Start
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "${tagGroup.tagIds.size} 标签",
                            fontSize = MaterialTheme.typography.labelSmall.fontSize,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                        )

                        if (reorderableScope != null) {
                            Icon(
                                imageVector = Icons.Filled.DragHandle,
                                contentDescription = "拖拽排序",
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                            )
                        }
                    }
                }
            }

            if (isSelected) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(Spacing.xs)
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(accentColor),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = "已选中",
                        tint = Color.White,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun TagGroupChip(
    tagGroup: TagGroupData,
    isSelected: Boolean,
    onClick: () -> Unit,
    onDoubleClick: (() -> Unit)? = null
) {
    var lastClickTime by remember { mutableStateOf(0L) }
    val DOUBLE_CLICK_DELAY = 300L

    Surface(
        shape = RoundedCornerShape(20.dp),
        color = if (isSelected) MaterialTheme.colorScheme.primary
        else MaterialTheme.colorScheme.surfaceVariant,
        tonalElevation = Elevation.Flat,
        border = if (isSelected) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
        } else null,
        modifier = Modifier
            .shadow(
                elevation = Elevation.Flat,
                shape = RoundedCornerShape(20.dp),
                ambientColor = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f) else Color.Transparent,
                spotColor = if (isSelected) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f) else Color.Transparent
            )
            .clickable {
                val currentTime = System.currentTimeMillis()
                if (currentTime - lastClickTime < DOUBLE_CLICK_DELAY && onDoubleClick != null) {
                    onDoubleClick()
                } else {
                    onClick()
                }
                lastClickTime = currentTime
            }
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Text(
                text = tagGroup.name,
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                color = if (isSelected) MaterialTheme.colorScheme.onPrimary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "${tagGroup.tagIds.size}",
                fontSize = MaterialTheme.typography.labelSmall.fontSize,
                color = if (isSelected) MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.7f)
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            )
        }
    }
}
