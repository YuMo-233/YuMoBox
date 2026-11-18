package com.example.yumoflatimagemanager.feature.viewer

import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 模糊占位（性能规范 §5.1 第二级 + §6.2「先缩后糊」）。
 *
 * **为什么不直接把小缩略图放大**：一张 128px 的缩略图铺到 1080px 的屏幕上，双线性放大后
 * 是软塌塌的色块加边缘的锯齿台阶；最近邻放大则是一格一格的马赛克。两种都像"图坏了"。
 * 先糊涂再放大，得到的是均匀的虚化，观感是"还没加载好"，而不是"这张图有问题"。
 *
 * **为什么必须先缩到约 300px 再糊（§6.2 的性能红线）**：模糊的开销与像素数成正比。
 * 对一张 1080px 的图做半径 10 的高斯模糊是几十毫秒，对 300px 的图做同样半径是不到一毫秒，
 * 而放大到屏幕后**观感没有区别**——反正都要被放大插值。所以顺序永远是"缩 → 糊 → 放大"，
 * 绝不能"糊 → 缩"或"整幅糊"。
 */
object BlurPolicy {

    /**
     * 模糊前先缩到的目标短边。
     *
     * 300 是 §6.2 明确给出的量级：再小会连大色块轮廓都糊掉（用户看不出这是哪张照片），
     * 再大则模糊开销成倍上升而观感没有改善。
     */
    const val BLUR_TARGET_EDGE = 300

    /**
     * 放大倍数不超过它就不糊。
     *
     * 缩略图本来就够大（放大不到 20%）时，它已经是一张清楚的预览图，糊一遍纯属白白损失细节；
     * 只有明显要被拉伸时才需要用模糊掩盖插值痕迹。
     */
    const val NO_BLUR_MAGNIFICATION = 1.2f

    /** 模糊半径上限。再大就只剩一团平均色，连"这是张什么照片"都看不出来。 */
    const val MAX_BLUR_RADIUS = 6

    /**
     * 这张缩略图当占位时该不该糊。
     *
     * @param thumbEdge 缩略图短边（像素）。
     * @param displayEdge 占位框短边（像素）。
     */
    fun shouldBlur(thumbEdge: Int, displayEdge: Int): Boolean {
        if (thumbEdge <= 0 || displayEdge <= 0) return false
        return displayEdge.toFloat() / thumbEdge > NO_BLUR_MAGNIFICATION
    }

    /**
     * 模糊前应当先缩到的短边：`min(现状, 300)`。
     *
     * **只缩不放**：缩略图本来比 300 还小时，放大到 300 再糊只是把同样的信息插值了一遍，
     * 白白多花几十万像素的模糊开销，观感完全一样。
     */
    fun blurTargetEdge(thumbEdge: Int): Int {
        if (thumbEdge <= 0) return BLUR_TARGET_EDGE
        return min(thumbEdge, BLUR_TARGET_EDGE)
    }

    /**
     * 模糊半径：按"缩到目标边之后还要被放大多少倍"取，夹在 `[1, MAX_BLUR_RADIUS]`。
     *
     * 放大得越狠，越需要更大的半径才能把插值台阶抹平；放大不明显时 1px 半径就够，
     * 保留更多可辨认的轮廓。
     */
    fun blurRadius(thumbEdge: Int, displayEdge: Int): Int {
        if (thumbEdge <= 0 || displayEdge <= 0) return 1
        val target = blurTargetEdge(thumbEdge)
        if (target <= 0) return 1
        return (displayEdge.toFloat() / target).roundToInt().coerceIn(1, MAX_BLUR_RADIUS)
    }
}
