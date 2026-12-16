package com.example.yumoflatimagemanager.ui.components

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil.request.CachePolicy
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.media.VideoThumbnailHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 统一的"按 [ImageItem] 出封面缩略图"组件，**专供「所有」相册 2×2 拼图**（不进网格热路径）。
 *
 * 为什么单独抽一个而不是继续用 `PixelArtAsyncImage`：
 * - 拼图 4 格是混合池（本地图 / 本地视频 / 云图 / 云视频），`PixelArtAsyncImage` 只懂图片，
 *   选到视频就是透明空块。这里按 [MediaThumbPolicy] 分派到正确加载方式。
 * - `PixelArtAsyncImage` 加载中/失败都返回透明 Box 且无 onError，"失败再切占位"做不到。
 *   故本组件把 [MediaPlaceholder] **叠在底层**：加载成功由上层盖住，失败就一直露静态占位
 *   （不再是"空气"）。
 *
 * 网格（`SimplifiedImageCard`）不调用本组件——那里有自己的滚动档位门控与 targetSize，
 * 直接套用会绕过性能优化。网格只对云视频做最小分支修正。
 */
@Composable
fun MediaThumb(
    image: ImageItem,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    /** 解码目标尺寸（像素）。null = 不指定（按原图/全尺寸解码，仅适合大图预览，不适合小封面）。 */
    targetSize: Int? = null,
    /** 封面加载完成回调（首页封面耗时埋点用；本地视频抽帧成功/失败均回调一次，避免埋点永不完成）。 */
    onLoaded: (() -> Unit)? = null,
    /** 加载**结束**回调（参数=是否成功），供"等全部封面落定"的埋点与失败兜底使用。 */
    onSettled: ((success: Boolean) -> Unit)? = null,
    /**
     * 是否允许发起新解码。首页快速甩动时传 false：已解码的封面照常直出，
     * 没缓存的封面等停稳再解，避免一屏封面同时排队把 UI 线程拖住。
     */
    allowNewDecode: Boolean = true,
    /** 当前滚动档位，仅用于解码并发限流。 */
    decodeMode: com.example.yumoflatimagemanager.ui.performance.ScrollLoadMode =
        com.example.yumoflatimagemanager.ui.performance.ScrollLoadMode.LOAD,
) {
    Box(modifier = modifier) {
        // 底层：中性静态占位。加载成功后被上层图片盖住；失败/加载中即长期显示，避免透明空块。
        MediaPlaceholder(modifier = Modifier.fillMaxSize(), loading = false)

        when (MediaThumbPolicy.of(image)) {
            ThumbSource.CLOUD_THUMB, ThumbSource.LOCAL_IMAGE -> {
                // 云图由 CloudThumbCache 自管磁盘缓存，Coil 不必重复落盘（READ_ONLY）。
                PixelArtAsyncImage(
                    model = image.uri,
                    contentDescription = image.name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = contentScale,
                    targetSize = targetSize,
                    diskCachePolicy = CachePolicy.READ_ONLY,
                    onLoaded = onLoaded,
                    onSettled = onSettled,
                    allowNewDecode = allowNewDecode,
                    decodeMode = decodeMode,
                )
            }
            ThumbSource.LOCAL_VIDEO_FRAME -> {
                LocalVideoFrame(
                    image = image,
                    contentScale = contentScale,
                    onLoaded = onLoaded,
                    onSettled = onSettled,
                )
            }
        }
    }
}

/**
 * 本地视频首帧：IO 线程抽帧（`VideoThumbnailHelper` 已带内存+磁盘缓存并按 uri 加锁，不自建缓存）。
 *
 * 用 [LaunchedEffect] 而非 `rememberCoroutineScope().launch`——前者随组件销毁自动取消，
 * 避免离开组合后仍往已失效的 state 写值。
 */
@Composable
private fun LocalVideoFrame(
    image: ImageItem,
    contentScale: ContentScale,
    onLoaded: (() -> Unit)? = null,
    onSettled: ((Boolean) -> Unit)? = null,
) {
    val context = LocalContext.current
    var bitmap by remember(image.uri) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(image.uri) {
        val bmp = withContext(Dispatchers.IO) {
            runCatching { VideoThumbnailHelper.getVideoThumbnail(context, image.uri) }.getOrNull()
        }
        bitmap = bmp?.takeIf { !it.isRecycled }
        // 抽帧失败也回调：埋点等的是"不再变化"，不是"一定成功"，否则单个坏视频会让指标永不完成。
        val ok = bitmap != null
        onLoaded?.invoke()
        onSettled?.invoke(ok)
    }

    // 缓存淘汰会 recycle 旧 Bitmap：渲染前必须再判一次，失效则退回底层占位。
    val bmp = bitmap
    if (bmp != null && !bmp.isRecycled) {
        Image(
            bitmap = bmp.asImageBitmap(),
            contentDescription = image.name ?: "视频",
            modifier = Modifier.fillMaxSize(),
            contentScale = contentScale,
        )
    }
}
