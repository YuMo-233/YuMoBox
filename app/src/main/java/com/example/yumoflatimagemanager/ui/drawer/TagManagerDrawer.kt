package com.example.yumoflatimagemanager.ui.drawer

import com.example.yumoflatimagemanager.ui.drawer.components.LocalVirtualAlbumTagFilterScope
import androidx.compose.ui.draw.shadow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.yumoflatimagemanager.ui.components.AppScrimAlpha
import com.example.yumoflatimagemanager.ui.components.AppScrim
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DragIndicator
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Tag
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import com.example.yumoflatimagemanager.ui.components.RenameTagDialog
import com.example.yumoflatimagemanager.ui.components.DeleteTagDialog
import com.example.yumoflatimagemanager.ui.drawer.components.TagItem
import com.example.yumoflatimagemanager.ui.drawer.components.ReferencedTagTreeItem
import com.example.yumoflatimagemanager.ui.drawer.components.SwipeToDeleteTagItem
import com.example.yumoflatimagemanager.ui.drawer.components.AddTagReferenceDialog
import com.example.yumoflatimagemanager.ui.drawer.components.TagManagerHeader
import com.example.yumoflatimagemanager.ui.drawer.components.TagGroupNavigationBar
import com.example.yumoflatimagemanager.ui.drawer.components.UntaggedTagItem
import com.example.yumoflatimagemanager.ui.drawer.components.TagDialogsContainer
import com.example.yumoflatimagemanager.ui.drawer.components.TagListContent
import com.example.yumoflatimagemanager.ui.drawer.components.DrawerSectionHeader
import com.example.yumoflatimagemanager.ui.drawer.components.DrawerSearchField
import com.example.yumoflatimagemanager.ui.drawer.components.DrawerTextButton
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.ui.screens.components.SelectedTagBar
import com.example.yumoflatimagemanager.ui.screens.components.buildSelectedChips
import com.example.yumoflatimagemanager.ui.screens.components.missingSelectedTagIds
import kotlin.math.roundToInt
import androidx.compose.ui.text.font.FontStyle
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.clickable
import androidx.compose.ui.zIndex
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.window.Dialog
import com.example.yumoflatimagemanager.data.local.TagEntity
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.utils.PinyinUtils

/**
 * 在标签树中递归查找标签名称
 *
 * [lookupTagName] 用于引用标签：引用节点只存 childTagId，名称按已有入口
 * TagRepository.getTagById 查询，查不到时由调用方回退到默认文案。
 */
internal suspend fun findTagNameRecursive(
    tags: List<TagWithChildren>,
    tagId: Long,
    lookupTagName: suspend (Long) -> String?
): String? {
    for (tagWithChildren in tags) {
        if (tagWithChildren.tag.id == tagId) return tagWithChildren.tag.name
        for (child in tagWithChildren.children) {
            if (child.id == tagId) return child.name
        }
        for (ref in tagWithChildren.referencedTags) {
            if (ref.childTagId == tagId) {
                // 引用标签不在标签树节点中，复用已有查询按 id 取名称
                return lookupTagName(tagId)
            }
        }
    }
    return null
}

/**
 * 标签管理抽屉组件
 */
