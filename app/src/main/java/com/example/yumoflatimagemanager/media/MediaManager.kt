package com.example.yumoflatimagemanager.media

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.NewImagePosition
import com.example.yumoflatimagemanager.data.RandomConfig
import com.example.yumoflatimagemanager.data.RandomMode
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.SortDirection
import com.example.yumoflatimagemanager.data.SortType
import com.example.yumoflatimagemanager.R
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.utils.naturalCompare
import java.io.File

/**
 * 媒体管理器，负责加载和管理设备上的媒体文件
 */
object MediaManager {
    
    /**
     * 从设备加载所有图片
     */
    fun loadImagesFromDevice(context: Context): List<ImageItem> {
        val images = mutableListOf<ImageItem>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Images.Media.BUCKET_ID,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.DATE_ADDED,        // 创建时间
            MediaStore.Images.Media.DATE_MODIFIED,     // 修改时间
            MediaStore.Images.Media.DATE_TAKEN,        // 拍摄时间
            MediaStore.Images.Media.SIZE               // 文件大小
        )
        val selection = null
        val selectionArgs = null
        val sortOrder = "${MediaStore.Images.Media.DATE_ADDED} DESC"

        try {
            android.util.Log.d("MediaManager", "开始加载图片，查询MediaStore...")
            context.contentResolver.query(
                MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                android.util.Log.d("MediaManager", "查询结果：${cursor.count}张图片")
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
                val bucketIdColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_ID)
                val bucketDisplayNameColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val dateAddedColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                val dateModifiedColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
                val dateTakenColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
                val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    val name = cursor.getString(nameColumn)
                    val bucketId = cursor.getString(bucketIdColumn)
                    val bucketDisplayName = cursor.getString(bucketDisplayNameColumn)
                    val dateAdded = cursor.getLong(dateAddedColumn) * 1000L // 转换为毫秒
                    val dateModified = cursor.getLong(dateModifiedColumn) * 1000L // 转换为毫秒
                    val dateTaken = cursor.getLong(dateTakenColumn)
                    val size = cursor.getLong(sizeColumn)
                    val uri = Uri.withAppendedPath(
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                        id.toString()
                    )

                    // 使用BUCKET_DISPLAY_NAME作为albumId，这样我们就能获取实际的文件夹名称
                    images.add(
                        ImageItem(
                            id = id.toString(),
                            uri = uri,
                            isVideo = false,
                            albumId = bucketDisplayName,
                            name = name,
                            captureTime = if (dateTaken > 0) dateTaken else dateAdded, // 优先使用拍摄时间
                            modifyTime = dateModified,
                            createTime = dateAdded,
                            size = size
                        )
                    )
                }
            }
        } catch (e: SecurityException) {
            // Android 13+ 权限问题
            android.util.Log.e("MediaManager", "权限错误，无法访问图片: ${e.message}")
            android.util.Log.e("MediaManager", "请确保已授予READ_MEDIA_IMAGES权限（Android 13+）或READ_EXTERNAL_STORAGE权限")
            e.printStackTrace()
        } catch (e: IllegalArgumentException) {
            // 无效的查询参数
            android.util.Log.e("MediaManager", "查询参数错误: ${e.message}")
            e.printStackTrace()
        } catch (e: Exception) {
            android.util.Log.e("MediaManager", "加载图片失败: ${e.message}")
            e.printStackTrace()
        }
        android.util.Log.d("MediaManager", "图片加载完成，共${images.size}张")
        return images
    }
    
    /**
     * 从设备加载所有视频
     */
    fun loadVideosFromDevice(context: Context): List<ImageItem> {
        val videos = mutableListOf<ImageItem>()
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.DATE_ADDED,        // 创建时间
            MediaStore.Video.Media.DATE_MODIFIED,     // 修改时间
            MediaStore.Video.Media.DATE_TAKEN,        // 拍摄时间
            MediaStore.Video.Media.SIZE               // 文件大小
        )
        val selection = null
        val selectionArgs = null
        val sortOrder = "${MediaStore.Video.Media.DATE_ADDED} DESC"

        try {
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder
            )?.use { cursor ->
                val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
                val nameColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
                val mimeTypeColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
                val bucketDisplayNameColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
                val dateAddedColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val dateModifiedColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
                val dateTakenColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_TAKEN)
                val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idColumn)
                    val name = cursor.getString(nameColumn)
                    val bucketDisplayName = cursor.getString(bucketDisplayNameColumn)
                    val dateAdded = cursor.getLong(dateAddedColumn) * 1000L // 转换为毫秒
                    val dateModified = cursor.getLong(dateModifiedColumn) * 1000L // 转换为毫秒
                    val dateTaken = cursor.getLong(dateTakenColumn)
                    val size = cursor.getLong(sizeColumn)
                    val uri = Uri.withAppendedPath(
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                        id.toString()
                    )

                    // 使用BUCKET_DISPLAY_NAME作为albumId，这样我们就能获取实际的文件夹名称
                    videos.add(
                        ImageItem(
                            id = id.toString(),
                            uri = uri,
                            isVideo = true,
                            albumId = bucketDisplayName,
                            name = name,
                            captureTime = if (dateTaken > 0) dateTaken else dateAdded, // 优先使用拍摄时间
                            modifyTime = dateModified,
                            createTime = dateAdded,
                            size = size
                        )
                    )
                }
            }
        } catch (e: SecurityException) {
            // Android 13+ 权限问题
            android.util.Log.e("MediaManager", "权限错误，无法访问视频: ${e.message}")
            android.util.Log.e("MediaManager", "请确保已授予READ_MEDIA_VIDEO权限（Android 13+）或READ_EXTERNAL_STORAGE权限")
            e.printStackTrace()
        } catch (e: IllegalArgumentException) {
            // 无效的查询参数
            android.util.Log.e("MediaManager", "查询参数错误: ${e.message}")
            e.printStackTrace()
        } catch (e: Exception) {
            android.util.Log.e("MediaManager", "加载视频失败: ${e.message}")
            e.printStackTrace()
        }
        return videos
    }
    
    /**
     * 从设备扫描所有包含图片的文件夹并创建相册
     */
    fun scanMediaFolders(context: Context, allImages: List<ImageItem>): List<Album> {
        val folderMap = mutableMapOf<String, MutableList<ImageItem>>()
        val albums = mutableListOf<Album>()
        
        // 按文件夹分组图片 - 使用更高效的分组方式
        for (image in allImages) {
            folderMap.getOrPut(image.albumId) { mutableListOf() }.add(image)
        }
        
        // 为每个文件夹创建相册
        for ((folderPath, images) in folderMap) {
            // 提取文件夹名称（处理各种路径格式，包括中文路径）
            val folderName = extractFolderName(folderPath)

            // 读取该相册已保存的排序配置，用于封面选取
            val savedSortConfig = com.example.yumoflatimagemanager.data.ConfigManager.readAlbumConfig().sortConfigs[folderPath]
                ?: SortConfig()
            // 使用 MediaCoverHelper 获取最佳封面（按排序取第一张图）
            val (coverUri, coverBitmap) = MediaCoverHelper.getBestCoverFromMediaList(context, images, savedSortConfig)
            
            // 检查是否为特殊文件夹（相机、截图、录屏等）
            val albumType = when {
                isCameraFolder(folderName, folderPath) -> AlbumType.MAIN
                isScreenshotFolder(folderName, folderPath) -> AlbumType.MAIN
                isScreenRecordingFolder(folderName, folderPath) -> AlbumType.MAIN
                else -> AlbumType.CUSTOM
            }
            
            // 为特殊相册使用更明确的名称
            val displayName = when {
                albumType == AlbumType.MAIN && isCameraFolder(folderName, folderPath) -> "相机"
                albumType == AlbumType.MAIN && isScreenshotFolder(folderName, folderPath) -> "截图"
                albumType == AlbumType.MAIN && isScreenRecordingFolder(folderName, folderPath) -> "录屏"
                else -> folderName
            }
            
            // 检查该相册是否为私密相册
            val isPrivate = SecureModeManager.isAlbumPrivate(context, folderPath)
            
            // 如果有视频封面 Bitmap，需要将其转换为 URI 以便后续使用
            // 这里我们仍然使用 coverUri，因为 coverBitmap 主要用于直接显示
            albums.add(
                Album(
                    id = folderPath,
                    name = displayName,
                    coverImage = R.drawable.ic_launcher_foreground,
                    coverUri = coverUri,
                    count = images.size,
                    type = albumType,
                    sortConfig = savedSortConfig, // 使用已保存排序配置，与封面一致
                    isPrivate = isPrivate // 设置相册的私密状态
                )
            )
        }
        
        // 优化相册排序：主要相册优先显示，然后是自定义相册
        return albums.sortedWith(compareBy {
            when (it.type) {
                AlbumType.MAIN -> 0
                AlbumType.GROUPED -> 0
                AlbumType.SYSTEM -> 1
                AlbumType.CUSTOM -> 2
            }
        })
    }
    
    /**
     * 根据排序配置对图片列表进行排序
     */
    fun sortImages(images: List<ImageItem>, sortConfig: SortConfig): List<ImageItem> {
        if (sortConfig.type == SortType.RANDOM) {
            val randomConfig = sortConfig.randomConfig ?: RandomConfig()
            return when (randomConfig.mode) {
                RandomMode.FULL_RANDOM -> shuffleFullRandom(images, randomConfig)
                RandomMode.RELEVANCE_RANDOM -> {
                    // 先按时间窗口分组聚簇，簇间随机打乱
                    shuffleRelevanceRandomFallback(images, randomConfig)
                }
            }
        }

        return images.sortedWith(Comparator<ImageItem> { image1, image2 ->
            val comparison = when (sortConfig.type) {
                SortType.CAPTURE_TIME -> image1.captureTime.compareTo(image2.captureTime)
                SortType.MODIFY_TIME -> image1.modifyTime.compareTo(image2.modifyTime)
                SortType.CREATE_TIME -> image1.createTime.compareTo(image2.createTime)
                SortType.NAME -> {
                    val name1 = image1.name ?: ""
                    val name2 = image2.name ?: ""
                    naturalCompare(name1, name2)
                }
                SortType.SIZE -> image1.size.compareTo(image2.size)
                SortType.IMAGE_COUNT -> 0
                SortType.RANDOM -> 0
            }
            if (sortConfig.direction == SortDirection.DESCENDING) -comparison else comparison
        })
    }

    /**
     * 获取当天日期种子（基于日期字符串的哈希值）
     */
    private fun getDailySeed(): Long {
        val dateStr = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
            .format(java.util.Date())
        return dateStr.hashCode().toLong()
    }

    /**
     * 获取手动刷新种子
     */
    private fun getManualRefreshSeed(): Long {
        return (getDailySeed() + 1) // 手动刷新用不同种子
    }

    private var useManualSeed = false
    private var manualSeed: Long = 0

    fun triggerManualRefresh() {
        manualSeed = System.currentTimeMillis()
        useManualSeed = true
    }

    fun resetToDailySeed() {
        useManualSeed = false
    }

    /**
     * 完全随机：Fisher-Yates 洗牌
     */
    private fun shuffleFullRandom(images: List<ImageItem>, config: RandomConfig): List<ImageItem> {
        val seed = if (useManualSeed) manualSeed else getDailySeed()
        val rng = java.util.Random(seed)

        // 先按 URI 排序，确保相同图片集输入顺序一致，不受集合来源影响
        val sortedImages = images.sortedBy { it.uri.toString() }

        // 检测新图片（根据已有缓存判断）
        val knowIds = imagesKnownIdsCache
        val newImages: MutableList<ImageItem>
        val oldImages: MutableList<ImageItem>

        if (knowIds.isEmpty()) {
            newImages = mutableListOf()
            oldImages = sortedImages.toMutableList()
        } else {
            newImages = sortedImages.filter { it.id.toString() !in knowIds }.toMutableList()
            oldImages = sortedImages.filter { it.id.toString() in knowIds }.toMutableList()
        }

        // 旧图 Fisher-Yates 洗牌
        for (i in oldImages.indices.reversed()) {
            val j = rng.nextInt(i + 1)
            val temp = oldImages[i]
            oldImages[i] = oldImages[j]
            oldImages[j] = temp
        }

        // 更新已缓存ID集
        imagesKnownIdsCache = images.map { it.id.toString() }.toSet()

        return when (config.newImagePosition) {
            NewImagePosition.TOP -> newImages + oldImages
            NewImagePosition.BOTTOM -> oldImages + newImages
        }
    }

    /**
     * 相关性随机回退方案（无 dHash 时，仅基于时间窗口分组）
     * dHash 聚类由 ViewModel 异步计算后调用 applyDHashClustering()
     */
    private fun shuffleRelevanceRandomFallback(images: List<ImageItem>, config: RandomConfig): List<ImageItem> {
        val seed = if (useManualSeed) manualSeed else getDailySeed()
        val windowMs = config.timeWindowHours.toLong() * 60 * 60 * 1000

        // 先按时间排序
        val sortedByTime = images.sortedBy { it.captureTime }

        // 时间窗口分组
        val clusters = mutableListOf<MutableList<ImageItem>>()
        for (img in sortedByTime) {
            if (clusters.isEmpty() || img.captureTime - clusters.last().last().captureTime > windowMs) {
                clusters.add(mutableListOf(img))
            } else {
                clusters.last().add(img)
            }
        }

        // 检测新图片
        val knowIds = imagesKnownIdsCache
        val newClusters = mutableListOf<MutableList<ImageItem>>()
        val oldClusters = mutableListOf<MutableList<ImageItem>>()

        for (cluster in clusters) {
            if (knowIds.isNotEmpty() && cluster.all { it.id.toString() !in knowIds }) {
                newClusters.add(cluster)
            } else {
                oldClusters.add(cluster)
            }
        }

        // 更新缓存
        imagesKnownIdsCache = images.map { it.id.toString() }.toSet()

        // 簇间随机打乱
        val rng = java.util.Random(seed)
        for (i in oldClusters.indices.reversed()) {
            val j = rng.nextInt(i + 1)
            val temp = oldClusters[i]
            oldClusters[i] = oldClusters[j]
            oldClusters[j] = temp
        }

        val allClusters = when (config.newImagePosition) {
            NewImagePosition.TOP -> newClusters + oldClusters
            NewImagePosition.BOTTOM -> oldClusters + newClusters
        }

        // 簇内保持原始时间顺序（连环画连贯）
        return allClusters.flatten()
    }

    /**
     * 缓存已排序图片的 ID 集合（用于新图检测）
     */
    private var imagesKnownIdsCache: Set<String> = emptySet()

    /**
     * 设置已知图片 ID 缓存（外部注入）
     */
    fun setImagesKnownIdsCache(ids: Set<String>) {
        imagesKnownIdsCache = ids
    }

    private const val TAG = "MediaManager"
    
    /**
     * 提取文件夹名称，处理各种路径格式，确保中文路径正确显示
     */
    private fun extractFolderName(path: String): String {
        try {
            // 处理不同的路径分隔符
            val pathParts = path.split('/', '\\')
            return pathParts.lastOrNull { it.isNotEmpty() } ?: path
        } catch (e: Exception) {
            // 处理可能的编码异常，确保返回有意义的名称
            return path.takeLast(30) // 至少返回路径的最后30个字符
        }
    }
    
    /**
     * 检查是否为相机文件夹，适配不同机型的相机路径
     */
    private fun isCameraFolder(folderName: String, folderPath: String): Boolean {
        val lowercaseName = folderName.lowercase()
        val lowercasePath = folderPath.lowercase()
        
        // 常见相机文件夹模式
        return lowercaseName.contains("camera") || 
               lowercaseName.contains("相机") ||
               lowercasePath.contains("dcim/camera") ||
               lowercasePath.contains("dcim\\camera") ||
               lowercasePath.contains("camera") && lowercasePath.contains("dcim") ||
               lowercasePath.contains("照相机")
    }
    
    /**
     * 检查是否为截图文件夹，适配不同机型的截图路径
     */
    private fun isScreenshotFolder(folderName: String, folderPath: String): Boolean {
        val lowercaseName = folderName.lowercase()
        val lowercasePath = folderPath.lowercase()
        
        // 常见截图文件夹模式
        return lowercaseName.contains("截图") ||
               lowercaseName.contains("screenshot") ||
               lowercasePath.contains("screenshot") ||
               lowercasePath.contains("screen_shot") ||
               lowercasePath.contains("screen-shot") ||
               lowercasePath.contains("screenshots") ||
               lowercasePath.contains("截屏") ||
               lowercasePath.contains("capture")
    }
    
    /**
     * 检查是否为录屏文件夹，适配不同机型的录屏路径
     */
    private fun isScreenRecordingFolder(folderName: String, folderPath: String): Boolean {
        val lowercaseName = folderName.lowercase()
        val lowercasePath = folderPath.lowercase()
        
        // 常见录屏文件夹模式
        return lowercaseName.contains("录屏") ||
               lowercaseName.contains("屏幕录制") ||
               lowercaseName.contains("screenrecording") ||
               lowercaseName.contains("screenrecord") ||
               lowercaseName.contains("screen recording") ||
               lowercaseName.contains("screen record") ||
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
     * 从私密文件夹加载图片（绕过 MediaStore，直接使用 File API）
     * 私密文件夹已被重命名为 .xxx，MediaStore 不会索引，需要手动扫描
     */
    fun loadImagesFromPrivateFolder(context: Context, folderPath: String, albumId: String): List<ImageItem> {
        val images = mutableListOf<ImageItem>()
        try {
            val folder = File(folderPath)
            if (!folder.exists() || !folder.isDirectory) return images

            val files = folder.listFiles() ?: return images
            val mediaExtensions = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "mp4", "3gp", "webm", "mkv")

            // 用非点号路径批量查 MediaStore，拿原始时间戳
            val mediaStoreTimestamps = queryMediaStoreViaNonDotPaths(context, files)

            files.forEach { file ->
                if (file.isDirectory) return@forEach
                val ext = file.extension.lowercase()
                if (ext !in mediaExtensions) return@forEach

                val isVideo = ext in setOf("mp4", "3gp", "webm", "mkv")
                val uri = Uri.fromFile(file)
                val msTs = mediaStoreTimestamps[file.absolutePath]

                val modifyTime = msTs?.modifyTime ?: file.lastModified()

                val captureTime = if (msTs?.captureTime != null && msTs.captureTime > 0) {
                    msTs.captureTime
                } else if (!isVideo) {
                    readExifCaptureTime(file) ?: modifyTime
                } else {
                    modifyTime
                }

                val createTime = if (msTs?.createTime != null && msTs.createTime > 0) {
                    msTs.createTime
                } else {
                    try {
                        val rawAttr = java.nio.file.Files.getAttribute(file.toPath(), "creationTime")
                        val ft = rawAttr as? java.nio.file.attribute.FileTime
                        if (ft != null) ft.toMillis() else modifyTime
                    } catch (_: Exception) {
                        modifyTime
                    }
                }

                images.add(
                    ImageItem(
                        id = "private_${file.absoluteFile.hashCode()}",
                        uri = uri,
                        isVideo = isVideo,
                        albumId = albumId,
                        name = file.name,
                        captureTime = captureTime,
                        modifyTime = modifyTime,
                        createTime = createTime,
                        size = file.length()
                    )
                )
            }
        } catch (e: Exception) {
            android.util.Log.e("MediaManager", "扫描私密文件夹失败: ${e.message}")
        }
        return images
    }

    /**
     * 用非点号路径批量查 MediaStore（文件夹重命名后 MediaStore 存的是旧路径）
     * 返回 map: 当前文件绝对路径 -> MediaStoreTimestamps
     */
    private fun queryMediaStoreViaNonDotPaths(
        context: Context, files: Array<File>
    ): Map<String, MediaStoreTimestamps> {
        val result = mutableMapOf<String, MediaStoreTimestamps>()
        // 对每个文件构建「非点号路径」
        val nonDotToActual = mutableMapOf<String, String>() // 非点号路径 -> 实际路径
        files.forEach { file ->
            val parent = file.parentFile ?: return@forEach
            val nonDotPath = if (parent.name.startsWith(".")) {
                java.io.File(java.io.File(parent.parentFile, parent.name.substring(1)), file.name).absolutePath
            } else {
                file.absolutePath
            }
            nonDotToActual[nonDotPath] = file.absolutePath
        }
        if (nonDotToActual.isEmpty()) return result

        val paths = nonDotToActual.keys.toList()
        val chunkSize = 200 // SQLite 参数上限约 999，分批查询
        try {
            paths.chunked(chunkSize).forEach { chunk ->
                val placeholders = chunk.joinToString(",") { "?" }
                // 查图片表
                val imgProjection = arrayOf(
                    MediaStore.Images.Media.DATA,
                    MediaStore.Images.Media.DATE_TAKEN,
                    MediaStore.Images.Media.DATE_MODIFIED,
                    MediaStore.Images.Media.DATE_ADDED
                )
                context.contentResolver.query(
                    MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                    imgProjection,
                    "${MediaStore.Images.Media.DATA} IN ($placeholders)",
                    chunk.toTypedArray(),
                    null
                )?.use { cursor ->
                    val dataIdx = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATA)
                    val takenIdx = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
                    val modIdx = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
                    val addIdx = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                    while (cursor.moveToNext()) {
                        val nonDotPath = cursor.getString(dataIdx) ?: continue
                        val actualPath = nonDotToActual[nonDotPath] ?: continue
                        if (!result.containsKey(actualPath)) {
                            result[actualPath] = MediaStoreTimestamps(
                                captureTime = cursor.getLong(takenIdx),
                                modifyTime = cursor.getLong(modIdx) * 1000L,
                                createTime = cursor.getLong(addIdx) * 1000L
                            )
                        }
                    }
                }

                // 查视频表
                val vidProjection = arrayOf(
                    MediaStore.Video.Media.DATA,
                    MediaStore.Video.Media.DATE_TAKEN,
                    MediaStore.Video.Media.DATE_MODIFIED,
                    MediaStore.Video.Media.DATE_ADDED
                )
                context.contentResolver.query(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    vidProjection,
                    "${MediaStore.Video.Media.DATA} IN ($placeholders)",
                    chunk.toTypedArray(),
                    null
                )?.use { cursor ->
                    val dataIdx = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATA)
                    val takenIdx = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_TAKEN)
                    val modIdx = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
                    val addIdx = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                    while (cursor.moveToNext()) {
                        val nonDotPath = cursor.getString(dataIdx) ?: continue
                        val actualPath = nonDotToActual[nonDotPath] ?: continue
                        if (!result.containsKey(actualPath)) {
                            result[actualPath] = MediaStoreTimestamps(
                                captureTime = cursor.getLong(takenIdx),
                                modifyTime = cursor.getLong(modIdx) * 1000L,
                                createTime = cursor.getLong(addIdx) * 1000L
                            )
                        }
                    }
                }
            }
        } catch (e: Exception) {
            android.util.Log.w("MediaManager", "查询 MediaStore 时间戳失败", e)
        }
        return result
    }

    private data class MediaStoreTimestamps(
        val captureTime: Long,
        val modifyTime: Long,
        val createTime: Long
    )

    /** 从图片 EXIF 中读取 DateTimeOriginal（格式 yyyy:MM:dd HH:mm:ss），转毫秒 */
    private fun readExifCaptureTime(file: java.io.File): Long? {
        val ext = file.extension.lowercase()
        if (ext !in setOf("jpg", "jpeg", "png", "webp")) return null
        return try {
            val exif = androidx.exifinterface.media.ExifInterface(file.absolutePath)
            val dateStr = exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME_ORIGINAL)
                ?: exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME)
            if (dateStr.isNullOrBlank()) return null
            val sdf = java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.US)
            sdf.parse(dateStr)?.time
        } catch (_: Exception) {
            null
        }
    }
}