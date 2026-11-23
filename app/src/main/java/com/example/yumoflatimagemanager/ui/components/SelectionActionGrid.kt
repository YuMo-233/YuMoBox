package com.example.yumoflatimagemanager.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference
import com.example.yumoflatimagemanager.data.MenuDragLogic
import com.example.yumoflatimagemanager.data.MenuOrderLogic
import com.example.yumoflatimagemanager.data.MenuOrderRepository

/**
 * 单容器多选菜单（相册列表 / 相册详情 / 相册网格三屏共用）。
 *
 * 结构与旧的「底栏 + 独立浮层抽屉」两态版不同：这里把「底部栏」和「更多抽屉」收进同一个
 * 纵向容器——收起时只露最底一行（外层项 + 焊死的「更多」），点「更多」向上展开多行抽屉项。
 *
 * 顺序模型直接复用 [MenuOrderLogic.flattenForEdit] 的扁平串 `outer… + MORE + drawer…`：
 * 「更多」哨兵左侧即底行内容，右侧即向上展开的抽屉段。渲染与拖拽共用这一份顺序，
 * 拖到「更多」左边 = 留在底栏、右边 = 进抽屉（[MenuOrderLogic.fromFlattened] 反推）。
 *
 * 布局要点：
 * - **每一行各自躺满**：抽屉项按每行最多 4 个切成若干行，每行一个
 *   `Row(fillMaxWidth, SpaceEvenly)` 均匀撑满；行与行之间**不要求竖列对齐**（用户明确要的 A 方案）。
 * - 底行 = 外层项 + 「更多」按钮，同样 `SpaceEvenly` 铺满，「更多」永远在最右端。
 * - 展开/收起用 [AnimatedVisibility] 纵向展开 + 淡入，只作用于抽屉段，底行常驻。
 * - 底行沿用非 compact 档（与旧两态版底栏逐像素等价）；抽屉段用 compact 档（20dp 图标 + small 文字），
 *   行距压到 [ROW_SPACING_DP]，整体比旧两态版更紧凑（见 DECISIONS.md）。
 *
 * 拖拽（阶段3）：**每格矩形全部实测**——`onGloballyPositioned` 记录每格在窗口坐标下的矩形，
 * 落点判定交给 [MenuDragLogic.resolveDropTarget]，不手推 `SpaceEvenly` 的几何
 * （真实行宽会随内容变化，手算必然漂移）。「更多」不参与落点判定、自身不可拖。
 * 长按任一按钮 = 展开抽屉（若尚未展开）+ 立即进入拖拽；松手即落盘。
 *
 * 供给面约定：调用方传入**全集**条目（[MenuEntry] 的 visible/enabled 表达业务开关），
 * 渲染层只按 [MenuOrderState.layout] 的顺序与 visible 过滤，缺 id 不静默丢按钮。
 *
 * @param outerEntries 外层区候补条目全集（含 visible=false 的，保持顺序位）
 * @param drawerEntries 抽屉区候补条目全集
 * @param menuOrder 排序状态（顺序 + 是否在拖拽整理态）
 * @param expanded 「更多」抽屉是否展开
 * @param onToggleMore 点「更多」切换展开/收起
 * @param onExpandedChange 展开态变化回调（长按需要主动展开时用）
 * @param moreEnabled 抽屉里是否还有可见条目；为 false 时「更多」置灰不可点
 */
