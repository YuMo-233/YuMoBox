package com.example.yumoflatimagemanager.feature.viewer

import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import androidx.exifinterface.media.ExifInterface
import java.io.File

/** 云端预览已转正。原文件的整图和局部解码都要使用相同的 EXIF 方向。 */
internal class ViewerOrientation private constructor(rawWidth: Int, rawHeight: Int, degrees: Int, flipped: Boolean) {
    val width = if (degrees % 180 == 0) rawWidth else rawHeight
    val height = if (degrees % 180 == 0) rawHeight else rawWidth

    private val toDisplay = Matrix().apply {
        if (flipped) setScale(-1f, 1f)
        postRotate(degrees.toFloat())
        val bounds = RectF(0f, 0f, rawWidth.toFloat(), rawHeight.toFloat())
        mapRect(bounds)
        postTranslate(-bounds.left, -bounds.top)
    }
    private val toFile = Matrix().also { toDisplay.invert(it) }

    /** 把用户当前看到的区域反算到文件的像素坐标，交给区域解码器。 */
    fun fileRect(display: Rect): Rect {
        val box = RectF(display)
        toFile.mapRect(box)
        return Rect().also { box.round(it) }
    }

    /** 调用方传入刚解码、尚未共享的位图。 */
    fun orient(raw: Bitmap): Bitmap =
        Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, toDisplay, false)
            .also { if (it !== raw) raw.recycle() }

    companion object {
        fun read(file: File, rawWidth: Int, rawHeight: Int): ViewerOrientation? {
            val exif = runCatching { ExifInterface(file) }.getOrNull() ?: return null
            val degrees = exif.rotationDegrees
            val flipped = exif.isFlipped
            if (degrees == 0 && !flipped) return null
            return ViewerOrientation(rawWidth, rawHeight, degrees, flipped)
        }
    }
}
