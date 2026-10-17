package com.example.yumoflatimagemanager.ui.components

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable

/**
 * 可在"双线性"与"最近邻"之间交叉淡入的位图 Drawable。
 *
 * 为什么需要它：`isFilterBitmap` 是布尔标志，Android 没有"半开半关"的滤波，所以抗锯齿开关
 * 只能是二值跳变。为了让进入超限放大区时画面不"啪"地变方，这里把同一张位图画两遍——
 * 先画双线性层（不透明打底），再按 [nearestMix] 叠加最近邻层，合成结果正好是
 * `mix × 最近邻 + (1 − mix) × 双线性`（不透明打底避免了与背景混合导致的偏色）。
 *
 * 保留 `is BitmapDrawable` 身份是刻意的：详情页里所有像素画判定都靠这个类型
 * （`isPixelArt` 分支直接改 paint），换成别的 Drawable 会让那些分支全部失效。
 */
internal class FilterCrossfadeBitmapDrawable(
    res: Resources,
    bitmap: Bitmap
) : BitmapDrawable(res, bitmap) {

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

    override fun draw(canvas: Canvas) {
        val target = if (forceNearest) 1f else nearestMix
        val p = paint
        if (target <= 0.002f) {
            p.isFilterBitmap = true
            super.draw(canvas)
            return
        }
        if (target >= 0.998f) {
            p.isFilterBitmap = false
            super.draw(canvas)
            return
        }
        val savedAlpha = p.alpha
        val savedFilter = p.isFilterBitmap
        p.isFilterBitmap = true
        super.draw(canvas)
        p.isFilterBitmap = false
        p.alpha = (target * savedAlpha).toInt().coerceIn(0, 255)
        super.draw(canvas)
        p.alpha = savedAlpha
        p.isFilterBitmap = savedFilter
    }
}
