package com.example.yumoflatimagemanager.feature.viewer

import android.animation.ValueAnimator
import android.view.View
import android.view.animation.LinearInterpolator

/**
 * 进度层的显示/淡出（性能规范 §5.4）。
 *
 * 为什么单独抽出来：详情页有"普通图 / 高分辨率图"两条入场路径，若各自写一份淡出动画，
 * 很容易一条写了 200ms、另一条忘了写，表现为"有的图进度圈是啪一下消失的"。
 *
 * 行为契约：
 * - [show]：立即可见、不透明。
 * - [fadeOut]：200ms 线性透明度 1 → 0.1（**不是 0**，最后一帧仍有极淡残影，
 *   视觉上像自然消散，避免末帧从半透明硬切到消失），动画结束再 `GONE`。
 * - 重复调用 [fadeOut] 幂等：已在淡出或已隐藏时不重启动画，避免翻页快速来回时抖动。
 */
object ViewerProgressOverlay {

    /** 正在跑的淡出动画。用弱键表而不是 View.setTag(int, Object)：后者要一个资源 id 当键。 */
    private val running = java.util.Collections.synchronizedMap(
        java.util.WeakHashMap<View, ValueAnimator>()
    )

    fun show(progress: View?) {
        val v = progress ?: return
        running.remove(v)?.cancel()
        v.alpha = 1f
        v.visibility = View.VISIBLE
    }

    fun fadeOut(progress: View?) {
        val v = progress ?: return
        if (v.visibility != View.VISIBLE) return
        // 已在淡出：幂等，不重启动画（快速来回翻页时防抖）
        if (running.containsKey(v)) return
        if (v.alpha <= ViewerLevelPolicy.PROGRESS_FADE_END_ALPHA) {
            v.visibility = View.GONE
            return
        }
        val startAt = android.os.SystemClock.uptimeMillis()
        val anim = ValueAnimator.ofFloat(1f, ViewerLevelPolicy.PROGRESS_FADE_END_ALPHA).apply {
            duration = ViewerLevelPolicy.PROGRESS_FADE_MS
            interpolator = LinearInterpolator()
            addUpdateListener { a -> v.alpha = a.animatedValue as Float }
            // AnimatorListenerAdapter 的 onAnimationEnd 在**被取消**时也会调（翻页复用、
            // hideNow/show 都会 cancel）。取消时记下的"时长"毫无意义，会把验收数据污染成
            // 几毫秒的假值，所以用 cancelled 标记区分：只统计真正自然播完的那一次。
            var cancelled = false
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: android.animation.Animator) {
                    running.remove(v)
                    v.visibility = View.GONE
                    // 验收埋点：设定 200ms 不等于实际 200ms——掉帧时动画会拖长，所以量真实经过时间。
                    if (cancelled) return
                    com.example.yumoflatimagemanager.ui.performance.PerfCellLog.log {
                        "progress_fade_ms=${android.os.SystemClock.uptimeMillis() - startAt}"
                    }
                }
            })
        }
        running[v] = anim
        anim.start()
    }

    /** 立刻隐藏（翻页复用/回收时用），不播动画。 */
    fun hideNow(progress: View?) {
        val v = progress ?: return
        running.remove(v)?.cancel()
        v.visibility = View.GONE
    }
}
