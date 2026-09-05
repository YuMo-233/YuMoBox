package com.example.yumoflatimagemanager.media

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 媒体内容管理器，负责处理媒体内容的加载、排序和监听等逻辑
 */
class MediaContentManager(private val context: Context) {
    // 所有图片列表
    var allImages: List<ImageItem> by mutableStateOf(emptyList())
        private set
    
    // 所有视频列表
    var allVideos: List<ImageItem> by mutableStateOf(emptyList())
        private set
    
    // 相册列表
    var albums: List<Album> by mutableStateOf(emptyList())
        private set
    
    // 私密相册图片列表（通过 File API 加载，绕过 MediaStore）
    var allPrivateImages: List<ImageItem> by mutableStateOf(emptyList())
        private set
    
    // 私密相册列表
    var privateAlbums: List<Album> by mutableStateOf(emptyList())
        private set
    
    // 媒体变化监听器
    private var mediaChangeListener: MediaChangeListener? = null
    
    // 媒体内容观察者
    private lateinit var mediaContentObserver: MediaContentObserver
    
    // 协程作用域
    private val coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    
    // 防抖Handler
    private val debounceHandler = Handler(Looper.getMainLooper())
    
    // 防抖延迟时间(毫秒)
    private val DEBOUNCE_DELAY = 500L
    
    // 是否正在加载媒体内容
    private var isLoadingMedia = false
    
    // 是否已初始化
    private var isInitialized = false
    
    // 挂起媒体重载：开关安全模式期间阻止 Observer 触发刷新
    @Volatile
    var suspendReload: Boolean = false
    
    /** 私密相册内容是否需重新扫描（避免每次 loadAlbumData 都扫盘） */
    @Volatile
    var privateContentDirty: Boolean = true
    
    /** 上次加载的私密相册 ID 集合，用于对比是否变化 */
    private var lastLoadedPrivateIds: Set<String> = emptySet()

    /** 上次全量加载完成时的时间戳（秒），用于后续增量查询 */
    private var lastLoadTimestamp = 0L
    
    /**
     * 强制刷新一次（忽略 suspendReload 标志），用于安全模式切换完成后
     */
    fun forceRefresh() {
        privateContentDirty = true
        loadAllMediaAsync()
    }

    /**
     * 从当前缓存中移除指定 ID 的图片/视频，不下拉 MediaStore。
     * 由调用方确保文件已被物理删除或移动。
     */
    fun removeImages(imageIds: Set<String>) {
        allImages = allImages.filter { it.id !in imageIds }
        allVideos = allVideos.filter { it.id !in imageIds }
        allPrivateImages = allPrivateImages.filter { it.id !in imageIds }
        if (imageIds.isNotEmpty()) privateContentDirty = true
    }

    /**
     * 向缓存中添加新的图片/视频记录（通常是文件操作后 MediaStore 已更新）。
     */
    fun addImages(newImages: List<ImageItem>) {
        if (newImages.isEmpty()) return
        val newIds = newImages.map { it.id }.toSet()
        allImages = allImages.filter { it.id !in newIds } + newImages.filter { !it.isVideo }
        allVideos = allVideos.filter { it.id !in newIds } + newImages.filter { it.isVideo }
        privateContentDirty = true
    }

    /**
     * 增量扫描相册（基于已修改的 allImages/allVideos/allPrivateImages）。
     * 不需要重新查询 MediaStore。
     */
    fun rescanAlbums() {
        scanAlbums()
    }

    /**
     * 初始化媒体内容管理器
     */
    fun initialize() {
        // 创建媒体内容观察者
        mediaContentObserver = MediaContentObserver(
            context,
            ::onMediaContentChanged
        )
        
        // 注册媒体内容观察者
        mediaContentObserver.register()
        
        // 初始加载媒体内容
        loadAllMedia()
        
        // 标记为已初始化
        isInitialized = true
    }
    
    /**
     * 设置媒体变化监听器
     */
    fun setMediaChangeListener(listener: MediaChangeListener) {
        this.mediaChangeListener = listener
    }
    
