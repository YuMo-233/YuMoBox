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
 * - [LOAD]：正常加载（停稳/慢速浏览）。此时格子可直接发起加载；若刚从 HOLD 退出会带交错延迟，铺满时渐次出现。
 * - [DEFERRED]：稍快的滚动。图片仍允许加载，但必须先在屏上驻留一小段（由组件实现），
 *   掠过的格子不发请求、稍作停留的格子会缓缓出图——即"稍快还是可以缓缓加载一点"。
 * - [HOLD]：极快滚动。彻底不发起新加载（已加载过的图仍直接显示），等速度降下来再加载。
 */
enum class ScrollLoadMode { LOAD, DEFERRED, HOLD }

/**
 * 快速滚动检测器
 *
 * 职责：测量 LazyVerticalGrid 的滚动速度，折算成 [ScrollLoadMode] 供网格按档位加载图片，
 * 参考 vivo 系统相册与 PictureSelector 的"快速滑动不加载"思路，但把二值门控细化为三档：
 * - 停稳/慢速(<=约3.5行/秒) → LOAD
 * - 中速(约3.5~14行/秒)   → DEFERRED（"稍快仍缓缓加载"）
 * - 极快(>约14行/秒)      → HOLD（彻底不加载）
 *
 * 速度用 EMA 平滑，避免单帧抖动造成档位来回跳。速度按"行/秒"计量（行高取自 layoutInfo），
 * 因此不同列数/屏幕密度下行为一致。
 *
 * 位移/速度度量只用滚动位置（单调位置 = 行号×行高+行内偏移），不依赖 isScrollInProgress：
 * 胶囊拖动是逐次短促 scrollBy，isScrollInProgress 会在每次调用间隙回落，若据此判定会导致快滚状态复位。
 * 滚动停住后由看门狗兜底复位到 LOAD，避免卡在高档位不加载。
 */
object ScrollPerformanceManager {

    // 速度分档阈值（行/秒）。行高因列数/屏幕而异，故用"行/秒"而不直接用 px/s
    private const val ROWS_PER_SEC_LOAD_MAX = 3.5f   // 低于它视为慢速浏览 → LOAD
    private const val ROWS_PER_SEC_HOLD_MIN = 14f    // 高于它视为极快滚动 → HOLD

    // EMA 平滑系数：新瞬时速度占比，越大越快适应当前速度
    private const val VELOCITY_EMA_ALPHA = 0.45f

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
        enabled: Boolean = true
    ): State<ScrollLoadMode> {
        if (!enabled) return remember { mutableStateOf(ScrollLoadMode.LOAD) }
        val mode = remember { mutableStateOf(ScrollLoadMode.LOAD) }

        // 上一次"发生位移"的时间，供两个协程共享：速度采集器更新它，静止看门狗读取它
        val lastMoveMs = remember { mutableLongStateOf(Long.MIN_VALUE) }

        // 速度采集器：位置变化时按"行/秒"更新 EMA 速度并映射到档位（不依赖 isScrollInProgress）
        LaunchedEffect(lazyGridState, spanCount) {
            var lastPos = scrollPositionPx(lazyGridState, spanCount)
            var lastEventMs = SystemClock.uptimeMillis()
            var emaRowsPerSec = -1f

            snapshotFlow {
                scrollPositionPx(lazyGridState, spanCount)
            }.collect { pos ->
                val nowMs = SystemClock.uptimeMillis()
                val deltaPx = abs(pos - lastPos)

                if (deltaPx > 0.5f) {
                    val rowHeightPx = currentRowHeightPx(lazyGridState).coerceAtLeast(1f)
                    val dtSec = (nowMs - lastEventMs).coerceAtLeast(1L).toFloat() / 1000f
                    val instRowsPerSec = (deltaPx / rowHeightPx) / dtSec

                    if (emaRowsPerSec < 0f) emaRowsPerSec = instRowsPerSec
                    else emaRowsPerSec = emaRowsPerSec * (1f - VELOCITY_EMA_ALPHA) + instRowsPerSec * VELOCITY_EMA_ALPHA

                    lastPos = pos
                    lastEventMs = nowMs
                    lastMoveMs.longValue = nowMs

                    val newMode = when {
                        emaRowsPerSec > ROWS_PER_SEC_HOLD_MIN -> ScrollLoadMode.HOLD
                        emaRowsPerSec > ROWS_PER_SEC_LOAD_MAX -> ScrollLoadMode.DEFERRED
                        else -> ScrollLoadMode.LOAD
                    }
                    if (newMode != mode.value) mode.value = newMode
                }
                // 无位移帧不处理（胶囊短促间隙等），交给看门狗按静止时长判定
            }
        }

        // 静止看门狗：真正停住（无位移且非滚动中）超过宽限 → 复位 LOAD，兜底触发恢复加载
        LaunchedEffect(lazyGridState, spanCount) {
            while (true) {
                delay(WATCHDOG_TICK_MS)
                val nowMs = SystemClock.uptimeMillis()
                val lastMove = lastMoveMs.longValue
                if (lastMove != Long.MIN_VALUE &&
                    !lazyGridState.isScrollInProgress &&
                    nowMs - lastMove >= IDLE_RESET_MS
                ) {
                    if (mode.value != ScrollLoadMode.LOAD) mode.value = ScrollLoadMode.LOAD
                }
            }
        }

        return mode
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