@Composable
fun SelectionActionGrid(
    outerEntries: List<MenuEntry>,
    drawerEntries: List<MenuEntry>,
    menuOrder: MenuOrderState,
    expanded: Boolean,
    onToggleMore: () -> Unit,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    moreEnabled: Boolean = true
) {
    // 全集按 id 索引：顺序只在 flat 里体现，外观（icon/label/enabled/visible/onClick）都从这里取。
    // id 与 label 解耦——label 会随场景变（编辑相册 / 重命名），持久化只用 id。
    val byId = remember(outerEntries, drawerEntries) {
        (outerEntries + drawerEntries).associateBy { it.id }
    }
    // 手势用的是 `pointerInput(Unit)` 的长生命周期协程，里面读到的普通局部变量会永久冻结在首次组合；
    // 因此这些会变的东西一律经 State 间接读取（下面一律读 `.value`）。
    val hapticState = rememberUpdatedState(LocalHapticFeedback.current)
    val byIdState = rememberUpdatedState(byId)
    val expandedState = rememberUpdatedState(expanded)
    val onExpandedChangeState = rememberUpdatedState(onExpandedChange)
    val menuOrderState = rememberUpdatedState(menuOrder)
    // 扁平顺序：outer… + MORE + drawer…。
    // 用**固定实例**的状态持有，而不是 `remember(menuOrder.layout)`：后者在布局变化时会换一个新
    // MutableState，而 `pointerInput(Unit)` 里的长生命周期 lambda 捕获的是旧实例，写入会丢失。
    val flatState = remember {
        mutableStateOf(MenuOrderLogic.flattenForEdit(menuOrder.layout))
    }
    // 布局变了（落盘后回流）才用持久化值重新铺一次；拖拽过程中的写入只动 flatState。
    LaunchedEffect(menuOrder.layout) {
        flatState.value = MenuOrderLogic.flattenForEdit(menuOrder.layout)
    }
    val flat = flatState.value

    // 每格实测矩形（窗口坐标，单位 px）。不参与 composition，只被手势与绘制读。
    // 起手时用「手指落点」而非格子中心做命中判定，避免落手偏移时跳一下。
    val cellRects = remember { mutableStateMapOf<String, MenuDragLogic.DragRect>() }

    // 拖拽会话：谁在被拖、手指相对起点的累计位移（px）、起点在窗口里的位置。
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragDelta by remember { mutableStateOf(Offset.Zero) }
    var dragOrigin by remember { mutableStateOf(Offset.Zero) }
    // 指针当前窗口坐标；graphicsLayer 在绘制阶段读它，拖动跟手不产生额外重组。
    val pointer = remember { mutableStateOf(Offset.Zero) }

    // 本机屏幕密度：手势里要把 dp 阈值换算成 px，长生命周期协程不能直接读组合期局部值。
    val densityState = rememberUpdatedState(LocalDensity.current.density)

    // 「已移入更多」提示每次会话只弹一次，避免拖拽过程中反复刷屏。
    val hasShownOverflowHint = remember { mutableStateOf(false) }

    /** 由当前扁平顺序 + 实测矩形组装落点候选（「更多」不参与，故永远换不走它）。 */
    fun dropCells(): List<MenuDragLogic.IndexedCell> {
        val sentinelAt = flatState.value.indexOf(MenuOrderLogic.MORE_SENTINEL)
        return flatState.value.mapIndexedNotNull { index, id ->
            if (id == MenuOrderLogic.MORE_SENTINEL) return@mapIndexedNotNull null
            // 隐藏项（visible=false）没有渲染、顺序位仍保留，但它不能当落点
            val entry = byIdState.value[id]
            if (entry == null || !entry.visible) return@mapIndexedNotNull null
            // 抽屉收起时抽屉段不在组合里，cellRects 里是上一轮的过期矩形，不能当落点
            val inDrawer = sentinelAt >= 0 && index > sentinelAt
            if (inDrawer && !expandedState.value) return@mapIndexedNotNull null
            val rect = cellRects[id] ?: return@mapIndexedNotNull null
            MenuDragLogic.IndexedCell(index = index, rect = rect)
        }
    }

    /**
     * 以指针所在位置为落点做一次换位。
     *
     * 下游 index 一律是**扁平顺序里的下标**（[dropCells] 直接带扁平下标），
     * 所以隐藏项（visible=false，没有矩形）仍留在原位，不会因为拖拽被挪走。
     */
    fun applyDropAtPointer(draggedId: String, pointerPos: Offset): Boolean {
        val currentFlat = flatState.value
        val draggedIndex = currentFlat.indexOf(draggedId)
        if (draggedIndex < 0) return false
        val selfRect = cellRects[draggedId] ?: return false

        val halfW = selfRect.width / 2f
        val halfH = selfRect.height / 2f
        val target = MenuDragLogic.resolveDropTarget(
            draggedRect = MenuDragLogic.DragRect(
                left = pointerPos.x - halfW,
                top = pointerPos.y - halfH,
                right = pointerPos.x + halfW,
                bottom = pointerPos.y + halfH,
            ),
            draggingIndex = draggedIndex,
            cells = dropCells(),
        )
        if (target == null || target == draggedIndex) return false
        val next = currentFlat.toMutableList()
        if (!MenuOrderLogic.moveMutable(next, draggedIndex, target)) return false
        // 落位后「更多」可能被顶到 MAX_OUTER 右侧：此时说明外层满了，
        // 有项被顺移进抽屉段——这是需要提示用户的「已移入更多」场景。
        val overflow = next.indexOf(MenuOrderLogic.MORE_SENTINEL) > MenuOrderLogic.MAX_OUTER
        // 夹紧「更多」：它的左侧最多 MAX_OUTER 项，超出的顺移进抽屉段
        flatState.value = MenuOrderLogic.clampSentinel(next)
        return overflow
    }

    /**
     * 一格：只负责实测矩形与被拖时的跟手变换。
     *
     * 手势**不挂在这里**：条目换行（抽屉↔底行）时组合实例会重建，挂在格子上的手势随之被系统取消，
     * 拖到一半就断。拖拽统一由外层容器的一个稳定手势驱动（见下方 [gridGestures]），
     * 起手时用实测矩形做命中判定。
     */
    @Composable
    fun cell(
        id: String,
        content: @Composable () -> Unit
    ) {
        val isDragging = draggingId == id
        // 外层 Box 保持「未变换的实测矩形」；跟手位移与放大放在内层 graphicsLayer。
        // 二者若同处一个节点，实测矩形会读到被自身位移污染的坐标，形成自激抖动。
        Box(
            modifier = Modifier
                .zIndex(if (isDragging) 1f else 0f)
                .onGloballyPositioned { coords ->
                    val b = coords.boundsInWindow()
                    cellRects[id] = MenuDragLogic.DragRect(
                        left = b.left,
                        top = b.top,
                        right = b.right,
                        bottom = b.bottom,
                    )
                }
        ) {
            Box(
                modifier = if (isDragging) {
                    Modifier.graphicsLayer {
                        val rect = cellRects[id]
                        if (rect != null) {
                            translationX = pointer.value.x - rect.centerX
                            translationY = pointer.value.y - rect.centerY
                        }
                        scaleX = DRAG_SCALE
                        scaleY = DRAG_SCALE
                    }
                } else {
                    Modifier
                }
            ) {
                content()
            }
        }
    }

    // 容器自身坐标：把手势的局部落点换算到窗口坐标，再与实测矩形比对。
    // 用普通引用而非 MutableState：onGloballyPositioned 在布局阶段回调，写 State 会触发重组
    // → 再布局 → 再回调，等于自激循环；这里只被手势读，无需参与重组。
    val gridCoordsRef = remember { AtomicReference<LayoutCoordinates?>(null) }

    /** 容器级稳定手势：长按 → 命中格 → 拖拽换位 → 松手落盘。 */
    val gridGestures = Modifier
        .onGloballyPositioned { gridCoordsRef.set(it) }
        .pointerInput(Unit) {
            // 自定义长按阈值：系统默认 ~400-500ms 太短，抽屉里点选「取消接入」这类精度要求高的
            // 按钮时容易误入整理态；600ms + 位移超阈值才算起手（见 DECISIONS.md）。
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                // 起点先记下来：长按判定期间手指可能抖动，起手时要用**原始按下点**做命中，
                // 否则按住 600ms 后手指略微偏移就抓不到本来想抓的格子。
                val downPos = down.position
                val coords = gridCoordsRef.get()
                val downWindow = coords?.localToWindow(downPos) ?: return@awaitEachGesture

                // 在超时窗口内等待「手指抬起」或「超时」：抬起=单击，超时=长按成立。
                val longPressed = withTimeoutOrNull(LONG_PRESS_TIMEOUT_MS) {
                    var released = false
                    while (!released) {
                        val event = awaitPointerEvent()
                        released = event.changes.none { it.pressed }
                    }
                    false
                } == null

                if (!longPressed) return@awaitEachGesture

                // 长按成立：命中判定（「更多」锁位，不作为起手目标；
                // 隐藏项 visible=false 残留矩形也不能被抓起来拖，与 dropCells() 同口径）。
                val hit = flatState.value.firstOrNull { id ->
                    id != MenuOrderLogic.MORE_SENTINEL &&
                        byIdState.value[id]?.visible == true &&
                        cellRects[id]?.contains(downWindow.x, downWindow.y) == true
                }
                if (hit == null) {
                    // 按在「更多」上：它永远锁在最右，拖它没有任何效果。
                    // 给一次微震替代弹字，让用户知道"这不是拖的"，不打断操作流。
                    if (flatState.value.firstOrNull { id ->
                            id == MenuOrderLogic.MORE_SENTINEL &&
                                cellRects[id]?.contains(downWindow.x, downWindow.y) == true
                        } != null
                    ) {
                        hapticState.value.performHapticFeedback(HapticFeedbackType.LongPress)
                    }
                    // 已经算「长按」了，抬起事件必须吞掉：否则系统/子按钮仍会把它当一次点击，
                    // 长按「更多」会在微震之后又收/展开一次抽屉。
                    withTimeoutOrNull(UPCONSUME_TIMEOUT_MS) {
                        while (true) {
                            val e = awaitPointerEvent(PointerEventPass.Initial)
                            e.changes.forEach { it.consume() }
                            if (e.changes.none { it.pressed }) return@withTimeoutOrNull
                        }
                    }
                    return@awaitEachGesture
                }

                // 抽屉收起态起手：先把抽屉展开并**等动画跑完**（否则手指还按着、
                // 目标格子已被动画推走，落点全错），再进入拖拽会话。
                if (!expandedState.value) {
                    onExpandedChangeState.value(true)
                    // 250ms 动画 + 少量余量；期间手指仍按着，用户感知是"按住不动"。
                    // 注意：手势作用域是 restricted suspension，不能直接 delay()，用超时等事件替代。
                    // 同时必须处理「等待期间手指已抬起」：否则后面拖拽循环再也等不到事件，
                    // draggingId 会永久挂住（面板一直停在抬起态的悬空格）。
                    var releasedEarly = false
                    withTimeoutOrNull(EXPAND_SETTLE_MS) {
                        while (true) {
                            val e = awaitPointerEvent(PointerEventPass.Initial)
                            val c = e.changes.firstOrNull { it.id == down.id } ?: e.changes.first()
                            if (!c.pressed) {
                                e.changes.forEach { it.consume() }
                                releasedEarly = true
                                return@withTimeoutOrNull
                            }
                        }
                    }
                    if (releasedEarly) return@awaitEachGesture
                }

                dragOrigin = downWindow
                pointer.value = downWindow
                dragDelta = Offset.Zero
                draggingId = hit
                // 震动只由 startEdit() 发一次（它是「进入整理态」的唯一入口），这里不再震。
                menuOrderState.value.startEdit()

                // 从这里开始事件一律在 Initial 阶段抢下并消费：
                // 否则同一根手指抬起时，子按钮的 combinedClickable 会把它当成一次点击，
                // 「长按进入整理态」会顺带触发那个按钮（真机上表现为整理态 + 误操作）。
                // Initial 阶段从父到子，容器先拿到，子节点看到的是已消费的 up，点击即被取消。

                // 拖拽阶段：等「位移超过阈值」才真正开始移动被拖格（防抖），
                // 之后每个事件都做一次落点判定。
                var started = false
                val dragThresholdPx = DRAG_START_THRESHOLD_DP.value * densityState.value
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: event.changes.first()
                    if (!change.pressed) {
                        // 抬起也消费掉，彻底断掉子按钮的点击判定
                        change.consume()
                        break
                    }

                    val delta = change.positionChange()
                    change.consume()
                    dragDelta += delta
                    pointer.value = dragOrigin + dragDelta

                    if (!started) {
                        // 阈值内不动：只跟手不换位，避免手指轻抖就重排
                        if (dragDelta.getDistance() >= dragThresholdPx) started = true
                    }
                    if (started) {
                        val overflowed = applyDropAtPointer(hit, dragOrigin + dragDelta)
                        // 外层满 4 被挤走一项进抽屉时轻提示一次（会话内去重，不刷屏）
                        if (overflowed && !hasShownOverflowHint.value) {
                            hasShownOverflowHint.value = true
                            AppMessageBus.show("已移入更多")
                        }
                    }
                }

                // 松手/取消统一收尾（MenuOrderRepository 内部 putStringSync/commit）
                draggingId = null
                menuOrderState.value.finishEdit(
                    MenuOrderLogic.fromFlattened(flatState.value)
                )
            }
        }

    val moreIndex = flat.indexOf(MenuOrderLogic.MORE_SENTINEL)
    val outerIds = if (moreIndex < 0) flat else flat.subList(0, moreIndex)
    val drawerIds = if (moreIndex < 0) emptyList() else flat.subList(moreIndex + 1, flat.size)

    // visible=false 只在这一步被过滤（顺序位保留在 flat 里，下次变可见仍回原位）。
    val outerVisible = outerIds.mapNotNull { byId[it] }.filter { it.visible }
    val drawerVisible = drawerIds.mapNotNull { byId[it] }.filter { it.visible }

    // 抽屉里已没有可见项时强制收起：否则「更多」置灰、面板却还挂着空抽屉段（C4）。
    // 两个 key 都要带上：只按 isEmpty 来的话，用户在「空抽屉但仍展开」的旧状态下
    // 不会再触发一次收起（isEmpty 没变）。
    LaunchedEffect(drawerVisible.isEmpty(), expanded) {
        if (drawerVisible.isEmpty() && expanded) onExpandedChange(false)
    }

    // 手势挂在这个**不随顺序变化而重建**的外层容器上：条目换行不会打断拖拽会话。
    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .then(gridGestures)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, bottom = 12.dp, end = 12.dp),
            shape = RoundedCornerShape(16.dp),
            shadowElevation = 8.dp,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 2.dp)
            ) {
                // 抽屉段：仅展开时渲染，每行各自 SpaceEvenly 躺满
                AnimatedVisibility(
                    visible = expanded && drawerVisible.isNotEmpty(),
                    enter = expandVertically(
                        animationSpec = tween(durationMillis = 250)
                    ) + fadeIn(animationSpec = tween(200)),
                    exit = shrinkVertically(
                        animationSpec = tween(durationMillis = 250)
                    ) + fadeOut(animationSpec = tween(150))
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(ROW_SPACING_DP)
                    ) {
                        drawerVisible.chunked(DRAWER_ROW_SIZE).forEach { rowEntries ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = DRAWER_ROW_MIN_HEIGHT_DP),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                rowEntries.forEach { entry ->
                                    cell(entry.id) {
                                        SelectionActionButton(
                                            icon = entry.icon,
                                            label = entry.label,
                                            onClick = entry.onClick,
                                            enabled = entry.enabled,
                                            compact = true
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 底行：外层项 + 焊死的「更多」（永远最右）；非 compact 档，与旧底栏逐像素等价
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = BOTTOM_ROW_MIN_HEIGHT_DP)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    outerVisible.forEach { entry ->
                        cell(entry.id) {
                            SelectionActionButton(
                                icon = entry.icon,
                                label = entry.label,
                                onClick = entry.onClick,
                                enabled = entry.enabled,
                                compact = false
                            )
                        }
                    }
                    cell(MenuOrderLogic.MORE_SENTINEL) {
                        MoreToggleButton(
                            expanded = expanded,
                            // 拖拽进行中不接受「更多」点击：此时手指一直按着，
                            // 收起会让被拖格的落点参照系瞬间消失（C3）。
                            onClick = { if (draggingId == null) onToggleMore() },
                            enabled = moreEnabled
                        )
                    }
                }
            }
        }
    }
}

