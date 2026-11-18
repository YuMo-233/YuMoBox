/*
This Source Code Form is subject to the terms of the Apache Public License,
ver. 2.0. If a copy of the Apache 2.0 was not distributed with this file, You can
obtain one at

                            https://www.apache.org/licenses/LICENSE-2.0

Copyright (c) 2025 YuMo
*/
package com.example.yumoflatimagemanager.ui.performance

import android.os.SystemClock
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect

/**
 * 网格图片加载档位：宿主根据滚动速度选择当前该让 cell 怎么加载。
 * - [LOAD]：正常加载（停稳/慢速浏览，或"减速预判"认为快要停稳时提前错峰补载）。
 * - [DEFERRED]：稍快的滚动。允许加载但必须先在屏上驻留一小段（由组件实现），掠过的格子不发请求。
 * - [HOLD]：极快滚动，彻底不发起新加载（已加载过的图仍直接显示），等速度降下来再加载。
 */
enum class ScrollLoadMode { LOAD, DEFERRED, HOLD }

/**
 * 滚动加载档位检测器
 *
 * 职责：测量 LazyVerticalGrid 的滚动速度，折算成 [ScrollLoadMode] 供网格按档位加载图片。
 * 只用"速度"做闸门（高速风暴要靠速度识别），并额外引入两个让切换更丝滑的手段：
 *
 * 1. 减速预判：速度只是 EMA 平滑后的"当前速度"，但人甩动后总是会减速停下。
 *    当检测到明显减速（加速度为较大负值）且速度已落到中低速段时，不等完全停稳就提前切到
 *    [ScrollLoadMode.LOAD]，让"将要停住的区域"提前错峰补载——停下来时不会整屏同时弹图，
 *    观感更像水漫铺满。
 * 2. 档位去抖：离开 HOLD（高档）需要连续若干次采样都低于阈值才生效，避免速度在档位边界
 *    附近抖动导致格子反复"加载↔不加载"。
 *
 * 位移/速度度量只用滚动位置（单调位置 = 行号×行高+行内偏移），不依赖 isScrollInProgress：
 * 胶囊拖动是逐次短促 scrollBy，isScrollInProgress 会在每次调用间隙回落，若据此判定会导致快滚状态复位。
 * "静止"只看位移：手指按住不动（即使 isScrollInProgress 因拖拽会话仍为 true）持续超过宽限，
 * 也视为已停稳并复位到 LOAD，避免"按住就不加载、松手才加载"的怪现象。
 */
object ScrollPerformanceManager {

    // 速度分档阈值（行/秒）。行高因列数/屏幕而异，故用"行/秒"而不直接用 px/s
    private const val ROWS_PER_SEC_LOAD_MAX = 3.5f   // 低于它视为慢速浏览 → LOAD
    private const val ROWS_PER_SEC_HOLD_MIN = 14f    // 高于它视为极快滚动 → HOLD

    // **瞬时极速直入 HOLD**：单次位移折算速度超过它，不等 EMA 平滑就立即进 HOLD。
    // 为什么需要：EMA 平滑系数 0.45，极速拖拽头几帧仍在 LOAD 档 → 那几帧照常发起大量解码，
    // 造成"刚拖瞬间卡一下"（真机实测偶发 95th 97ms 尖刺、Slow UI thread 集中在前段）。
    // 取 HOLD 阈值的 2 倍：只有真正极速位移才直入，正常慢滚不会误判。
    private const val ROWS_PER_SEC_INSTANT_HOLD = ROWS_PER_SEC_HOLD_MIN * 2f

    // 减速预判：明显减速（加速度低于该值，单位 行/秒²）且速度已 <= 该值时，
    // 提前放行 LOAD，让将停区域先出图（错峰、更丝滑）
    private const val ROWS_PER_SEC_EARLY_RELEASE_MAX = 6f
    private const val ACCEL_DECEL_THRESHOLD = -60f

    // 档位去抖：离开 HOLD 需要连续几次采样都低于阈值才生效
    private const val ZONE_SETTLE_SAMPLES = 2

