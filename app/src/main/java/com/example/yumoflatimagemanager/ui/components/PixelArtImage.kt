/*
This Source Code Form is subject to the terms of the Apache Public License,
ver. 2.0. If a copy of the Apache 2.0 was not distributed with this file, You can
obtain one at

                    https://www.apache.org/licenses/LICENSE-2.0

Copyright (c) 2025 YuMo
*/
package com.example.yumoflatimagemanager.ui.components

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import androidx.collection.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import coil.imageLoader
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.example.yumoflatimagemanager.data.ConfigManager
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

// 判断长宽比"值得特判"的阈值：达到该比例后 Coil FIT 正方形解码会把短边压到显糊。
// 取 2.0：16:9/4:3 等常规照片(≤1.78)不会命中，常见整屏截图(≈2.1~2.2)会命中。
private const val STRIP_ASPECT_RATIO = 2f

// 长条图中心区域解码的小型复用缓存（Coil 只缓存 FIT 整图结果，区域解码结果需自行缓存，
// 否则反复进出屏时每格都重新 region-decode，快滚会卡）。按字节计容量，避免撑爆内存。
private val stripRegionCache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
    override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
}

// 源图最短边缓存：避免每格/每次封面都重复读文件头。key = model.toString()
private val sourceShortSideCache = LruCache<String, Int>(512)

/**
 * 读取源图最短边（像素画判定要用"源图真实尺寸"，不能用解码后尺寸：
 * 16×16 像素画若被 Coil 放大解码到格尺寸，短边会越过阈值被判成普通照片→平滑模糊）。
 * 读取失败返回 null，调用方回退用解码后尺寸。
 */
private fun querySourceShortSide(context: Context, model: Any?): Int? {
    if (model == null) return null
    val key = model.toString()
    sourceShortSideCache.get(key)?.let { return it }
    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    try {
        when (model) {
            is Uri -> when (model.scheme) {
                ContentResolver.SCHEME_CONTENT ->
                    context.contentResolver.openInputStream(model)?.use {
                        BitmapFactory.decodeStream(it, null, opts)
                    }
                ContentResolver.SCHEME_FILE -> BitmapFactory.decodeFile(model.path, opts)
                else -> null
            }
            is File -> BitmapFactory.decodeFile(model.absolutePath, opts)
            else -> null
        }
    } catch (e: Exception) {
        // 忽略：读不到源尺寸时按解码后尺寸判定
    }
    val short = if (opts.outWidth > 0 && opts.outHeight > 0) {
        min(opts.outWidth, opts.outHeight)
    } else null
    if (short != null) sourceShortSideCache.put(key, short)
    return short
}

/** 解码出的位图是否属于"极端长条"（Crop 正方形格时 Coil FIT 已把短边压没）。 */
private fun isExtremeStrip(bitmap: Bitmap): Boolean {
    val long = maxOf(bitmap.width, bitmap.height)
    val short = minOf(bitmap.width, bitmap.height)
    return short > 0 && long / short.toFloat() >= STRIP_ASPECT_RATIO
}

/**
 * 对极端长条图只解码"中心正方形区域"（Crop 到正方形网格时实际可见的就是这一块），
 * 让短边分辨率≈目标格尺寸，而不是把整条图 FIT 进小方块（短边只剩几像素→模糊）。
 *
 * 需要原图可 seek（文件/content fd）才能 region-decode；不可用则返回 null 走 Coil 兜底。
 * 注意：不处理 EXIF 旋转。竖拍照片多是 4:3 短条不会命中；能命中极端长条的（超长截图/长图）
 * 通常无 EXIF 方向，因此可忽略旋转差异。
 */
