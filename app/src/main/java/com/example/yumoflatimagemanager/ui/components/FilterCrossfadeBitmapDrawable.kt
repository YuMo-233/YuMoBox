package com.example.yumoflatimagemanager.ui.components

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import kotlin.math.roundToInt

/**
 * 抗锯齿可交叉淡入、位图可原地替换的 BitmapDrawable。
 *
 * **为什么需要它**
 * 1. `isFilterBitmap` 是布尔标志，Android 没有"半开半关"的滤波。为了让进入超限放大区时画面
 *    不"啪"地变方，这里把同一张位图画两遍：先画双线性层打底，再按 [nearestMix] 叠加最近邻层，
 *    合成结果正好是 `mix × 最近邻 + (1 − mix) × 双线性`。
 * 2. 换位图不能走 `ImageView.setImageDrawable()`：PhotoView 会在那里同步 `update()` 清空缩放矩阵，
 *    新位图尺寸变化还会触发 `requestLayout` → `setFrame()` → 又一次 `update()`。于是"摆回去"的
 *    倍率会被第二次重置覆盖，用户看到画面缩一下再弹回。改用 [replaceBitmap] 原地换位图，
 *    完全不碰 ImageView，缩放/平移/边界一个都不动。
 *
 * 保留 `is BitmapDrawable` 身份是刻意的：详情页里所有像素画判定都靠这个类型。
 */