@Composable
fun TagManagerDrawer(
    viewModel: MainViewModel,
    drawerController: DrawerController,
    isOpen: Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    showSubTagAlbumButton: Boolean = true,
    showScrim: Boolean = true
) {
    val keyboardController = LocalSoftwareKeyboardController.current


    // 创建一个拖动手势处理的channel
    val dragChannel = remember { Channel<Float>() }
    val coroutineScope = rememberCoroutineScope()
    
    // 监听拖动事件
    LaunchedEffect(Unit) {
        dragChannel.receiveAsFlow().collect {
            // 如果向右拖动超过一定阈值（100像素），关闭抽屉
            if (it > 100) {
                onClose()
                keyboardController?.hide()
            }
        }
    }
    
    // 使用AnimatedContent和offset来实现抽屉的显示/隐藏，避免销毁Composable树
    val offsetX by animateFloatAsState(
        targetValue = if (isOpen) 0f else -320f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow)
    )
    val alpha by animateFloatAsState(
        targetValue = if (isOpen) AppScrimAlpha else 0f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow)
    )
    
    // 背景遮罩 - 使用offset和alpha实现显示/隐藏
    if (showScrim && alpha > 0f) {
        AppScrim(
            modifier = Modifier.zIndex(9f),
            alpha = alpha,
            onClick = {
                onClose()
                keyboardController?.hide()
            }
        )
    }

    // 抽屉内容 - 使用offset实现显示/隐藏
    //
    // 冷启动时这棵树不进组合：标签抽屉内含搜索框、标签列表等整套界面，即使被推到屏幕外，
    // 首帧也要把它们全部组合一遍（实测启动窗口里主线程栈就停在 TagManagerContent 的
    // OutlinedTextField 上）。改成"从没打开过就不组合"，打开过一次之后保持常驻，
    // 与原设计"避免销毁 Composable 树"的意图一致（后续开合仍靠 offset 平移）。
    var hasOpenedBefore by remember { mutableStateOf(false) }
    if (isOpen) hasOpenedBefore = true
    if (hasOpenedBefore) {
        Surface(
            modifier = Modifier
                .fillMaxHeight()
                .width(320.dp)
                .offset(x = offsetX.dp)
                .zIndex(10f)
                // 抽屉要有投影才像"浮在内容之上"（原先只有 tonalElevation，平面观感）。
                // ambient/spot 用纯黑低透明度，与 TagGroupNavigationBar 的阴影处理一致；
                // 这是**阴影环境色，不是遮罩（scrim）**——遮罩已统一由 AppScrim 负责。
                .shadow(
                    elevation = 8.dp,
                    shape = RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp),
                    ambientColor = Color.Black.copy(alpha = 0.2f),
                    spotColor = Color.Black.copy(alpha = 0.2f)
                )
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
            shape = RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp), // 改为右边圆角
            // 不加 tonalElevation：M3 的 tonal 叠色会把白底染成淡紫，行内白卡片/透明行就不统一了。
            // 浮起感交给上面的 shadow。
            color = MaterialTheme.colorScheme.surface
        ) {
            TagManagerContent(
                viewModel = viewModel,
                drawerController = drawerController,
                onClose = onClose,
                dragChannel = dragChannel,
                showSubTagAlbumButton = showSubTagAlbumButton
            )
        }
    }
}

/**
 * 标签管理内容
 */