    // EMA 平滑系数：速度 vs 加速度（加速度系数更小 → 更平滑，只用于识别"趋势"不用于闸门）
    private const val VELOCITY_EMA_ALPHA = 0.45f
    private const val ACCEL_EMA_ALPHA = 0.3f

    // 看门狗：停稳后超过该时长仍无位移 → 复位 LOAD
    private const val IDLE_RESET_MS = 150L

    // 看门狗轮询间隔
    private const val WATCHDOG_TICK_MS = 100L

    /**
     * 观察 [lazyGridState] 的滚动速度，返回当前应使用的 [ScrollLoadMode]。
     * [spanCount] 为网格列数，用于把 item 索引折算成单调滚动行位置。
     * [enabled] 为 false 时恒返回 [ScrollLoadMode.LOAD]（宿主可关闭门控）。
     */
    @Composable
    fun rememberScrollLoadMode(
        lazyGridState: LazyGridState,
        spanCount: Int,
        enabled: Boolean = true,
        /**
         * 外部持有的档位状态。传入时本函数写入它、不再自建，从而让**同一份档位**
         * 既驱动格子加载门控，又被自定义预取策略读取（见 [ScrollAwareGridPrefetchStrategy]）。
         * 预取策略必须在 `rememberLazyGridState` 时就绪，而档位又依赖该 state，
         * 靠外部 state 打断这个顺序依赖。
         */
        modeState: MutableState<ScrollLoadMode>? = null
    ): State<ScrollLoadMode> {
        if (!enabled) return remember { mutableStateOf(ScrollLoadMode.LOAD) }
        val mode = modeState ?: remember { mutableStateOf(ScrollLoadMode.LOAD) }

        // 上一次"发生位移"的时间，供两个协程共享：速度采集器更新它，静止看门狗读取它
        val lastMoveMs = remember { mutableLongStateOf(Long.MIN_VALUE) }

        // 速度采集器：位置变化时按"行/秒"更新 EMA 速度/加速度并映射到档位（不依赖 isScrollInProgress）
        LaunchedEffect(lazyGridState, spanCount) {
            var lastPos = scrollPositionPx(lazyGridState, spanCount)
            var lastEventMs = SystemClock.uptimeMillis()
            var emaRowsPerSec = -1f   // <0 表示尚未有速度样本
            var emaAccel = 0f
            // 离开 HOLD 的去抖计数：需要连续低速采样达到 [ZONE_SETTLE_SAMPLES] 才生效
            var settleCount = 0

            snapshotFlow {
                scrollPositionPx(lazyGridState, spanCount)
            }.collect { pos ->
                val nowMs = SystemClock.uptimeMillis()
                val deltaPx = abs(pos - lastPos)

                if (deltaPx > 0.5f) {
                    val rowHeightPx = currentRowHeightPx(lazyGridState).coerceAtLeast(1f)
                    val dtSec = (nowMs - lastEventMs).coerceAtLeast(1L).toFloat() / 1000f
                    val instRowsPerSec = (deltaPx / rowHeightPx) / dtSec

                    if (emaRowsPerSec < 0f) {
                        emaRowsPerSec = instRowsPerSec
                    } else {
                        val prevVelocity = emaRowsPerSec
                        emaRowsPerSec = prevVelocity * (1f - VELOCITY_EMA_ALPHA) + instRowsPerSec * VELOCITY_EMA_ALPHA
                        val instAccel = (emaRowsPerSec - prevVelocity) / dtSec // 行/秒²
                        emaAccel = emaAccel * (1f - ACCEL_EMA_ALPHA) + instAccel * ACCEL_EMA_ALPHA
                    }

                    lastPos = pos
                    lastEventMs = nowMs
                    lastMoveMs.longValue = nowMs

                    // 瞬时极速：不等 EMA 平滑，直接进 HOLD（避免极速拖拽头几帧仍狂解码造成尖刺）。
                    val newMode = if (instRowsPerSec > ROWS_PER_SEC_INSTANT_HOLD) {
                        settleCount = 0
                        ScrollLoadMode.HOLD
                    } else {
                        nextMode(
                            velocity = emaRowsPerSec,
                            accel = emaAccel,
                            current = mode.value,
                            settleCountRef = { settleCount = it },
                            currentSettleCount = settleCount
                        )
                    }
                    if (newMode != mode.value) mode.value = newMode
                }
                // 无位移帧不处理（胶囊短促间隙等），交给看门狗按静止时长判定
            }
        }

        // 静止看门狗：只看"最后一次位移"距今的时长——无位移持续超过宽限即复位 LOAD。
        // 故意不判 isScrollInProgress：手指按住不动时 Compose 拖拽会话会让它保持 true，
        // 若依赖它，"快滚后按住看"会一直停在 HOLD 不加载，直到松手才恢复。
        LaunchedEffect(lazyGridState, spanCount) {
            while (true) {
                delay(WATCHDOG_TICK_MS)
                val nowMs = SystemClock.uptimeMillis()
                val lastMove = lastMoveMs.longValue
                if (lastMove != Long.MIN_VALUE && nowMs - lastMove >= IDLE_RESET_MS) {
                    if (mode.value != ScrollLoadMode.LOAD) mode.value = ScrollLoadMode.LOAD
                }
            }
        }

        return mode
    }

