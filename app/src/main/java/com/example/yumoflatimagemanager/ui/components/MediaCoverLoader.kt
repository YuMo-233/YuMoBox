package com.example.yumoflatimagemanager.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.asImageBitmap
import coil.compose.rememberAsyncImagePainter
import coil.request.ImageRequest
import com.example.yumoflatimagemanager.media.VideoThumbnailHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 媒体封面加载器
 * 统一处理图片和视频的封面加载
 */
object MediaCoverLoader {
    
    // 视频文件扩展名
    private val VIDEO_EXTENSIONS = setOf(
        ".mp4", ".mov", ".avi", ".mkv", ".wmv", ".flv", ".webm", ".3gp", ".m4v"
    )
    
    /**
     * 判断是否为视频 URI
     */
    fun isVideoUri(context: Context, uri: Uri): Boolean {
        // 方法 1：检查文件扩展名（快速）
        val path = uri.path ?: return false
        val lastDotIndex = path.lastIndexOf('.')
        
        // 如果没有找到点号，或者点号在最后一位，跳过扩展名检查
        if (lastDotIndex <= 0) {
            // 直接检查 MIME 类型
            val mimeType = context.contentResolver.getType(uri)
            return mimeType?.startsWith("video/") == true
        }
        
        val extension = path.substring(lastDotIndex).lowercase()
        if (extension in VIDEO_EXTENSIONS) {
            return true
        }
        
        // 方法 2：检查 MIME 类型（更准确）
        val mimeType = context.contentResolver.getType(uri)
        return mimeType?.startsWith("video/") == true
    }
    
    /**
     * 异步加载视频缩略图
     */
    suspend fun loadVideoThumbnail(context: Context, uri: Uri): Bitmap? {
        return withContext(Dispatchers.IO) {
            try {
                VideoThumbnailHelper.getVideoThumbnail(context, uri)
            } catch (e: Exception) {
                null
            }
        }
    }
}

/**
 * Composable 函数：智能封面加载
 * 自动检测文件类型并选择合适的加载方式
 * 
 * @param uri 媒体文件 URI
 * @param onSuccess 加载成功回调
 * @param onError 加载失败回调
 */
@Composable
fun rememberSmartCoverPainter(
    uri: Uri?,
    onSuccess: () -> Unit = {},
    onError: () -> Unit = {}
): androidx.compose.ui.graphics.painter.Painter {
    val context = LocalContext.current
    
    // 视频缩略图缓存
    var videoThumbnail by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var isVideo by remember(uri) { mutableStateOf(false) }
    var isLoading by remember(uri) { mutableStateOf(true) }
    
    // 检测文件类型并加载
    LaunchedEffect(uri) {
        if (uri == null) {
            isLoading = false
            return@LaunchedEffect
        }
        
        // 检测是否为视频
        isVideo = MediaCoverLoader.isVideoUri(context, uri)
        
        if (isVideo) {
            // 视频：异步加载缩略图
            videoThumbnail = MediaCoverLoader.loadVideoThumbnail(context, uri)
            isLoading = false
            
            if (videoThumbnail != null) {
                onSuccess()
            } else {
                onError()
            }
        } else {
            // 图片：Coil 会自动加载，不需要预处理
            isLoading = false
        }
    }
    
    // 返回合适的 Painter
    return if (videoThumbnail != null && isVideo) {
        // 视频且有缩略图：直接使用 Bitmap
        androidx.compose.ui.graphics.painter.BitmapPainter(
            videoThumbnail!!.asImageBitmap()
        )
    } else {
        // 图片：使用 Coil 加载
        val coilPainter = rememberAsyncImagePainter(
            ImageRequest.Builder(context)
                .data(uri)
                .crossfade(true)
                .build(),
            onError = {
                if (!isVideo) onError()
            },
            onSuccess = {
                if (!isVideo) onSuccess()
            }
        )
        coilPainter
    }
}
