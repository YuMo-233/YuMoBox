package com.example.yumoflatimagemanager.feature.tag.manager

import android.content.Context
import com.example.yumoflatimagemanager.R
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.defaultSortConfigFor
import com.example.yumoflatimagemanager.data.SortType
import com.example.yumoflatimagemanager.data.repo.TagRepository
import com.example.yumoflatimagemanager.feature.filter.manager.FilterEngine
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.media.MediaManager
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.ui.AlbumManager
import com.example.yumoflatimagemanager.ui.ScreenManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/**
 * 标签虚拟相册的取数与打开动作。
 *
 * 标签相册是**标签域的一等公民**，不是"另一种真实相册"：它的取图口径必须与网格标签筛选同源
 * （复用 [FilterEngine.filterByTags] 的三段式匹配），否则"点开虚拟相册"和"打开标签过滤"
 * 会看到不同的图。故放在 tag 域而非 album 域，避免被误改成第二套相册逻辑。见 ADR 0022 ⑤4。
 */
class TagAlbumProvider(
    private val context: Context,
    private val scope: CoroutineScope,
    private val tagRepo: TagRepository,
    private val mediaContentManager: MediaContentManager,
    private val albumManager: AlbumManager,
    private val screenManager: ScreenManager,
    private val filterEngine: FilterEngine,
    private val clearAllTagFilters: () -> Unit,
    private val imagesProvider: () -> List<ImageItem>,
    private val onImagesChanged: (List<ImageItem>) -> Unit,
    private val onUpdateGridColumnCount: (Album) -> Unit,
    private val pendingOperationImageIdsProvider: () -> Set<String>,
    // 虚拟相册抽屉里的临时标签选择：每次取图现场读取，退出虚拟相册即清空；
    // 外面（网格/相册详情）为空集合，取图口径退化成「只看相册自身 tagId」，行为不变。
    private val virtualAlbumActiveTagIdsProvider: () -> Set<Long> = { emptySet() },
    private val virtualAlbumExcludedTagIdsProvider: () -> Set<Long> = { emptySet() }
) {

    /** 以标签相册模式打开标签（无名称重载，等价于空名称） */
    fun openTagAsAlbum(tagId: Long) = openTagAsAlbum(tagId, "")

    /**
     * 以标签相册模式打开标签。
     * 设置该标签为唯一激活过滤，并切换到相册详情页。
     */
    fun openTagAsAlbum(tagId: Long, tagName: String) {
        clearAllTagFilters()

        val savedSortConfig = ConfigManager.readAlbumConfig().sortConfigs["tag_$tagId"]
            ?: defaultSortConfigFor("tag_$tagId")

        val tagAlbum = Album(
            id = "tag_$tagId",
            name = tagName,
            coverImage = R.drawable.ic_launcher_foreground,
            count = 0,
            type = AlbumType.CUSTOM,
            sortConfig = savedSortConfig
        )

        screenManager.navigateToAlbumDetail()
        albumManager.switchToAlbum(tagAlbum)
        onImagesChanged(emptyList())

        loadTagAlbumImages(tagAlbum)
    }

    /** 加载标签相册的网格首屏（切相册时调用） */
    fun loadTagAlbumImages(album: Album) {
        scope.launch {
            val tagId = album.id.removePrefix("tag_").toLongOrNull() ?: return@launch
            val savedSortConfig = ConfigManager.readAlbumConfig().sortConfigs[album.id]
                ?: defaultSortConfigFor(album.id)
            val sortConfig = if (savedSortConfig.type == SortType.RANDOM) {
                savedSortConfig.copy(randomConfig = ConfigManager.readAlbumConfig().randomConfig)
            } else {
                savedSortConfig
            }

            onUpdateGridColumnCount(album)

            // 与网格标签筛选**同源**：复用 FilterEngine 三段式（地址含大小复核 → 大小预筛 → 内容身份），
            // 避免"点开虚拟相册"与"打开标签过滤"两套口径看到不同图（含云图 cloudId 地址槽的命中）。
            val base = mediaContentManager.allImages + mediaContentManager.allVideos +
                mediaContentManager.allCloudImages
            // 相册自身 tagId 始终参与（相册不会脱离自己的标签），临时选择作为额外过滤条件一起取交集。
            val filtered = filterEngine.filterByTags(
                base,
                virtualAlbumActiveTagIdsProvider() + tagId,
                virtualAlbumExcludedTagIdsProvider()
            )

            onImagesChanged(
                MediaManager.sortImages(filtered, sortConfig)
                    .filter { it.id !in pendingOperationImageIdsProvider() }
            )

            // 更新相册计数和排序配置
            if (albumManager.selectedAlbum?.id == album.id) {
                albumManager.switchToAlbum(
                    album.copy(
                        count = imagesProvider().size,
                        name = album.name.ifBlank {
                            runCatching {
                                runBlocking(Dispatchers.IO) { tagRepo.getTagById(tagId) }?.name ?: ""
                            }.getOrDefault("")
                        },
                        sortConfig = sortConfig
                    )
                )
            }
        }
    }

    /**
     * 获取标签相册的图片列表（无副作用，供 TagVirtualAlbumScreen 使用）
     *
     * 与网格标签筛选**统一设计**：直接复用三段式匹配（地址含大小复核 → 大小预筛 → 内容身份），
     * 保证"点开虚拟相册"和"打开标签过滤"看到同一批图；地址变化（安全模式/换机）由身份兜底。
     * 基础列表在安全模式开启时并入私密图（与主网格筛选范围一致）。
     */
    suspend fun getTagAlbumImages(
        tagId: Long,
        sortConfig: SortConfig = ConfigManager.readAlbumConfig().sortConfigs["tag_$tagId"]
            ?: defaultSortConfigFor("tag_$tagId")
    ): List<ImageItem> = withContext(Dispatchers.IO) {
        val secureMode = runCatching { SecureModeManager.isSecureModeEnabled(context) }.getOrDefault(false)
        val base = mediaContentManager.allImages + mediaContentManager.allVideos +
            (if (secureMode) mediaContentManager.allPrivateImages else emptyList()) +
            mediaContentManager.allCloudImages
        // 相册自身 tagId 始终参与（相册不会脱离自己的标签），临时选择作为额外过滤条件一起取交集。
        val matched = filterEngine.filterByTags(
            base,
            virtualAlbumActiveTagIdsProvider() + tagId,
            virtualAlbumExcludedTagIdsProvider()
        )
        // **与 loadTagAlbumImages 同口径**：处于「进行中移动/复制」的图片立刻从视图剔除，
        // 不等整库刷新——否则 DF-1 修好的回闪会从标签虚拟相册这条读路径漏回来。
        MediaManager.sortImages(matched, sortConfig)
            .filter { it.id !in pendingOperationImageIdsProvider() }
    }
}
