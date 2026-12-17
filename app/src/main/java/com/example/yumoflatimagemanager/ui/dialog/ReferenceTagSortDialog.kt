package com.example.yumoflatimagemanager.ui.dialog

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.ui.drawer.components.ReferencedTagTreeItem
import com.example.yumoflatimagemanager.ui.components.progress.CircularProgressIndeterminate
import sh.calvin.reorderable.ReorderableColumn
import sh.calvin.reorderable.ReorderableItem

/**
 * 层级数据类，用于存储每一层的信息
 */
private data class SortLayer(
    /**
     * 层身份。异步回填/刷新靠它定位目标层，**不能用下标**：
     * 层栈会 push/pop，闭包里捕获的下标早晚会指向别的层。
     */
    val layerId: Long,
    val parentTag: TagWithChildren,
    val referencedTags: List<TagWithChildren>,
    // 本地状态，用于拖拽时实时更新
    var localReferencedTags: List<TagWithChildren>,
    /** 这一层的引用标签还在后台查：界面显示加载中，而不是"暂无引用标签"。 */
    val isLoading: Boolean = false
)

/**
 * 查出一层引用的子标签（按 sortOrder 升序，查不到的照旧丢弃）。
 *
 * 这两处原先各自裹着 runBlocking 在组合期/点击事件里同步打 N 次数据库，
 * 冷缓存下打开对话框就会卡住首帧；改成挂起函数交给 LaunchedEffect 在后台跑。
 */
private suspend fun loadReferencedChildren(
    viewModel: MainViewModel,
    parent: TagWithChildren
): List<TagWithChildren> = parent.referencedTags
    .sortedBy { it.sortOrder }
    .mapNotNull { ref -> viewModel.getTagWithChildrenForUi(ref.childTagId) }

/**
 * 引用标签排序对话框
 * 支持递归展开多层引用标签进行排序
 */