/** 抽屉每行最多 4 个。 */
private const val DRAWER_ROW_SIZE = 4

/** 行与行之间的纵向间距（比旧两态版更紧凑，见 DECISIONS.md）。 */
private val ROW_SPACING_DP = 4.dp

/** 抽屉行最小高度。 */
private val DRAWER_ROW_MIN_HEIGHT_DP = 52.dp

/** 底行最小高度（收起态即整体高度，含外 padding 后约 68~72dp）。 */
private val BOTTOM_ROW_MIN_HEIGHT_DP = 56.dp

/** 被拖项的放大倍数（比静止态略大，给出「拿起来了」的反馈）。 */
private const val DRAG_SCALE = 1.06f

/** 长按阈值：按住这么久才进入拖拽整理态（比系统默认 ~500ms 更长，避免误触）。 */
private const val LONG_PRESS_TIMEOUT_MS = 600L

/** 抽屉展开动画 250ms + 余量：收起态起手时先展开、等布局稳定再起拖，否则落点会飞。 */
private const val EXPAND_SETTLE_MS = 320L

/** 起手位移阈值：长按后手指要移动超过这个距离才真正开始换位（防抖，避免误触重排）。 */
private val DRAG_START_THRESHOLD_DP = 8.dp

/**
 * 「吞掉抬起事件」的超时上限：长按成立但没有可拖目标（按在「更多」或面板空白处）时，
 * 需要把本次手势剩余事件吃掉以免被子按钮当作点击。用户抬指后立即结束，此值只是兜底。
 */