private fun decodeStripCenterSquare(context: Context, model: Any?, targetSize: Int): Bitmap? {
    if (targetSize <= 0) return null
    val cacheKey = (model?.toString().orEmpty()) + "#$targetSize"
    stripRegionCache.get(cacheKey)?.let { if (!it.isRecycled) return it }
    return try {
        val pfd = when (model) {
            is Uri -> when (model.scheme) {
                ContentResolver.SCHEME_CONTENT -> context.contentResolver.openFileDescriptor(model, "r")
                ContentResolver.SCHEME_FILE -> File(model.path.orEmpty()).takeIf { it.exists() }?.let {
                    android.os.ParcelFileDescriptor.open(it, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
                }
                else -> null
            }
            is File -> android.os.ParcelFileDescriptor.open(model, android.os.ParcelFileDescriptor.MODE_READ_ONLY)
            else -> null
        } ?: return null

        try {
            val decoder = BitmapRegionDecoder.newInstance(pfd.fileDescriptor, false) ?: return null
            try {
                val w = decoder.width
                val h = decoder.height
                if (w <= 0 || h <= 0) return null
                // 中心正方形的边长 = 原图短边；格是正方形 + Crop，只显示这一块
                val side = min(w, h)
                // 目标解码边长 targetSize：inSampleSize 取 2 的幂，使 side/sample 尽量接近 targetSize 且不超 2 倍
                var sample = 1
                while (side / (sample * 2) >= targetSize && sample * 2 <= 256) sample *= 2
                val options = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                val rect = Rect(
                    (w - side) / 2,
                    (h - side) / 2,
                    (w - side) / 2 + side,
                    (h - side) / 2 + side
                )
                val decoded = decoder.decodeRegion(rect, options)
                if (decoded != null && !decoded.isRecycled) {
                    stripRegionCache.put(cacheKey, decoded)
                }
                decoded
            } finally {
                decoder.recycle()
            }
        } finally {
            pfd.close()
        }
    } catch (e: Exception) {
        null
    }
}

fun isPixelArt(shortestSide: Int): Boolean {
    val threshold = ConfigManager.readAlbumConfig().pixelArtThreshold
    if (threshold < 0) return false
    if (threshold == 0) return true
    return shortestSide <= threshold
}

/**
 * 像素画兼容图片。
 *
 * 性能要点：刻意不用 SubcomposeAsyncImage —— 它在网格/封面高频进出时每次都要做一次
 * subcomposition（Compose 官方列为滚动列表反模式）。这里改用 Coil 的 [ImageRequest.execute]
 * 在 IO 线程直接拿解码结果，再按"是否像素画"在 Canvas 自绘：
 * - 像素画（源图最短边 ≤ 阈值，见 [querySourceShortSide] 说明）：FilterQuality.None（最近邻，无抗锯齿），
 *   小图放大后保留清晰像素格子（锯齿）；
 * - 普通图：FilterQuality.Low 平滑绘制，几何（Fit/Crop 居中）与原实现一致。
 *
 * 注意：像素画判定一律以源图真实短边为准，网格/封面各处一致，不再提供 forceSmooth 开关——
 * 之前封面用 forceSmooth=true 无条件禁用像素画，导致用户设置的像素画封面被平滑变糊。
 *
 * 加载中/出错/非 BitmapDrawable（如动图，网格滚动中开动画本就是卡顿源）留空占位。
 * 加载协程随 [LaunchedEffect] 取消而取消，不泄漏。
 */
@Composable
fun PixelArtAsyncImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    targetSize: Int? = null,
    onLoaded: (() -> Unit)? = null,
    // 磁盘缓存策略：默认 ENABLED（保持全量读写，兼容老调用方）；
    // 网格小图可传 READ_ONLY（不写磁盘，只读已有缓存），避免本地小图重复写盘放大 I/O
    diskCachePolicy: CachePolicy = CachePolicy.ENABLED
) {
    val context = LocalContext.current
    var bitmap by remember(model, targetSize) { mutableStateOf<ImageBitmap?>(null) }
    // 源图最短边：像素画判定基准。解码前后都可能触发重组，须作为 state 参与判定的正确性
    var sourceShortSide by remember(model, targetSize) { mutableStateOf<Int?>(null) }
    var loaded by remember(model, targetSize) { mutableStateOf(false) }

    LaunchedEffect(model, targetSize) {
        // 先读源图真实短边：若 16×16 像素画被放大解码到格尺寸(338)，解码短边越过阈值会被
        // 误判成普通照片；以源图尺寸判定则无论解码目标多大都能正确识别像素画。
        val sourceShort = withContext(Dispatchers.IO) {
            querySourceShortSide(context, model)
        }
        sourceShortSide = sourceShort

        // Coil execute 走其自身调度器，不占主线程；Compose 随格子销毁自动取消在途请求
        val coilBitmap = withContext(Dispatchers.IO) {
            val request = ImageRequest.Builder(context).apply {
                data(model)
                if (targetSize != null) {
                    size(targetSize)
                    // 关键：不允许 Coil 把"小于目标的源图"放大到目标尺寸。
                    // 像素画源图(如16×16)若被放大解码到338，短边会越过阈值 256 被当普通照片平滑；
                    // INEXACT 让解码保持源图原尺寸，普通大图仍正常缩放到 targetSize。
                    precision(coil.size.Precision.INEXACT)
                }
                // 硬件位图：纹理由 GPU 常驻，Canvas 每帧 draw 不再逐帧上传软件位图（快滚卡顿的关键缓解）
                allowHardware(true)
                diskCachePolicy(diskCachePolicy)
                crossfade(false)
            }.build()
            val d = runCatching { context.imageLoader.execute(request).drawable }
                .getOrNull() as? BitmapDrawable
            d?.bitmap?.takeIf { !it.isRecycled }
        }

        // 网格/封面用 Crop 显示正方形区域时，Coil 的 `.size(正方形)` 默认按 FIT 采样：
        // 长条图被整体压缩进正方形框，短边只剩几像素，再放大铺满格 → 越长条越糊。
        // 这里在解码结果确实极端细长时才补一次中心方形区域解码，短边分辨率≈目标格，
        // 内存也不随条长增长（普通图仍走上方 Coil 快速路径，不受影响）。
        val longStripBitmap = if (contentScale == ContentScale.Crop && targetSize != null &&
            coilBitmap != null && isExtremeStrip(coilBitmap)
        ) {
            withContext(Dispatchers.IO) {
                decodeStripCenterSquare(context, model, targetSize)
            }
        } else null

        val bmp = (longStripBitmap ?: coilBitmap)
        if (bmp != null && !bmp.isRecycled) {
            bitmap = bmp.asImageBitmap()
            if (!loaded) {
                loaded = true
                onLoaded?.invoke()
            }
        }
    }

    val bmp = bitmap
    if (bmp == null) {
        // 加载中 / 出错：中性静态占位（不再是透明空盒 → 消除"空白"）。
        // 刻意 loading=false：一屏几十格，逐格 shimmer 动画会压主线程。
        MediaPlaceholder(modifier = modifier.fillMaxSize(), loading = false)
        return
    }

    // 像素画判定优先用源图真实短边；读不到源尺寸时退回解码后短边兜底
    val isPixel = isPixelArt(sourceShortSide ?: min(bmp.width, bmp.height))
    Canvas(
        modifier = modifier
            .fillMaxSize()
            // 裁剪到本组件边界：Crop 会把细长图放大到远超画布，不裁剪会“溢出”到相邻元素/封面上
            .clipToBounds()
            .then(
                // 保留无障碍语义，便于辅助功能/AI 元素树识别该图片（自绘无系统 ImageView 时需手动补）
                if (contentDescription != null) {
                    Modifier.semantics { this.contentDescription = contentDescription }
                } else Modifier
            )
    ) {
        val scale = when (contentScale) {
            ContentScale.Fit -> minOf(size.width / bmp.width, size.height / bmp.height)
            else -> maxOf(size.width / bmp.width, size.height / bmp.height)
        }
        val dstW = (bmp.width * scale).roundToInt()
        val dstH = (bmp.height * scale).roundToInt()
        val ox = ((size.width - dstW) / 2f).roundToInt()
        val oy = ((size.height - dstH) / 2f).roundToInt()
        drawImage(
            image = bmp,
            dstOffset = IntOffset(ox, oy),
            dstSize = IntSize(dstW, dstH),
            filterQuality = if (isPixel) FilterQuality.None else FilterQuality.Low
        )
    }
}
