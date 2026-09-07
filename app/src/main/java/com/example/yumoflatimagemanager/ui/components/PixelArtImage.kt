/*
This Source Code Form is subject to the terms of the Apache Public License,
ver. 2.0. If a copy of the Apache 2.0 was not distributed with this file, You can
obtain one at

                    https://www.apache.org/licenses/LICENSE-2.0

Copyright (c) 2025 YuMo
*/
package com.example.yumoflatimagemanager.ui.components

import android.graphics.drawable.BitmapDrawable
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
import coil.request.ImageRequest
import com.example.yumoflatimagemanager.data.ConfigManager
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
 * - 像素画（最短边 ≤ 阈值）且未 [forceSmooth]：FilterQuality.None（最近邻，无抗锯齿）；
 * - 普通图：FilterQuality.Low 平滑绘制，几何（Fit/Crop 居中）与原实现一致。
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
    forceSmooth: Boolean = false,
    onLoaded: (() -> Unit)? = null
) {
    val context = LocalContext.current
    var bitmap by remember(model, targetSize) { mutableStateOf<ImageBitmap?>(null) }
    var loaded by remember(model, targetSize) { mutableStateOf(false) }

    LaunchedEffect(model, targetSize) {
        val request = ImageRequest.Builder(context).apply {
            data(model)
            if (targetSize != null) size(targetSize)
            // 硬件位图：纹理由 GPU 常驻，Canvas 每帧 draw 不再逐帧上传软件位图（快滚卡顿的关键缓解）
            allowHardware(true)
            crossfade(false)
        }.build()
        // Coil execute 走其自身调度器，不占主线程；Compose 随格子销毁自动取消在途请求
        val drawable = withContext(Dispatchers.IO) {
            runCatching { context.imageLoader.execute(request).drawable }.getOrNull()
        }
        val d = drawable as? BitmapDrawable
        val b = d?.bitmap
        if (b != null && !b.isRecycled) {
            bitmap = b.asImageBitmap()
            if (!loaded) {
                loaded = true
                onLoaded?.invoke()
            }
        }
    }

    val bmp = bitmap
    if (bmp == null) {
        // 加载中 / 出错：留空占位（尺寸由调用方 modifier 保证）
        Box(modifier = modifier.fillMaxSize())
        return
    }

    val isPixel = !forceSmooth && isPixelArt(min(bmp.width, bmp.height))
    Canvas(
        modifier = modifier
            .fillMaxSize()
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
