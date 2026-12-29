package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.activity.compose.BackHandler
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import com.example.yumoflatimagemanager.ui.theme.Radius
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.ui.theme.StatusColors
import com.example.yumoflatimagemanager.ui.screens.components.SelectedTagBar
import com.example.yumoflatimagemanager.ui.screens.components.buildSelectedChips
import com.example.yumoflatimagemanager.ui.screens.components.missingSelectedTagIds
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.ui.drawer.DrawerController
import kotlinx.coroutines.flow.Flow
import com.example.yumoflatimagemanager.utils.PinyinUtils

/**
 * 全屏标签选择页面
 * 用于为多选图片添加/移除标签
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TagSelectionScreen(
    tagsFlow: Flow<List<TagWithChildren>>,
    selectedTagIds: Set<Long>,
    onToggleTag: (Long) -> Unit,
    onConfirm: () -> Unit,
    onRemove: () -> Unit,
    onCancel: () -> Unit,
    onCreateTag: () -> Unit,
    viewModel: MainViewModel?,
    // 打开本页时是否自动聚焦搜索栏并弹键盘（Item 348，设置项「编辑标签自动聚焦搜索」，默认关）
    autoFocusSearch: Boolean = false,
    // 进入虚拟相册详情需要 DrawerController（在选择页内部渲染覆盖层，避免 zIndex 层级冲突）
    drawerController: DrawerController? = null,
    modifier: Modifier = Modifier
) {
    var tags by remember { mutableStateOf<List<TagWithChildren>>(emptyList()) }
    var searchQuery by remember { mutableStateOf("") }
    val tagViewModel = viewModel?.tagViewModel
    val selectedTagGroupId by remember { derivedStateOf { tagViewModel?.selectedTagGroupId } }
    var currentGroupTagIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    val keyboardController = LocalSoftwareKeyboardController.current
    val searchFocusRequester = remember { androidx.compose.ui.focus.FocusRequester() }
    
    // 子标签网格页覆盖层状态：进入后先显示网格，网格内可再进虚拟相册详情
    var gridParentTagId by remember { mutableStateOf<Long?>(null) }
    var gridParentTagName by remember { mutableStateOf("") }
    var detailTagId by remember { mutableStateOf<Long?>(null) }
    var detailTagName by remember { mutableStateOf("") }
    // 覆盖层可见状态：驱动出入场动画与系统返回键（动画播放期间保持 true，避免返回误关整个页面）
    var showGrid by remember { mutableStateOf(false) }
    var showDetail by remember { mutableStateOf(false) }

    // 与 MainActivity 页面切换一致的出入场动画：右滑入/右滑出 + 淡入淡出
    val slideMillis = if (com.example.yumoflatimagemanager.DebugEnv.isDebug) 0 else 300
    val fadeMillis = if (com.example.yumoflatimagemanager.DebugEnv.isDebug) 0 else 200
    val pageEnter = slideInHorizontally(
        initialOffsetX = { it },
        animationSpec = tween(durationMillis = slideMillis, easing = FastOutSlowInEasing)
    ) + fadeIn(animationSpec = tween(durationMillis = fadeMillis))
    val pageExit = slideOutHorizontally(
        targetOffsetX = { it },
        animationSpec = tween(durationMillis = slideMillis, easing = FastOutSlowInEasing)
    ) + fadeOut(animationSpec = tween(durationMillis = fadeMillis))
    
    // 关闭页面时同时关闭输入法
    val dismissWithKeyboard: () -> Unit = {
        keyboardController?.hide()
        onCancel()
    }
    
    // 确认/移除时同样先关闭输入法，与取消行为保持一致
    val confirmWithKeyboard: () -> Unit = {
        keyboardController?.hide()
        onConfirm()
    }
    val removeWithKeyboard: () -> Unit = {
        keyboardController?.hide()
        onRemove()
    }

    // 自动聚焦搜索栏（设置项「编辑标签自动聚焦搜索」，默认关）：开启时进页面即聚焦并弹软键盘；
    // 关闭时什么都不做，保持原行为（不抢焦点、不弹键盘）。
    LaunchedEffect(autoFocusSearch) {
        if (autoFocusSearch) {
            searchFocusRequester.requestFocus()
            keyboardController?.show()
        }
    }
    
    // 处理系统返回键：先逐层关闭覆盖层（虚拟相册详情 → 子标签网格），最后关闭整个选择页
    BackHandler(enabled = showDetail || showGrid) {
        if (showDetail) {
            showDetail = false
        } else if (showGrid) {
            showGrid = false
        } else {
            dismissWithKeyboard()
        }
    }
    BackHandler(enabled = !showDetail && !showGrid) {
        dismissWithKeyboard()
    }
    
    // 处理网格入口按钮点击：记录父标签信息，随后在最外层覆盖层渲染子标签网格页
    val openGrid: (Long, String) -> Unit = { tagId, tagName ->
        gridParentTagId = tagId
        gridParentTagName = tagName
        showGrid = true
    }

    // 处理标签虚拟相册入口：无引用标签直接打开自己的虚拟相册（图片列表）详情页
    val openAlbum: (Long, String) -> Unit = { tagId, tagName ->
        detailTagId = tagId
        detailTagName = tagName
        showDetail = true
    }

    // 收集标签数据
    LaunchedEffect(tagsFlow) {
        try {
            tagsFlow.collect { tagList ->
                tags = tagList
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // 标签列表加载后后台预热 HanLP 拼音缓存，避免首次搜索时在 UI 线程逐标签现算转拼音
    LaunchedEffect(tags) {
        com.example.yumoflatimagemanager.utils.PinyinUtils.warmUpWhenReady(
            tags.flatMap { twc ->
                listOf(twc.tag.name) + twc.children.map { it.name }
            }.distinct()
        )
    }

    // 缓存当前选中标签组的标签ID集合，避免在组合中直接调用挂起函数
    LaunchedEffect(selectedTagGroupId, tags) {
        if (selectedTagGroupId == null) {
            currentGroupTagIds = emptySet()
        } else if (viewModel != null) {
            val groupTags = viewModel.getTagsByTagGroupId(selectedTagGroupId!!, tags)
            currentGroupTagIds = groupTags.map { it.tag.id }.toSet()
        }
    }
    
    // 教程弹窗状态
    var showTutorialDialog by rememberSaveable { mutableStateOf(false) }
    var showTutorialAgain by rememberSaveable { mutableStateOf(true) }

    // 显示提示信息（走全应用唯一提示条 AppMessageBus，不再用页面级 Snackbar）
    fun showCreateTagHint() {
        AppMessageBus.show("请输入标签名称")
    }
    
    // 处理创建标签按钮点击
    fun handleCreateTag() {
        if (searchQuery.isNotBlank()) {
            viewModel?.tagViewModel?.addTag(searchQuery)
        } else {
            if (showTutorialAgain) {
                showTutorialDialog = true
            } else {
                showCreateTagHint()
            }
        }
    }
    
    // 已选标签条数据：名称优先从 tags 树取；树里查不到的 id 异步补名，仍无则「标签#id」
    val missingSelectedIds = remember(tags, selectedTagIds) {
        missingSelectedTagIds(tags, selectedTagIds)
    }
    val resolvedTagNames by produceState<Map<Long, String>>(
        initialValue = emptyMap(),
        missingSelectedIds,
        viewModel
    ) {
        value = if (missingSelectedIds.isEmpty()) {
            emptyMap()
        } else {
            val vm = viewModel
            if (vm == null) {
                emptyMap()
            } else {
                val resolved = LinkedHashMap<Long, String>()
                missingSelectedIds.forEach { id ->
                    vm.getTagNameById(id)?.let { resolved[id] = it }
                }
                resolved
            }
        }
    }
    val selectedChips = remember(tags, selectedTagIds, resolvedTagNames) {
        buildSelectedChips(tags, selectedTagIds, resolvedTagNames)
    }

    // 使用Box确保层级正确，避免被其他UI元素挡住
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background) // 跟随主题背景色
    ) {
        Column(
            modifier = Modifier.fillMaxSize()
        ) {
            // 顶部应用栏
            TopAppBar(
                title = {
                    Text(
                        text = "选择标签",
                        fontSize = MaterialTheme.typography.titleMedium.fontSize,
                        fontWeight = FontWeight.Medium
                    )
                },
                navigationIcon = {
                    IconButton(onClick = dismissWithKeyboard) {
                        // 全屏覆盖层统一「返回箭头」
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "返回"
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
            
            // 搜索框和创建标签按钮
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    modifier = Modifier
                        .weight(1f)
                        .focusRequester(searchFocusRequester),
                    placeholder = { Text("搜索标签…") },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(
                                    imageVector = Icons.Filled.Clear,
                                    contentDescription = "清除搜索"
                                )
                            }
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (searchQuery.isNotEmpty()) {
                                // 有搜索词：只清空搜索词，保留焦点与键盘，方便接着搜下一个
                                searchQuery = ""
                            } else if (selectedTagIds.isNotEmpty()) {
                                // 无搜索词且有已选标签：等价于点「确定」，收键盘并执行确认
                                confirmWithKeyboard()
                            } else {
                                // 无搜索词也没有已选标签：只收键盘，没有可确认的内容，不提示不报错
                                keyboardController?.hide()
                            }
                        }
                    )
                )
                
                // 创建标签按钮
                IconButton(
                    onClick = { handleCreateTag() },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = "创建标签"
                    )
                }
            }
            
            // 已选标签条（方案 A）：搜索行下方固定单行，0 个已选时整条隐藏
            SelectedTagBar(
                chips = selectedChips,
                onRemove = onToggleTag
            )

            // 标签列表
            if (tags.isEmpty()) {
                // 显示空状态
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "暂无标签，请先创建标签",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = MaterialTheme.typography.bodyMedium.fontSize
                    )
                }
            } else {
                // 按是否有引用分组（与标签抽屉一致的分隔线分组）
                val (withRefs, withoutRefs) = remember(tags) {
                    val a = mutableListOf<TagWithChildren>()
                    val b = mutableListOf<TagWithChildren>()
                    tags.forEach { twc ->
                        if (twc.referencedTags.isNotEmpty()) a.add(twc) else b.add(twc)
                    }
                    // 对分组内的标签进行排序，使用新的分组排序字段
                    a.sortWith(compareBy({ it.tag.referencedGroupSortOrder }, { it.tag.name }))
                    b.sortWith(compareBy({ it.tag.normalGroupSortOrder }, { it.tag.name }))
                    Pair(a, b)
                }

                // 过滤：无搜索时按当前分组过滤并分区；有搜索时纯相似度单列表（不分有/无引用）
                val isSearching = searchQuery.isNotBlank()
                val searchResults = if (!isSearching) emptyList() else {
                    // 只匹配本体标签名，与标签抽屉一致，避免子标签干扰排序
                    tags.mapNotNull { twc ->
                        val result = PinyinUtils.matchMultiTerm(listOf(twc.tag.name), searchQuery)
                        if (result.matched) twc to result.score else null
                    }.sortedByDescending { it.second }.map { it.first }
                }
                val (filteredWithRefs, filteredWithoutRefs) = remember(
                    withRefs, withoutRefs, searchQuery, selectedTagGroupId, currentGroupTagIds
                ) {
                    if (searchQuery.isBlank()) {
                        val filtered = if (selectedTagGroupId == null) tags else {
                            tags.filter { currentGroupTagIds.contains(it.tag.id) }
                        }
                        splitByRefs(filtered)
                    } else {
                        Pair(emptyList(), emptyList())
                    }
                }

                // 绑定到全局 ViewModel 的展开集合，确保与标签抽屉保持一致且可持久化
                val baseExpandedTagIds = viewModel?.tagViewModel?.expandedTagIds ?: emptySet()
                val refExpandedTagIds = viewModel?.tagViewModel?.expandedReferencedTagIds ?: emptySet()
                val listState = rememberLazyListState()
                
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    state = listState,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    if (isSearching) {
                        // 搜索态：相似度排名的单列表，无分区标题、无分隔线
                        items(searchResults, key = { it.tag.id }) { tagWithChildren ->
                            TagSelectionTreeItem(
                                tagWithChildren = tagWithChildren,
                                isSelected = tagWithChildren.tag.id in selectedTagIds,
                                onSelect = onToggleTag,
                                expandedTagIds = baseExpandedTagIds,
                                onToggleExpand = { tagId ->
                                    viewModel?.tagViewModel?.toggleTagExpanded(tagId)
                                },
                                level = 0,
                                viewModel = viewModel,
                                selectedTagIds = selectedTagIds,
                                onOpenGrid = openGrid,
                                onOpenAlbum = openAlbum
                            )
                        }
                    } else {
                        // 上半部分：有引用标签的标签（这些标签本身引用了其他标签）
                        // 例如：标签B引用了标签C，那么标签B作为本体标签出现在这里
                        if (filteredWithRefs.isNotEmpty()) {
                            item {
                                Text(
                                    text = "有引用标签的本体标签",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = Spacing.sm)
                                )
                            }

                            items(filteredWithRefs) { tagWithChildren ->
                                TagSelectionTreeItem(
                                    tagWithChildren = tagWithChildren,
                                    isSelected = tagWithChildren.tag.id in selectedTagIds,
                                    onSelect = onToggleTag,
                                    // 本体标签使用本体展开状态，与标签抽屉保持一致
                                    expandedTagIds = baseExpandedTagIds,
                                    onToggleExpand = { tagId ->
                                        viewModel?.tagViewModel?.toggleTagExpanded(tagId)
                                    },
                                    level = 0,
                                    viewModel = viewModel,
                                    selectedTagIds = selectedTagIds,
                                    onOpenGrid = openGrid,
                                    onOpenAlbum = openAlbum
                                )
                            }
                        }

                        // 分隔线
                        if (filteredWithRefs.isNotEmpty() && filteredWithoutRefs.isNotEmpty()) {
                            item {
                                HorizontalDivider(
                                    modifier = Modifier.padding(vertical = 8.dp),
                                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                                )
                            }
                        }

                        // 下半部分：没有引用标签的标签（这些标签没有引用任何其他标签）
                        // 例如：标签C没有引用其他标签，那么标签C作为本体标签出现在这里
                        if (filteredWithoutRefs.isNotEmpty()) {
                            item {
                                Text(
                                    text = "无引用标签的本体标签",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = Spacing.sm)
                                )
                            }

                            items(filteredWithoutRefs) { tagWithChildren ->
                                TagSelectionTreeItem(
                                    tagWithChildren = tagWithChildren,
                                    isSelected = tagWithChildren.tag.id in selectedTagIds,
                                    onSelect = onToggleTag,
                                    // 本体标签使用本体展开状态，与标签抽屉保持一致
                                    expandedTagIds = baseExpandedTagIds,
                                    onToggleExpand = { tagId ->
                                        viewModel?.tagViewModel?.toggleTagExpanded(tagId)
                                    },
                                    level = 0,
                                    viewModel = viewModel,
                                    selectedTagIds = selectedTagIds,
                                    onOpenGrid = openGrid,
                                    onOpenAlbum = openAlbum
                                )
                            }
                        }
                    }
                }
            }
            
            // 底部操作栏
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
                    // 移除按钮（左下角）
                    TextButton(
                        onClick = removeWithKeyboard,
                        enabled = selectedTagIds.isNotEmpty()
                    ) {
                        Text("移除")
                    }
                    
                    Spacer(modifier = Modifier.weight(1f))
                    
                    // 取消按钮
                    TextButton(onClick = dismissWithKeyboard) {
                        Text("取消")
                    }
                    
                    // 确定按钮
                    TextButton(
                        onClick = confirmWithKeyboard,
                        enabled = selectedTagIds.isNotEmpty()
                    ) {
                        Text("确定")
                    }
                }
            }
        }
        
        // 教程弹窗
        if (showTutorialDialog) {
            AlertDialog(
                onDismissRequest = {
                    showTutorialDialog = false
                    showCreateTagHint()
                },
                title = { Text(text = "创建标签教程") },
                text = {
                    Column {
                        Text(text = "请在搜索框中输入标签名称，然后点击加号按钮创建标签")
                        Spacer(modifier = Modifier.height(16.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = !showTutorialAgain,
                                onCheckedChange = { showTutorialAgain = !it }
                            )
                            Text(text = "不再显示此教程")
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showTutorialDialog = false
                            showCreateTagHint()
                        }
                    ) {
                        Text(text = "我知道了")
                    }
                }
            )
        }

        // 子标签网格选择页覆盖层：全屏覆盖，返回后回到树形列表。
        // 渲染在 TagSelectionScreen 内部而非 MainActivity 层，避免 zIndex(300) 盖住外部虚拟相册
        AnimatedVisibility(
            visible = showGrid,
            enter = pageEnter,
            exit = pageExit,
            modifier = Modifier
                .fillMaxSize()
                .zIndex(30f)
        ) {
            val parentTagId = gridParentTagId
            if (parentTagId != null && viewModel != null) {
                TagSelectionGridScreen(
                    viewModel = viewModel,
                    parentTagId = parentTagId,
                    parentTagName = gridParentTagName,
                    selectedTagIds = selectedTagIds,
                    onToggleTag = onToggleTag,
                    onBack = { showGrid = false },
                    onConfirm = confirmWithKeyboard,
                    onRemove = removeWithKeyboard,
                    onCancel = dismissWithKeyboard,
                    onOpenVirtualAlbum = { tagId, tagName ->
                        detailTagId = tagId
                        detailTagName = tagName
                        showDetail = true
                    },
                    // 详情打开时网格让出返回键：先关详情、再关网格，逐层返回不跳层
                    detailOpen = showDetail
                )
            }
        }

        // 虚拟相册详情覆盖层：zIndex 必须高于子标签网格页(30f)，否则会被网格页盖住看不到
        AnimatedVisibility(
            visible = showDetail,
            enter = pageEnter,
            exit = pageExit,
            modifier = Modifier
                .fillMaxSize()
                .zIndex(40f)
        ) {
            if (detailTagId != null && viewModel != null && drawerController != null) {
                // readOnly = true：编辑标签场景的临时预览，只保留普通浏览（看图/大图/排序/列数）
                TagVirtualAlbumScreen(
                    viewModel = viewModel,
                    drawerController = drawerController,
                    tagId = detailTagId!!,
                    tagName = detailTagName,
                    onDismiss = { showDetail = false },
                    readOnly = true
                )
            }
        }
    }
}

/**
 * 递归树形标签项（用于选择页面）
 */
