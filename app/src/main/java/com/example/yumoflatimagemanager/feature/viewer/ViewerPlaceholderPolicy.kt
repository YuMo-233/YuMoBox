package com.example.yumoflatimagemanager.feature.viewer

import kotlin.math.ceil
import kotlin.math.min

/**
 * 详情页占位框的尺寸预演（性能规范 §5.2「占位尺寸精确预演」）。
 *
 * **要解决的问题**：原生图到达之前，占位图与真图的 intrinsic 尺寸不同。`PhotoView` 是
 * `match_parent`，两者尺寸不同 → `requestLayout` → `setFrame` → `update()`，表现为
 * "画面跳一下再撑开"。根因不是占位图不好看，而是**占位框的宽高比与真图不一致**。
 *
 * **做法**：拿到源图宽高后立刻算出"这张图在这个视图里按适配规则会占多大一块"，把这个尺寸
 * 锁给占位 drawable。真图上屏时算出来的尺寸完全相同，于是没有任何布局变化。
 *
 * **横屏/旋转**：规范里的第二套预演表是为"启动期一次算好、运行期只读"的引擎准备的。本项目的
 * 视图尺寸在 bind 时随 Activity 配置变化，[fitSize] 直接读当下的 view 尺寸，旋转后自然重算，
 * 不需要维护第二套。
 */
object ViewerPlaceholderPolicy {

    /** 取系统缩略图时的最小边长：再小就只剩一团色块，不值得一次磁盘往返。 */
    const val MIN_THUMB_EDGE = 128

    /** 取系统缩略图时的最大边长：再大就接近整幅解码，与"低清垫底"的定位矛盾。 */
    const val MAX_THUMB_EDGE = 1024

    /** 源图尺寸未知时的兜底边长。 */
    const val DEFAULT_THUMB_EDGE = 512

    /**
     * 源图按"完整装进视图"规则适配后的占位框尺寸。
     *
     * 规则与 `PhotoView` 的初始适配一致：取宽高两个方向的缩放比里**较小**的那个，
     * 保证整张图都能看到。结果向上取整并夹在视图范围内——`ceil` 可能比视图多 1px，
     * 那 1px 会触发一次多余布局，必须夹掉。
     *
     * @return `[宽, 高]`；源图或视图尺寸非法（≤0）时返回 null，调用方保持旧行为。
     */
    fun fitSize(srcWidth: Int, srcHeight: Int, viewWidth: Int, viewHeight: Int): IntArray? {
        if (srcWidth <= 0 || srcHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) return null
        val scale = min(
            viewWidth.toFloat() / srcWidth,
            viewHeight.toFloat() / srcHeight,
        )
        if (scale <= 0f || !scale.isFinite()) return null
        val w = ceil(srcWidth * scale).toInt().coerceIn(1, viewWidth)
        val h = ceil(srcHeight * scale).toInt().coerceIn(1, viewHeight)
        return intArrayOf(w, h)
    }

    /**
     * 该向系统要多大边长的缩略图。
     *
     * 用**短边**做基准：长边会被放大显示，但占位图本来就要被后续清晰图替换，
     * 按短边取值可以在"够看出画面内容"和"解码/缓存开销小"之间取平。
     * 长条图（短边远小于长边）因此拿到的缩略图很小，正是我们想要的——它只是垫底。
     */
    fun thumbnailEdge(fittedWidth: Int, fittedHeight: Int): Int {
        if (fittedWidth <= 0 || fittedHeight <= 0) return DEFAULT_THUMB_EDGE
        return min(fittedWidth, fittedHeight).coerceIn(MIN_THUMB_EDGE, MAX_THUMB_EDGE)
    }
}