    /**
     * 检查是否已初始化
     */
    fun isInitialized(): Boolean = isInitialized
    
    /**
     * 加载所有媒体内容 - 同步版本
     */
    fun loadAllMedia() {
        if (isLoadingMedia) return
        
        isLoadingMedia = true
        privateContentDirty = true  // 私密数据需重新扫描
        
        // 加载所有图片
        allImages = MediaManager.loadImagesFromDevice(context)
        
        // 加载所有视频
        allVideos = MediaManager.loadVideosFromDevice(context)
        
        // 批量刷新"临时展示图片"索引（替代每个格子逐张主线程 DB 查询，快速滚动卡顿修复）
        runCatching { TemporaryUriIndex.refresh(context) }
        
        // 扫描相册
        scanAlbums()
        
        lastLoadTimestamp = System.currentTimeMillis() / 1000
        isLoadingMedia = false
    }
    
    /**
     * 异步加载所有媒体内容
     */
    fun loadAllMediaAsync() {
        coroutineScope.launch {
            val images = MediaManager.loadImagesFromDevice(context)
            val videos = MediaManager.loadVideosFromDevice(context)

            // 批量刷新"临时展示图片"索引（替代每个格子逐张主线程 DB 查询，快速滚动卡顿修复）
            runCatching { TemporaryUriIndex.refresh(context) }

            // 在主线程更新UI状态
            withContext(Dispatchers.Main) {
                privateContentDirty = true
                allImages = images
                allVideos = videos
                scanAlbums()
                lastLoadTimestamp = System.currentTimeMillis() / 1000
                
                // 通知监听器
                mediaChangeListener?.onMediaChanged()
            }
        }
    }
    
    /**
     * 防抖处理媒体内容变化
     */
    private fun debounceMediaUpdate() {
        // 移除之前的回调
        debounceHandler.removeCallbacks(mediaUpdateRunnable)
        
        // 设置新的延迟回调
        debounceHandler.postDelayed(mediaUpdateRunnable, DEBOUNCE_DELAY)
    }
    
    /**
     * 媒体更新Runnable
     */
    private val mediaUpdateRunnable = Runnable {
        loadAllMediaAsync()
    }
    
