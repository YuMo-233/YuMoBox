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
 * 快速滚动检测器
 *
 * 职责：检测 LazyVerticalGrid 是否处于"快速滚动"状态。
 * 快速滚动期间宿主应暂停逐格图片加载（未加载过的 cell 不发 Coil 请求、保持空白），
 * 待滚动明显放慢或完全停止后再恢复加载——参考 vivo 系统相册与 PictureSelector 的
 * "快速滑动不加载"策略，避免飞滚/拖拽快滚时路过的 cell 瞬时大量触发解码导致卡顿甚至 OOM。
 *
 * 采用"位移驱动 + 双阈值时间窗迟滞 + 静止看门狗"：
 * - 判定只看滚动位置位移，不依赖 isScrollInProgress：胶囊拖动是逐次短促的 scrollBy，
 *   isScrollInProgress 会在每次调用间隙回落为 false，若据此复位会导致快滚状态永远来不及置位。
 * - 进入快速滚动：某次位移 > [FAST_THRESHOLD_PX]
 * - 退出快速滚动（仍在小幅移动，慢速漫滚场景）：位移持续 <= [SLOW_THRESHOLD_PX] 超过 [SLOW_SUSTAIN_MS]
 * - 退出快速滚动（已静止）：看门狗检测到"无位移且非滚动中"持续超过 [SLOW_SUSTAIN_MS] 后复位
 *   （位移停止后 snapshotFlow 不再发事件，需要看门狗兜底，避免卡在快速滚动态一直不加载）
 *
 * 位移度量为单调滚动位置（行号×行高+行内偏移）。之所以不用 firstVisibleItemScrollOffset：
 * 它只是"首个可见 item 行内的像素偏移"，每滚过一行就会回卷归零，跨行连续快滚时测不准位移。
 */
object ScrollPerformanceManager {

    // 进入"快速滚动"的位移阈值（px/事件），沿用 PictureSelector 参考值 150
    private const val FAST_THRESHOLD_PX = 150f

    // 判定"已明显放慢"的位移阈值（px/事件），低于它并持续一段时间才允许恢复加载
    private const val SLOW_THRESHOLD_PX = 60f

    // 慢速/静止需持续的时长：滚动中持续慢速超过它、或静止超过它，都退出快速滚动
    private const val SLOW_SUSTAIN_MS = 150L

    // 看门狗轮询间隔：只读滚动状态，成本极低；静止判定粒度 100ms 已够
    private const val WATCHDOG_TICK_MS = 100L

    /**
     * 观察 [lazyGridState] 的滚动速度，返回"当前是否处于快速滚动"的只读状态。
     * [spanCount] 为网格列数，用于把 item 索引折算成单调滚动行位置。
     * [enabled] 为 false 时恒返回 false（宿主可关闭门控）。
     */
    @Composable
    fun rememberIsFastScrolling(
        lazyGridState: LazyGridState,
        spanCount: Int,
        enabled: Boolean = true
    ): State<Boolean> {
        if (!enabled) return remember { mutableStateOf(false) }
        val isFast = remember { mutableStateOf(false) }

        // 上一次"发生位移"的时间，供两个协程共享：位移采集器更新它，静止看门狗读取它
        val lastMoveMs = remember { mutableLongStateOf(Long.MIN_VALUE) }

        // 位移采集器：位置每次变化都按位移增量判定快慢（不依赖 isScrollInProgress）
        LaunchedEffect(lazyGridState, spanCount) {
            var lastPos = scrollPositionPx(lazyGridState, spanCount)
            // 慢速观察窗起点；Long.MIN_VALUE 表示"当前不在观察慢速"
            var slowSinceMs = Long.MIN_VALUE

            snapshotFlow {
                scrollPositionPx(lazyGridState, spanCount)
            }.collect { pos ->
                val nowMs = SystemClock.uptimeMillis()
                val deltaPx = abs(pos - lastPos)

                if (deltaPx > 0.5f) {
                    lastPos = pos
                    lastMoveMs.longValue = nowMs

                    if (deltaPx > FAST_THRESHOLD_PX) {
                        // 大幅位移：进入/保持快速滚动，并重置慢速观察窗
                        if (!isFast.value) isFast.value = true
                        slowSinceMs = Long.MIN_VALUE
                    } else if (isFast.value) {
                        if (deltaPx <= SLOW_THRESHOLD_PX) {
                            // 已明显放慢但仍在小幅移动：累积慢速时长，达标即退出快速滚动
                            if (slowSinceMs == Long.MIN_VALUE) slowSinceMs = nowMs
                            else if (nowMs - slowSinceMs >= SLOW_SUSTAIN_MS) {
                                isFast.value = false
                                slowSinceMs = Long.MIN_VALUE
                            }
                        } else {
                            // 位移落在 (SLOW, FAST] 之间的"观望区"：重置慢速窗避免误退
                            slowSinceMs = Long.MIN_VALUE
                        }
                    }
                }
                // deltaPx <= 0.5f 视为本帧无位移（胶囊滚动的短促间隙等），不处理，
                // 交给静止看门狗按"静止时长"判定，避免短间隙把快速滚动状态打回。
            }
        }

        // 静止看门狗：滚动真正停住后（无位移 + 非滚动中）超过宽限即复位，兜底触发恢复加载
        LaunchedEffect(lazyGridState, spanCount) {
            while (true) {
                delay(WATCHDOG_TICK_MS)
                if (!isFast.value) continue
                val lastMove = lastMoveMs.longValue
                if (lastMove == Long.MIN_VALUE) continue
                val nowMs = SystemClock.uptimeMillis()
                if (!lazyGridState.isScrollInProgress && nowMs - lastMove >= SLOW_SUSTAIN_MS) {
                    isFast.value = false
                }
            }
        }

        return isFast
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
}