@Composable
private fun TagSelectionTreeItem(
    tagWithChildren: TagWithChildren,
    isSelected: Boolean,
    onSelect: (Long) -> Unit,
    expandedTagIds: Set<Long>,
    onToggleExpand: (Long) -> Unit,
    level: Int,
    viewModel: MainViewModel?,
    selectedTagIds: Set<Long>,
    onOpenGrid: ((Long, String) -> Unit)? = null,
    onOpenAlbum: ((Long, String) -> Unit)? = null
) {
    val tag = tagWithChildren.tag
    val hasChildren = tagWithChildren.children.isNotEmpty() || tagWithChildren.referencedTags.isNotEmpty()
    val isExpanded = expandedTagIds.contains(tag.id)
    val sortedChildren = remember(tagWithChildren.children) {
        tagWithChildren.children.sortedWith(compareBy<TagEntity>({ it.sortOrder }, { it.name.lowercase() }))
    }
    val sortedReferencedTags = remember(tagWithChildren.referencedTags) {
        tagWithChildren.referencedTags.sortedBy { it.sortOrder }
    }

    // 白色圆角背景容器 - 包裹整个标签树
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (level * 16).dp, bottom = 4.dp)
            .background(
                MaterialTheme.colorScheme.surface,
                RoundedCornerShape(8.dp)
            )
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Column {
            // 主标签项
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelect(tag.id) }
                    .background(
                        if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                        RoundedCornerShape(Radius.sm)
                    )
                    .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                if (onOpenGrid != null) {
                    // 网格入口：有子标签进入子标签网格选择；无引用标签直接打开该标签虚拟相册详情
                    IconButton(
                        onClick = {
                            if (hasChildren) {
                                onOpenGrid?.invoke(tag.id, tag.name)
                            } else {
                                onOpenAlbum?.invoke(tag.id, tag.name)
                            }
                        },
                        modifier = Modifier.size(20.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.GridView,
                            contentDescription = if (hasChildren) "子标签网格选择" else "标签相册",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                } else if (hasChildren) {
                    Spacer(modifier = Modifier.width(20.dp))
                }
                // 展开/折叠（带动画）
                if (hasChildren) {
                    IconButton(onClick = { onToggleExpand(tag.id) }, modifier = Modifier.size(20.dp)) {
                        val rotation by animateFloatAsState(
                            targetValue = if (isExpanded) 90f else 0f,
                            animationSpec = tween(300, easing = FastOutSlowInEasing),
                            label = "arrow_rotation"
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = if (isExpanded) "折叠" else "展开",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.rotate(rotation)
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.width(20.dp))
                }

                    // 标签图标与名称
                    Icon(
                        imageVector = Icons.Filled.Tag,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = tag.name,
                        fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    // 图片数量统计（双括号显示）
                    val directImageCount = if (viewModel != null) {
                        val tagStats = remember(tag.id) {
                            derivedStateOf { viewModel.tagViewModel.tagStatistics[tag.id] }
                        }
                        tagStats.value?.directImageCount ?: 0
                    } else 0
                    val totalImageCount = if (viewModel != null) {
                        val tagStats = remember(tag.id) {
                            derivedStateOf { viewModel.tagViewModel.tagStatistics[tag.id] }
                        }
                        tagStats.value?.totalImageCount ?: 0
                    } else tag.imageCount
                    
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
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    // 多选状态指示器（Checkbox）
                    Spacer(modifier = Modifier.width(6.dp))
                    Checkbox(
                        checked = isSelected,
                        onCheckedChange = { onSelect(tag.id) },
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            // 子项 - 在同一个白色背景内（带动画）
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
                Column {
                    // 子标签（仅一层）
                    sortedChildren.forEach { childTag: TagEntity ->
                        TagSelectionLeafItem(
                            tag = childTag,
                            isSelected = childTag.id in selectedTagIds,
                            onSelect = onSelect,
                            level = 0, // 在白色背景内，不需要额外缩进
                            viewModel = viewModel
                        )
                    }

                    // 引用标签（递归展开）
                    sortedReferencedTags.forEach { ref: com.example.yumoflatimagemanager.data.local.TagReferenceEntity ->
                    var referencedTagWithChildren by remember(ref.childTagId) { mutableStateOf<TagWithChildren?>(null) }
                    
                    // 异步获取完整的引用标签信息
                    LaunchedEffect(ref.childTagId, viewModel) {
                        if (viewModel != null) {
                            try {
                                // 获取完整的TagWithChildren信息
                                val allTags: List<com.example.yumoflatimagemanager.data.local.TagWithChildren> = viewModel.getAllTagsWithChildren()
                                val foundTag = allTags.find { it.tag.id == ref.childTagId }
                                if (foundTag != null) {
                                    referencedTagWithChildren = foundTag
                                }
                            } catch (e: Exception) {
                                // 保持null状态，避免闪退
                                e.printStackTrace()
                            }
                        }
                    }
                    
                    if (referencedTagWithChildren != null) {
                        // 递归展开引用标签，传递onSelect让用户可以选择引用标签
                        // 引用标签总是使用引用展开状态，避免与本体标签联动
                        // 引用标签使用灰色文字以区分本体标签
                        TagSelectionTreeItemWithGrayText(
                            tagWithChildren = referencedTagWithChildren!!,
                            isSelected = referencedTagWithChildren!!.tag.id in selectedTagIds,
                            onSelect = onSelect,
                            // 引用标签使用引用展开状态，与本体标签独立
                            expandedTagIds = viewModel?.tagViewModel?.expandedReferencedTagIds ?: emptySet(),
                            onToggleExpand = { tagId -> viewModel?.tagViewModel?.toggleReferencedTagExpanded(tagId) ?: Unit },
                            level = 0, // 在白色背景内，不需要额外缩进
                            viewModel = viewModel,
                            selectedTagIds = selectedTagIds,
                            onOpenGrid = onOpenGrid,
                            onOpenAlbum = onOpenAlbum
                        )
                    } else {
                        // 如果无法获取完整信息，显示为叶子项
                        var tagName by remember(ref.childTagId) { mutableStateOf("标签#${ref.childTagId}") }
                        
                        LaunchedEffect(ref.childTagId, viewModel) {
                            if (viewModel != null) {
                                try {
                                    val name = viewModel.getTagNameById(ref.childTagId)
                                    if (name != null) {
                                        tagName = name
                                    }
                                } catch (e: Exception) {
                                    // 保持默认名称，避免闪退
                                    e.printStackTrace()
                                }
                            }
                        }
                        
                        TagSelectionLeafItemWithGrayText(
                            tag = TagEntity(id = ref.childTagId, name = tagName),
                            isSelected = ref.childTagId in selectedTagIds,
                            onSelect = onSelect,
                            level = 0, // 在白色背景内，不需要额外缩进
                            viewModel = viewModel
                        )
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun TagSelectionLeafItem(
    tag: TagEntity,
    isSelected: Boolean,
    onSelect: (Long) -> Unit,
    level: Int,
    viewModel: MainViewModel?
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (level * 16).dp, bottom = 4.dp)
            .clickable { onSelect(tag.id) }
            .background(
                if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                MaterialTheme.shapes.small
            )
            .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Spacer(modifier = Modifier.width(20.dp))
        Icon(
            imageVector = Icons.Filled.Tag,
            contentDescription = null,
            modifier = Modifier.size(20.dp),
            tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = tag.name,
            fontSize = MaterialTheme.typography.bodyMedium.fontSize,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        // 图片数量统计（双括号显示）
        val directImageCount = if (viewModel != null) {
            val tagStats = remember(tag.id) { derivedStateOf { viewModel.tagViewModel.tagStatistics[tag.id] } }
            tagStats.value?.directImageCount ?: 0
        } else 0
        val totalImageCount = if (viewModel != null) {
            val tagStats = remember(tag.id) { derivedStateOf { viewModel.tagViewModel.tagStatistics[tag.id] } }
            tagStats.value?.totalImageCount ?: 0
        } else tag.imageCount
        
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
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        Checkbox(
            checked = isSelected,
            onCheckedChange = { onSelect(tag.id) },
            modifier = Modifier.size(20.dp)
        )
    }
}

/**
 * 引用标签的树形标签项（用于选择页面，使用灰色文字）
 */
@Composable
private fun TagSelectionTreeItemWithGrayText(
    tagWithChildren: TagWithChildren,
    isSelected: Boolean,
    onSelect: (Long) -> Unit,
    expandedTagIds: Set<Long>,
    onToggleExpand: (Long) -> Unit,
    level: Int,
    viewModel: MainViewModel?,
    selectedTagIds: Set<Long>,
    onOpenGrid: ((Long, String) -> Unit)? = null,
    onOpenAlbum: ((Long, String) -> Unit)? = null
) {
    val tag = tagWithChildren.tag
    val hasChildren = tagWithChildren.children.isNotEmpty() || tagWithChildren.referencedTags.isNotEmpty()
    val isExpanded = expandedTagIds.contains(tag.id)
    val sortedChildren = remember(tagWithChildren.children) {
        tagWithChildren.children.sortedWith(compareBy<TagEntity>({ it.sortOrder }, { it.name.lowercase() }))
    }
    val sortedReferencedTags = remember(tagWithChildren.referencedTags) {
        tagWithChildren.referencedTags.sortedBy { it.sortOrder }
    }

    // 白色圆角背景容器
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (level * 16).dp, bottom = 4.dp)
            .background(
                MaterialTheme.colorScheme.surface,
                RoundedCornerShape(8.dp)
            )
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onSelect(tag.id) }
                .background(
                    if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                    RoundedCornerShape(Radius.sm)
                )
                .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                if (onOpenGrid != null) {
                    // 网格入口：有子标签进入子标签网格选择；无引用标签直接打开该标签虚拟相册详情
                    IconButton(
                        onClick = {
                            if (hasChildren) {
                                onOpenGrid?.invoke(tag.id, tag.name)
                            } else {
                                onOpenAlbum?.invoke(tag.id, tag.name)
                            }
                        },
                        modifier = Modifier.size(20.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.GridView,
                            contentDescription = if (hasChildren) "子标签网格选择" else "标签相册",
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                } else if (hasChildren) {
                    Spacer(modifier = Modifier.width(20.dp))
                }
                // 展开/折叠（带动画）
                if (hasChildren) {
                    IconButton(onClick = { onToggleExpand(tag.id) }, modifier = Modifier.size(20.dp)) {
                        val rotation by animateFloatAsState(
                            targetValue = if (isExpanded) 90f else 0f,
                            animationSpec = tween(300, easing = FastOutSlowInEasing),
                            label = "arrow_rotation"
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = if (isExpanded) "折叠" else "展开",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), // 灰色
                            modifier = Modifier.rotate(rotation)
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.width(20.dp))
                }

                // 标签图标与名称（灰色）
                Icon(
                    imageVector = Icons.Filled.Tag,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f) // 灰色
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = tag.name,
                    fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                    color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), // 灰色
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                // 图片数量统计（双括号显示）
                val directImageCount = if (viewModel != null) {
                    val tagStats = remember(tag.id) {
                        derivedStateOf { viewModel.tagViewModel.tagStatistics[tag.id] }
                    }
                    tagStats.value?.directImageCount ?: 0
                } else 0
                val totalImageCount = if (viewModel != null) {
                    val tagStats = remember(tag.id) {
                        derivedStateOf { viewModel.tagViewModel.tagStatistics[tag.id] }
                    }
                    tagStats.value?.totalImageCount ?: 0
                } else tag.imageCount
                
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
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f) // 更浅的灰色
                    )
                }

                // 多选状态指示器（Checkbox）
                Spacer(modifier = Modifier.width(6.dp))
                Checkbox(
                    checked = isSelected,
                    onCheckedChange = { onSelect(tag.id) },
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }

    // 子项（引用标签的子项也使用灰色，带动画）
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
        Column {
            // 子标签（仅一层）
            sortedChildren.forEach { childTag: TagEntity ->
                TagSelectionLeafItemWithGrayText(
                    tag = childTag,
                    isSelected = childTag.id in selectedTagIds,
                    onSelect = onSelect,
                    level = level + 1,
                    viewModel = viewModel
                )
            }

            // 引用标签（递归展开）
            sortedReferencedTags.forEach { ref: com.example.yumoflatimagemanager.data.local.TagReferenceEntity ->
            var referencedTagWithChildren by remember(ref.childTagId) { mutableStateOf<TagWithChildren?>(null) }
            
            // 异步获取完整的引用标签信息
            LaunchedEffect(ref.childTagId, viewModel) {
                if (viewModel != null) {
                    try {
                        val allTags: List<com.example.yumoflatimagemanager.data.local.TagWithChildren> = viewModel.getAllTagsWithChildren()
                        val foundTag = allTags.find { it.tag.id == ref.childTagId }
                        if (foundTag != null) {
                            referencedTagWithChildren = foundTag
                        }
                    } catch (e: Exception) {
                        e.printStackTrace()
                    }
                }
            }
            
            if (referencedTagWithChildren != null) {
                TagSelectionTreeItemWithGrayText(
                    tagWithChildren = referencedTagWithChildren!!,
                    isSelected = referencedTagWithChildren!!.tag.id in selectedTagIds,
                    onSelect = onSelect,
                    expandedTagIds = viewModel?.tagViewModel?.expandedReferencedTagIds ?: emptySet(),
                    onToggleExpand = { tagId -> viewModel?.tagViewModel?.toggleReferencedTagExpanded(tagId) ?: Unit },
                    level = level + 1,
                    viewModel = viewModel,
                    selectedTagIds = selectedTagIds,
                    onOpenGrid = onOpenGrid,
                    onOpenAlbum = onOpenAlbum
                )
            } else {
                var tagName by remember(ref.childTagId) { mutableStateOf("标签#${ref.childTagId}") }
                
                LaunchedEffect(ref.childTagId, viewModel) {
                    if (viewModel != null) {
                        try {
                            val name = viewModel.getTagNameById(ref.childTagId)
                            if (name != null) {
                                tagName = name
                            }
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                }
                
                TagSelectionLeafItemWithGrayText(
                    tag = TagEntity(id = ref.childTagId, name = tagName),
                    isSelected = ref.childTagId in selectedTagIds,
                    onSelect = onSelect,
                    level = level + 1,
                    viewModel = viewModel
                )
            }
        }
        }
    }
}

/**
 * 引用标签的叶子项（使用灰色文字）
 */
@Composable
private fun TagSelectionLeafItemWithGrayText(
    tag: TagEntity,
    isSelected: Boolean,
    onSelect: (Long) -> Unit,
    level: Int,
    viewModel: MainViewModel?
) {
    // 白色圆角背景容器
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = (level * 16).dp, bottom = 4.dp)
            .background(
                MaterialTheme.colorScheme.surface,
                RoundedCornerShape(8.dp)
            )
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onSelect(tag.id) }
                .background(
                    if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                    RoundedCornerShape(Radius.sm)
                )
                .padding(horizontal = Spacing.sm, vertical = Spacing.sm),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Spacer(modifier = Modifier.width(20.dp))
            Icon(
                imageVector = Icons.Filled.Tag,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f) // 灰色
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = tag.name,
                fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                color = if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), // 灰色
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            // 图片数量统计（双括号显示）
            val directImageCount = if (viewModel != null) {
                val tagStats = remember(tag.id) { derivedStateOf { viewModel.tagViewModel.tagStatistics[tag.id] } }
                tagStats.value?.directImageCount ?: 0
            } else 0
            val totalImageCount = if (viewModel != null) {
                val tagStats = remember(tag.id) { derivedStateOf { viewModel.tagViewModel.tagStatistics[tag.id] } }
                tagStats.value?.totalImageCount ?: 0
            } else tag.imageCount
            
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
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f) // 更浅的灰色
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Checkbox(
                checked = isSelected,
                onCheckedChange = { onSelect(tag.id) },
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

// 工具：按是否有引用分组；keepSearchOrder=true 时保持传入顺序（搜索时保留相似度排序）
private fun splitByRefs(list: List<TagWithChildren>, keepSearchOrder: Boolean = false): Pair<List<TagWithChildren>, List<TagWithChildren>> {
    val withRefs = mutableListOf<TagWithChildren>()
    val withoutRefs = mutableListOf<TagWithChildren>()
    list.forEach { twc ->
        if (twc.referencedTags.isNotEmpty()) withRefs.add(twc) else withoutRefs.add(twc)
    }
    if (!keepSearchOrder) {
        withRefs.sortWith(compareBy({ it.tag.referencedGroupSortOrder }, { it.tag.name }))
        withoutRefs.sortWith(compareBy({ it.tag.normalGroupSortOrder }, { it.tag.name }))
    }
    return Pair(withRefs, withoutRefs)
}