    /**
     * 扫描相册
     */
    private fun scanAlbums() {
        // 合并所有图片和视频
        val allMediaItems = allImages + allVideos
        
        // 扫描相册
        val scannedAlbums = MediaManager.scanMediaFolders(context, allMediaItems)
        
        // 创建"所有"相册 - 使用 MediaCoverHelper 获取最佳封面
        val (allCoverUri, _) = MediaCoverHelper.getBestCoverFromMediaList(context, allMediaItems, SortConfig())
        val allAlbum = Album(
            id = "all",
            name = "所有",
            coverImage = R.drawable.ic_launcher_foreground,
            coverUri = allCoverUri,
            count = allMediaItems.size,
            type = AlbumType.MAIN,
            sortConfig = SortConfig()
        )
        
        // 创建"视频"相册 - 使用 MediaCoverHelper 获取最佳封面
        val (videoCoverUri, _) = MediaCoverHelper.getBestCoverFromMediaList(context, allVideos, SortConfig())
        val videoAlbum = Album(
            id = "video",
            name = "视频",
            coverImage = R.drawable.ic_launcher_foreground,
            coverUri = videoCoverUri,
            count = allVideos.size,
            type = AlbumType.MAIN,
            sortConfig = SortConfig()
        )
        
        // 筛选出相机相册
        val cameraAlbum = scannedAlbums.find { it.name == "相机" || isCameraAlbum(it.name) }
        
        // 分离截图和录屏文件
        val screenshotItems = allMediaItems.filter { item ->
            !item.isVideo && isScreenshotFolder(item.albumId ?: "")
        }
        
        val screenRecordingItems = allMediaItems.filter { item ->
            item.isVideo && (isScreenRecordingFolder(item.albumId ?: "") || isScreenRecordingFile(item.name ?: ""))
        }
        
        // 创建截图相册 - 使用 MediaCoverHelper 获取最佳封面
        val screenshotsAlbum = if (screenshotItems.isNotEmpty()) {
            val (screenshotCoverUri, _) = MediaCoverHelper.getBestCoverFromMediaList(context, screenshotItems, SortConfig())
            Album(
                id = "screenshots",
                name = "截图",
                coverImage = R.drawable.ic_launcher_foreground,
                coverUri = screenshotCoverUri,
                count = screenshotItems.size,
                type = AlbumType.MAIN,
                sortConfig = SortConfig()
            )
        } else {
            null
        }
        
        // 创建录屏相册 - 使用 MediaCoverHelper 获取最佳封面
        val screenRecordingAlbum = if (screenRecordingItems.isNotEmpty()) {
            val (screenRecordingCoverUri, _) = MediaCoverHelper.getBestCoverFromMediaList(context, screenRecordingItems, SortConfig())
            Album(
                id = "screen_recordings",
                name = "录屏",
                coverImage = R.drawable.ic_launcher_foreground,
                coverUri = screenRecordingCoverUri,
                count = screenRecordingItems.size,
                type = AlbumType.MAIN,
                sortConfig = SortConfig()
            )
        } else {
            null
        }
        
        // 构建主要相册列表
        val mainAlbums = mutableListOf<Album>()
        mainAlbums.add(allAlbum)
        mainAlbums.add(videoAlbum)
        if (cameraAlbum != null) mainAlbums.add(cameraAlbum)
        if (screenshotsAlbum != null) mainAlbums.add(screenshotsAlbum)
        if (screenRecordingAlbum != null) mainAlbums.add(screenRecordingAlbum)
        
        // 构建自定义相册列表（排除主要相册）
        val customAlbums = scannedAlbums.filter { album ->
            album.type == AlbumType.CUSTOM && 
            !mainAlbums.any { it.name == album.name || it.id == album.id }
        }
        
        // 更新相册列表
        albums = mainAlbums + customAlbums
    }
    
    /**
     * 检查是否为截图文件夹
     */
    private fun isScreenshotFolder(folderPath: String): Boolean {
        val lowercasePath = folderPath.lowercase()
        return lowercasePath.contains("截图") ||
               lowercasePath.contains("screenshot") ||
               lowercasePath.contains("screen_shot") ||
               lowercasePath.contains("screen-shot") ||
               lowercasePath.contains("screenshots") ||
               lowercasePath.contains("截屏") ||
               lowercasePath.contains("capture")
    }
    
    /**
     * 检查是否为录屏文件夹
     */
    private fun isScreenRecordingFolder(folderPath: String): Boolean {
        val lowercasePath = folderPath.lowercase()
        return lowercasePath.contains("录屏") ||
               lowercasePath.contains("屏幕录制") ||
               lowercasePath.contains("screenrecording") ||
               lowercasePath.contains("screenrecord") ||
               lowercasePath.contains("screen recording") ||
               lowercasePath.contains("screen record") ||
               lowercasePath.contains("screen-recording") ||
               lowercasePath.contains("screen-record") ||
               lowercasePath.contains("recording") && lowercasePath.contains("screen") ||
               lowercasePath.contains("record") && lowercasePath.contains("screen") ||
               lowercasePath.contains("screen_video") ||
               lowercasePath.contains("screen video")
    }
    
    /**
     * 检查是否为截图文件
     */
    private fun isScreenshotFile(fileName: String): Boolean {
        val lowercaseName = fileName.lowercase()
        return lowercaseName.contains("截图") ||
               lowercaseName.contains("screenshot") ||
               lowercaseName.contains("screen_shot") ||
               lowercaseName.contains("screen-shot") ||
               lowercaseName.contains("截屏") ||
               lowercaseName.contains("capture")
    }
    
