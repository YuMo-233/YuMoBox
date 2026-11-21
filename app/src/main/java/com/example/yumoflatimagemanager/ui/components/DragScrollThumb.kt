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
import com.example.yumoflatimagemanager.ui.theme.Elevation
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.ui.theme.Radius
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

// 内容滑行跟手节拍：跟随协程每 tick 推进一次"目标像素−当前像素"（单帧步长另有屏高上限保证画面连续）。
private const val FOLLOW_TICK_MS = 16L
// 松手后 settle 动画的锁存时长：期间拇指保持手指目标位，超过该时长内容必然已追平，解锁交给 snapshot
private const val SETTLE_LOCK_MS = 420L
// 长按拖动中"静止自动收尾"：手指在目标位置停住但仍按住、内容还没追上时，间隔该时长触发一次松手式收尾跳转
private const val STATIONARY_JUMP_DELAY_MS = 300L
// 触发静止自动收尾要求本次拖动累计行程至少占轨道 30%，避免小范围捏拖也频繁跳转
private const val MIN_TRAVEL_FOR_STATIONARY_JUMP = 0.3f
// 静止判定防抖死区：距最近一次"有效移动"锚点的累计净位移 < 该值一律视为"没动"。
// 手抖绕着锚点振荡（净位移小）→ 不重设计时器，静止 300ms 才凑得齐，自动收尾才可能触发；
// 慢速连续拖动净位移会快速越阈 → 正确重设计时，避免拖到半路被误判静止而误跳。
// 5dp ≈ 屏上十几 px，介于"很轻手抖"与系统触滑阈值（8dp）之间；过大则正常拖动发粘
private val STATIONARY_DEADBAND_DP = 5.dp

/** 胶囊圆角：= 常规宽度 26dp 的一半，使其成为完整胶囊（组件固有形状，不进 Radius 档位） */
private val CapsuleCorner = 13.dp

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
 * - 活动区间默认底部内缩 [bottomInsetDp]=24dp，胶囊不贴屏幕底边（比默认 16dp 再往上削，便于滑到最底端）。
 *
 * @param scrollOffsetPxProvider 当前“图片区已滚像素”（宿主按各自 Lazy 状态近似：行号×行距 + 行内偏移）。
 * @param totalRows 总行数 = ceil(itemCount / spanCount)，用于估算行区总高与百分比。
 * @param scrollByPx 以像素连续滚动一段。
 * @param labelForRow 可选：给目标行生成气泡文案；null 显示百分比。
 * @param topInsetDp 内容区顶部留白（如网格 contentPadding.top），只用于把活动区间起点对齐到“第一行
 *                   实际出现的位置”，不参与可滚量计算（顶部留白会先于首行被滚出屏幕）。
 * @param bottomInsetDp 容器底部视觉间距（默认 24dp），让胶囊不紧贴屏幕底部；不参与可滚量计算。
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
 * @param persistent 用户设置「滚动条常驻」：true 时胶囊进页面即显示、停止滚动不淡出。外观与尺寸
 *                   仍保持正式版（不放大、不加调试用无障碍描述）。默认 false 保持原观感。
 */
