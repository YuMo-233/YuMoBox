package com.example.yumoflatimagemanager.media

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.effectiveSortConfigFor
import com.example.yumoflatimagemanager.R
import com.example.yumoflatimagemanager.data.CloudAlbumBindings
import com.example.yumoflatimagemanager.secure.SecureModeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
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

    // 媒体池 URI 集合：封面成员校验用它做 O(1) 命中。
    // 以前每张标签卡片都要把三个列表整体遍历一遍并逐项 uri.toString()（8000 图 × 30 卡），
    // 现在只在列表本身变化时重建一次集合。
    private val mediaUriSetState = androidx.compose.runtime.derivedStateOf {
        buildSet {
            allImages.forEach { add(it.uri.toString()) }
            allVideos.forEach { add(it.uri.toString()) }
            allPrivateImages.forEach { add(it.uri.toString()) }
            // 云图（未下载）也在展示池里，封面成员校验要认它们（阶段二 T2）
            cloudImagesByAlbum.values.forEach { list -> list.forEach { add(it.uri.toString()) } }
        }
    }
    val mediaUriSet: Set<String> get() = mediaUriSetState.value

    /** 同一份成员列表同时供角标、网格和封面使用，避免每个相册都过滤一遍全库。 */
    private val badgeCountsState = androidx.compose.runtime.derivedStateOf {
        val ids = localMembers.keys + cloudImagesByAlbum.keys
        if (ids.isEmpty()) emptyMap() else {
            (ids + listOf("all", "video", "screenshots", "screen_recordings")).associateWith { id ->
                val members = filterForAlbum(id)
                val cloud = members.count { it.isCloudOnly }
                (members.size - cloud) to cloud
            }
        }
    }

    fun badgeCountsFor(albumId: String): Pair<Int, Int>? = badgeCountsState.value[logicalId(albumId)]
    
    // 私密相册列表
    var privateAlbums: List<Album> by mutableStateOf(emptyList())
        private set

    // ── 云相册（阶段二）：仅云端有、本机无对应本地目录的相册 ──
    // 由 MediaCloudRepository 刷新后写入；主页相册列表 = 本地相册 ∪ cloudAlbums。
    var cloudAlbums: List<Album> by mutableStateOf(emptyList())
        private set

    // 卡和成员的键都用逻辑 ID。保留 cloud → local 映射，下载完成时已打开的云卡仍能取到本机成员。
    private var cloudCards: Map<String, Album> by mutableStateOf(emptyMap())
    private var cloudToLocal: Map<String, String> by mutableStateOf(emptyMap())
    private var cloudImagesByAlbum: Map<String, List<ImageItem>> by mutableStateOf(emptyMap())
    var allCloudImages: List<ImageItem> by mutableStateOf(emptyList())
        private set

    private val localMembers by androidx.compose.runtime.derivedStateOf {
        (allImages + allVideos + allPrivateImages).groupBy { it.albumId }
    }
    private fun logicalId(id: String): String = cloudToLocal[id] ?: id

    /** 绑定来自清单读取时的 CloudAlbumBindings 快照，云卡名永远不参与配对。 */
    fun setCloudContent(cloudAlbumList: List<Album>, imagesByAlbumId: Map<String, List<ImageItem>>) {
        val candidates = cloudAlbumList.mapNotNull { card ->
            card.localAlbumId?.takeIf { LocalAlbumKey.directory(it) != null }?.let { card.id to it }
        }
        // 两个账号声称同一原目录时保留两个独立云卡，等待明确归属。
        val counts = candidates.groupingBy { it.second }.eachCount()
        cloudToLocal = candidates.filter { counts[it.second] == 1 }.toMap()
        cloudCards = cloudAlbumList.associate { card ->
            val id = logicalId(card.id)
            id to card.copy(id = id, localAlbumId = cloudToLocal[card.id])
        }
        cloudImagesByAlbum = cloudAlbumList.associate { card ->
            val id = logicalId(card.id)
            id to imagesByAlbumId[card.id].orEmpty().map { if (it.albumId == id) it else it.copy(albumId = id) }
        }
        allCloudImages = cloudImagesByAlbum.values.flatten()
        scanAlbums()
    }

    fun isCloudLinked(album: Album): Boolean =
        album.isCloudOnly || album.cloudDriveId != null || logicalId(album.id) in cloudCards

    /** 兼容已有调用者，参数是成员的 albumId，不接受显示名。 */
    fun isAlbumNameCloudLinked(name: String): Boolean = logicalId(name) in cloudCards

    fun clearCloudContent() = setCloudContent(emptyList(), emptyMap())

    /** 旧调用者未给相册时必须全局唯一，跨账号同 remoteId 不推断归属。 */
    fun removeCloudImage(remoteId: String, albumId: String? = null) {
        val id = albumId ?: cloudImagesByAlbum.entries.singleOrNull { (_, items) ->
            items.any { it.remoteId == remoteId }
        }?.key ?: return
        removePlaceholders(mapOf(id to setOf(remoteId)))
    }

    /** 批量下载完成时只更新一次聚合成员和封面。 */
    fun removeCloudImages(items: Collection<ImageItem>) {
        val removed = items.groupBy { it.albumId }.mapValues { (_, rows) -> rows.mapNotNullTo(hashSetOf()) { it.remoteId } }
        removePlaceholders(removed)
    }

    private fun removePlaceholders(removed: Map<String, Set<String>>) {
        val changed = mutableSetOf<String>()
        for ((id, keys) in removed) {
            val requested = logicalId(id)
            val source = if (requested in cloudImagesByAlbum) requested
                else CloudAlbumBindings.find(requested)?.cloudAlbumId ?: continue
            val items = cloudImagesByAlbum[source] ?: continue
            val remaining = items.filterNot { it.remoteId in keys }
            if (remaining.size == items.size) continue
            // 首次下载刚建立绑定，老快照中仍是纯云卡。
            val newId = if (source.startsWith("cloud_")) {
                CloudAlbumBindings.find(source)?.localAlbumId?.takeIf { it !in cloudCards } ?: source
            } else source
            if (newId != source) {
                val card = cloudCards[source] ?: continue
                cloudToLocal = cloudToLocal + (source to newId)
                cloudCards = cloudCards - source + (newId to card.copy(id = newId, localAlbumId = newId))
            }
            cloudImagesByAlbum = cloudImagesByAlbum - source +
                (newId to if (source == newId) remaining else remaining.map { it.copy(albumId = newId) })
            changed += newId
        }
        if (changed.isEmpty()) return
        allCloudImages = cloudImagesByAlbum.values.flatten()
        updateCloudCards(changed)
    }

    // 媒体变化监听器
    private var mediaChangeListener: MediaChangeListener? = null
    
    // 媒体内容观察者
    private lateinit var mediaContentObserver: MediaContentObserver
    
    // 协程作用域。
    // **为什么是 `var` + @Volatile**：release() 会 cancel() 它，而本类允许"先 release 后在同一实例上
    // 重新 initialize"（选择器开合复用同一实例）。若仍是 `val`，cancel 后无人重建，重新 initialize 后的
    // launch 会因 scope 已取消而**静默不执行**（任务永远不跑也不报错）——最难排查的一类潜伏缺陷。
    // 改成可重建后由 initialize() 按需换新。@Volatile：initialize 跑在 IO 线程、release 跑在主线程。
    @Volatile
    private var coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    
    // 防抖Handler
    private val debounceHandler = Handler(Looper.getMainLooper())
    
    // 防抖延迟时间(毫秒)
    private val DEBOUNCE_DELAY = 500L
    
    // 是否正在加载媒体内容
    private var isLoadingMedia = false
    
    // 是否已初始化。
    // @Volatile：initialize() 跑在 Dispatchers.IO（选择器里 withContext），release() 跑在主线程，
    // 不加可见性修饰的话 release 可能读到旧值 false 而跳过注销观察者。
    @Volatile
    private var isInitialized = false
    
    // 挂起媒体重载：开关安全模式期间阻止 Observer 触发刷新
    @Volatile
    var suspendReload: Boolean = false

    /** 后台期间收到过 MediaStore 变动：等回前台补一次重扫，避免后台空转（发热/耗电）。 */
    @Volatile
    private var pendingRescanInBackground: Boolean = false

    /** 前台状态监听器，initialize 时注册、release 时注销。 */
    private val foregroundListener: (Boolean) -> Unit = ::onAppForegroundChanged
    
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
     * **立即**从内存视图移除若干相册（含其本地图片与云相册条目），随后重建相册列表。
     *
     * 用途：删除相册的**乐观隐藏**——用户点确认后卡片当场消失，不必等后台真删完（真删要删几十个
     * 文件 + 调 Graph 删云端目录，数秒级）。后台删完后调用方再 `loadAllMedia()` 校准一次。
     *
     * 为什么先剔图片再重建：`scanAlbums()` 是按 `allImages` 的 `albumId` 分组的，图片还在就会把
     * 同名自定义相册重新建出来（删了又复活）。云相册那几份缓存也要一并剔除，否则 `cloudAlbums`
     * 里同名条目会把它加回来。
     */
    fun removeAlbumsImmediately(albums: List<Album>) {
        if (albums.isEmpty()) return
        val ids = albums.mapTo(mutableSetOf()) { logicalId(it.id) }
        allImages = allImages.filterNot { it.albumId in ids }
        allVideos = allVideos.filterNot { it.albumId in ids }
        allPrivateImages = allPrivateImages.filterNot { it.albumId in ids }
        cloudCards = cloudCards - ids
        cloudToLocal = cloudToLocal.filterValues { it !in ids }
        cloudImagesByAlbum = cloudImagesByAlbum - ids
        allCloudImages = cloudImagesByAlbum.values.flatten()
        scanAlbums()
    }

    /**
     * 初始化媒体内容管理器
     */
    fun initialize() {
        // 幂等守卫：重复 initialize 会再注册一套 ContentObserver 造成泄漏（旋转/重进页面场景）
        if (isInitialized) return
        // **scope 重建**：上一次 release() 已 cancel() 它，同一实例再次 initialize（选择器复用）
        // 必须换新 scope，否则后续 launch 全部静默失效。以 isActive 判定：已取消才重建；
        // 首次进入时 scope 本来活跃，保留原实例 → 行为与旧实现完全一致。
        if (!coroutineScope.isActive) {
            coroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        }
        // 创建媒体内容观察者
        mediaContentObserver = MediaContentObserver(
            context,
            ::onMediaContentChanged
        )
        
        // 注册媒体内容观察者
        mediaContentObserver.register()

        // 订阅进程前台状态：后台期间的变动先记脏，回前台补扫（与上面的 register 一一对应）
        com.example.yumoflatimagemanager.AppForegroundState.addListener(foregroundListener)

        // 标记为已初始化 —— 必须紧跟注册之后，不能放在 loadAllMedia() 之后。
        // 首扫要几百毫秒，这期间用户若立刻退出选择器，onDispose 里的 release() 会因
        // isInitialized 还是 false 而直接 return，已经 register() 的 ContentObserver（以及
        // 刚加的前台监听器）就永远没人注销：每开一次选择器泄漏一套观察者，正是 LK-1 的同类问题。
        // 提前到"资源已经握在手里"的这一刻置位，release() 的幂等守卫从此时起才真正对应实际状态。
        isInitialized = true

        // 初始加载媒体内容（耗时操作放在置位之后，避免它撑大上面的竞速窗口）
        loadAllMedia()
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
    
    /** 同一个目录可能同时有公开与已隐藏的本层成员，先合并成员再建唯一的卡。 */
    private fun scanAlbums() {
        val hidden = allPrivateImages.mapTo(hashSetOf()) { it.albumId }
        val physical = MediaManager.scanMediaFolders(context, localMembers).map { card ->
            val cloud = cloudCards[card.id]
            if (cloud == null) card else mergedCard(card, cloud)
        }
        val cloudOnly = cloudCards.values.mapNotNull { card ->
            if (card.id in localMembers || cloudImagesByAlbum[card.id].isNullOrEmpty()) null
            else cloudCard(card)
        }
        val saved = ConfigManager.readAlbumConfig().sortConfigs
        fun systemCard(id: String, name: String, items: List<ImageItem>): Album {
            val config = effectiveSortConfigFor(saved, id)
            val cover = CoverPicker.pickFirstItem(items, config)
            return Album(
                id = id, name = name, type = AlbumType.MAIN, count = items.size, sortConfig = config,
                coverImage = R.drawable.ic_launcher_foreground,
                coverUri = cover?.uri,
                coverItem = cover?.takeIf { id != "all" && it.isVideo }
            )
        }
        val main = buildList {
            add(systemCard("all", "所有", filterForAlbum("all")))
            add(systemCard("video", "视频", filterForAlbum("video")))
            addAll(physical.filter { it.type == AlbumType.MAIN && it.id !in hidden })
            val screenshots = filterForAlbum("screenshots")
            if (screenshots.isNotEmpty()) add(systemCard("screenshots", "截图", screenshots))
            val recordings = filterForAlbum("screen_recordings")
            if (recordings.isNotEmpty()) add(systemCard("screen_recordings", "录屏", recordings))
        }
        val visible = main + physical.filter { it.type != AlbumType.MAIN && it.id !in hidden } + cloudOnly
        publish(visible, physical.filter { it.id in hidden })
    }

    private fun publish(visible: List<Album>, hidden: List<Album>) {
        val labeled = LocalAlbumKey.withLocations(visible + hidden)
        albums = labeled.take(visible.size)
        privateAlbums = labeled.drop(visible.size)
        cloudAlbums = albums.filter { it.type == AlbumType.CLOUD }
    }

    private fun mergedCard(card: Album, cloud: Album): Album {
        val members = filterForAlbum(card.id)
        val cover = CoverPicker.pickFirstItem(members, card.sortConfig)
        return card.copy(
            name = cloud.name, count = members.size, cloudDriveId = cloud.cloudDriveId,
            localAlbumId = card.id, coverUri = cover?.uri, coverItem = cover?.takeIf { it.isVideo || it.isCloudOnly }
        )
    }

    private fun cloudCard(card: Album): Album {
        val items = cloudImagesByAlbum[card.id].orEmpty()
        val config = effectiveSortConfigFor(ConfigManager.readAlbumConfig().sortConfigs, card.id)
        val cover = CoverPicker.pickFirstItem(items, config)
        return card.copy(
            count = items.size, coverUri = cover?.uri, coverItem = cover, sortConfig = config,
            isPrivate = SecureModeManager.isAlbumPrivate(context, card.id)
        )
    }

    /** 仅重算当前批次和“所有”，首次落地建卡时才重建列表。 */
    private fun updateCloudCards(changed: Set<String>) {
        val localCards = (albums + privateAlbums).filter { it.type != AlbumType.CLOUD }.mapTo(hashSetOf()) { it.id }
        if (changed.any { it in localMembers && it !in localCards }) {
            scanAlbums()
            return
        }
        fun replacement(card: Album): Album? {
            if (card.id == "all") {
                val members = filterForAlbum("all")
                val cover = CoverPicker.pickFirstItem(members, card.sortConfig)
                return card.copy(count = members.size, coverUri = cover?.uri)
            }
            val id = logicalId(card.id)
            if (id !in changed) return card
            val source = cloudCards[id] ?: return card
            return when {
                card.type != AlbumType.CLOUD -> mergedCard(card, source)
                id in localMembers || cloudImagesByAlbum[id].isNullOrEmpty() -> null
                else -> cloudCard(source)
            }
        }
        publish(albums.mapNotNull(::replacement), privateAlbums.mapNotNull(::replacement))
    }
    
    /**
     * 根据多个相册ID获取合并后的图片（去重）
     */
    fun getImagesByAlbumIds(albumIds: List<String>, sortConfig: SortConfig): List<ImageItem> {
        val result = mutableListOf<ImageItem>()
        val seenUris = mutableSetOf<String>()

        for (albumId in resolveAlbumIds(albumIds)) {
            val items = filterForAlbum(albumId)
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
        val filteredImages = filterForAlbum(albumId)
        // 应用排序
        return MediaManager.sortImages(filteredImages, sortConfig)
    }

    /** 仅限展示读取的旧键兼容。无法唯一匹配的旧名称不返回任何同名目录。 */
    internal fun resolveAlbumIds(ids: List<String>): List<String> {
        if (ids.isEmpty()) return emptyList()
        val known = localMembers.keys + cloudCards.keys
        val legacy = LocalAlbumKey.uniqueLegacyIds(known)
        return ids.map { id ->
            when {
                id in known || id in cloudToLocal -> logicalId(id)
                id in SYSTEM_IDS -> id
                else -> legacy[id] ?: id
            }
        }.distinct()
    }

    private fun filterForAlbum(albumId: String): List<ImageItem> = when (val id = logicalId(albumId)) {
        "all" -> AllAlbumCover.mergeCandidates(allImages, allVideos, allPrivateImages, allCloudImages)
        "video" -> allVideos + allPrivateImages.filter { it.isVideo }
        "screenshots" -> {
            val folders = localMembers.keys.filterTo(hashSetOf(), AlbumProjection::isScreenshotFolder)
            (allImages + allPrivateImages).filter { !it.isVideo && it.albumId in folders }
        }
        "screen_recordings" -> {
            val folders = localMembers.keys.filterTo(hashSetOf(), AlbumProjection::isScreenRecordingFolder)
            (allVideos + allPrivateImages).filter {
                it.isVideo && (it.albumId in folders || AlbumProjection.isScreenRecordingFile(it.name.orEmpty()))
            }
        }
        else -> {
            val locals = localMembers[id].orEmpty()
            val cloud = cloudImagesByAlbum[id].orEmpty()
            if (cloud.isEmpty()) locals else AllAlbumCover.mergeCandidates(locals, emptyList(), emptyList(), cloud)
        }
    }

    private companion object {
        val SYSTEM_IDS = setOf("all", "video", "screenshots", "screen_recordings", "grouped")
    }

    /** 只读已确认的位置。标记本身不触发创建目录或下载，隐藏外壳也不产生空相册。 */
    fun loadPrivateContent(context: Context, privateAlbumIds: List<String>) {
        val ids = privateAlbumIds.toSet()
        if (!privateContentDirty && ids == lastLoadedPrivateIds) return
        val privateItems = mutableListOf<ImageItem>()
        val visited = hashSetOf<String>()
        for (marked in ids) {
            val id = logicalId(marked)
            val folder = runCatching { SecureModeManager.resolvePrivateAlbumDir(context, id) }.getOrNull() ?: continue
            if (!folder.isDirectory || !visited.add(folder.absolutePath)) continue
            val original = runCatching { SecureModeManager.publicAlbumDir(context, id) }.getOrNull() ?: continue
            val owner = LocalAlbumKey.idFor(original)
            privateItems += MediaManager.loadImagesFromPrivateFolder(context, folder.absolutePath, owner)
        }
        // 系统索引的旧路径可能晚于移动才消失。只查私密目录已读到的本层同名项，
        // 明确不存在才去掉公开占位。两边都有、权限不够或状态未知时保留双方。
        if (privateItems.isNotEmpty()) {
            val names = privateItems.groupBy { it.albumId }.mapValues { (key, items) ->
                LocalAlbumKey.directory(key) to items.mapNotNullTo(hashSetOf()) { it.name }
            }
            fun stale(item: ImageItem): Boolean {
                val (dir, hiddenNames) = names[item.albumId] ?: return false
                val name = item.name ?: return false
                if (dir == null || name !in hiddenNames || name != java.io.File(name).name) return false
                return runCatching {
                    java.nio.file.Files.notExists(java.io.File(dir, name).toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)
                }.getOrDefault(false)
            }
            allImages = allImages.filterNot(::stale)
            allVideos = allVideos.filterNot(::stale)
        }
        lastLoadedPrivateIds = ids
        privateContentDirty = false
        allPrivateImages = privateItems
        scanAlbums()
    }

    /**
     * 媒体内容变化回调
     */
    private fun onMediaContentChanged() {
        // 观察者也会收到外部应用写完媒体的通知。后台同化与界面重扫分开。
        SecureModeManager.onMediaChanged(context)
        // 开关安全模式期间挂起重载，避免大量改名操作触发反复刷新
        if (suspendReload || SecureModeManager.isProcessing()) return
        // 后台（含云端同步/批量下载大量写盘）期间不重扫：界面无人看，重扫纯属空转耗电。
        // 只记脏标记，回前台补一次（见 onAppForegroundChanged）。
        if (com.example.yumoflatimagemanager.AppForegroundState.isBackgroundConfirmed) {
            pendingRescanInBackground = true
            return
        }
        // 使用防抖机制避免频繁刷新
        debounceMediaUpdate()
    }

    /**
     * 前台状态变化回调：从后台回到前台且期间积压过媒体变动，则补一次重扫。
     * 放在防抖之后仍然走 [loadAllMediaAsync]，保持原有"异步 + 只写一次 UI"的语义。
     */
    private fun onAppForegroundChanged(foreground: Boolean) {
        if (!foreground) return
        if (!pendingRescanInBackground) return
        // 先判闸门，再清脏标记。反过来的话，回前台时若正处于投放/上传的 suspendReload 期间，
        // 脏标记会先被清掉，然后 return —— 这次积压的变动就永久丢了，之后再也不会补扫。
        // 保持"标记还在"才有下一次机会（安全模式切换结束时 forceRefresh 也会兜一次）。
        if (suspendReload) return
        pendingRescanInBackground = false
        debounceMediaUpdate()
    }
    
    
    /**
     * 释放资源
     */
    fun release() {
        // 幂等守卫：mediaContentObserver 是 lateinit，未初始化/重复 release 时
        // 直接 unregister 会抛 UninitializedProperty 或重复注销异常
        if (!isInitialized) return
        isInitialized = false
        // 注销媒体内容观察者
        runCatching { context.contentResolver.unregisterContentObserver(mediaContentObserver) }

        // 退订前台状态，避免持有已释放实例的监听器（泄漏）
        com.example.yumoflatimagemanager.AppForegroundState.removeListener(foregroundListener)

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