@Composable
private fun TagManagerContent(
    viewModel: MainViewModel,
    drawerController: DrawerController,
    onClose: () -> Unit,
    dragChannel: Channel<Float>,
    showSubTagAlbumButton: Boolean = true
) {
    val coroutineScope = rememberCoroutineScope()
    val tags by viewModel.tagsFlow.collectAsState(initial = emptyList())
    var searchQuery by remember { mutableStateOf("") }

    // 标签列表加载后后台预热 HanLP 拼音缓存，避免首次搜索时在 UI 线程逐标签现算转拼音
    LaunchedEffect(tags) {
        PinyinUtils.warmUpWhenReady(tags.flatMap { twc ->
            listOf(twc.tag.name) + twc.children.map { it.name }
        }.distinct())
    }
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    
    // 教程弹窗状态
    var showTutorialDialog by rememberSaveable { mutableStateOf(false) }
    var showTutorialAgain by rememberSaveable { mutableStateOf(true) }

    // 双击检测状态
    var lastClickTime by remember { mutableStateOf(0L) }

    // 显示提示信息（走全应用唯一提示条 AppMessageBus，不再用页面级 Snackbar）
    fun showCreateTagHint() {
        AppMessageBus.show("请输入标签名称")
    }
    
    // 处理创建标签按钮点击
    fun handleCreateTag() {
        if (searchQuery.isNotBlank()) {
            viewModel.tagViewModel.addTag(searchQuery.trim())
            // 保留搜索框内容，不清除
        } else {
            if (showTutorialAgain) {
                showTutorialDialog = true
            } else {
                showCreateTagHint()
            }
        }
    }

   
    // 异步更新标签统计信息 - 智能缓存版本
    LaunchedEffect(tags) {
        // 只更新未缓存的标签统计信息
        val tagIds = tags.map { it.tag.id } + listOf(-1L) // 包含未分类标签
        viewModel.updateTagStatisticsBatchIfNeeded(tagIds)
    }
        
        // 标签组过滤逻辑 - 根据当前选中的标签组ID过滤标签
        val selectedTagGroupId by remember {
            derivedStateOf { viewModel.tagViewModel.selectedTagGroupId }
        }
        
        // 标签组过滤后的标签
        var tagGroupFilteredTags by remember { mutableStateOf(tags) }
        
        // 监听标签组变化，更新过滤后的标签
        LaunchedEffect(tags, selectedTagGroupId, viewModel.tagViewModel.tagGroupsFlow) {
            tagGroupFilteredTags = if (selectedTagGroupId == null) {
                // 未选择任何标签组，显示所有标签
                tags
            } else {
                // 选择了特定标签组，只显示该组下的标签
                viewModel.getTagsByTagGroupId(selectedTagGroupId!!, tags)
            }
        }
        
        // 搜索和标签组结合的过滤与排序逻辑
        val filteredTags by remember(tags, tagGroupFilteredTags, selectedTagGroupId, searchQuery) {
            derivedStateOf {
                if (searchQuery.isBlank()) {
                    return@derivedStateOf tagGroupFilteredTags
                }

                // 搜索时基于所有标签，使用拼音匹配 + 相似度排序（纯相似度，不掺标签组权重）
                tags.mapNotNull { tagWithChildren ->
                    val result = PinyinUtils.matchMultiTerm(listOf(tagWithChildren.tag.name), searchQuery)
                    if (result.matched) tagWithChildren to result.score else null
                }.sortedByDescending { it.second }.map { it.first }
            }
        }
        
    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
            .fillMaxSize()
            // 不再给整列加 16dp 内边距：标题行、分区头、标签行各自持有 16dp 水平内边距，
            // 这样分区头的 1px 分隔线和行的选中底色可以铺满整宽（旧写法两边各留白，底色像"贴片"）。
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        coroutineScope.launch {
                            dragChannel.send(dragAmount)
                        }
                    }
                )
            }
            .pointerInput(searchQuery) {
                detectTapGestures(
                    onPress = {
                        if (searchQuery.isEmpty()) {
                            focusManager.clearFocus(force = false)
                        }
                        try {
                            awaitRelease()
                        } catch (_: Throwable) {
                        }
                    }
                )
            }
        ) {
            // ① 标题行 56dp：左「标签管理」16sp/600，右关闭按钮（视觉 40dp / 触控 48dp）
            // 关闭 = 收起抽屉并收键盘；旧版标题右侧的「重置标签状态」已按要求去掉
            // （取消某几个标签的勾选、再点一次组胶囊回到全部组，都能达到原来重置的目的）。
            TagManagerHeader(
                onClose = {
                    keyboardController?.hide()
                    onClose()
                }
            )

            // ② 组导航行 44dp：可横滑的组胶囊（weight 1f）+ 右侧固定两个 40dp 图标按钮
            TagGroupNavigationBar(viewModel = viewModel)

            // 已选标签条：SelectedTagBar 自身 contentPadding 为 0（依赖外层 16dp 缩进），这里补上
            Box(modifier = Modifier.padding(horizontal = Spacing.lg)) {
                DrawerSelectedTagBar(viewModel = viewModel, tags = tags)
            }

            // ③ 未分类分区：36dp 分区头（自带 1px 分隔线）+ 56dp 未分类行
            DrawerSectionHeader(title = "未分类")

            UntaggedTagItem(
                viewModel = viewModel,
                lastClickTime = lastClickTime,
                onClickTimeUpdate = { lastClickTime = it }
            )
            // 标签列表 - 根据当前选中的标签组和搜索关键词过滤
            TagListContent(
                viewModel = viewModel,
                filteredTags = filteredTags,
                modifier = Modifier.weight(1f),
                searchActive = searchQuery.isNotBlank(),
                onOpenSubTagAlbum = if (showSubTagAlbumButton) { { tagId ->
                    coroutineScope.launch {
                        val tagName = findTagNameRecursive(tags, tagId) {
                            viewModel.tagRepo.getTagById(it)?.name
                        }
                        drawerController.openSubTagAlbum(tagId, tagName ?: "标签相册")
                    }
                } } else null,
                onOpenTagAlbum = if (showSubTagAlbumButton) { { tagId ->
                    coroutineScope.launch {
                        val tagName = findTagNameRecursive(tags, tagId) {
                            viewModel.tagRepo.getTagById(it)?.name
                        }
                        drawerController.openVirtualAlbum(tagId, tagName ?: "标签相册")
                    }
                } } else null
            )
            
            // ⑤ 底部操作条：48dp 搜索框（weight 1f）+「＋ 新建标签」文字按钮 40dp
            // 两者是 Row 的兄弟节点，间距 8dp，各自 ≥40dp，矩形不相交；不再是一个孤零零的 40dp 圆加号。
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DrawerSearchField(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    modifier = Modifier.weight(1f),
                )
                DrawerTextButton(
                    text = "新建标签",
                    icon = Icons.Filled.Add,
                    onClick = { handleCreateTag() },
                )
            }
        }
        
        // 所有对话框
        TagDialogsContainer(
            viewModel = viewModel,
            onClose = onClose
        )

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
    }
}