@Composable
fun DragScrollThumb(
    scrollOffsetPxProvider: () -> Float,
    totalRows: Int,
    scrollByPx: (Float) -> Unit,
    labelForRow: ((Int) -> String?)? = null,
    modifier: Modifier = Modifier,
    topInsetDp: Dp = 0.dp,
    bottomInsetDp: Dp = 64.dp,
    bottomContentPadDp: Dp = 0.dp,
    rowHeightPx: Float = 200f,
    fadeDelayMs: Long = 2500L,
    scrollToFraction: ((Float) -> Unit)? = null,
    settleToFraction: ((Float) -> Unit)? = null,
    preparePx: (suspend (Float) -> Unit)? = null,
    persistent: Boolean = false
) {
    if (totalRows <= 1 || rowHeightPx <= 0f) return

    // debug 构建下的 AI 调试优化：胶囊常驻不淡出且整体加大，提高 AI「截图→看坐标→点击/拖动」的命中容错
    val debugMode = DebugEnv.isDebug
    // 常驻只影响"是否淡出"，不改变尺寸；debug 同时放大便于 AI 命中
    val alwaysVisible = debugMode || persistent
    val capsuleWidth = if (debugMode) 36.dp else 26.dp
    val capsuleHeight = if (debugMode) 80.dp else 60.dp
    // 胶囊圆角 = 半宽（26/2）→ 真正的胶囊形；这是组件固有形状，不是布局圆角档位
    val capsuleCorner = if (debugMode) 15.dp else CapsuleCorner
    val arrowIconSize = if (debugMode) 22.dp else 18.dp

    val density = LocalDensity.current
    val topInsetPx = with(density) { topInsetDp.toPx() }
    val bottomInsetPx = with(density) { bottomInsetDp.toPx() }
    val bottomContentPadPx = with(density) { bottomContentPadDp.toPx() }
    val capsuleHeightPx = with(density) { capsuleHeight.toPx() }
    // 防抖死区换算成 px，供 onDrag 内"累计净位移"比较（与跟手同一坐标口径）
    val stationaryDeadbandPx = with(density) { STATIONARY_DEADBAND_DP.toPx() }
    val scope = rememberCoroutineScope()

    var containerHeightPx by remember { mutableStateOf(0) }
    // 常驻（debug 或用户设置）下初始即可见；否则保持旧行为：滚动才出现、静止后淡出
    var thumbVisible by remember { mutableStateOf(alwaysVisible) }
    var dragging by remember { mutableStateOf(false) }
    // 松手收尾动画进行中：期间拇指锁定在手指目标处，不被 snapshot 拉回（内容尚在追赶）
    var settling by remember { mutableStateOf(false) }
    // NaN = 首帧尚未对齐。首帧静默落位，避免“一进页面顶部就闪一下”的假象
    var thumbPixel by remember { mutableFloatStateOf(Float.NaN) }
    // 拖动越出端点时产生的视觉过冲量（px），松手后弹簧回 0
    var overshootPx by remember { mutableFloatStateOf(0f) }
    var hideJob by remember { mutableStateOf<Job?>(null) }

    // 拖动"跟手定位"状态：pendingFraction 是拇指(手指)所在的目标位置，内容经 follow 协程
    // 以受步长约束的方式逐帧追向它（拖动中拇指即时到位、内容快速跟上，最终比例一致）。
    var pendingFraction by remember { mutableFloatStateOf(Float.NaN) }
    val followJob = remember { mutableStateOf<Job?>(null) }
    // 本次拖动到达的最大行程占比（相对拖动起点），用于"很长距离"判定；每次 onDrag 重置计时
    var maxTravelFraction by remember { mutableFloatStateOf(0f) }
    // 手指静止检测 job：指头停住仍按住时延迟触发一次自动收尾跳转
    val stationaryJob = remember { mutableStateOf<Job?>(null) }

    // 活动区间（端点位置 = 胶囊中心），底部保留 24dp 视觉间隙（"往上削"，避免胶囊贴底不方便滑到最下面）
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
        // 常驻不淡出（用户设置或 debug）：会消失的控件每次截图状态都不同，无法可靠命中
        if (alwaysVisible) return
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
    // settling=true（松手收尾动画期间）不覆盖拇指：拇指停在手指目标处，避免被尚在追赶的内容拉回跳位
    LaunchedEffect(totalRows, rowHeightPx) {
        snapshotFlow { currentPixel() }.collectLatest { target ->
            if (!dragging && !settling) {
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

    // 用户切换「滚动条常驻」开关即时生效（无需重启/重进页面）：
    // 打开 → 立即显示并落位；关闭 → 立即淡出（若正在拖动则等松手后再由 dragging 分支收尾）。
    LaunchedEffect(alwaysVisible) {
        if (alwaysVisible) {
            if (thumbPixel.isNaN()) {
                val target = currentPixel()
                if (!target.isNaN()) thumbPixel = target
            }
            thumbVisible = true
        } else if (!dragging) {
            thumbVisible = false
        }
    }

    LaunchedEffect(dragging) {
        if (dragging) {
            hideJob?.cancel()
            thumbVisible = true
        } else {
            // 松手：过冲量弹簧回弹到 0。
            // 若正处在 settle 收尾动画中则不移位拇指（内容在追向手指目标，追平后由 snapshot 接管无缝衔接）
            if (!settling) {
                val target = currentPixel()
                if (!target.isNaN()) thumbPixel = target
            }
            overshootPx = 0f
            scheduleFadeOut()
        }
    }

    /**
     * 请求把内容平滑滑到拇指目标比例 [target]。启动跟随协程：每帧以"目标像素−当前像素"的差距为步长，
     * 但单帧不超过约一屏（保证相邻帧画面重叠、滚动像普通滑动一样连续，而非整行瞬移），小差距则像素级跟手。
     * 手指慢移时 1px 也有响应（小相册不再"没反应"）；远距拖动时快速流动但画面连续。拖动中循环自动追最新目标。
     */
    fun requestFollow(target: Float) {
        pendingFraction = target.coerceIn(0f, 1f)
                if (followJob.value?.isActive != true) {
            followJob.value = scope.launch {
                while (isActive) {
                    val t = pendingFraction
                    if (t.isNaN()) break                    // 手势结束/复位
                    val curPx = scrollOffsetPxProvider().coerceIn(0f, maxScrollPx)
                    val targetPx = t * maxScrollPx
                    val delta = targetPx - curPx
                    if (abs(delta) <= 0.5f) {               // 已贴近，精确收尾
                        scrollByPx(delta)
                        pendingFraction = Float.NaN
                        break
                    }
                    // 单帧最大移动量 ≤ 约半屏：任何一帧都不让画面整体被新内容整屏替换（连续感来源）。
                    // 0.8 屏在 1 万张大相册下每帧组合 ~32 个新 item，主线程被占满 400ms+；
                    // 0.5 屏把每帧组合量压到 ~20 个，实测拖动全程 0 卡死帧。
                    val maxStepPx = containerHeightPx.toFloat().coerceAtLeast(1f) * 0.5f
                    val stepPx = if (abs(delta) > maxStepPx) sign(delta) * maxStepPx else delta
                    // **先备后滚（背压）**：把本次步进即将进屏的那段低清备好再滚动——
                    // 顺序不能反（规格口径："可视窗口重算必须早于它触发的重绘"）。
                    // 备图是 IO（~8ms/张、10 路并发），主线程只看到画面在匀速推进；
                    // 反过来"先滚后补"时新格子首帧必为洋红（实测峰值恒 = 屏容）。
                    if (preparePx != null) {
                        com.example.yumoflatimagemanager.ui.performance.ChromaProbe.log(
                            "ev=follow step=${stepPx} rowH=${rowHeightPx} vis=${scrollOffsetPxProvider().toInt()}"
                        )
                        preparePx(stepPx)
                    }
                    scrollByPx(stepPx)
                    delay(FOLLOW_TICK_MS)
                }
            }
        }
    }

    /**
     * 长按拖动中的"静止自动收尾"：用户把胶囊拖到目标位置后手指停住但仍按住，
     * 若内容还在慢速追赶（落后超过约一行）且本段拖动行程 ≥ 轨道 30%，则执行一次与松手
     * 完全一致的收尾跳转（settleToFraction / scrollToFraction / scrollByPx），免去漫长等待；
     * "停住"带防抖死区（[STATIONARY_DEADBAND_DP]）：轻微手抖不重设计时器、也不打断已触发的
     * 收尾，只有移出死区的真实移动才会取消 [settling] 并恢复跟手。
     */
    fun maybeJumpWhileHolding() {
        if (!dragging) return
        // 收尾动画飞行中不重复触发（上一次跳转还没落定又跳一次会互相打架）
        if (settling) return
        if (maxTravelFraction < MIN_TRAVEL_FOR_STATIONARY_JUMP) return
        val f = pendingFraction
        if (f.isNaN() || travel <= 0f || maxScrollPx <= 0f) return
        val curPx = scrollOffsetPxProvider().coerceIn(0f, maxScrollPx)
        val targetPx = f * maxScrollPx
        // 落后 ≤ 约一行就视为已追上，无需再跳
        if (abs(targetPx - curPx) <= rowHeightPx) return
        // 停止自驱追赶，交给与松手一致的收尾（可被用户继续拖动打断）。
        // 远距（落后 > 6 行）不做动画落位：动画要逐帧组合沿途 item，大相册实测
        // 单帧卡 548~831ms、清缓存后沿途洋红全屏。直接瞬跳落位，跟手协程已取消。
        val rowsBehind = if (rowHeightPx > 0f) abs(targetPx - curPx) / rowHeightPx else 0f
        followJob.value?.cancel()
        followJob.value = null
        when {
            settleToFraction != null && rowsBehind <= 6f -> {
                settling = true
                settleToFraction(f)
                scope.launch {
                    delay(SETTLE_LOCK_MS)
                    settling = false
                }
            }
            else -> scrollToFraction?.invoke(f)
        }
    }

    /** 重置手指静止计时：仅"有效移动"（越过防抖死区）后调用；微抖不重置，
     *  停住 [STATIONARY_JUMP_DELAY_MS] 后尝试自动收尾 */
    fun resetStationaryTimer() {
        stationaryJob.value?.cancel()
        stationaryJob.value = scope.launch {
            delay(STATIONARY_JUMP_DELAY_MS)
            maybeJumpWhileHolding()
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
                            shape = RoundedCornerShape(Radius.sm),
                            color = MaterialTheme.colorScheme.inverseSurface,
                            contentColor = MaterialTheme.colorScheme.inverseOnSurface,
                            shadowElevation = Elevation.Overlay
                        ) {
                            Text(
                                text = bubbleText,
                                style = MaterialTheme.typography.labelLarge,
                                fontSize = MaterialTheme.typography.bodyMedium.fontSize,
                                modifier = Modifier.padding(horizontal = Spacing.md, vertical = Spacing.sm)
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
                                width = 2.dp,
                                // 静态边框唯一色源 = outline（见 borders-outline 议题）
                                color = MaterialTheme.colorScheme.outline,
                                shape = RoundedCornerShape(capsuleCorner)
                            )
                            .then(
                                // debug 下暴露无障碍语义，让 mobile-mcp 的 list_elements_on_screen 能在元素树中发现它
                                if (debugMode) Modifier.semantics {
                                    contentDescription = "快滚胶囊"
                                } else Modifier
                            )
                            .pointerInput(travel, maxScrollPx) {
                                // 拖动模型：内容/拇指都用"比例增量"推进（dragAmount 是手指帧间相对位移，
                                // 与坐标系/胶囊移动无关，天然不漂移）。端点由 fractionToPixel 的 clamp + overshoot 兜住。
                                var startFraction = 0f
                                var accumulatedFraction = 0f
                                // 防抖锚点：最近一次"有效移动"时的累计行程。净位移相对它累计而非看单帧幅度；
                                // 锚点沿用 fraction 口径（与跟手同一数据源），避免用胶囊节点坐标——
                                // 节点随手指位移，其局部坐标会被位移抵消，导致判抖失真
                                var stillnessAnchorFraction = 0f
                                detectDragGestures(
                                    onDragStart = {
                                        if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
                                            com.example.yumoflatimagemanager.ui.performance.ChromaProbe
                                                .log("ev=dragstart")
                                        }
                                        dragging = true
                                        if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
                                            com.example.yumoflatimagemanager.ui.performance.ChromaProbe.log("ev=dragstart2")
                                        }
                                        if (thumbPixel.isNaN()) thumbPixel = currentPixel()
                                        startFraction = pixelToFraction(thumbPixel)
                                        accumulatedFraction = 0f
                                        stillnessAnchorFraction = 0f
                                        maxTravelFraction = 0f
                                        stationaryJob.value?.cancel()
                                        stationaryJob.value = null
                                        overshootPx = 0f
                                        thumbVisible = true
                                        settling = false
                                        pendingFraction = Float.NaN
                                        followJob.value?.cancel()
                                        followJob.value = null
                                    },
                                    onDrag = moving@{ change, dragAmount ->
                                        change.consume()
                                        if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
                                            com.example.yumoflatimagemanager.ui.performance.ChromaProbe
                                                .log("ev=drag dy=%.0f".format(dragAmount.y))
                                        }
                                        // 整段手指行程 ≈ 整段轨道滚动（防抖判定复用这份累计，口径与跟手一致）
                                        accumulatedFraction += dragAmount.y / travel
                                        // 防抖：自最近一次"有效移动"锚点起的累计净位移越过死区才算真的移动。
                                        // 手抖绕锚点振荡 → 净位移 < 死区 → 视为没动；慢速连续拖动净位移快速越阈 → 算移动
                                        val movedBeyondDeadband = abs(
                                            accumulatedFraction - stillnessAnchorFraction
                                        ) * travel >= stationaryDeadbandPx
                                        if (movedBeyondDeadband) {
                                            stillnessAnchorFraction = accumulatedFraction
                                        } else if (settling) {
                                            // 自动收尾已触发而手指仅是微抖：整段忽略——不取消 settling、
                                            // 也不启动跟手协程。只有移出死区的真实拖动才会在下方接管并打断
                                            return@moving
                                        }
                                        // 用户真实移动：退出可能进行中的自动收尾锁存，恢复跟手
                                        settling = false
                                        maxTravelFraction = maxOf(
                                            maxTravelFraction,
                                            abs(accumulatedFraction)
                                        )
                                        val rawFraction = startFraction + accumulatedFraction
                                        // 拇指跟手（可越出端点一小段，视觉过冲由 overshoot 绘制）
                                        thumbPixel = fractionToPixel(rawFraction)
                                        overshootPx = overshootAmountFor(rawFraction)
                                        // 内容：像素级逐帧追向拇指目标比例（端点由 Lazy 自行截断）
                                        requestFollow(rawFraction.coerceIn(0f, 1f))
                                        // 仅"有效移动"重置静止计时：微抖不重置 → 停稳 300ms 即可触发自动收尾
                                        if (movedBeyondDeadband) resetStationaryTimer()
                                    },
                                    onDragEnd = {
                                        dragging = false
                                        stationaryJob.value?.cancel()
                                        stationaryJob.value = null
                                        // 松手：停自驱追赶并把残余距离收尾（settle 动画可被用户新触摸打断）。
                                        // 仅"动画式收尾"需要锁存拇指（内容尚在追赶）；即时定位立刻到位无需锁
                                        followJob.value?.cancel()
                                        followJob.value = null
                                        val f = pendingFraction
                                        if (!f.isNaN()) {
                                            when {
                                                settleToFraction != null -> {
                                                    settling = true
                                                    settleToFraction(f)
                                                    // 动画必然在锁存期内完成，解锁后内容已就位、snapshot 接管无跳变
                                                    scope.launch {
                                                        delay(SETTLE_LOCK_MS)
                                                        settling = false
                                                    }
                                                }
                                                scrollToFraction != null -> scrollToFraction(f)
                                                else -> scrollByPx(
                                                    (f * maxScrollPx) -
                                                        scrollOffsetPxProvider().coerceIn(0f, maxScrollPx)
                                                )
                                            }
                                        } else {
                                            settling = false
                                        }
                                        pendingFraction = Float.NaN
                                    },
                                    onDragCancel = {
                                        stationaryJob.value?.cancel()
                                        stationaryJob.value = null
                                        overshootPx = 0f
                                        dragging = false
                                        settling = false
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
                            Spacer(Modifier.height(Spacing.xs))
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