internal class FilterCrossfadeBitmapDrawable(
    res: Resources,
    bitmap: Bitmap
) : BitmapDrawable(res, bitmap) {

    /**
     * 一块清晰瓦片：位图 + 它在源图坐标系里的矩形 + 源图总尺寸。
     *
     * 带源图尺寸是为了换算屏幕位置时不必知道打底的采样率——两者都归一化到同一块 bounds。
     */
    internal class Tile(
        val bitmap: Bitmap,
        val srcRect: IntArray,
        val sourceWidth: Int,
        val sourceHeight: Int,
    )

    /** BitmapDrawable.bitmap 始终是构造时的图。连续升级时应取当前真正绘制的图。 */
    var current: Bitmap = bitmap
        private set

    /** 升级过渡中"正在离开"的旧位图；静止时为 null。 */
    private var outgoing: Bitmap? = null

    private var upgradeAnimator: ValueAnimator? = null

    /** 0 = 全双线性，1 = 全最近邻。 */
    var nearestMix: Float = 0f
        set(value) {
            val v = value.coerceIn(0f, 1f)
            if (field != v) {
                field = v
                invalidateSelf()
            }
        }

    /** 像素画：恒定最近邻，跳过交叉淡入。 */
    var forceNearest: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidateSelf()
            }
        }

    /** 0 = 全是旧位图，1 = 全是新位图，中间即交叉淡入进度。 */
    private var upgradeMix: Float = 1f
        set(value) {
            if (field != value) {
                field = value
                invalidateSelf()
            }
        }

    /**
     * 尺寸锁：第一次把 Coil 的 drawable 换成我们的时候，对外仍报**旧**的 intrinsic 尺寸。
     * 尺寸没变 → ImageView 不 requestLayout → PhotoView 不会在布局里再 update() 一次。
     * 内部仍按自然像素绘制（见 [drawBitmapLayer]），清晰度不损失。
     */
    private var lockedWidth: Int = 0
    private var lockedHeight: Int = 0

    fun lockIntrinsicSize(width: Int, height: Int) {
        if (width > 0 && height > 0) {
            lockedWidth = width
            lockedHeight = height
        }
    }

    /**
     * 把画布（intrinsic）显式设成给定尺寸。
     *
     * 与 [lockIntrinsicSize] 是同一个字段，语义不同：锁尺寸是为了"对外谎报旧尺寸、避免重排"，
     * 这里是**故意**让画布换成新尺寸（换高清图时比例变了，必须跟着变，否则图会被裁）。
     */
    fun setIntrinsicSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        lockedWidth = width
        lockedHeight = height
        invalidateSelf()
    }

    override fun getIntrinsicWidth(): Int =
        if (lockedWidth > 0) lockedWidth else super.getIntrinsicWidth()

    override fun getIntrinsicHeight(): Int =
        if (lockedHeight > 0) lockedHeight else super.getIntrinsicHeight()

    /** 当前位图的真实宽度。intrinsic 可能被尺寸锁定成旧值，判断"够不够清晰"必须看这个。 */
    val bitmapWidth: Int
        get() = current.width

    /**
     * 原地换位图：新旧交叉淡入，不触碰 ImageView / PhotoView 的任何状态。
     * 倍率、平移、边界全部保持不变，所以不会出现"缩一下再弹回"。
     */
    fun replaceBitmap(next: Bitmap, fadeMillis: Long = DEFAULT_UPGRADE_FADE_MS, force: Boolean = false) {
        // 不比现在更清晰就别换：同一张图重复解码出同样大小的位图时，换一次就是白闪一次。
        // force=true 用于"画布比例变了"的换图：此时像素总数可能不变甚至更少，但必须换。
        if (next === current) return
        if (!force && next.width <= current.width) return
        val previous = current
        current = next
        fadeFrom(previous, fadeMillis)
    }

    /** 两张图始终共用当前画布与手势矩阵，只更新透明度。 */
    fun fadeFrom(previous: Bitmap, fadeMillis: Long = DEFAULT_UPGRADE_FADE_MS) {
        upgradeAnimator?.cancel()
        upgradeAnimator = null
        if (fadeMillis <= 0L || previous.isRecycled || previous === current) {
            outgoing = null
            upgradeMix = 1f
            invalidateSelf()
            return
        }
        outgoing = previous
        upgradeMix = 0f
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = fadeMillis
            addUpdateListener { upgradeMix = it.animatedValue as Float }
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                if (upgradeAnimator === animation) {
                    upgradeAnimator = null
                    outgoing = null
                    upgradeMix = 1f
                    invalidateSelf()
                }
            }
        })
        upgradeAnimator = animator
        animator.start()
        invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty || current.width <= 0 || current.height <= 0) return
        val mix = if (forceNearest) 1f else nearestMix
        val old = outgoing
        val up = upgradeMix
        when {
            old == null || up >= 0.999f -> drawMixed(canvas, current, mix, 255)
            up <= 0.001f -> drawMixed(canvas, old, mix, 255)
            else -> {
                drawMixed(canvas, old, mix, 255)
                drawMixed(canvas, current, mix, (up * 255f).roundToInt().coerceIn(0, 255))
            }
        }
        // 高清瓦片可能在过渡中途就绪，不能在第一帧直接盖住预览。
        if (up > 0f) drawTiles(canvas, mix, up)
    }

    /** 当前在画的瓦片集合。空列表 = 只有打底位图（改造前的行为）。 */
    private var tiles: List<Tile> = emptyList()

    /**
     * 换上一批瓦片。**打底位图永远先画满**，瓦片只是叠在它上面的清晰局部，
     * 所以任何时刻都不会出现空洞。
     */
    fun setTiles(next: List<Tile>) {
        if (tiles === next) return
        tiles = next
        invalidateSelf()
    }

    fun clearTiles() {
        if (tiles.isEmpty()) return
        tiles = emptyList()
        invalidateSelf()
    }

    /**
     * 把瓦片按源图坐标归一化后画进 bounds。
     *
     * 换算方式：`srcRect` 是源图坐标，先除以源图尺寸归一化，再乘 bounds 尺寸，
     * 即得它在屏幕上的位置。打底位图的采样率是多少都不影响对齐。
     */
    private fun drawTiles(canvas: Canvas, mix: Float, opacity: Float) {
        if (tiles.isEmpty()) return
        val b = bounds
        val p = paint
        val savedFilter = p.isFilterBitmap
        val savedAlpha = p.alpha
        p.alpha = (savedAlpha * opacity).roundToInt().coerceIn(0, 255)
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        for (tile in tiles) {
            val bmp = tile.bitmap
            if (bmp.isRecycled || bmp.width <= 0 || bmp.height <= 0) continue
            if (tile.sourceWidth <= 0 || tile.sourceHeight <= 0) continue
            val sx = w / tile.sourceWidth
            val sy = h / tile.sourceHeight
            val left = b.left + tile.srcRect[0] * sx
            val top = b.top + tile.srcRect[1] * sy
            val right = b.left + tile.srcRect[2] * sx
            val bottom = b.top + tile.srcRect[3] * sy
            // 瓦片与打底同源同色，滤波开关要跟当前像素化程度一致，否则接缝处观感跳变
            p.isFilterBitmap = mix < 0.5f
            canvas.drawBitmap(bmp, null, android.graphics.RectF(left, top, right, bottom), p)
        }
        p.alpha = savedAlpha
        p.isFilterBitmap = savedFilter
    }

    private fun drawMixed(canvas: Canvas, bmp: Bitmap, mix: Float, alpha: Int) {
        if (alpha <= 0) return
        when {
            mix <= 0.002f -> drawBitmapLayer(canvas, bmp, filter = true, alpha = alpha)
            mix >= 0.998f -> drawBitmapLayer(canvas, bmp, filter = false, alpha = alpha)
            else -> {
                drawBitmapLayer(canvas, bmp, filter = true, alpha = alpha)
                drawBitmapLayer(canvas, bmp, filter = false, alpha = (alpha * mix).roundToInt())
            }
        }
    }

    /**
     * 按**自然像素**把位图画进 bounds：intrinsic 可能被尺寸锁定成旧值（比位图小），
     * 这里用画布缩放补偿，避免"先缩到 bounds 再被视图矩阵放大"的二次重采样。
     */
    private fun drawBitmapLayer(canvas: Canvas, bmp: Bitmap, filter: Boolean, alpha: Int) {
        if (alpha <= 0 || bmp.width <= 0 || bmp.height <= 0) return
        val b = bounds
        val p = paint
        val savedFilter = p.isFilterBitmap
        val savedAlpha = p.alpha
        p.isFilterBitmap = filter
        p.alpha = (alpha * savedAlpha / 255).coerceIn(0, 255)
        canvas.save()
        canvas.translate(b.left.toFloat(), b.top.toFloat())
        canvas.scale(b.width().toFloat() / bmp.width, b.height().toFloat() / bmp.height)
        canvas.drawBitmap(bmp, 0f, 0f, p)
        canvas.restore()
        p.isFilterBitmap = savedFilter
        p.alpha = savedAlpha
    }

    companion object {
        /** 位图升级时的交叉淡入时长：够长到看不出硬切，够短到不拖慢观察。 */
        const val DEFAULT_UPGRADE_FADE_MS = 180L
    }
}
