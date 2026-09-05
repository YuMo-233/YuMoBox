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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import kotlin.math.abs
import kotlinx.coroutines.flow.collect

/**
 * 快速滚动检测器
 *
 * 职责：检测 LazyVerticalGrid 是否处于"快速滚动"状态。
 * 快速滚动期间宿主应暂停逐格图片加载（cell 不发起 Coil 请求），待滚动明显放慢或完全停止后再恢复加载——
 * 参考 vivo 系统相册与 PictureSelector 的"快速滑动不加载"策略，避免飞滚/拖拽快滚时
 * 路过的 cell 瞬时大量触发解码导致卡顿甚至 OOM（大相册/大标签相册尤为明显）。
 *
 * 采用"双阈值 + 时间窗"迟滞状态机，避免滚动速度在阈值附近抖动导致加载反复开关：
 * - 进入快速滚动：某次滚动事件位移 > [FAST_THRESHOLD_PX]
 * - 退出快速滚动（滚动仍在进行，慢速漫滚场景）：位移持续 <= [SLOW_THRESHOLD_PX] 超过 [SLOW_SUSTAIN_MS]
 * - 退出快速滚动（滚动停止）：isScrollInProgress == false 立即退出
 *
 * 位移度量为单调滚动位置（行号×行高+行内偏移）。之所以不用 firstVisibleItemScrollOffset：
 * 它只是"首个可见 item 行内的像素偏移"，每滚过一行就会回卷归零，跨行连续快滚时测不准位移。
 */
object ScrollPerformanceManager {

    // 进入"快速滚动"的位移阈值（px/事件），沿用 PictureSelector 参考值 150
    private const val FAST_THRESHOLD_PX = 150f

    // 判定"已明显放慢"的位移阈值（px/事件），低于它并持续一段时间才允许恢复加载
    private const val SLOW_THRESHOLD_PX = 60f

    // 慢速需持续的时长：超过该时间窗仍未出现 >SLOW_THRESHOLD_PX 的位移，才退出快速滚动
    private const val SLOW_SUSTAIN_MS = 150L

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

        LaunchedEffect(lazyGridState, spanCount) {
            var lastPos = scrollPositionPx(lazyGridState, spanCount)
            // 慢速观察窗起点；Long.MIN_VALUE 表示"当前不在观察慢速"
            var slowSinceMs = Long.MIN_VALUE

            snapshotFlow {
                lazyGridState.isScrollInProgress to scrollPositionPx(lazyGridState, spanCount)
            }.collect { (scrolling, pos) ->
                if (!scrolling) {
                    // 滚动彻底停止：立即恢复加载（LazyGrid 只组合可视区，此处只会加载当前这一屏）
                    if (isFast.value) isFast.value = false
                    slowSinceMs = Long.MIN_VALUE
                    lastPos = pos
                } else {
                    val deltaPx = abs(pos - lastPos)
                    lastPos = pos

                    if (deltaPx > FAST_THRESHOLD_PX) {
                        // 大幅位移：进入/保持快速滚动，并重置慢速观察窗
                        if (!isFast.value) isFast.value = true
                        slowSinceMs = Long.MIN_VALUE
                    } else if (isFast.value && deltaPx <= SLOW_THRESHOLD_PX) {
                        // 处于快速滚动但当前位移已明显放慢：开始累积慢速时长
                        val nowMs = SystemClock.uptimeMillis()
                        if (slowSinceMs == Long.MIN_VALUE) slowSinceMs = nowMs
                        else if (nowMs - slowSinceMs >= SLOW_SUSTAIN_MS) {
                            // 已稳定放慢（滚动未停，慢速漫滚场景）：退出快速滚动并恢复加载
                            isFast.value = false
                            slowSinceMs = Long.MIN_VALUE
                        }
                    } else {
                        // 位移落在 (SLOW, FAST] 之间：介于快慢之间的"观望区"，重置慢速窗避免误退
                        slowSinceMs = Long.MIN_VALUE
                    }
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