    /**
     * 由"EMA 速度 + EMA 加速度 + 当前档位"推算下一档位（纯函数便于推理）。
     * - 速度 > HOLD 阈值：直接 HOLD，重置去抖计数。
     * - 刚从 HOLD 掉下来：需连续 [ZONE_SETTLE_SAMPLES] 次低速（去抖）；若期间"明显减速且速度
     *   已很低"则提前切 LOAD（减速预判，提前错峰补载）。
     * - 常态（非 HOLD）：按速度映射 DEFERRED / LOAD。
     */
    private fun nextMode(
        velocity: Float,
        accel: Float,
        current: ScrollLoadMode,
        currentSettleCount: Int,
        settleCountRef: (Int) -> Unit
    ): ScrollLoadMode {
        if (velocity > ROWS_PER_SEC_HOLD_MIN) {
            settleCountRef(0)
            return ScrollLoadMode.HOLD
        }

        if (current == ScrollLoadMode.HOLD) {
            // 正在从高速回落：先累积"低速确认"次数，避免在阈值边缘抖动
            val newSettle = currentSettleCount + 1
            val decelEarlyRelease = accel < ACCEL_DECEL_THRESHOLD && velocity <= ROWS_PER_SEC_EARLY_RELEASE_MAX
            if (newSettle >= ZONE_SETTLE_SAMPLES || decelEarlyRelease) {
                settleCountRef(0)
                // 减速预判：明显减速且速度已低 → 直接 LOAD（不等驻留），让将停区域先出图
                if (decelEarlyRelease) return ScrollLoadMode.LOAD
                return if (velocity > ROWS_PER_SEC_LOAD_MAX) ScrollLoadMode.DEFERRED else ScrollLoadMode.LOAD
            }
            settleCountRef(newSettle)
            return ScrollLoadMode.HOLD
        }

        settleCountRef(0)
        return if (velocity > ROWS_PER_SEC_LOAD_MAX) ScrollLoadMode.DEFERRED else ScrollLoadMode.LOAD
    }

    /**
     * 把网格滚动位置折算为单调递增的像素位置，避免跨行回卷导致位移测不准。
     * 行高取当前首个可见 item 的主轴尺寸；网格间距带来的少量误差在阈值容忍范围内。
     */
    private fun scrollPositionPx(state: LazyGridState, spanCount: Int): Float {
        val first = state.layoutInfo.visibleItemsInfo.firstOrNull() ?: return 0f
        val rowHeightPx = first.size.height.coerceAtLeast(1).toFloat()
        val cols = spanCount.coerceAtLeast(1)
        val row = state.firstVisibleItemIndex / cols
        return row * rowHeightPx + state.firstVisibleItemScrollOffset
    }

    /** 当前行的像素高度（用于把像素位移折算成"行/秒"） */
    private fun currentRowHeightPx(state: LazyGridState): Float {
        val first = state.layoutInfo.visibleItemsInfo.firstOrNull() ?: return 1f
        return first.size.height.coerceAtLeast(1).toFloat()
    }
}
