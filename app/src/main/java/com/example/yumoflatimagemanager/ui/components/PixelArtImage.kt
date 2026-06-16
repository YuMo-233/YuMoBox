package com.example.yumoflatimagemanager.ui.components

import android.graphics.drawable.BitmapDrawable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import coil.compose.SubcomposeAsyncImage
import coil.compose.SubcomposeAsyncImageContent
import coil.request.ImageRequest
import com.example.yumoflatimagemanager.data.ConfigManager
import kotlin.math.min
import kotlin.math.roundToInt

fun isPixelArt(shortestSide: Int): Boolean {
    val threshold = ConfigManager.readAlbumConfig().pixelArtThreshold
    if (threshold < 0) return false
    if (threshold == 0) return true
    return shortestSide <= threshold
}

@Composable
fun PixelArtAsyncImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    targetSize: Int? = null
) {
    val context = LocalContext.current
    val request = remember(model, targetSize) {
        ImageRequest.Builder(context).apply {
            data(model)
            if (targetSize != null) size(targetSize)
            crossfade(false)
        }.build()
    }

    SubcomposeAsyncImage(
        model = request,
        contentDescription = contentDescription,
        modifier = modifier,
        contentScale = contentScale,
        success = { state ->
            val d = state.result.drawable
            if (d is BitmapDrawable && isPixelArt(min(d.bitmap.width, d.bitmap.height))) {
                val bmp = d.bitmap.asImageBitmap()
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val s = minOf(size.width / bmp.width, size.height / bmp.height)
                    val sw = (bmp.width * s).toInt()
                    val sh = (bmp.height * s).toInt()
                    when (contentScale) {
                        ContentScale.Fit -> {
                            val dx = ((size.width - sw) / 2f).roundToInt()
                            val dy = ((size.height - sh) / 2f).roundToInt()
                            drawImage(bmp, dstSize = IntSize(sw, sh), dstOffset = androidx.compose.ui.unit.IntOffset(dx, dy), filterQuality = FilterQuality.None)
                        }
                        else -> {
                            val scale = maxOf(size.width / bmp.width, size.height / bmp.height)
                            val sw2 = (bmp.width * scale).toInt()
                            val sh2 = (bmp.height * scale).toInt()
                            val sx = ((bmp.width - size.width / scale) / 2f).toInt().coerceAtLeast(0)
                            val sy = ((bmp.height - size.height / scale) / 2f).toInt().coerceAtLeast(0)
                            val srcW = minOf(bmp.width - sx, (size.width / scale).toInt())
                            val srcH = minOf(bmp.height - sy, (size.height / scale).toInt())
                            drawImage(bmp,
                                srcOffset = androidx.compose.ui.unit.IntOffset(sx, sy),
                                srcSize = IntSize(srcW, srcH),
                                dstSize = IntSize(sw2, sh2),
                                filterQuality = FilterQuality.None)
                        }
                    }
                }
            } else {
                SubcomposeAsyncImageContent()
            }
        }
    )
}
