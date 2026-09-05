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
import androidx.compose.ui.unit.IntOffset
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
    targetSize: Int? = null,
    forceSmooth: Boolean = false,
    onLoaded: (() -> Unit)? = null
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
            onLoaded?.invoke()
            val d = state.result.drawable
            if (!forceSmooth && d is BitmapDrawable && isPixelArt(min(d.bitmap.width, d.bitmap.height))) {
                val bmp = d.bitmap.asImageBitmap()
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val scale = when (contentScale) {
                        ContentScale.Fit -> minOf(size.width / bmp.width, size.height / bmp.height)
                        else -> maxOf(size.width / bmp.width, size.height / bmp.height)
                    }
                    val dstW = (bmp.width * scale).roundToInt()
                    val dstH = (bmp.height * scale).roundToInt()
                    val ox = ((size.width - dstW) / 2f).roundToInt()
                    val oy = ((size.height - dstH) / 2f).roundToInt()
                    drawImage(bmp,
                        dstOffset = IntOffset(ox, oy),
                        dstSize = IntSize(dstW, dstH),
                        filterQuality = FilterQuality.None)
                }
            } else {
                SubcomposeAsyncImageContent()
            }
        }
    )
}
