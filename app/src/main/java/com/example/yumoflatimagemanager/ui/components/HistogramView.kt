package com.example.yumoflatimagemanager.ui.components

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

class HistogramView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var rData: IntArray? = null
    private var gData: IntArray? = null
    private var bData: IntArray? = null

    private val rPaint = Paint().apply {
        color = Color.parseColor("#FF5252")
        isAntiAlias = true
    }
    private val gPaint = Paint().apply {
        color = Color.parseColor("#66BB6A")
        isAntiAlias = true
    }
    private val bPaint = Paint().apply {
        color = Color.parseColor("#42A5F5")
        isAntiAlias = true
    }
    private val mixedPaint = Paint().apply {
        isAntiAlias = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        if (rData == null || gData == null || bData == null) return

        val width = width.toFloat()
        val height = height.toFloat()
        val binCount = rData!!.size

        if (binCount == 0) return

        val maxVal = maxOf(
            rData!!.maxOrNull() ?: 0,
            gData!!.maxOrNull() ?: 0,
            bData!!.maxOrNull() ?: 0
        )
        if (maxVal == 0) return

        val binWidth = width / binCount

        for (i in 0 until binCount) {
            val x = i * binWidth
            val rw = rData!![i].toFloat() / maxVal * height
            val gw = gData!![i].toFloat() / maxVal * height
            val bw = bData!![i].toFloat() / maxVal * height

            rPaint.alpha = 160
            gPaint.alpha = 160
            bPaint.alpha = 160

            canvas.drawRect(x, height - rw, x + binWidth + 1f, height, rPaint)
            canvas.drawRect(x, height - gw, x + binWidth + 1f, height, gPaint)
            canvas.drawRect(x, height - bw, x + binWidth + 1f, height, bPaint)
        }
    }

    fun setHistogram(r: IntArray, g: IntArray, b: IntArray) {
        rData = r
        gData = g
        bData = b
        invalidate()
    }
}
