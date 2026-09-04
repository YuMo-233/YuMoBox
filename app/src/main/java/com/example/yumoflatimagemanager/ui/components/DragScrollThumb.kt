package com.example.yumoflatimagemanager.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 相册网格的“拖拽快滚”浮空胶囊（右侧竖向胶囊，内含 ↑↓）。
 *
 * 定位模型（业界 scrollbar 语义）：胶囊位置 = 已滚像素 / 真实最大可滚像素，再线性映射到活动区间。
 * 宿主传 scrollOffsetPxProvider（≈ 首可见行号×行距 + 行内滚动偏移，即“图片区已滚像素”），组件用
 * “行区总高 + 底部内容留白 − 容器可视高”作为可滚总量（分母）。旧实现把“行区总高”直接当分母，
 * 漏扣可视高：滚动到底时偏移量永远达不到分母 → 胶囊永远停在中途、离底部差一截；内容越接近一屏
 * （可滚量越小）错位越明显，甚至因位置停留在错误区域而“看不见”。
 *
 * - 内容不足一屏（无可滚动量）时整组件隐藏（原生滚动条行为，不渲染）；
 * - 滚动出现、静置 fadeDelayMs 淡出；首帧静默落位，不闪一下再消失；
 * - 按住出现气泡：时间排序给日期、其余给百分比；
 * - 胶囊：主题 surface 实体浅色底 + 主题主色描边，↑↓ 图标主色。
 *
 * @param scrollOffsetPxProvider 当前“图片区已滚像素”（宿主按各自 Lazy 状态近似：行号×行距 + 行内偏移）。
 * @param totalRows 总行数 = ceil(itemCount / spanCount)，用于估算行区总高与百分比。
 * @param scrollByPx 以像素连续滚动一段。
 * @param labelForRow 可选：给目标行生成气泡文案；null 显示百分比。
 * @param topInsetDp 内容区顶部留白（如网格 contentPadding.top），只用于把活动区间起点对齐到“第一行
 *                   实际出现的位置”，不参与可滚量计算（顶部留白会先于首行被滚出屏幕）。
 * @param bottomInsetDp 容器底部视觉避让（让胶囊不要压到别的 UI），不参与可滚量计算。
 * @param bottomContentPadDp 内容区底部额外滚动留白（如网格 contentPadding.bottom），会真实加长可滚总量。
 * @param rowHeightPx 单行像素高 = 单元格高 + 纵向间距（滚动脉冲单位与分母估算共用，须与真实网格一致）。
 */
