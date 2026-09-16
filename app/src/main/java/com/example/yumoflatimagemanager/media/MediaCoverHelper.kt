package com.example.yumoflatimagemanager.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import com.example.yumoflatimagemanager.data.ImageItem
import java.io.File
import java.io.FileOutputStream

/**
 * 媒体封面获取工具类
 * 统一处理图片和视频的封面获取，支持所有常见媒体格式
 */
object MediaCoverHelper {
    private const val TAG = "MediaCoverHelper"
    private const val THUMBNAIL_SIZE = 256
    private const val MAX_RETRY_COUNT = 3 // 最大重试次数
    private const val COVER_CACHE_DIR = "cover_cache" // 视频封面缓存目录
    // 封面缓存总量上限：超过任一指标即从最旧文件开始清理。
    // 历史教训：早期用 cover_${UUID}.jpg 命名，每次封面临时文件只增不删，随媒体扫描反复累积（曾达 1254 个/25MB）。
    private const val COVER_CACHE_MAX_FILES = 200 // 单视频最多生成一个缓存文件，200 覆盖绝大多数场景封面临时文件
    private const val COVER_CACHE_MAX_BYTES = 20L * 1024 * 1024 // 20MB
    private val RETRY_DELAY_FALLBACK_MS = listOf(0L, 1000L, 3000L) // 无时长信息时尝试的时间点
    
    /**
     * 从媒体列表中获取最佳封面
     * 优先使用图片，其次使用视频缩略图
     * 自动跳过无法获取封面的文件
     * 
     * @param context 上下文
     * @param mediaItems 媒体项目列表
     * @param sortConfig 排序配置（不为null时按排序后取第一张作为封面）
     * @return Pair<Uri?, Bitmap?> 最佳封面的 URI 和 Bitmap（如果是视频则返回 Bitmap）
     */
    fun getBestCoverFromMediaList(
        context: Context,
        mediaItems: List<ImageItem>,
        sortConfig: com.example.yumoflatimagemanager.data.SortConfig? = null
    ): Pair<Uri?, Bitmap?> {
        if (mediaItems.isEmpty()) {
            return Pair(null, null)
        }
        
        // 如果提供了排序配置，先排序再取第一张非视频作为封面
        val sortedItems = if (sortConfig != null) {
            MediaManager.sortImages(mediaItems, sortConfig)
        } else {
            mediaItems
        }
        
        // 首先尝试获取图片作为封面（图片加载更快，不需要解码视频）
        for (imageItem in sortedItems) {
            if (!imageItem.isVideo) {
                // 图片直接返回 URI，由 Coil 加载
                return Pair(imageItem.uri, null)
            }
        }
        
        // 如果没有图片，尝试获取视频缩略图
        for (videoItem in mediaItems) {
            if (videoItem.isVideo) {
                try {
                    val thumbnail = getVideoCover(context, videoItem.uri)
                    if (thumbnail != null && !thumbnail.isRecycled) {
                        // key 用源视频 uri，避免同视频反复生成新 UUID 文件（历史曾累积数千个封面缓存文件）
                        val cacheUri = saveBitmapToCache(context, videoItem.uri, thumbnail)
                        if (cacheUri != null) {
                            return Pair(cacheUri, null)
                        }
                        return Pair(videoItem.uri, thumbnail)
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "获取视频封面失败：${e.message}", e)
                    // 继续尝试下一个视频
                }
            }
        }
        
        // 如果所有尝试都失败，返回第一个媒体的 URI（让 Coil 尝试加载）
        return Pair(mediaItems.firstOrNull()?.uri, null)
    }
    
    /**
     * 获取单个媒体的封面
     * 根据媒体类型自动选择图片加载或视频缩略图提取
     * 
     * @param context 上下文
     * @param uri 媒体文件 URI
     * @param isVideo 是否为视频
     * @return Bitmap? 视频缩略图（如果是图片则返回 null，由 Coil 加载）
     */
    fun getMediaCover(
        context: Context,
        uri: Uri,
        isVideo: Boolean
    ): Bitmap? {
        return if (isVideo) {
            getVideoCover(context, uri)
        } else {
            // 图片返回 null，由 Coil 直接加载
            null
        }
    }
    
