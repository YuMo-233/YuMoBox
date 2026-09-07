package com.example.yumoflatimagemanager.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.example.yumoflatimagemanager.DebugEnv
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sign

// 快速档判定：最近 4 帧拖动"净位移"（带符号累加，滑动窗口）判定当前是否真甩动。
// 带滞回避免边界抖动：净位移 ≥ FAST_DRAG_NET_PX 进入直跳档；≤ FAST_DRAG_EXIT_NET_PX 退回平滑 1:1
//（快甩后不松手放慢速度也能自动回平滑）。手抖正负抵消净量小，始终走平滑。
private const val FAST_DRAG_NET_PX = 90f
private const val FAST_DRAG_EXIT_NET_PX = 50f

// 追尾滑行动画参数：每 tick 向目标推进"剩余差距"的比例 + tick 间隔(ms)。
// 快速甩动远距时每帧走大比例（滑行快），越近步长越小，形成近似惯性的减速落点
private const val FOLLOW_APPROACH_RATE = 0.25f
private const val FOLLOW_TICK_MS = 16L

/**
 * 相册网格的“拖拽快滚”浮空胶囊（右侧竖向胶囊，内含 ↑↓）。
 *
 * 定位模型（业界 scrollbar 语义）：胶囊位置 = 已滚像素 / 真实最大可滚像素（= 行区总高 + 底部内容
 * 留白 − 容器可视高），再线性映射到活动区间。跟随滚动用 [snapshotFlow] 驱动——宿主滚动状态每帧变化
 * 都会触发更新，避免旧实现 30fps 轮询带来的“一顿一顿”感。
 *
 * 手感细节：
 * - 内容不足一屏（无可滚动量）时整组件隐藏（原生滚动条行为，不渲染）；
 * - 首帧静默落位，不在进页面时闪一下；滚动出现、静止 [fadeDelayMs] 后淡出；
 * - 拖动到底/顶采用“弹性过冲”：胶囊可以小幅冲出端点并在松手后弹簧回弹，同时滚动命令继续下发，
 *   直到页面滚到 Lazy 网格的真实端点（消除“胶囊到端了页面还能再滚一点”的死区呆滞）；
 * - 活动区间默认底部内缩 [bottomInsetDp]=16dp，胶囊不贴屏幕底边。
 *
 * @param scrollOffsetPxProvider 当前“图片区已滚像素”（宿主按各自 Lazy 状态近似：行号×行距 + 行内偏移）。
 * @param totalRows 总行数 = ceil(itemCount / spanCount)，用于估算行区总高与百分比。
 * @param scrollByPx 以像素连续滚动一段。
 * @param labelForRow 可选：给目标行生成气泡文案；null 显示百分比。
 * @param topInsetDp 内容区顶部留白（如网格 contentPadding.top），只用于把活动区间起点对齐到“第一行
 *                   实际出现的位置”，不参与可滚量计算（顶部留白会先于首行被滚出屏幕）。
 * @param bottomInsetDp 容器底部视觉间距（默认 16dp），让胶囊不紧贴屏幕底部；不参与可滚量计算。
 * @param bottomContentPadDp 内容区底部额外滚动留白（如网格 contentPadding.bottom），会真实加长可滚总量。
 * @param rowHeightPx 单行像素高 = 单元格高 + 纵向间距（滚动脉冲单位与分母估算共用，须与真实网格一致）。
 * @param fadeDelayMs 滚动/拖动停止后到开始淡出的静置时长。
 * @param scrollToFraction 可选"按比例直跳"命令（fraction∈[0,1]）。大相册拖动胶囊时若走 scrollByPx，
 *                        一次大幅位移会让 Lazy 逐行迭代定位（O(滚过行数)）导致明显卡顿；宿主应改传该回调，
 *                        用 Lazy 的 scrollToItem(行号) 直接落位（O(1)）。提供后拖动按手指速度分流：
 *                        慢速拖动（本帧位移小）→ 内容按 1:1 像素平滑跟手、可正常出图，不放大不跳行；
 *                        快速甩动（本帧位移大）→ scrollToItem 直跳，O(1) 秒达。避免整行瞬移的"一闪一闪"。
 * @param settleToFraction 松手时的"惯性收尾"命令（fraction∈[0,1]）。宿主应实现为 Lazy 的
 *                        animateScrollToItem —— 走 Compose 滚动协作区，用户一旦开始普通滚动会
 *                       自动打断该动画并接管，避免"胶囊补位动画与手指普通滚动抢 LazyState"造成闪烁。
 */