    /**
     * 检查是否为录屏文件
     */
    private fun isScreenRecordingFile(fileName: String): Boolean {
        val lowercaseName = fileName.lowercase()
        return lowercaseName.contains("录屏") ||
               lowercaseName.contains("屏幕录制") ||
               lowercaseName.contains("screenrecording") ||
               lowercaseName.contains("screenrecord") ||
               lowercaseName.contains("screen recording") ||
               lowercaseName.contains("screen record") ||
               lowercaseName.contains("screen-recording") ||
               lowercaseName.contains("screen-record") ||
               lowercaseName.contains("recording") && lowercaseName.contains("screen") ||
               lowercaseName.contains("record") && lowercaseName.contains("screen") ||
               lowercaseName.contains("screen_video") ||
               lowercaseName.contains("screen video")
    }
    
    /**
     * 根据多个相册ID获取合并后的图片（去重）
     */
    fun getImagesByAlbumIds(albumIds: List<String>, sortConfig: SortConfig): List<ImageItem> {
        val allMediaItems = allImages + allVideos + allPrivateImages

        val result = mutableListOf<ImageItem>()
        val seenUris = mutableSetOf<String>()

        for (albumId in albumIds) {
            val items = getImagesByAlbumId(albumId, SortConfig())
            for (item in items) {
                if (seenUris.add(item.uri.toString())) {
                    result.add(item)
                }
            }
        }

        return MediaManager.sortImages(result, sortConfig)
    }

    /**
     * 根据相册ID获取相册中的图片
     */
    fun getImagesByAlbumId(albumId: String, sortConfig: SortConfig): List<ImageItem> {
        val allMediaItems = allImages + allVideos
        
        val filteredImages = when (albumId) {
            "all" -> allMediaItems + allPrivateImages
            "video" -> allVideos + allPrivateImages.filter { it.isVideo }
            "screenshots" -> {
                val normal = allMediaItems.filter { item ->
                    !item.isVideo && isScreenshotFolder(item.albumId ?: "")
                }
                val private = allPrivateImages.filter { item ->
                    !item.isVideo && isScreenshotFolder(item.albumId ?: "")
                }
                normal + private
            }
            "screen_recordings" -> {
                val normal = allMediaItems.filter { item ->
                    item.isVideo && (isScreenRecordingFolder(item.albumId ?: "") || isScreenRecordingFile(item.name ?: ""))
                }
                val private = allPrivateImages.filter { item ->
                    item.isVideo && (isScreenRecordingFolder(item.albumId ?: "") || isScreenRecordingFile(item.name ?: ""))
                }
                normal + private
            }
            else -> {
                // 先查常规相册，再查私密相册
                val normalImages = allMediaItems.filter { it.albumId == albumId }
                val privateImages = allPrivateImages.filter { it.albumId == albumId }
                normalImages + privateImages
            }
        }
        
        // 应用排序
        return MediaManager.sortImages(filteredImages, sortConfig)
    }

    /**
     * 加载私密相册内容（File API 绕过 MediaStore）
     * 私密文件夹被重命名为 .xxx，MediaStore 不索引，需要直接扫目录
     */
    fun loadPrivateContent(context: Context, privateAlbumIds: List<String>) {
        // ── 缓存命中：ID 相同且未被标记脏 → 跳过扫描 ──
        val idsSet = privateAlbumIds.toSet()
        if (!privateContentDirty && idsSet == lastLoadedPrivateIds) return
        if (privateAlbumIds.isEmpty()) {
            lastLoadedPrivateIds = emptySet()
            allPrivateImages = emptyList()
            privateAlbums = emptyList()
            privateContentDirty = false
            return
        }

        lastLoadedPrivateIds = idsSet
        privateContentDirty = false

        val privateImages = mutableListOf<ImageItem>()
        val albumList = mutableListOf<Album>()

        for (albumId in privateAlbumIds) {
            // 获取带 . 前缀的私密文件夹路径
            val paths = com.example.yumoflatimagemanager.media.AlbumPathManager.getAllAlbumRealPaths(context, ".$albumId")
            if (paths.isEmpty()) continue

            val folderPath = paths.first()
            val folderFile = java.io.File(folderPath)
            if (!folderFile.exists() || !folderFile.isDirectory) continue

            // 扫描该目录下的所有媒体文件
            val images = MediaManager.loadImagesFromPrivateFolder(context, folderPath, albumId)
            privateImages.addAll(images)

            // 读取该相册自己的排序配置
            val albumSortConfig = com.example.yumoflatimagemanager.data.ConfigManager.readAlbumConfig()
                .sortConfigs[albumId] ?: com.example.yumoflatimagemanager.data.SortConfig()

            // 使用 MediaCoverHelper 按排序获取封面
            val (coverUri, _) = com.example.yumoflatimagemanager.media.MediaCoverHelper.getBestCoverFromMediaList(
                context, images, albumSortConfig
            )

            albumList.add(
                com.example.yumoflatimagemanager.data.Album(
                    id = albumId,
                    name = albumId,  // 显示时由 UI 去除 . 前缀
                    coverImage = com.example.yumoflatimagemanager.R.drawable.ic_launcher_foreground,
                    coverUri = coverUri,
                    count = images.size,
                    type = com.example.yumoflatimagemanager.data.AlbumType.CUSTOM,
                    sortConfig = albumSortConfig,
                    isPrivate = true
                )
            )
        }

        allPrivateImages = privateImages
        privateAlbums = albumList
    }