@Composable
fun ReferenceTagSortDialog(
    parentTag: TagWithChildren,
    viewModel: MainViewModel,
    onDismiss: () -> Unit
) {
    // 层级栈，管理多层嵌套。
    // 首帧**不做任何查询**：层先摆出来（isLoading=true），引用子标签由下面的
    // LaunchedEffect 在后台查完再回填。父标签本来就没有引用时直接进空态，不发查询。
    var layerStack by remember {
        mutableStateOf(
            listOf(
                SortLayer(
                    layerId = 0L,
                    parentTag = parentTag,
                    referencedTags = emptyList(),
                    localReferencedTags = emptyList(),
                    isLoading = parentTag.referencedTags.isNotEmpty()
                )
            )
        )
    }
    // 层 id 分配器：只在主线程（事件/组合）里读，不需要原子性
    var nextLayerId by remember { mutableStateOf(1L) }

    // 当前层
    val currentLayer = layerStack.last()

    /**
     * 后台补查当前层的引用子标签。
     *
     * key 用 (层 id, 父标签的引用列表)：父标签的引用变了说明这层的目标集合变了，要重查；
     * 层 id 变了说明用户进了另一层。isLoading 为 false 时的重新加载由下面的刷新
     * LaunchedEffect 负责，这里只管首次填充。
     */
    LaunchedEffect(
        currentLayer.layerId,
        currentLayer.parentTag.referencedTags,
        currentLayer.isLoading
    ) {
        if (!currentLayer.isLoading) return@LaunchedEffect
        val loaded = loadReferencedChildren(viewModel, currentLayer.parentTag)
        // 按 layerId 回填，不按下标：查询期间层栈可能已经变了
        layerStack = layerStack.map { layer ->
            if (layer.layerId != currentLayer.layerId) layer
            else layer.copy(
                referencedTags = loaded,
                localReferencedTags = loaded,
                isLoading = false
            )
        }
    }

    // 监听刷新触发器，当引用标签排序发生变化时重新加载。
    // 触发器初值是 0L，而 LaunchedEffect 首次组合必然会跑一次 —— 那一次查的正是
    // 上面"首次填充"effect 刚查过的同一个 parentTag：等于进一次层打两遍库，还会把
    // 列表整体换成新实例，让 ReorderableColumn 重设、视觉上闪一下。
    // 故记下"上次处理过的触发器值"，首跑只登记不查询。用普通数组持有（非 mutableStateOf），
    // 它只做跨 effect 的判断，不该触发重组。
    val lastHandledTrigger = remember { arrayOfNulls<Long>(1) }
    LaunchedEffect(viewModel.tagViewModel.tagReferenceRefreshTrigger) {
        val trigger = viewModel.tagViewModel.tagReferenceRefreshTrigger
        if (lastHandledTrigger[0] == null) {
            // 首跑：首次数据由上面的填充 effect 负责，这里登记后直接返回
            lastHandledTrigger[0] = trigger
            return@LaunchedEffect
        }
        lastHandledTrigger[0] = trigger
        // 从数据库重新获取当前父标签的最新数据
        val layerId = currentLayer.layerId
        val refreshedParentTag = viewModel.getTagWithChildrenForUi(currentLayer.parentTag.tag.id)
            ?: return@LaunchedEffect

        // 重新加载当前层的引用标签，按 sortOrder 排序
        val updatedReferencedTags = loadReferencedChildren(viewModel, refreshedParentTag)

        // 更新当前层的本地状态（同样按 layerId 定位）
        layerStack = layerStack.map { layer ->
            if (layer.layerId != layerId) layer
            else layer.copy(
                parentTag = refreshedParentTag,
                referencedTags = updatedReferencedTags,
                localReferencedTags = updatedReferencedTags,
                isLoading = false
            )
        }
    }

    // 进入下一层（子引用标签的排序）。
    // 层立刻压栈（显示加载中），子标签交给上面的 LaunchedEffect 后台查 —— 点击不再阻塞主线程。
    val navigateToChild: (TagWithChildren) -> Unit = { childTag ->
        val childLayerId = nextLayerId
        nextLayerId = childLayerId + 1
        layerStack = layerStack + SortLayer(
            layerId = childLayerId,
            parentTag = childTag,
            referencedTags = emptyList(),
            localReferencedTags = emptyList(),
            isLoading = childTag.referencedTags.isNotEmpty()
        )
    }
    
    // 返回上一层
    val navigateBack: () -> Unit = {
        if (layerStack.size > 1) {
            layerStack = layerStack.dropLast(1)
        } else {
            // 第一层，关闭对话框
            onDismiss()
        }
    }
    
    // 更新本地排序状态。
    // 按 layerId 定位目标层，不用 dropLast + 追加：拖拽回调可能在这一层已经被
    // 进/退操作换掉之后才走到这里，用下标口径会把新Tags写到错误的层上。
    // 其余三处（首次填充 / 刷新 / 进子层）都是按 layerId 定位，这里统一口径。
    val updateLocalTags: (List<TagWithChildren>) -> Unit = { newTags ->
        layerStack = layerStack.map { layer ->
            if (layer.layerId != currentLayer.layerId) layer
            else layer.copy(localReferencedTags = newTags)
        }
    }
    
    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 500.dp),
            shape = MaterialTheme.shapes.large
        ) {
            Column(
                modifier = Modifier.fillMaxWidth()
            ) {
                // 标题栏
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "引用标签排序",
                            style = MaterialTheme.typography.headlineSmall
                        )
                        
                        // 面包屑导航
                        Text(
                            text = layerStack.joinToString(" > ") { it.parentTag.tag.name },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                
                HorizontalDivider()
                
                // 引用标签列表
                // 后台查库期间先给加载态：改造前是 runBlocking 同步查、首帧即终态，
                // 异步化后若直接判空会先闪"暂无引用标签"再冒列表，比转圈更像出错，故必须先判 isLoading。
                if (currentLayer.isLoading) {
                    Box(
                        // weight(1f)：与下面空态、列表态同高。Card 是 heightIn(max=500dp)
                        // 而不是固定高，加载态若按内容撑（150~200dp），数据回来的一瞬整个
                        // 弹窗会从矮跳到高；进层/钻子层/返父层每次都跳一次。
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndeterminate(
                                size = 32.dp,
                                strokeWidth = 3.dp
                            )
                            Text(
                                text = "加载中…",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else if (currentLayer.localReferencedTags.isEmpty()) {
                    // 空状态
                    Box(
                        // weight(1f)：理由同上面的加载态 —— 三态同高，切态不跳。
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(32.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Tag,
                                contentDescription = null,
                                modifier = Modifier.size(48.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                            )
                            Text(
                                text = "暂无引用标签",
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                } else {
                    ReorderableColumn(
                        list = currentLayer.localReferencedTags,
                        onSettle = { fromIndex, toIndex ->
                            // 更新引用标签的排序
                            viewModel.moveChildTag(currentLayer.parentTag.tag.id, fromIndex, toIndex)
                            // 更新本地状态
                            val newTags = currentLayer.localReferencedTags.toMutableList().apply {
                                add(toIndex, removeAt(fromIndex))
                            }
                            updateLocalTags(newTags)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(horizontal = 16.dp)
                    ) { index, tagWithChildren, isDragging ->
                        key(tagWithChildren.tag.id) {
                            ReorderableItem {
                                ReferencedTagTreeItem(
                                    parentTagId = currentLayer.parentTag.tag.id,
                                    childTagId = tagWithChildren.tag.id,
                                    viewModel = viewModel,
                                    level = layerStack.size,
                                    useReferencedTagExpansion = true,
                                    reorderableScope = this@ReorderableItem
                                )
                            }
                        }
                    }
                }
                
                HorizontalDivider()
                
                // 底部操作栏
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // 左侧：返回按钮
                    IconButton(onClick = navigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = if (layerStack.size > 1) "返回上一层" else "关闭"
                        )
                    }
                    
                    // 右侧：保存所有按钮
                    Button(
                        onClick = {
                            // 保存所有层级的排序结果并关闭
                            onDismiss()
                        }
                    ) {
                        Text("保存所有")
                    }
                }
            }
        }
    }
}