private const val UPCONSUME_TIMEOUT_MS = 1_000L

/**
 * 多选菜单的排序状态持有者（由页面创建，向下传给 [SelectionActionGrid]）。
 *
 * @param layout 当前生效的排序（外层区 + 抽屉区）
 * @param editing 是否处于「拖拽整理态」
 * @param startEdit 进入整理态（会震动一次）
 * @param finishEdit 退出整理态并把新顺序落盘
 */
class MenuOrderState(
    val layout: MenuOrderLogic.MenuLayout,
    val editing: Boolean,
    val startEdit: () -> Unit,
    val finishEdit: (MenuOrderLogic.MenuLayout) -> Unit
)

/**
 * 读取页面持久化的菜单顺序，并暴露「进入/退出整理态」的入口。
 * 长按进入整理态时震动一次（仅此一次，拖拽过程内不再震）。
 */
@Composable
fun rememberMenuOrderState(pageKey: String): MenuOrderState {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val repository = remember { MenuOrderRepository.getInstance(context) }
    var layout by remember(pageKey) {
        mutableStateOf(repository.load(pageKey))
    }
    var editing by remember(pageKey) { mutableStateOf(false) }

    return MenuOrderState(
        layout = layout,
        editing = editing,
        startEdit = {
            if (!editing) {
                editing = true
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            }
        },
        finishEdit = { newLayout ->
            layout = newLayout
            repository.save(pageKey, newLayout)
            editing = false
        }
    )
}