@Composable
fun DragScrollThumb(
    scrollOffsetPxProvider: () -> Float,
    totalRows: Int,
    scrollByPx: (Float) -> Unit,
    labelForRow: ((Int) -> String?)? = null,
    modifier: Modifier = Modifier,
    topInsetDp: Dp = 0.dp,
    bottomInsetDp: Dp = 0.dp,
    bottomContentPadDp: Dp = 0.dp,
    rowHeightPx: Float = 200f,
    fadeDelayMs: Long = 1200L
) {
    if (totalRows <= 1 || rowHeightPx <= 0f) return

    val density = LocalDensity.current
    val topInsetPx = with(density) { topInsetDp.toPx() }
    val bottomInsetPx = with(density) { bottomInsetDp.toPx() }
    val bottomContentPadPx = with(density) { bottomContentPadDp.toPx() }
    val capsuleHeightPx = with(density) { 60.dp.toPx() }
    val scope = rememberCoroutineScope()

    var containerHeightPx by remember { mutableStateOf(0) }
    var thumbVisible by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    // NaN = 首帧尚未对齐。首帧静默落位，避免“一进页面顶部就闪一下然后消失”的假象
    var thumbPixel by remember { mutableFloatStateOf(Float.NaN) }
    var hideJob by remember { mutableStateOf<Job?>(null) }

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

    fun pixelToFraction(px: Float): Float =
        if (travel <= 0f) 0f
        else ((px - rangeTop) / travel).coerceIn(0f, 1f)

    fun fractionToPixel(fraction: Float): Float =
        rangeTop + travel * fraction.coerceIn(0f, 1f)

    /**
     * 实时计算胶囊应处像素位。必须每次从 [containerHeightPx]（state）重新读取并现算几何，
     * 不能复用组合期闭包里的 rangeBottom/travel——它们首次组合时容器还没测量（高=0），
     * 捕获进协程会导致轮询永远按旧值算，胶囊永远不出现/不跟随。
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

    fun scheduleFadeOut() {
        hideJob?.cancel()
        if (!dragging) {
            hideJob = scope.launch {
                delay(fadeDelayMs)
                thumbVisible = false
            }
        }
    }

    // 轮询对齐：页面滚动时胶囊始终跟到真实位置（不依赖离散行号，避免“对不上/不动”）。
    // key 随 totalRows/rowHeightPx 变化，保证切相册/换列数后按新内容计算
    LaunchedEffect(totalRows, rowHeightPx) {
        while (true) {
            if (!dragging) {
                val target = currentPixel()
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
            delay(33) // ≈30fps，开销低
        }
    }

    LaunchedEffect(dragging) {
        if (dragging) {
            hideJob?.cancel()
            thumbVisible = true
        } else {
            val target = currentPixel()
            if (!target.isNaN()) thumbPixel = target
            scheduleFadeOut()
        }
    }

    // 手指在整个区间行程上滑过 ≈ 滚动 maxScrollPx 像素（拖动量与真实可滚量严格对应）
    val fingerToScrollFactor = (maxScrollPx / travel).coerceAtLeast(1f)

    // 气泡内容按当前胶囊比例映射到“行”
    val bubbleFraction = if (thumbPixel.isNaN()) 0f else pixelToFraction(thumbPixel)
    val bubbleRow = (bubbleFraction * (totalRows - 1)).roundToInt()
    val bubbleText = labelForRow?.invoke(bubbleRow)
        ?: "${(bubbleRow * 100f / (totalRows - 1)).roundToInt()}%"

    val capsuleTopDp by animateDpAsState(
        targetValue = with(density) {
            ((if (thumbPixel.isNaN()) rangeTop else thumbPixel) - capsuleHeightPx / 2f).toDp()
        },
        animationSpec = tween(durationMillis = if (dragging) 0 else 100),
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
                            y = with(density) { capsuleTopDp.toPx() }.roundToInt()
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
                            .width(26.dp)
                            .height(60.dp)
                            .graphicsLayer {
                                scaleX = if (dragging) 1.08f else 1f
                                scaleY = if (dragging) 1.08f else 1f
                            }
                            .clip(RoundedCornerShape(13.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .border(
                                width = 1.5.dp,
                                color = MaterialTheme.colorScheme.primary,
                                shape = RoundedCornerShape(13.dp)
                            )
                            .pointerInput(travel, maxScrollPx) {
                                var startFraction = 0f
                                var accumulatedFraction = 0f
                                detectDragGestures(
                                    onDragStart = {
                                        dragging = true
                                        if (thumbPixel.isNaN()) thumbPixel = currentPixel()
                                        startFraction = pixelToFraction(thumbPixel)
                                        accumulatedFraction = 0f
                                        thumbVisible = true
                                    },
                                    onDrag = { change, dragAmount ->
                                        change.consume()
                                        // 按行程比例换算：整段手指 ≈ 整段滚动（拖动量与 thumb 视觉位置同源）
                                        accumulatedFraction += dragAmount.y / travel
                                        val fraction = (startFraction + accumulatedFraction)
                                            .coerceIn(0f, 1f)
                                        thumbPixel = fractionToPixel(fraction)
                                        scrollByPx(dragAmount.y * fingerToScrollFactor)
                                    },
                                    onDragEnd = { dragging = false },
                                    onDragCancel = { dragging = false }
                                )
                            }
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                imageVector = Icons.Filled.KeyboardArrowUp,
                                contentDescription = "向上",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.height(2.dp))
                            Icon(
                                imageVector = Icons.Filled.KeyboardArrowDown,
                                contentDescription = "向下",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