    /**
     * 刷新系统相册计数和封面，包含私密相册中的项目
     * 在 loadPrivateContent 之后调用，确保计数准确
     */
    fun refreshSystemAlbumCounts() {
        if (allPrivateImages.isEmpty()) return
        val privateVideos = allPrivateImages.filter { it.isVideo }
        val privateScreenshots = allPrivateImages.filter {
            !it.isVideo && isScreenshotFolder(it.albumId ?: "")
        }
        val privateRecordings = allPrivateImages.filter {
            it.isVideo && (isScreenRecordingFolder(it.albumId ?: "") || isScreenRecordingFile(it.name ?: ""))
        }
        albums = albums.map { album ->
            when (album.id) {
                "all" -> {
                    val combined = allImages + allVideos + allPrivateImages
                    val (coverUri, _) = MediaCoverHelper.getBestCoverFromMediaList(context, combined, com.example.yumoflatimagemanager.data.SortConfig())
                    album.copy(count = combined.size, coverUri = coverUri)
                }
                "video" -> {
                    val combined = allVideos + privateVideos
                    val (coverUri, _) = MediaCoverHelper.getBestCoverFromMediaList(context, combined, com.example.yumoflatimagemanager.data.SortConfig())
                    album.copy(count = combined.size, coverUri = coverUri)
                }
                "screenshots" -> {
                    val normalCount = album.count
                    album.copy(count = normalCount + privateScreenshots.size)
                }
                "screen_recordings" -> {
                    val normalCount = album.count
                    album.copy(count = normalCount + privateRecordings.size)
                }
                else -> album
            }
        }
    }

    /**
     * 媒体内容变化回调
     */
    private fun onMediaContentChanged() {
        // 开关安全模式期间挂起重载，避免大量改名操作触发反复刷新
        if (suspendReload) return
        // 清空"全部"相册封面缓存，确保下次显示时刷新
        SimplifiedImageLoaderHelper.invalidateAllAlbumCoverCache()
        // 使用防抖机制避免频繁刷新
        debounceMediaUpdate()
    }
    
    /**
     * 检查是否为相机相册
     */
    private fun isCameraAlbum(folderName: String): Boolean {
        return folderName.lowercase().contains("camera") || 
               folderName.lowercase().contains("相机")
    }
    
    /**
     * 释放资源
     */
    fun release() {
        // 注销媒体内容观察者
        context.contentResolver.unregisterContentObserver(mediaContentObserver)
        
        // 取消所有协程
        coroutineScope.cancel()
        
        // 移除所有待处理的回调
        debounceHandler.removeCallbacksAndMessages(null)
    }
    
    /**
     * 媒体变化监听器接口
     */
    interface MediaChangeListener {
        fun onMediaChanged()
    }
}