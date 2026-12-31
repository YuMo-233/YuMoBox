package com.example.yumoflatimagemanager.media

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.NewImagePosition
import com.example.yumoflatimagemanager.data.RandomConfig
import com.example.yumoflatimagemanager.data.RandomMode
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.SortDirection
import com.example.yumoflatimagemanager.data.SortType
import com.example.yumoflatimagemanager.R
import com.example.yumoflatimagemanager.secure.DirectMedia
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
            MediaStore.Images.Media.SIZE,
            MediaStore.MediaColumns.DATA
        ) + AlbumPathManager.locationColumns()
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
                val directories = AlbumPathManager.MediaDirectories(context, cursor)
                val dateAddedColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
                val dateModifiedColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)
                val dateTakenColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
                val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)

                while (cursor.moveToNext()) {
                    // 铁律：单条坏数据绝不中断整批加载（曾因一条"无归属记录"导致 1448 张图只加载出 122 张）
                    try {
                        val id = cursor.getLong(idColumn)
                        val name = cursor.getString(nameColumn)
                        val albumId = directories.publicAlbumId() ?: continue

                        val dateAdded = cursor.getLong(dateAddedColumn) * 1000L // 转换为毫秒
                        val dateModified = cursor.getLong(dateModifiedColumn) * 1000L // 转换为毫秒
                        val dateTaken = cursor.getLong(dateTakenColumn)
                        val size = cursor.getLong(sizeColumn)
                        val uri = Uri.withAppendedPath(
                            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                            id.toString()
                        )

                        images.add(
                            ImageItem(
                                id = id.toString(),
                                uri = uri,
                                isVideo = false,
                                albumId = albumId,
                                name = name,
                                captureTime = if (dateTaken > 0) dateTaken else dateAdded, // 优先使用拍摄时间
                                modifyTime = dateModified,
                                createTime = dateAdded,
                                size = size
                            )
                        )
                    } catch (e: Exception) {
                        android.util.Log.w("MediaManager", "跳过异常图片记录：${e.message}")
                    }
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
            MediaStore.Video.Media.SIZE,              // 文件大小
            // 时长：顺手填进 VideoDurationIndex。用同一次游标多读一列，**
            // 不额外多一次查询**——时长的其它来源（抽帧）要等解码器，首帧必是 0:00。
            MediaStore.Video.Media.DURATION,
            MediaStore.MediaColumns.DATA
        ) + AlbumPathManager.locationColumns()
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
                val directories = AlbumPathManager.MediaDirectories(context, cursor)
                val dateAddedColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
                val dateModifiedColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
                val dateTakenColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_TAKEN)
                val sizeColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
                val durationColumn = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)

                while (cursor.moveToNext()) {
                    // 铁律：单条坏数据绝不中断整批加载（与图片加载器同规）
                    try {
                        val id = cursor.getLong(idColumn)
                        val name = cursor.getString(nameColumn)
                        val albumId = directories.publicAlbumId() ?: continue

                        val dateAdded = cursor.getLong(dateAddedColumn) * 1000L // 转换为毫秒
                        val dateModified = cursor.getLong(dateModifiedColumn) * 1000L // 转换为毫秒
                        val dateTaken = cursor.getLong(dateTakenColumn)
                        val size = cursor.getLong(sizeColumn)
                        val uri = Uri.withAppendedPath(
                            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                            id.toString()
                        )
                        // 顺手把时长写进索引：扫描是全量的，一次填满；格子挂载即命中，
                        // 首帧就显示真实时长（不依赖抽帧何时完成）。
                        val durationMs = cursor.getLong(durationColumn)
                        if (durationMs > 0L) VideoDurationIndex.put(uri, durationMs)

                        videos.add(
                            ImageItem(
                                id = id.toString(),
                                uri = uri,
                                isVideo = true,
                                albumId = albumId,
                                name = name,
                                captureTime = if (dateTaken > 0) dateTaken else dateAdded, // 优先使用拍摄时间
                                modifyTime = dateModified,
                                createTime = dateAdded,
                                size = size
                            )
                        )
                    } catch (e: Exception) {
                        android.util.Log.w("MediaManager", "跳过异常视频记录：${e.message}")
                    }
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
    
    fun scanMediaFolders(context: Context, allImages: List<ImageItem>): List<Album> =
        LocalAlbumKey.withLocations(scanMediaFolders(context, allImages.groupBy { it.albumId }))

    /** 直接复用网格按目录分组的成员，避免为相册列表重复构建全库索引。 */
    internal fun scanMediaFolders(context: Context, folderMap: Map<String, List<ImageItem>>): List<Album> {
        val albums = mutableListOf<Album>()
        val sortConfigs = ConfigManager.readAlbumConfig().sortConfigs
        val uniqueIds = LocalAlbumKey.uniqueLegacyIds(folderMap.keys)
        for ((folderPath, images) in folderMap) {
            val folderName = LocalAlbumKey.displayName(folderPath)
            val savedSortConfig = sortConfigs[folderPath]
                ?: sortConfigs[folderName]?.takeIf { uniqueIds[folderName] == folderPath }
                ?: com.example.yumoflatimagemanager.data.defaultSortConfigFor(folderName)
            val cover = CoverPicker.pickFirstItem(images, savedSortConfig)
            val displayName = when {
                isCameraFolder(folderName) -> "相机"
                AlbumProjection.isScreenshotFolder(folderName) -> "截图"
                AlbumProjection.isScreenRecordingFolder(folderName) -> "录屏"
                else -> null
            }
            val albumType = if (displayName != null) AlbumType.MAIN else AlbumType.CUSTOM
            
            // 检查该相册是否为私密相册
            val isPrivate = SecureModeManager.isAlbumPrivate(context, folderPath)
            
            albums.add(
                Album(
                    id = folderPath,
                    name = LocalAlbumKey.title(context, folderPath, displayName ?: folderName),
                    coverImage = R.drawable.ic_launcher_foreground,
                    coverUri = cover?.uri,
                    coverItem = cover?.takeIf { it.isVideo },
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
                AlbumType.CLOUD -> 3 // 纯云相册排最后
            }
        })
    }
    
    /**
     * 根据排序配置对图片列表进行排序
     */
    fun sortImages(images: List<ImageItem>, sortConfig: SortConfig): List<ImageItem> {
        // 设置页「随机排序」总开关关闭时，历史已设为随机的相册退回普通排序，不再打乱（Item 349 方案 B）
        val randomSortEnabled = ConfigManager.readAlbumConfig().randomConfig?.enabled != false
        if (sortConfig.type == SortType.RANDOM && randomSortEnabled) {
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
            // 并列（尤其同秒/同毫秒）时用文件名自然序做**稳定次级键**，永不反转：
            // 云端 createdDateTime 与 EXIF 都是秒精度，同秒多图必然并列；若靠输入顺序，
            // 下载回本地后 MediaStore 顺序可能变、导致排序与接入前不一致（见 ADR 0031）。
            // 两侧（云图列表与本地列表）走同一比较器 → 规则一致 → 下载前后顺序相同。
            if (comparison != 0) {
                if (sortConfig.direction == SortDirection.DESCENDING) -comparison else comparison
            } else {
                naturalCompare(image1.name ?: "", image2.name ?: "")
            }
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
    private fun isCameraFolder(folderName: String): Boolean =
        folderName.contains("camera", ignoreCase = true) || folderName.contains("相机")
    
    /**
     * 从私密文件夹加载图片（绕过 MediaStore，直接使用 File API）
     * 私密文件夹已被重命名为 .xxx，MediaStore 不会索引，需要手动扫描
     * 优先使用 .metadata_cache 中的原始 MediaStore 时间戳，fallback 到 file.lastModified()
     */
    fun loadImagesFromPrivateFolder(context: Context, folderPath: String, albumId: String): List<ImageItem> {
        val images = mutableListOf<ImageItem>()
        try {
            val folder = File(folderPath)
            if (!folder.exists() || !folder.isDirectory) return images

            // ★ 加载时间戳缓存
            val timestampCache = com.example.yumoflatimagemanager.secure.SecureModeManager.loadAlbumTimestampsCache(folderPath)

            val files = folder.listFiles() ?: return images
            files.forEach { file ->
                if (!DirectMedia.isMediaName(file)) return@forEach
                val isVideo = DirectMedia.isVideo(file)
                // 一次读取文件类型、大小、修改时间。目录中正在移动的单个文件失效时继续扫其余文件。
                val attrs = try {
                    java.nio.file.Files.readAttributes(file.toPath(), java.nio.file.attribute.BasicFileAttributes::class.java,
                        java.nio.file.LinkOption.NOFOLLOW_LINKS)
                } catch (_: java.io.IOException) {
                    return@forEach
                } catch (_: SecurityException) {
                    return@forEach
                }
                if (!attrs.isRegularFile) return@forEach
                val uri = Uri.fromFile(file)
                val lastMod = attrs.lastModifiedTime().toMillis()

                // ★ 从缓存获取原始时间戳，缺失则用 lastModified()
                val cached = timestampCache[file.name]
                val captureTime = cached?.first ?: lastMod
                val modifyTime = cached?.second ?: lastMod
                val createTime = cached?.third ?: lastMod

                images.add(
                    ImageItem(
                        id = "private_${albumId}_${java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(file.name.toByteArray())}",
                        uri = uri,
                        isVideo = isVideo,
                        albumId = albumId,
                        name = file.name,
                        captureTime = captureTime,
                        modifyTime = modifyTime,
                        createTime = createTime,
                        size = attrs.size()
                    )
                )
            }
        } catch (e: Exception) {
            android.util.Log.e("MediaManager", "扫描私密文件夹失败: ${e.message}")
        }
        return images
    }

}