/**
 * 抽屉顶部（标签组导航栏之下、未分类之前）的已选标签条。
 *
 * 主页与标签虚拟相册页共用同一个抽屉，所以数据源分两种情况：
 * - [LocalVirtualAlbumTagFilterScope] 非空 = 正处在标签虚拟相册页：只读写临时作用域，
 *   退出虚拟相册即清空，绝不回写外部全局集合；
 * - 为空 = 主页（网格 / 相册详情）：读写全局 activeTagFilterIds / excludedTagIds。
 *
 * 标签名优先从抽屉已有的 [tags] 树取；树里没有的 id 用 tagRepo 补名，仍取不到则「标签#id」
 * 兜底，兜底项照样可点取消。
 */
@Composable
private fun DrawerSelectedTagBar(
    viewModel: MainViewModel,
    tags: List<TagWithChildren>
) {
    // CompositionLocal 必须在 composable 作用域读取；点击回调里只能用这个值
    val virtualAlbumScope = LocalVirtualAlbumTagFilterScope.current
    val activeIds = virtualAlbumScope?.activeTagIds ?: viewModel.tagViewModel.activeTagFilterIds
    val excludedIds = virtualAlbumScope?.excludedTagIds ?: viewModel.tagViewModel.excludedTagIds

    val missingIds = remember(tags, activeIds, excludedIds) {
        missingSelectedTagIds(tags, activeIds + excludedIds)
    }
    val resolvedNames by produceState<Map<Long, String>>(
        initialValue = emptyMap(),
        missingIds,
        viewModel
    ) {
        value = if (missingIds.isEmpty()) {
            emptyMap()
        } else {
            val resolved = LinkedHashMap<Long, String>()
            missingIds.forEach { id ->
                viewModel.tagViewModel.getTagNameById(id)?.let { resolved[id] = it }
            }
            resolved
        }
    }
    val chips = remember(tags, activeIds, excludedIds, resolvedNames) {
        buildSelectedChips(tags, activeIds + excludedIds, resolvedNames)
    }

    SelectedTagBar(
        chips = chips,
        onRemove = { id ->
            val scope = virtualAlbumScope
            if (scope != null) scope.onToggleActive(id) else viewModel.toggleTagFilter(id)
        },
        excludedIds = excludedIds,
        onRemoveExcluded = { id ->
            val scope = virtualAlbumScope
            if (scope != null) scope.onToggleExclusion(id) else viewModel.toggleTagExclusion(id)
        },
        // 抽屉 Column 已自带 16dp 内边距，这里传 0 避免双重缩进
        contentPadding = PaddingValues(horizontal = 0.dp)
    )
}
