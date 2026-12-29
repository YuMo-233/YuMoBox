package com.example.yumoflatimagemanager.feature.viewer

import kotlin.math.abs
import kotlin.math.min

/**
 * 视口里的一块矩形（像素，原点在 View 左上角）。用于描述"这张图在屏幕上占的那一块"。
 */
data class CanvasRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
    val centerX: Float get() = left + width / 2f
    val centerY: Float get() = top + height / 2f
}

/**
 * 落地到 PhotoView 的一次变换：倍率 + 捏合焦点（`setScale(scale, focusX, focusY)` 的两个焦点参数）。
 */
data class CanvasTransform(
    val scale: Float,
    val focusX: Float,
    val focusY: Float,
)

/**
 * 一次"画布换尺寸"的完整几何方案。
 *
 * @property oldRect 旧画布的适配矩形（旧 intrinsic 按适配规则在视口里占的那块）。
 * @property newRect 新画布的适配矩形（新图按适配规则在视口里占的那块）。
 * @property target 保持锚点不动所需的目标变换。
 * @property anchorU 锚点在新旧画布上共同的归一化图像坐标（0..1，可略出界=看着画布外）。
 * @property anchorV 同上，纵向。
 * @property canvasChanged 新旧适配矩形是否不同（不同才需要动画布，相同就走原地换图）。
 */
data class CanvasTransitionPlan(
    val oldRect: CanvasRect,
    val newRect: CanvasRect,
    val target: CanvasTransform,
    val anchorU: Float,
    val anchorV: Float,
    val canvasChanged: Boolean,
)

/**
 * 高清图到位时的画布几何换算（纯函数，无 Android 依赖）。
 *
 * 预览短边取整可能造成比例差。高清图需要重算适配矩形时，从用户当前缩放和拖动后的
 * 显示区域取锚点，避免重新居中。
 *
 * **做法**：先把新图的适配矩形算出来，再把"用户正在看的那一点"（默认视口中心）在旧画布上的
 * 归一化坐标求出来，最后反解出"让这个归一化点落回同一屏幕坐标"的倍率与捏合焦点。
 * 这样画布可以放心换成高清图的真实尺寸，而屏幕上的定位点不动。
 *
 * 适配规则与 PhotoView 的 `FIT_CENTER` 同口径：两个方向取**较小**的缩放比、居中。这里刻意
 * 不取整（[ViewerPlaceholderPolicy.fitSize] 才是取整后夹进视口的那套，用于锁占位尺寸）。
 */
object HdCanvasTransition {

    /** 两个适配矩形的宽高差都在这以内，就认为画布没变（亚像素差异不值得为它重排一次）。 */
    const val CANVAS_TOLERANCE_PX = 1.0f

    /** 倍率与 1 的差小于这个值就按"适配态"处理：适配态下 PhotoView 只居中、没有自由平移。 */
    const val UNIT_SCALE_EPSILON = 1e-3f

    /**
     * 图片按"完整装进视口"适配后的矩形；尺寸非法返回 null（调用方保持旧行为）。
     */
    fun fitRect(imageWidth: Int, imageHeight: Int, viewWidth: Int, viewHeight: Int): CanvasRect? {
        if (imageWidth <= 0 || imageHeight <= 0 || viewWidth <= 0 || viewHeight <= 0) return null
        val scale = min(
            viewWidth.toFloat() / imageWidth,
            viewHeight.toFloat() / imageHeight,
        )
        if (!(scale > 0f) || !scale.isFinite()) return null
        val width = imageWidth * scale
        val height = imageHeight * scale
        return CanvasRect(
            left = (viewWidth - width) / 2f,
            top = (viewHeight - height) / 2f,
            width = width,
            height = height,
        )
    }

    /** 两个适配矩形是否可视为同一块画布。 */
    fun sameCanvas(a: CanvasRect, b: CanvasRect, tolerance: Float = CANVAS_TOLERANCE_PX): Boolean =
        abs(a.width - b.width) <= tolerance && abs(a.height - b.height) <= tolerance

    /** 屏幕点落在画布上的归一化坐标（0..1；点在画布外时会超出这个范围，照实返回）。 */
    fun normalizedOnImage(rect: CanvasRect, x: Float, y: Float): FloatArray {
        val u = if (rect.width > 0f) (x - rect.left) / rect.width else 0.5f
        val v = if (rect.height > 0f) (y - rect.top) / rect.height else 0.5f
        return floatArrayOf(u, v)
    }

