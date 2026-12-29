package com.example.yumoflatimagemanager.ui.components

import android.content.Context
import android.util.AttributeSet
import com.example.yumoflatimagemanager.feature.viewer.CanvasRect
import com.example.yumoflatimagemanager.feature.viewer.HdCanvasTransition
import com.github.chrisbanes.photoview.PhotoView

/** PhotoView 2.0 在布局回调中重置手势矩阵，即使宽高未变。只保护本次布局，不跨帧记忆旧手势。 */
internal class ViewerPhotoView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : PhotoView(context, attrs) {
    var restoringLayout = false
        private set

    override fun layout(l: Int, t: Int, r: Int, b: Int) {
        preserveZoom(requireSameDrawable = true) {
            // 中间的一倍只存在于 PhotoView 的布局过程，不让它触发工具栏和高清分块更新。
            restoringLayout = scale > 1f
            try {
                super.layout(l, t, r, b)
            } finally {
                restoringLayout = false
            }
        }
    }
}

/** 只在同步操作清除了缩放时，按最新视口还原图片中心点。 */
internal inline fun PhotoView.preserveZoom(requireSameDrawable: Boolean = false, change: () -> Unit) {
    val image = drawable
    val zoom = scale
    val rect = if (image != null && zoom > 1f && width > 0 && height > 0) displayRect else null
    if (rect == null || rect.width() <= 0f || rect.height() <= 0f) {
        change()
        return
    }
    // displayRect 由控件复用，在替换图片、重新布局之前把坐标算出来。
    val u = (width / 2f - rect.left) / rect.width()
    val v = (height / 2f - rect.top) / rect.height()
    change()
    if (requireSameDrawable && drawable !== image) return
    if (scale != 1f || width <= 0 || height <= 0) return
    val fit = displayRect ?: return
    val target = HdCanvasTransition.transformKeepingAnchor(
        CanvasRect(fit.left, fit.top, fit.width(), fit.height()),
        HdCanvasTransition.targetScale(zoom, minimumScale, maximumScale),
        u, v, width / 2f, height / 2f, width, height,
    )
    setScale(target.scale, target.focusX, target.focusY, false)
}
