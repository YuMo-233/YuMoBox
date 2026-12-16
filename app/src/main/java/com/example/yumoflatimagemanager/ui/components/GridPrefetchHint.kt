package com.example.yumoflatimagemanager.ui.components

/**
 * **低清预取提示（单槽位）**——让预取器不必等 16ms 轮询 layoutInfo 才发现"下一批要进屏的格子"。
 *
 * 为什么需要：预取器只能从 layoutInfo 反推可视区，慢速滚动完全够用；但胶囊跟手是**每次调用
 * `scrollByPx(delta)` 就整批替换约半屏**的离散跳转。若只在进屏后才发现，那一屏 40 格的首帧
 * 必然落空（实测洋红峰值恒 = 屏容）。宿主在调用 scrollByPx 时已经确切知道"这次滚动会让哪段
 * 索引从屏外进到屏内"，把它写进来，预取器当帧就能开始取低清。
 *
 * 只有一处消费（每个网格一个预取器），单槽位足够。
 * volatile 读写，不走 Compose state，不触发重组。
 */
object GridPrefetchHint {
    /** 即将进屏的索引区间（含端点）；`Float.NaN` 表示当前无提示。 */
    @Volatile var targetFrom: Int = Int.MIN_VALUE
    @Volatile var targetTo: Int = Int.MIN_VALUE
    @Volatile private var setAtMs: Long = 0L

    /**
     * 标记 [from]..[to] 即将进屏。
     *
     * 对快滚：宿主先标目标行、调用 scrollByPx 瞬跳，落点屏的格于是进屏 → 预取器当帧取到。
     * 对普通跟手：宿主标的是**实际要滚动的窗口**（当前可视区 + 本次 delta 覆盖的区段），
     * 不是远处落点——否则预取器会把许可全花在几百行开外，屏幕前沿反而取不到。
     */
    fun setRange(from: Int, to: Int) {
        targetFrom = from
        targetTo = to
        setAtMs = System.currentTimeMillis()
    }

    /** [withinMs] 内设置过则返回 true（调用方自行读 [targetFrom]/[targetTo]）。 */
    fun fresh(withinMs: Long = 250L): Boolean {
        val f = targetFrom
        return f != Int.MIN_VALUE && System.currentTimeMillis() - setAtMs <= withinMs
    }

    /** 清空提示（一次滚动结束后调用，避免陈旧区间误导预取器）。 */
    fun clear() {
        targetFrom = Int.MIN_VALUE
        targetTo = Int.MIN_VALUE
    }
}
