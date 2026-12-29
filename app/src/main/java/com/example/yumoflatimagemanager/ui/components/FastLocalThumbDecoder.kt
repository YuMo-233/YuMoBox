package com.example.yumoflatimagemanager.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.exifinterface.media.ExifInterface

/**
 * 直解结果：位图 + 源图短边。
 *
 * 源图短边顺手带回，是因为解码前本来就要读一次尺寸来算采样率。调用方（像素画判定）
 * 正需要这个值——不捎带的话，它得为同一张图再打开一次流，那是一次多余的跨进程往返。
 */
internal class FastThumb(val bitmap: Bitmap, val sourceShortSide: Int)

/**
 * 本地图片的直解快路径。
 *
 * 为什么需要它：网格封面只需「格宽」级别的小位图，走通用图片加载库要付整条链路的代价
 * （请求构建、缓存键、拦截器、调度、变换）。实测同一张 1080×1440 的 JPEG，通用链路耗时
 * 0.5~3 秒，而这里「读字节 + 带采样率解码」只要 10~140 毫秒，差一到两个数量级。首页首屏
 * 封面全显示的时间基本就由这个差距决定。
 * file:// 使用文件采样，content:// 才有整读的字节上限。云图、未指定尺寸和直解失败的请求
 * 都交回原加载链路。
 *
 * 为什么一次读完再解、而不是「读尺寸/解码/读 EXIF」各开一次流：每次 openInputStream 走
 * MediaStore 的 ContentProvider 都要一次跨进程往返（实测单次几十到上百毫秒），拆成三次
 * 反而比整读慢一倍以上。代价是并发解码时各持一份源字节，所以有 [MAX_BYTES] 上限兜着。
 */
internal object FastLocalThumbDecoder {

    /**
     * 超过这个体积就不自己解，交回原链路。
     *
     * 整读源文件意味着每路并发解码各持一份源字节，上限即内存上限：并发许可数（本机 2~4）
     * 乘以这个值就是最坏情况的临时占用，必须在内存红线以内。手机照片上百 KB 到几 MB，
     * 8MB 已经覆盖绝大多数；超大图本来就该走带门槛的慢路径。
     */
    private const val MAX_BYTES = 8 * 1024 * 1024