    /**
     * 获取视频封面缩略图
     * 支持所有常见视频格式：.mp4, .mov, .avi, .mkv, .wmv, .flv, .webm 等
     * 
     * @param context 上下文
     * @param uri 视频 URI
     * @return Bitmap? 视频缩略图，如果无法获取则返回 null
     */
    private fun getVideoCover(context: Context, uri: Uri): Bitmap? {
        // 首先检查缓存
        val thumbnailCache = VideoThumbnailCache.getInstance(context)
        val cachedBitmap = thumbnailCache.getThumbnail(uri)
        if (cachedBitmap != null && !cachedBitmap.isRecycled) {
            Log.d(TAG, "从缓存获取视频封面：$uri")
            return cachedBitmap
        }
        
        // 使用同步锁避免并发访问同一个视频文件
        val lockKey = uri.toString()
        synchronized(lockKey) {
            var bitmap: Bitmap? = null
            var retriever: android.media.MediaMetadataRetriever? = null
            var assetFileDescriptor: android.content.res.AssetFileDescriptor? = null
            
            try {
                retriever = android.media.MediaMetadataRetriever()
                
                // 设置视频数据源
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                    retriever.setDataSource(context, uri)
                } else {
                    // 兼容旧版 Android 系统
                    try {
                        assetFileDescriptor = context.contentResolver.openAssetFileDescriptor(uri, "r")
                        if (assetFileDescriptor != null) {
                            retriever.setDataSource(
                                assetFileDescriptor.fileDescriptor,
                                assetFileDescriptor.startOffset,
                                assetFileDescriptor.length
                            )
                        } else {
                            retriever.setDataSource(uri.toString())
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "设置 AssetFileDescriptor 失败：${e.message}，尝试直接使用 URI")
                        try {
                            retriever.setDataSource(uri.toString())
                        } catch (innerE: Exception) {
                            Log.e(TAG, "设置 URI 数据源也失败：${innerE.message}")
                            return null
                        }
                    }
                }
                
                // 获取视频时长
                val durationString = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)
                val duration = durationString?.toLongOrNull() ?: 0L
                
                // 尝试不同的时间点提取缩略图
                val timePoints = if (duration > 0) {
                    listOf(
                        0L,           // 首帧
                        duration / 4, // 1/4 处
                        duration / 2  // 中间
                    )
                } else {
                    RETRY_DELAY_FALLBACK_MS
                }
                
                // 尝试不同时间点
                for (timeMs in timePoints) {
                    try {
                        bitmap = retriever.getFrameAtTime(
                            timeMs * 1000, // 转换为微秒
                            android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                        )
                        
                        if (bitmap != null && !bitmap.isRecycled) {
                            Log.d(TAG, "成功在时间点 $timeMs 毫秒提取到视频封面：$uri")
                            break
                        } else {
                            bitmap = null
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "提取时间点 $timeMs 毫秒的封面失败：${e.message}")
                        bitmap = null
                    }
                }
                
                // 如果仍然没有获取到，尝试使用默认选项
                if (bitmap == null) {
                    try {
                        bitmap = retriever.getFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST)
                        if (bitmap != null && !bitmap.isRecycled) {
                            Log.d(TAG, "使用默认选项成功提取封面：$uri")
                        } else {
                            // 最后尝试：使用任意时间点
                            bitmap = retriever.getFrameAtTime()
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "使用默认选项提取封面失败：${e.message}")
                        bitmap = null
                    }
                }
                
