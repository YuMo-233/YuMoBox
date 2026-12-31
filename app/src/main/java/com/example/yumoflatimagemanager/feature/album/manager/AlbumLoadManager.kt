package com.example.yumoflatimagemanager.feature.album.manager

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.R
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.RandomConfig
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.defaultSortConfigFor
import com.example.yumoflatimagemanager.data.SortDirection
import com.example.yumoflatimagemanager.data.SortType
import com.example.yumoflatimagemanager.media.AlbumMembership
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.startup.StartupCacheManager
import com.example.yumoflatimagemanager.ui.AlbumManager
import com.example.yumoflatimagemanager.utils.naturalCompare
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 相册数据加载与缓存（自 MainViewModel 抽出，见 ADR 0022 ⑤2）。
 *
 * 职责：缓存快照回填、最新数据加载与排序、相册图片装载（普通/分类/标签相册分流）、启动缓存写回。
 * 与 ViewModel 的耦合通过构造回调收口：状态（mainAlbums/customAlbums/images）仍由 ViewModel 持有，
 * 本类只负责算出"应该是什么"，再交回去。
 *
 * 日志 tag 保持 "MainViewModel"，沿用既有排查习惯。
 */
class AlbumLoadManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val mediaContentManager: MediaContentManager,
    private val albumManager: AlbumManager,
    private val pendingOperationImageIdsProvider: () -> Set<String>,
    private val movingInPlaceImageIdsProvider: () -> Set<String>,
    private val previousImagesProvider: () -> List<ImageItem>,
    private val onMainAlbumsChanged: (List<Album>) -> Unit,
    private val onCustomAlbumsChanged: (List<Album>) -> Unit,
    private val onImagesChanged: (List<ImageItem>) -> Unit,
    private val onUpdateAllTagStatistics: () -> Unit,
    private val onUpdateGridColumnCount: (Album) -> Unit,
    private val onTriggerFilterUpdate: () -> Unit,
    private val onLoadTagAlbumImages: (Album) -> Unit
) {

    /**
     * 后台保存缓存 + 预热渲染
     */
    suspend fun saveCacheAndWarmup() {
        try {
            val allAlbums = mediaContentManager.albums + mediaContentManager.privateAlbums
            // 只存相册列表。原实现还顺带序列化全部图片与视频（上千条），但那份
            // images_cache.dat 全仓没有任何读取方——纯写不读，每次启动白付一次序列化。
            StartupCacheManager.saveAlbumsCache(allAlbums)
            onUpdateAllTagStatistics()
        } catch (e: Exception) {
            Log.e("MainViewModel", "保存缓存失败: ${e.message}")
        }
    }

    /**
     * 从缓存更新相册数据到UI
     */
    fun updateAlbumsFromCache(cachedAlbums: List<Album>) {
        // 主要相册包含 MAIN 和 GROUPED 类型（分类相册不应被过滤掉）
        val mainAlbumsList = cachedAlbums.filter {
            it.type == AlbumType.MAIN || it.type == AlbumType.GROUPED
        }
        val customAlbumsList = cachedAlbums.filter {
            it.type == AlbumType.CUSTOM || it.type == AlbumType.CLOUD
        }

        // 更新相册管理器中的数据
        albumManager.setAlbumsData(mainAlbumsList, customAlbumsList, cachedAlbums)

        // 更新可观察的状态变量，触发UI重新渲染
        onMainAlbumsChanged(mainAlbumsList)
        onCustomAlbumsChanged(customAlbumsList)

        Log.d("MainViewModel", "相册数据已更新到UI，共${cachedAlbums.size}个相册，主要相册${mainAlbumsList.size}个，自定义相册${customAlbumsList.size}个")
        Log.d("MainViewModel", "状态变量更新 - mainAlbums: ${mainAlbumsList.size}, customAlbums: ${customAlbumsList.size}")
    }

    /**
     * 异步加载最新数据（不更新UI，用于有缓存的情况）
     */
    suspend fun loadLatestDataAsyncWithoutUIUpdate() {
        try {
            // 在后台加载最新数据
            val allAlbums = mediaContentManager.albums + mediaContentManager.privateAlbums
            val allImages = mediaContentManager.allImages
            val allVideos = mediaContentManager.allVideos

            // 分离主要相册和自定义相册
            val mainAlbumsList = allAlbums.filter { it.type == AlbumType.MAIN }
            val customAlbumsList = allAlbums.filter {
                it.type == AlbumType.CUSTOM || it.type == AlbumType.CLOUD
            }

            // 主要相册应用主要相册排序配置
            val mainAlbumsSortConfig = ConfigManager.readAlbumConfig().mainAlbumsSortConfig
            val sortedMainAlbums = sortAlbums(mainAlbumsList, mainAlbumsSortConfig)

            // 自定义相册应用用户选择的排序配置
            val sortConfig = ConfigManager.readAlbumConfig().albumsSortConfig
            val sortedCustomAlbums = sortAlbums(customAlbumsList, sortConfig)

            // 合并排序后的相册列表
            val sortedAlbums = sortedMainAlbums + sortedCustomAlbums

            // 只更新内部数据，不更新UI状态
            albumManager.setAlbumsData(sortedMainAlbums, sortedCustomAlbums, sortedAlbums)

            // 保存到缓存
            StartupCacheManager.saveAlbumsCache(sortedAlbums)

            // 更新标签统计
            onUpdateAllTagStatistics()

            Log.d("MainViewModel", "最新数据加载完成（无UI更新）")

        } catch (e: Exception) {
            Log.e("MainViewModel", "加载最新数据失败: ${e.message}")
        }
    }

    /**
     * 异步加载最新数据
     */
    suspend fun loadLatestDataAsync() {
        try {
            // 在后台加载最新数据
            val allAlbums = mediaContentManager.albums + mediaContentManager.privateAlbums
            val allImages = mediaContentManager.allImages
            val allVideos = mediaContentManager.allVideos

            // 分离主要相册和自定义相册
            val mainAlbumsList = allAlbums.filter { it.type == AlbumType.MAIN }
            val customAlbumsList = allAlbums.filter {
                it.type == AlbumType.CUSTOM || it.type == AlbumType.CLOUD
            }

            // 主要相册应用主要相册排序配置
            val mainAlbumsSortConfig = ConfigManager.readAlbumConfig().mainAlbumsSortConfig
            val sortedMainAlbums = sortAlbums(mainAlbumsList, mainAlbumsSortConfig)

            // 自定义相册应用用户选择的排序配置
            val sortConfig = ConfigManager.readAlbumConfig().albumsSortConfig
            val sortedCustomAlbums = sortAlbums(customAlbumsList, sortConfig)

            // 合并排序后的相册列表
            val sortedAlbums = sortedMainAlbums + sortedCustomAlbums

            // 更新UI
            withContext(Dispatchers.Main) {
                updateAlbumsFromCache(sortedAlbums)
            }

            // 保存到缓存
            StartupCacheManager.saveAlbumsCache(sortedAlbums)

            // 更新标签统计
            onUpdateAllTagStatistics()

            Log.d("MainViewModel", "最新数据加载完成")

        } catch (e: Exception) {
            Log.e("MainViewModel", "加载最新数据失败: ${e.message}")
        }
    }

    /**
     * 对相册列表进行排序（实例入口，逻辑在 companion 的纯函数里，便于单测）
     */
    fun sortAlbums(albums: List<Album>, sortConfig: SortConfig): List<Album> =
        sortAlbumsPure(albums, sortConfig)

    /**
     * 加载相册数据。
     *
     * @param cloudAlbums 启动首帧专用：启动流程已把云缓存解析成 (云相册, 云图映射) 备着，
     * 这里在写 UI 之前**一次性并入** [mediaContentManager]，使首帧即最终布局。
     * 启动以外的调用一律传 null（默认），走既有路径——那时云数据由
     * MediaCloudRepository 刷新后经 setCloudContent 自行并入。
     */
    fun loadAlbumData(
        cloudAlbums: Pair<List<Album>, Map<String, List<ImageItem>>>? = null
    ) {
        // 启动首帧：把云缓存数据并入（等效于一次 setCloudContent），但赶在写 UI 之前，
        // 与本地数据合并成同一份最终列表——只组合一次，卡片不会"先少几张再补齐"。
        if (cloudAlbums != null) {
            mediaContentManager.setCloudContent(cloudAlbums.first, cloudAlbums.second)
        }
        // 先加载私密相册内容
        val privateIds = SecureModeManager.getPrivateAlbumIds(context)
        if (privateIds.isNotEmpty()) {
            mediaContentManager.loadPrivateContent(context, privateIds)
        } else if (mediaContentManager.privateAlbums.isNotEmpty()) {
            mediaContentManager.loadPrivateContent(context, emptyList())
        }
        // 两侧已按原目录合并。重名本机、纯云和跨账号相册保留独立卡片。
        val allAlbums = mediaContentManager.privateAlbums + mediaContentManager.albums

        // 防御：媒体数据尚未加载完成时不创建错误状态
        if (allAlbums.isEmpty()) {
            Log.w("MainViewModel", "loadAlbumData: 相册列表为空，跳过本次更新")
            return
        }

        // 分离主要相册和自定义相册（云相册归入"我的相册"区）
        val mainAlbumsList = allAlbums.filter { it.type == AlbumType.MAIN }
        val customAlbumsList = allAlbums.filter {
            it.type == AlbumType.CUSTOM || it.type == AlbumType.CLOUD
        }

        // 主要相册应用用户选择的排序配置
        val mainAlbumsSortConfig = ConfigManager.readAlbumConfig().mainAlbumsSortConfig
        val sortedMainAlbums = sortAlbums(mainAlbumsList, mainAlbumsSortConfig).toMutableList()

        // 插入分类相册到主要相册列表，参与统一排序
        val groupedAlbumName = "分类相册"
        val config = ConfigManager.readAlbumConfig()
        val childIds = mediaContentManager.resolveAlbumIds(config.groupedAlbumChildIds)
        val groupedSort = config.sortConfigs["grouped"] ?: defaultSortConfigFor("grouped")
        val groupedMembers = mediaContentManager.getImagesByAlbumIds(childIds, groupedSort)
        val groupedCover = com.example.yumoflatimagemanager.media.CoverPicker.pickFirstImage(groupedMembers)

        val existingGrouped = sortedMainAlbums.find { it.type == AlbumType.GROUPED }
        if (existingGrouped == null) {
            val groupedAlbum = Album(
                id = "grouped",
                name = groupedAlbumName,
                coverImage = R.drawable.ic_launcher_foreground,
                coverUri = groupedCover?.uri,
                coverItem = groupedCover?.takeIf { it.isVideo || it.isCloudOnly },
                count = groupedMembers.size,
                type = AlbumType.GROUPED,
                sortConfig = groupedSort
            )
            sortedMainAlbums.add(groupedAlbum)
        }
        // 加入分类相册后重新排序
        val reSortedMainAlbums = sortAlbums(sortedMainAlbums, mainAlbumsSortConfig).toMutableList()

        // 自定义相册应用用户选择的排序配置
        val sortConfig = ConfigManager.readAlbumConfig().albumsSortConfig
        val sortedCustomAlbums = sortAlbums(customAlbumsList, sortConfig)

        // 合并排序后的相册列表
        val sortedAlbums = reSortedMainAlbums + sortedCustomAlbums

        // 更新相册管理器中的数据
        albumManager.setAlbumsData(reSortedMainAlbums, sortedCustomAlbums, sortedAlbums)

        // 更新UI状态变量，触发UI重新渲染
        onMainAlbumsChanged(reSortedMainAlbums)
        onCustomAlbumsChanged(sortedCustomAlbums)

        Log.d("MainViewModel", "loadAlbumData完成 - mainAlbums: ${reSortedMainAlbums.size}, customAlbums: ${sortedCustomAlbums.size}")
        Log.d("MainViewModel", "主要相册保持默认排序，自定义相册应用用户排序配置")

        // 如果当前有选中的相册，重新加载该相册的图片
        albumManager.selectedAlbum?.let { selected ->
            val currentId = mediaContentManager.resolveAlbumIds(listOf(selected.id)).single()
            val latest = sortedAlbums.firstOrNull { it.id == currentId } ?: selected
            if (latest != selected) albumManager.switchToAlbum(latest)
            loadAlbumImages(latest)
        }
    }

    /**
     * 异步加载所有媒体内容和相册数据
     */
    fun loadAllDataAsync() {
        scope.launch {
            // 在IO线程中异步加载媒体内容和私密相册内容
            withContext(Dispatchers.IO) {
                mediaContentManager.loadAllMedia()
                // 在IO线程预加载私密相册内容，避免loadAlbumData在主线程执行文件I/O
                val privateIds = SecureModeManager.getPrivateAlbumIds(context)
                if (privateIds.isNotEmpty()) {
                    mediaContentManager.loadPrivateContent(context, privateIds)
                } else if (mediaContentManager.privateAlbums.isNotEmpty()) {
                    mediaContentManager.loadPrivateContent(context, emptyList())
                }
            }

            // 在主线程中更新UI数据（loadPrivateContent缓存已命中，不阻塞）
            withContext(Dispatchers.Main) {
                loadAlbumData()
            }
        }
    }

    /**
     * 加载指定相册的图片
     */
    fun loadAlbumImages(album: Album) {
        if (album.id.startsWith("tag_")) {
            onLoadTagAlbumImages(album)
            return
        }
        if (album.type == AlbumType.GROUPED) {
            loadGroupedAlbumImages(album)
            return
        }
        // 同化检查（切换相册时触发，防抖内部处理）
        SecureModeManager.requestAssimilation(context)
        val savedSortConfig = ConfigManager.readAlbumConfig().sortConfigs[album.id]
            ?: (mediaContentManager.albums + mediaContentManager.privateAlbums).find { it.id == album.id }?.sortConfig
            ?: defaultSortConfigFor(album.id)
        val sortConfig = mergeRandomConfig(savedSortConfig)

        // 根据当前屏幕方向获取该相册的网格列数配置
        onUpdateGridColumnCount(album)

        // 使用媒体内容管理器获取相册中的图片
        val pending = pendingOperationImageIdsProvider()
        onImagesChanged(
            carryOverMovingInPlace(
                mediaContentManager.getImagesByAlbumId(album.id, sortConfig)
                    .filter { it.id !in pending }
            )
        )

        // 同步 selectedAlbum.sortConfig，确保 UI 排序菜单显示正确状态
        if (albumManager.selectedAlbum?.id == album.id) {
            albumManager.switchToAlbum(album.copy(sortConfig = sortConfig))
        }

        // 触发过滤更新，确保标签过滤状态应用到新相册的图片上
        onTriggerFilterUpdate()
    }

    /**
     * 移动中途的重扫可能还没拿到新记录（MediaStore 扫描是异步的），
     * 若直接把新列表替换上去，正在原地移动的图会掉一下再回来。
     * 这里把"上一版里存在、新版里缺失"的原地移动图片补回去，等移动完成后的刷新再换成新记录。
     */
    private fun carryOverMovingInPlace(fresh: List<ImageItem>): List<ImageItem> {
        val movingIds = movingInPlaceImageIdsProvider()
        if (movingIds.isEmpty()) return fresh
        val previous = previousImagesProvider()
        val freshIds = fresh.map { it.id }.toHashSet()
        // 移动会重建 MediaStore 记录：id/uri 都变，但文件本身（名字、大小）不变。
        // 若新列表已出现同一文件的新记录，就不要再补回旧的，否则会短暂重复。
        val freshFileKeys = fresh.map { it.name to it.size }.toHashSet()
        val currentAlbum = albumManager.selectedAlbum ?: return fresh
        val groupedChildIds = mediaContentManager.resolveAlbumIds(ConfigManager.readAlbumConfig().groupedAlbumChildIds)
        // 收集待补回项及其在原列表中的位置，避免补到末尾导致网格跳位
        val carried = previous.withIndex()
            .filter { (_, item) ->
                item.id in movingIds && item.id !in freshIds &&
                    (item.name to item.size) !in freshFileKeys &&
                    AlbumMembership.belongsTo(currentAlbum, item.albumId, groupedChildIds)
            }
        if (carried.isEmpty()) return fresh

        // 按原索引降序插入：先插后面的位置，前面插入时不会打乱已插入项的下标
        val result = fresh.toMutableList()
        carried.sortedByDescending { it.index }.forEach { (prevIndex, item) ->
            result.add(prevIndex.coerceIn(0, result.size), item)
        }
        return result
    }

    /**
     * 加载分类相册的合并图片
     */
    private fun loadGroupedAlbumImages(album: Album) {
        val config = ConfigManager.readAlbumConfig()
        val childIds = mediaContentManager.resolveAlbumIds(config.groupedAlbumChildIds)
        val savedSortConfig = config.sortConfigs[album.id] ?: defaultSortConfigFor(album.id)
        val sortConfig = mergeRandomConfig(savedSortConfig)

        onUpdateGridColumnCount(album)

        val pending = pendingOperationImageIdsProvider()
        onImagesChanged(
            carryOverMovingInPlace(
                if (childIds.isEmpty()) {
                    emptyList()
                } else {
                    mediaContentManager.getImagesByAlbumIds(childIds, sortConfig)
                        .filter { it.id !in pending }
                }
            )
        )

        if (albumManager.selectedAlbum?.id == album.id) {
            albumManager.switchToAlbum(album.copy(sortConfig = sortConfig))
        }

        onTriggerFilterUpdate()
    }

    /**
     * 随机模式已改为全局配置（设置页），重新进入相册时整体同步，避免相册快照残留旧模式。
     */
    private fun mergeRandomConfig(savedSortConfig: SortConfig): SortConfig {
        if (savedSortConfig.type != SortType.RANDOM) return savedSortConfig
        val globalRandomConfig = ConfigManager.readAlbumConfig().randomConfig ?: RandomConfig()
        val albumRandomConfig = savedSortConfig.randomConfig ?: RandomConfig()
        val mergedRandomConfig = albumRandomConfig.copy(
            mode = globalRandomConfig.mode,
            timeWindowHours = globalRandomConfig.timeWindowHours,
            similarityThreshold = globalRandomConfig.similarityThreshold,
            newImagePosition = globalRandomConfig.newImagePosition
        )
        return savedSortConfig.copy(randomConfig = mergedRandomConfig)
    }

    companion object {
        /**
         * 相册排序的纯实现（便于单测锁定行为，ADR 0022 Q3）。
         * 名称类排序一律走 naturalCompare；IMAGE_COUNT 直接比数量；未知类型退回名称排序。
         */
        internal fun sortAlbumsPure(albums: List<Album>, sortConfig: SortConfig): List<Album> {
            return albums.sortedWith(Comparator<Album> { album1, album2 ->
                val comparison = when (sortConfig.type) {
                    SortType.NAME -> naturalCompare(album1.name ?: "", album2.name ?: "")
                    SortType.MODIFY_TIME -> naturalCompare(album1.name ?: "", album2.name ?: "")
                    SortType.IMAGE_COUNT -> album1.count.compareTo(album2.count)
                    else -> naturalCompare(album1.name ?: "", album2.name ?: "")
                }

                // 根据排序方向调整比较结果
                if (sortConfig.direction == SortDirection.DESCENDING) -comparison else comparison
            })
        }
    }
}