    /**
     * 解码到「短边不小于 [targetSize]」的位图，绝不放大。
     *
     * 返回 null 表示「这条路走不通」，调用方应回落，**不是**「这张图坏了」。
     */
    fun decode(context: Context, model: Any?, targetSize: Int?): FastThumb? {
        if (targetSize == null || targetSize <= 0) return null
        val uri = model as? Uri ?: return null
        if (!isLocalScheme(uri.scheme)) return null
        if (uri.scheme == "file") {
            val path = uri.path ?: return null
            return runCatching { decodeFile(path, targetSize) }.getOrNull()
        }

        val bytes = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val declared = input.available()
                if (declared > MAX_BYTES) return@use null
                val buffer = java.io.ByteArrayOutputStream(declared.coerceAtLeast(16 * 1024))
                val chunk = ByteArray(32 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(chunk)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_BYTES) return@use null
                    buffer.write(chunk, 0, n)
                }
                buffer.toByteArray()
            }
        }.getOrNull() ?: return null
        if (bytes.isEmpty()) return null

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        // 尺寸读不出来、或者是动图/非静态格式（宽高为负），都交回原链路。
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, targetSize)
            // 自己算采样率，别让系统再按密度二次缩放（那会给长条图算出更小的短边）。
            inScaled = false
        }
        val decoded = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) }
            .getOrNull()
            ?.takeIf { !it.isRecycled } ?: return null

        val ready = applyExifRotation(shrinkTowardTarget(decoded, targetSize)) {
            ExifInterface(java.io.ByteArrayInputStream(bytes))
        }
        return FastThumb(ready, minOf(bounds.outWidth, bounds.outHeight))
    }

    /** file:// 可直接按采样率解码，不必像 ContentProvider 那样为了省跨进程调用而整读。 */
    internal fun decodeFile(path: String, targetSize: Int, preview: Boolean = false): FastThumb? {
        if (targetSize <= 0) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return null
        val options = BitmapFactory.Options().apply {
            // 预览按长边限量，清晰图保持原有短边采样策略。特别长的图由网格的中心区域解码兜底。
            val longer = maxOf(width, height)
            inSampleSize = if (preview) sampleSizeFor(longer, longer, targetSize)
                else sampleSizeFor(width, height, targetSize)
            while ((width.toLong() / inSampleSize) * (height / inSampleSize) > 4_194_304L) {
                inSampleSize *= 2
            }
            inScaled = false
        }
        val decoded = BitmapFactory.decodeFile(path, options)?.takeUnless { it.isRecycled } ?: return null
        val ready = applyExifRotation(shrinkTowardTarget(decoded, targetSize)) { ExifInterface(path) }
        return FastThumb(ready, minOf(width, height))
    }

    /**
     * 只有本机文件系统上的图片才走直解。
     *
     * 云图（`yumocloud://`）由 [com.example.yumoflatimagemanager.sync.media.CloudThumbCache] 自管
     * 磁盘缓存与失效，绕过它会拿到过期缩略图；网络图更不该在这里同步拉。
     */
    internal fun isLocalScheme(scheme: String?): Boolean = scheme == "content" || scheme == "file"

    /**
     * 采样率：让解码后的**短边**不小于目标值，同时保持 2 的整数幂（解码器只认这个，且幂次采样
     * 不会引入额外的重采样失真）。绝不放大——源图本来就小于目标时返回 1。
     */
    internal fun sampleSizeFor(width: Int, height: Int, targetSize: Int): Int {
        val shortSide = minOf(width, height)
        if (shortSide <= targetSize) return 1
        var sample = 1
        while (shortSide / (sample * 2) >= targetSize && sample < (1 shl 8)) {
            sample *= 2
        }
        return sample
    }

    /**
     * 只处理**极端长条图**的内存超配，普通图不需要这一步。
     *
     * 为什么普通图不用管：[sampleSizeFor] 的循环条件是"再降一档就小于目标"，所以采样后的
     * 短边落在 `[target, 2×target)`——最多是目标的 2 倍，本就在可接受范围。
     * （旧实现在这里还留了一个"短边超过两倍就按短边收"的分支，那个条件在常规尺寸下数学上
     * 永不成立，是死代码，已删除。）
     *
     * **长条图的问题不一样**：短边只比目标略大（2600×340、目标 338）时采样率只能取 1，
     * 而长边 2600 是目标的 7.7 倍——位图总像素仍是目标格的 7.7 倍，一屏几格就顶到内存红线。
     * 按短边缩放根本减不了长边，所以这里按**长边**收，把总像素压回目标格量级。
     * 网格对这类图用 Crop 只显示中心正方形，长边大部分本来不可见；能显示的那块
     * 清晰度由随后的中心区域解码（`PixelArtImage.decodeStripCenterSquare`）保证。
     * 只在总像素确实超过目标格 4 倍时才动，短条图与普通图一律不受影响。
     */
    private fun shrinkTowardTarget(bitmap: Bitmap, targetSize: Int): Bitmap {
        val shortSide = minOf(bitmap.width, bitmap.height)
        val longSide = maxOf(bitmap.width, bitmap.height)
        val isExtremeStrip = longSide >= shortSide * 2
        val pixels = bitmap.width.toLong() * bitmap.height
        if (!isExtremeStrip) return bitmap
        if (pixels <= targetSize.toLong() * targetSize * 4) return bitmap
        val scale = targetSize.toFloat() / longSide
        val width = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val height = (bitmap.height * scale).toInt().coerceAtLeast(1)
        if (width >= bitmap.width && height >= bitmap.height) return bitmap
        return runCatching {
            Bitmap.createScaledBitmap(bitmap, width, height, true)
                .also { if (it !== bitmap) bitmap.recycle() }
        }.getOrDefault(bitmap)
    }

    /**
     * 按 EXIF 方向摆正位图。
     *
     * 通用加载库会自动做这一步，直解不会——漏掉它，竖拍照片会横躺着显示，
     * 属于"清晰度没降但观感退化"，比慢更不可接受。方向为正常/读不到 EXIF 时原样返回，
     * 需要旋转时新建一张并回收原图（多一份瞬时内存，缩略图级别可以接受）。
     */
    private inline fun applyExifRotation(bitmap: Bitmap, exif: () -> ExifInterface): Bitmap {
        val orientation = runCatching {
            exif().getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = android.graphics.Matrix()
        when (orientation) {
            androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            androidx.exifinterface.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            androidx.exifinterface.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            androidx.exifinterface.media.ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            androidx.exifinterface.media.ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                .also { if (it !== bitmap) bitmap.recycle() }
        }.getOrDefault(bitmap)
    }
}