    /**
     * 目标倍率：**沿用用户当前倍率**，只夹到 `[minScale, maxScale]`。
     *
     * 为什么不按新旧适配矩形的宽高比折算：PhotoView 的倍率恒相对"适配尺寸"，它是用户意图的
     * 直接表达。按比例折算会在比例变化时把整幅图撑出视口（该看全的看不全），或者把已放大的
     * 细节强行缩小，两种都与"不裁剪、不跳"相悖。
     */
    fun targetScale(oldScale: Float, minScale: Float, maxScale: Float): Float {
        val lo = if (minScale > 0f) minScale else 1f
        val hi = if (maxScale > lo) maxScale else lo
        if (!(oldScale > 0f) || !oldScale.isFinite()) return lo
        return oldScale.coerceIn(lo, hi)
    }

    /**
     * 求"把归一化点 (u, v) 摆回屏幕 (anchorX, anchorY)"的倍率与捏合焦点。
     *
     * PhotoView 的变换语义：`屏幕 = focus + scale × (p − focus)`，`p` 是适配矩形里的坐标。
     * 即 `屏幕 = scale × p + t`，`t = (1 − scale) × focus`。先按锚点解出想要的平移 `t`，再按
     * PhotoView 自己的边界规则夹一次（图比视口小的方向居中、大的方向不许露黑边），最后换算回
     * 焦点。先夹后换算的好处：动画终点与 PhotoView `checkMatrixBounds` 的结果一致，不会再被
     * 二次修正一次（表现就是"动画停住后又微移一下"）。
     */
    fun transformKeepingAnchor(
        newRect: CanvasRect,
        scale: Float,
        u: Float,
        v: Float,
        anchorX: Float,
        anchorY: Float,
        viewWidth: Int,
        viewHeight: Int,
    ): CanvasTransform {
        if (!(scale > 0f) || newRect.width <= 0f || newRect.height <= 0f) {
            return CanvasTransform(1f, anchorX, anchorY)
        }
        if (abs(scale - 1f) <= UNIT_SCALE_EPSILON) {
            // 适配态：图本来就贴满（或居中于）视口，没有自由平移；锚点只能是图像中心。
            return CanvasTransform(1f, viewWidth / 2f, viewHeight / 2f)
        }
        val px = newRect.left + u * newRect.width
        val py = newRect.top + v * newRect.height
        val tx = clampTranslation(anchorX - scale * px, scale * newRect.width, viewWidth, scale * newRect.left)
        val ty = clampTranslation(anchorY - scale * py, scale * newRect.height, viewHeight, scale * newRect.top)
        return CanvasTransform(
            scale = scale,
            focusX = tx / (1f - scale),
            focusY = ty / (1f - scale),
        )
    }

    /**
     * 按 PhotoView 的边界规则夹平移量。
     *
     * @param wanted 想让"适配矩形左上角"落到的屏幕坐标（`scale × p.topLeft + t`）。
     * @param contentSize 图在屏幕上这个方向的长度（`scale × 适配长度`）。
     * @param origin 适配矩形左上角在该方向上的坐标（换算成平移量用）。
     */
    private fun clampTranslation(wanted: Float, contentSize: Float, viewSize: Int, origin: Float): Float {
        if (!(contentSize > 0f) || viewSize <= 0) return 0f
        return if (contentSize <= viewSize) {
            // 图比视口小：只能居中。
            (viewSize - contentSize) / 2f - origin
        } else {
            // 图比视口大：允许平移，但两边都不许露出来。
            wanted.coerceIn(viewSize - contentSize - origin, -origin)
        }
    }

    /**
     * 一站式方案：给定旧画布尺寸/倍率、锚点屏幕坐标、新图尺寸，算出新画布与保持锚点的目标变换。
     *
     * @return 尺寸非法时返回 null，调用方应保持旧行为（锁尺寸 / 原地换图）。
     */
    fun plan(
        oldImageWidth: Int,
        oldImageHeight: Int,
        oldScale: Float,
        anchorX: Float,
        anchorY: Float,
        newImageWidth: Int,
        newImageHeight: Int,
        viewWidth: Int,
        viewHeight: Int,
        minScale: Float,
        maxScale: Float,
        // 换图瞬间用户实际看到的整图边界，包含缩放和拖动产生的位移。
        displayedRect: CanvasRect? = null,
    ): CanvasTransitionPlan? {
        val oldRect = fitRect(oldImageWidth, oldImageHeight, viewWidth, viewHeight) ?: return null
        val newRect = fitRect(newImageWidth, newImageHeight, viewWidth, viewHeight) ?: return null
        val visible = displayedRect?.takeIf { it.width > 0f && it.height > 0f } ?: oldRect
        val anchor = normalizedOnImage(visible, anchorX, anchorY)
        val scale = targetScale(oldScale, minScale, maxScale)
        return CanvasTransitionPlan(
            oldRect = oldRect,
            newRect = newRect,
            target = transformKeepingAnchor(newRect, scale, anchor[0], anchor[1], anchorX, anchorY, viewWidth, viewHeight),
            anchorU = anchor[0],
            anchorV = anchor[1],
            canvasChanged = !sameCanvas(oldRect, newRect),
        )
    }
}