@Composable
fun DragScrollThumb(
    scrollOffsetPxProvider: () -> Float,
    totalRows: Int,
    scrollByPx: (Float) -> Unit,
    labelForRow: ((Int) -> String?)? = null,
    modifier: Modifier = Modifier,
    topInsetDp: Dp = 0.dp,
    bottomInsetDp: Dp = 16.dp,
    bottomContentPadDp: Dp = 0.dp,
    rowHeightPx: Float = 200f,
    fadeDelayMs: Long = 2500L,
    scrollToFraction: ((Float) -> Unit)? = null,
    settleToFraction: ((Float) -> Unit)? = null
) {
    if (totalRows <= 1 || rowHeightPx <= 0f) return

    // debug 构建下的 AI 调试优化：胶囊常驻不淡出且整体加大，提高 AI「截图→看坐标→点击/拖动」的命中容错
    val debugMode = DebugEnv.isDebug
    val capsuleWidth = if (debugMode) 36.dp else 26.dp
    val capsuleHeight = if (debugMode) 80.dp else 60.dp
    val capsuleCorner = if (debugMode) 15.dp else 13.dp
    val arrowIconSize = if (debugMode) 22.dp else 18.dp

    val density = LocalDensity.current
    val topInsetPx = with(density) { topInsetDp.toPx() }
    val bottomInsetPx = with(density) { bottomInsetDp.toPx() }
    val bottomContentPadPx = with(density) { bottomContentPadDp.toPx() }
    val capsuleHeightPx = with(density) { capsuleHeight.toPx() }
    val scope = rememberCoroutineScope()

    var containerHeightPx by remember { mutableStateOf(0) }
    // debug 下初始即可见（常驻）；release 保持旧行为：滚动才出现、静止后淡出
    var thumbVisible by remember { mutableStateOf(debugMode) }
    var dragging by remember { mutableStateOf(false) }
    // NaN = 首帧尚未对齐。首帧静默落位，避免“一进页面顶部就闪一下”的假象
    var thumbPixel by remember { mutableFloatStateOf(Float.NaN) }
    // 拖动越出端点时产生的视觉过冲量（px），松手后弹簧回 0
    var overshootPx by remember { mutableFloatStateOf(0f) }
    var hideJob by remember { mutableStateOf<Job?>(null) }

    // 快速甩动"追尾滑行"状态：fastEngaged 升到组件级，让拖动手势与跟随协程共享。
    // 甩动中不瞬跳，而是由协程每帧向 pendingFraction 指数逼近（有连续退场/进场运动轨迹）；
    // 松手后协程继续惯性补位到目标，速度降回慢速档则协程自动让位给 1:1 像素滚动。
    var fastEngaged by remember { mutableStateOf(false) }
    var pendingFraction by remember { mutableFloatStateOf(Float.NaN) }
    val followJob = remember { mutableStateOf<Job?>(null) }

    // 活动区间（端点位置 = 胶囊中心），底部默认留 16dp 视觉间距
    val rangeTop = topInsetPx + capsuleHeightPx / 2f
    val rangeBottom = (containerHeightPx - bottomInsetPx - capsuleHeightPx / 2f)
        .coerceAtLeast(rangeTop + 1f)
    val travel = rangeBottom - rangeTop

    // 真实可滚量 = 行区总高 + 底部可继续滚的留白 − 容器可视高。
    // 推导：Lazy 总内容高 = 顶部留白 + 行区 + 底部留白，可滚像素 = 内容高 − 可视高；
    // provider 返回“图片区已滚像素”= 实际滚动量 − 顶部留白，故分母恰为上式（顶部留白不参与）。
    val maxScrollPx =
        (totalRows * rowHeightPx + bottomContentPadPx - containerHeightPx).coerceAtLeast(0f)
    // 内容不足一屏（或容器尚未完成测量）→ 没有快滚价值，不渲染胶囊
    val canScroll = containerHeightPx > 0 && maxScrollPx > 1f

    fun fractionToPixel(fraction: Float): Float =
        rangeTop + travel * fraction.coerceIn(0f, 1f)

    fun pixelToFraction(px: Float): Float =
        if (travel <= 0f) 0f
        else ((px - rangeTop) / travel).coerceIn(0f, 1f)

    /**
     * 实时计算胶囊应处像素位。必须每次从 [containerHeightPx]（state）重新读取并现算几何，
     * 不能复用组合期闭包里的 rangeBottom/travel——它们首次组合时容器还没测量（高=0）。
     * @return 无法滚动或容器未测量时返回 NaN。
     */
    fun currentPixel(): Float {
        val h = containerHeightPx
        if (h <= 0) return Float.NaN
        val top = topInsetPx + capsuleHeightPx / 2f
        val bottom = (h - bottomInsetPx - capsuleHeightPx / 2f).coerceAtLeast(top + 1f)
        val tr = bottom - top
        val maxS = (totalRows * rowHeightPx + bottomContentPadPx - h).coerceAtLeast(0f)
        if (maxS <= 1f) return Float.NaN
        return top + tr * (scrollOffsetPxProvider() / maxS).coerceIn(0f, 1f)
    }

    /** 手指已越过端点的 fraction 换算成阻尼过冲量：越远越“顶住”，最多冲出端点约 15% 行程 */
    fun overshootAmountFor(frac: Float): Float {
        val clamped = frac.coerceIn(0f, 1f)
        val extra = frac - clamped
        if (extra == 0f) return 0f
        val maxOver = travel * 0.15f
        return sign(extra) * maxOver * (1f - exp(-abs(extra) * 3f))
    }

    fun scheduleFadeOut() {
        // debug 下常驻不淡出：AI 靠截图定位，会消失的控件每次截图状态都不同，无法可靠命中
        if (debugMode) return
        hideJob?.cancel()
        if (!dragging) {
            hideJob = scope.launch {
                delay(fadeDelayMs)
                thumbVisible = false
            }
        }
    }

    // 帧同步跟随：宿主 Lazy 滚动 offset 是 snapshot state，每帧变化都会重新发射并驱动胶囊落位，
    // 不再用固定频率轮询，避免滚动跟随时“一顿一顿”。
    // key 随 totalRows/rowHeightPx 变化，切相册/换列数后按新内容计算。
    LaunchedEffect(totalRows, rowHeightPx) {
        snapshotFlow { currentPixel() }.collectLatest { target ->
            if (!dragging) {
                if (!target.isNaN()) {
                    if (thumbPixel.isNaN()) {
                        thumbPixel = target // 首帧静默落位
                    } else if (abs(target - thumbPixel) > 0.5f) {
                        thumbPixel = target
                        thumbVisible = true
                        scheduleFadeOut()
                    }
                }
            }
        }
    }

    LaunchedEffect(dragging) {
        if (dragging) {
            hideJob?.cancel()
            thumbVisible = true
        } else {
            // 松手：吸附到真实位置，过冲量弹簧回弹到 0，再开始静置倒计时
            val target = currentPixel()
            if (!target.isNaN()) thumbPixel = target
            overshootPx = 0f
            scheduleFadeOut()
        }
    }

    // 手指在整个区间行程上滑过 ≈ 滚动 maxScrollPx 像素（拖动量与真实可滚量严格对应）
    val fingerToScrollFactor = (maxScrollPx / travel).coerceAtLeast(1f)

    /** 内容当前滚动位置占可滚总量的比例（0..1），供追尾动画估算当前位置 */
    fun contentFraction(): Float =
        if (maxScrollPx <= 1f) 0f
        else (scrollOffsetPxProvider() / maxScrollPx).coerceIn(0f, 1f)

    /**
     * 请求把内容平滑滑行到 [target]（0..1）。首个请求启动跟随协程：每帧以指数逼近方式
     * 向最新 pendingFraction 滑一步，产生连续运动轨迹（旧内容退场/新内容进场都可见）；
     * 追近到容差内精确落定即结束。快速档持续拖动手势时只需不断更新 pendingFraction。
     */
    fun requestFollow(target: Float) {
        if (scrollToFraction == null) return
        pendingFraction = target.coerceIn(0f, 1f)
        if (followJob.value?.isActive != true) {
            followJob.value = scope.launch {
                // 每帧逼近当前 pending：快甩远距先大步快速滑行，越近步长越小（近似惯性落点）
                while (isActive) {
                    if (!fastEngaged) break                 // 降速回平滑档 → 让位 1:1
                    val t = pendingFraction
                    if (t.isNaN()) break                    // 手势已结束/复位
                    val cur = contentFraction()
                    if (abs(t - cur) < 0.002f) {            // 贴近目标，精确落定一次后结束
                        scrollToFraction(t)
                        pendingFraction = Float.NaN
                        break
                    }
                    scrollToFraction(cur + (t - cur) * FOLLOW_APPROACH_RATE)
                    delay(FOLLOW_TICK_MS)
                }
            }
        }
    }

    // 气泡内容按当前胶囊比例映射到“行”
    val bubbleFraction = if (thumbPixel.isNaN()) 0f else pixelToFraction(thumbPixel)
    val bubbleRow = (bubbleFraction * (totalRows - 1)).roundToInt()
    val bubbleText = labelForRow?.invoke(bubbleRow)
        ?: "${(bubbleRow * 100f / (totalRows - 1)).roundToInt()}%"

    // 过冲动画：拖动中跟手（高刚性弹簧），松手 target=0 产生轻微回弹
    val animatedOvershoot by animateFloatAsState(
        targetValue = overshootPx,
        animationSpec = spring(
            dampingRatio = if (dragging) Spring.DampingRatioNoBouncy else Spring.DampingRatioLowBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "dragCapsuleOvershoot"
    )
    val capsuleTopDp by animateDpAsState(
        targetValue = with(density) {
            ((if (thumbPixel.isNaN()) rangeTop else thumbPixel) - capsuleHeightPx / 2f).toDp()
        },
        animationSpec = spring(
            dampingRatio = if (dragging) Spring.DampingRatioNoBouncy else Spring.DampingRatioMediumBouncy,
            stiffness = if (dragging) Spring.StiffnessHigh else Spring.StiffnessMedium
        ),
        label = "dragCapsuleTop"
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { containerHeightPx = it.height }
    ) {
        if (canScroll) {
            AnimatedVisibility(
                visible = thumbVisible || dragging,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(end = 4.dp)
                    .offset {
                        IntOffset(
                            x = 0,
                            y = with(density) { capsuleTopDp.toPx() }.roundToInt() +
                                animatedOvershoot.roundToInt()
                        )
                    },
                enter = fadeIn(tween(160)) + scaleIn(initialScale = 0.85f, animationSpec = tween(160)),
                exit = fadeOut(tween(160)) + scaleOut(targetScale = 0.85f, animationSpec = tween(160))
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // 信息气泡：仅按住时出现，位于胶囊左侧
                    if (dragging) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.inverseSurface,
                            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                            shadowElevation = 6.dp
                        ) {
                            Text(
                                text = bubbleText,
                                style = MaterialTheme.typography.labelLarge,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                    }

                    // 竖向胶囊：主题实体浅色底 + 主色描边，内含 ↑↓
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .width(capsuleWidth)
                            .height(capsuleHeight)
                            .graphicsLayer {
                                scaleX = if (dragging) 1.08f else 1f
                                scaleY = if (dragging) 1.08f else 1f
                            }
                            .clip(RoundedCornerShape(capsuleCorner))
                            .background(MaterialTheme.colorScheme.surface)
                            .border(
                                width = 1.5.dp,
                                color = MaterialTheme.colorScheme.primary,
                                shape = RoundedCornerShape(capsuleCorner)
                            )
                            .then(
                                // debug 下暴露无障碍语义，让 mobile-mcp 的 list_elements_on_screen 能在元素树中发现它
                                if (debugMode) Modifier.semantics {
                                    contentDescription = "快滚胶囊"
                                } else Modifier
                            )
                            .pointerInput(travel, maxScrollPx) {
                                var startFraction = 0f
                                var accumulatedFraction = 0f
                                // 快速甩动识别：用"最近4帧净位移"判速（滑动窗口，抗手抖）——
                                // 手抖是高频正负交替，净位移很小不会误判；真甩动连续同向大位移净量很快超过阈值
                                val lastDys = FloatArray(4)
                                var dysIdx = 0
                                var dysNet = 0f
                                detectDragGestures(
                                    onDragStart = {
                                        dragging = true
                                        if (thumbPixel.isNaN()) thumbPixel = currentPixel()
                                        startFraction = pixelToFraction(thumbPixel)
                                        accumulatedFraction = 0f
                                        overshootPx = 0f
                                        thumbVisible = true
                                        lastDys.fill(0f)
                                        dysIdx = 0
                                        dysNet = 0f
                                        // 新手势复位快速档/动画，避免上一次惯性滑行残留
                                        fastEngaged = false
                                        pendingFraction = Float.NaN
                                        followJob.value?.cancel()
                                        followJob.value = null
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        // 行程比例换算：整段手指 ≈ 整段滚动
                                        accumulatedFraction += dragAmount.y / travel
                                        val rawFraction = startFraction + accumulatedFraction
                                        // 胶囊本体停在端点内，越出的部分转成视觉过冲
                                        thumbPixel = fractionToPixel(rawFraction)
                                        overshootPx = overshootAmountFor(rawFraction)

                                        // 净位移窗口每帧更新（带滞回）：
                                        // 净量 ≥ 进入阈值 → 快速档；净量 ≤ 退出阈值 → 退回平滑档（不松手也能降速回平滑）。
                                        // 中间区保持当前档位，避免边缘抖动来回切
                                        dysNet -= lastDys[dysIdx]
                                        lastDys[dysIdx] = dragAmount.y
                                        dysNet += dragAmount.y
                                        dysIdx = (dysIdx + 1) % lastDys.size
                                        if (abs(dysNet) >= FAST_DRAG_NET_PX) {
                                            fastEngaged = true
                                        } else if (abs(dysNet) <= FAST_DRAG_EXIT_NET_PX) {
                                            fastEngaged = false
                                        }
                                        // 落位按是否"真甩动"分流：
                                        // - 慢速/手抖/甩后降速 → 内容 1:1 像素跟手，平滑逐图浏览、可正常出图；
                                        // - 快速甩动 → 启动"追尾滑行"：由跟随协程每帧指数逼近 pending，
                                        //   内容有连续退场/进场运动（不瞬切整屏），松手后惯性补位到目标。
                                        // 无 scrollToFraction 的宿主退回原放大行程 scrollBy 保兼容。
                                        if (fastEngaged && scrollToFraction != null) {
                                            requestFollow(rawFraction.coerceIn(0f, 1f))
                                        } else if (scrollToFraction != null) {
                                            scrollByPx(dragAmount.y)
                                        } else {
                                            scrollByPx(dragAmount.y * fingerToScrollFactor)
                                        }
                                    },
                                    onDragEnd = {
                                        dragging = false
                                        // 松手：停止自驱追尾协程，把剩余距离交给宿主 Lazy 动画一次性惯性落位。
                                        // 用 animateScrollToItem 走 Compose 滚动协作区——用户立刻开始普通滚动会自动打断它接管，
                                        // 不会再出现"补位动画 vs 手指滚动"抢 LazyState 的双驱闪烁
                                        followJob.value?.cancel()
                                        followJob.value = null
                                        val f = pendingFraction
                                        if (!f.isNaN()) {
                                            if (settleToFraction != null) {
                                                settleToFraction(f)
                                            } else {
                                                scrollToFraction?.invoke(f.coerceIn(0f, 1f))
                                            }
                                        }
                                        pendingFraction = Float.NaN
                                        fastEngaged = false
                                    },
                                    onDragCancel = {
                                        overshootPx = 0f
                                        dragging = false
                                        fastEngaged = false
                                        pendingFraction = Float.NaN
                                        followJob.value?.cancel()
                                        followJob.value = null
                                    }
                                )
                            }
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                imageVector = Icons.Filled.KeyboardArrowUp,
                                contentDescription = "向上",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(arrowIconSize)
                            )
                            Spacer(Modifier.height(2.dp))
                            Icon(
                                imageVector = Icons.Filled.KeyboardArrowDown,
                                contentDescription = "向下",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(arrowIconSize)
                            )
                        }
                    }
                }
            }
        }
    }
}