                // 调整缩略图大小
                if (bitmap != null && !bitmap.isRecycled) {
                    bitmap = resizeBitmap(bitmap, THUMBNAIL_SIZE, THUMBNAIL_SIZE)
                    Log.d(TAG, "调整后的视频封面尺寸：${bitmap.width}x${bitmap.height}")
                    
                    // 缓存缩略图
                    thumbnailCache.putThumbnail(uri, bitmap)
                }
                
            } catch (e: Exception) {
                Log.e(TAG, "获取视频封面失败：${e.message}", e)
                bitmap = null
            } finally {
                // 确保资源被正确释放
                try {
                    assetFileDescriptor?.close()
                } catch (e: Exception) {
                    Log.e(TAG, "关闭 AssetFileDescriptor 失败：${e.message}")
                }
                
                try {
                    retriever?.release()
                } catch (e: Exception) {
                    Log.e(TAG, "释放 MediaMetadataRetriever 失败：${e.message}")
                }
            }
            
            return bitmap
        }
    }
    
    /**
     * 调整位图大小
     * 
     * @param bitmap 原始位图
     * @param targetWidth 目标宽度
     * @param targetHeight 目标高度
     * @return 调整后的位图
     */
    private fun resizeBitmap(bitmap: Bitmap, targetWidth: Int, targetHeight: Int): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        
        // 计算缩放比例
        val scaleWidth = targetWidth.toFloat() / width
        val scaleHeight = targetHeight.toFloat() / height
        val scaleFactor = kotlin.math.min(scaleWidth, scaleHeight)
        
        // 创建缩放后的 Bitmap
        val scaledBitmap = android.graphics.Bitmap.createScaledBitmap(
            bitmap,
            (width * scaleFactor).toInt(),
            (height * scaleFactor).toInt(),
            true
        )
        
        // 如果原始 Bitmap 与缩放后的不同，则回收原始 Bitmap
        if (scaledBitmap != bitmap) {
            bitmap.recycle()
        }
        
        return scaledBitmap
    }
    
    /**
     * 将 Bitmap 保存到缓存文件并返回 file:// URI
     * 用于视频封面，使 Coil 可以直接加载缓存文件
     *
     * @param sourceUri 源视频 uri：用作缓存文件名 key（md5），同视频固定同名覆盖写，
     *                  避免历史上 UUID 随机命名导致的"只增不删"累积
     */
    private fun saveBitmapToCache(context: Context, sourceUri: Uri, bitmap: Bitmap): Uri? {
        return try {
            val cacheDir = File(context.cacheDir, COVER_CACHE_DIR)
            if (!cacheDir.exists()) {
                cacheDir.mkdirs()
            }
            // 先控制总量再写：历史遗留的 UUID 命名文件也会在此被逐步清掉
            trimCoverCache(cacheDir)
            val cacheFile = File(cacheDir, "cover_${sourceUri.toString().md5()}.jpg")
            FileOutputStream(cacheFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 90, out)
                out.flush()
            }
            Uri.fromFile(cacheFile)
        } catch (e: Exception) {
            Log.e(TAG, "保存视频封面缓存失败：${e.message}", e)
            null
        }
    }

    /**
     * 封面缓存总量控制：文件数或总大小任一超限时，从最旧文件开始清理至达标。
     * 历史 UUID 文件是"同名覆盖"改不掉的存量，靠此收敛到上限以内。
     */
    private fun trimCoverCache(cacheDir: File) {
        val files = cacheDir.listFiles() ?: return
        var remaining = files.size // 动态计数：每次删除后递减，判断用剩余数而非原始数组长度
        var totalBytes = files.sumOf { it.length() }
        if (remaining <= COVER_CACHE_MAX_FILES && totalBytes <= COVER_CACHE_MAX_BYTES) {
            return
        }
        // 最旧优先删：按 lastModified 升序（旧文件在前），逐个删直到数量与大小都达标
        val sorted = files.sortedBy { it.lastModified() }
        for (file in sorted) {
            if (remaining <= COVER_CACHE_MAX_FILES && totalBytes <= COVER_CACHE_MAX_BYTES) {
                break
            }
            totalBytes -= file.length()
            if (file.delete()) {
                remaining--
                Log.d(TAG, "封面缓存超限清理: ${file.name}")
            }
        }
    }

    /** uri 的 md5，用于生成稳定的缓存文件名（与 VideoThumbnailCache 保持一致实现） */
    private fun String.md5(): String {
        val messageDigest = java.security.MessageDigest.getInstance("MD5")
        val digest = messageDigest.digest(this.toByteArray())
        val hexString = StringBuilder()
        for (b in digest) {
            hexString.append(String.format("%02x", b))
        }
        return hexString.toString()
    }
}
