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
import com.example.yumoflatimagemanager.sync.media.MediaCloudScanner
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

    /**
     * 相册 id → (本地数, 云图数)。供首页云角标 `badgeFor` 用，替代"每卡每次重组都全库 filter+sort"。
     *
     * 为什么是 derivedStateOf 而非每次现算：角标只需计数、**不需要排序**；此前 `badgeFor` 每张卡
     * 每帧都调 `getImagesByAlbumId`（内部对 allImages+allVideos 全表 filter + sortImages），相册一多
     * 就是"相册数 × 图片数"的主线程尖峰。这里只在**媒体状态本身变化**时重算一次(≈每次扫描完成后)，
     * 其余重组直接读缓存。计数口径与网格同源：复用 [countForAlbum]（与 getImagesByAlbumId 同一过滤逻辑，仅不排序）。
     */
    private val badgeCountsState = androidx.compose.runtime.derivedStateOf {
        // 读取全部相关状态，使其变化时失效重算
        val local = allImages
        val localV = allVideos
        val priv = allPrivateImages
        val cloudByAlbum = cloudImagesByAlbum
        val cloudByName = cloudImagesByName
        if (local.isEmpty() && localV.isEmpty() && priv.isEmpty() && cloudByAlbum.isEmpty()) {
            emptyMap<String, Pair<Int, Int>>()
        } else {
            val ids = buildSet {
                // 虚拟聚合相册（"所有/视频/截图/录屏"）的 id 不出现在任何 item.albumId 里，
                // 但首页如果它们已接入云端也要画角标 → 显式纳入。
                add("all"); add("video"); add("screenshots"); add("screen_recordings")
                local.forEach { add(it.albumId) }
                localV.forEach { add(it.albumId) }
                priv.forEach { add(it.albumId) }
                cloudByAlbum.keys.forEach { add(it) }
                cloudByName.keys.forEach { add(it) }
            }
            ids.associateWith { id ->
                val items = countForAlbum(id, local, localV, priv, cloudByAlbum, cloudByName)
                val cloudCount = items.first
                val localCount = items.second - cloudCount
                localCount to cloudCount
            }
        }
    }

    /** 相册 id → (本地数, 云图数)。O(1) 读缓存，供首页角标。 */
    fun badgeCountsFor(albumId: String): Pair<Int, Int>? = badgeCountsState.value[albumId]
    
    // 私密相册列表
    var privateAlbums: List<Album> by mutableStateOf(emptyList())
        private set

    // ── 云相册（阶段二）：仅云端有、本机无对应本地目录的相册 ──
    // 由 MediaCloudRepository 刷新后写入；主页相册列表 = 本地相册 ∪ cloudAlbums。
    var cloudAlbums: List<Album> by mutableStateOf(emptyList())
        private set

    // 云相册 id → 其云图列表（纯云态，未下载）。仅供相册详情页取用。
    private var cloudImagesByAlbum: Map<String, List<ImageItem>> = emptyMap()

    // 云相册名 → 其云图列表。本地有同名相册时，详情页按本地相册名也能取到云图（混合态）。
    private var cloudImagesByName: Map<String, List<ImageItem>> = emptyMap()

    // 云相册名 → 其云端 driveId。同名本地/私密卡吸收云信息时用（同一相册只出一张卡）。
    private var cloudDriveIdByName: Map<String, String> = emptyMap()

    // 云端"album/" 下存在的相册目录名集合（**与云图是否已下载无关**）。
    // 用于 isCloudLinked：已接入但全部已下载的相册，其云图列表为空，只有这个集合能证明"它在云端"。
    private var cloudAlbumNames: Set<String> = emptySet()

    /**
     * 全部云图（未下载，纯云态）的扁平列表。供"所有"聚合相册与标签虚拟相册并入（阶段二 T2）。
     * **不并入 [allImages]**——那会污染 20+ 个"本地媒体"消费方（计数、扫描、封面缓存等）。
     */
    var allCloudImages: List<ImageItem> by mutableStateOf(emptyList())
        private set

    /**
     * 由 [com.example.yumoflatimagemanager.sync.media.MediaCloudRepository] 在云端清单刷新后调用。
     *
     * 合并规则：云端目录名与某本地相册同名时，**不新增云卡片**——本地那张卡即代表"混合态"，
     * 其详情页按名取到本地 + 云图；否则才新增一张纯云卡片。避免"上传后再看到两张同名相册"。
     *
     * @param cloudAlbumList 云相册（type = CLOUD，id = "cloud_<driveId>"）
     * @param imagesByAlbumId 相册 id（cloud_<driveId>）→ 云图列表
     */
    fun setCloudContent(cloudAlbumList: List<Album>, imagesByAlbumId: Map<String, List<ImageItem>>) {
        // 去重基准 = 本地相册 **∪ 私密相册**（裸名）。私密相册在独立支路（privateAlbums），
        // 此前不纳入 → 云端同名目录照常新增云卡 → 同一相册两张卡、云图重复（审查 P0-2）。
        val localNames = (albums.filterNot { it.type == AlbumType.CLOUD }.map { it.name } +
            privateAlbums.map { it.name }).toSet()
        val merged = cloudAlbumList.filterNot { it.name in localNames }
        val byName = cloudAlbumList.associate { it.name to (imagesByAlbumId[it.id] ?: emptyList()) }
        val driveIdByName = cloudAlbumList.mapNotNull { a -> a.cloudDriveId?.let { a.name to it } }.toMap()

        cloudAlbums = merged
        cloudImagesByAlbum = imagesByAlbumId
        cloudImagesByName = byName
        cloudDriveIdByName = driveIdByName
        cloudAlbumNames = cloudAlbumList.map { it.name }.toSet()
        allCloudImages = imagesByAlbumId.values.flatten()
        // 云相册并入主页列表（scanAlbums 只在本地媒体变化时跑，不会带上云相册，故此处补充）。
        // 同名本地/私密卡吸收云端 driveId：让"已接入"判定（isCloudLinked / 意图键）对合并后的
        // 单卡仍成立（审查 P0-2/P0-3 的连带面）。
        albums = albums.filterNot { it.type == AlbumType.CLOUD }.map { withCloudDriveId(it) } + merged
        privateAlbums = privateAlbums.map { withCloudDriveId(it) }
        // "所有"聚合相册的计数与封面纳入云图（阶段二 T2）；封面本地优先，无本地封面时用首张云图合成 uri
        updateAllAlbumForCloud()
    }

    /** 若本地/私密相册与某云端目录同名，把它原本没有的 cloudDriveId 补上（身份统一）。 */
    private fun withCloudDriveId(album: Album): Album =
        if (album.cloudDriveId == null && album.name in cloudDriveIdByName) {
            album.copy(cloudDriveId = cloudDriveIdByName[album.name])
        } else album

    /**
     * 把"所有"聚合相册的 count/coverUri 更新为"本地 + 云图"。
     * 只在 [setCloudContent] 后调用（cloud 变化触发）；本地媒体重扫时 [scanAlbums] 会重建"所有"。
     */
    private fun updateAllAlbumForCloud() {
        if (allCloudImages.isEmpty()) return
        val localCount = allImages.size + allVideos.size
        albums = albums.map { album ->
            if (album.id != "all") album
            else album.copy(
                count = localCount + allCloudImages.size,
                coverUri = album.coverUri ?: allCloudImages.firstOrNull()?.uri
            )
        }
    }

    /**
     * 该相册是否与云端有关联（纯云相册，或本地同名相册已被接入过云端）。
     *
     * **判据是"云端存在同名目录"，不是"有未下载的云图"**：已接入但**全部已下载**的相册，
     * 其云图列表为空（下载后从云清单过滤掉），若按云图列表判会被误判成"未接入"，
     * 导致"固定到本机/释放空间"菜单与云角标都不出现（真机实测）。
     */
    fun isCloudLinked(album: Album): Boolean =
        album.type == AlbumType.CLOUD ||
            album.cloudDriveId != null ||
            album.name in cloudImagesByName.keys ||
            // 云端目录名集合（含已全部下载的相册，此时其云图列表已空）
            album.name in cloudAlbumNames

    /** 按相册名判定是否已接入云端（供只有 albumId/name 的场景，如网格单元释放空间）。 */
    fun isAlbumNameCloudLinked(name: String): Boolean =
        name in cloudImagesByName.keys || name in cloudAlbumNames

    /** 清空云相册（未登录/关闭同步时）。 */
    fun clearCloudContent() {
        cloudAlbums = emptyList()
        cloudImagesByAlbum = emptyMap()
        cloudImagesByName = emptyMap()
        cloudDriveIdByName = emptyMap()
        cloudAlbumNames = emptySet()
        allCloudImages = emptyList()
        albums = albums.filterNot { it.type == AlbumType.CLOUD }
    }

    /**
     * 移除某张已下载的云图占位（下载完成后，本地已有真实文件，云占位不应再显示）。
     * 同步更新对应云相册的计数。
     */
    fun removeCloudImage(remoteId: String) {
        val changed = HashMap<String, List<ImageItem>>(cloudImagesByAlbum)
        var removedFrom: String? = null
        for ((albumId, list) in cloudImagesByAlbum) {
            if (list.any { it.remoteId == remoteId }) {
                changed[albumId] = list.filterNot { it.remoteId == remoteId }
                removedFrom = albumId
                break
            }
        }
        if (removedFrom == null) return
        cloudImagesByAlbum = changed
        cloudImagesByName = cloudImagesByName.mapValues { (_, list) ->
            list.filterNot { it.remoteId == remoteId }
        }
        cloudAlbums = cloudAlbums.map { a ->
            if (a.id == removedFrom) a.copy(count = changed[removedFrom]?.size ?: 0) else a
        }
        allCloudImages = changed.values.flatten()
        albums = albums.filterNot { it.type == AlbumType.CLOUD } + cloudAlbums
        // "所有"聚合相册的计数随云图减少（占位已被本地真实文件取代）
        albums = albums.map { album ->
            if (album.id == "all") album.copy(count = allImages.size + allVideos.size + allCloudImages.size)
            else album
        }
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
        val names = albums.map { it.name }.toSet()
        val ids = albums.map { it.id }.toSet()
        // 1) 移除这些相册的本地图片/视频（按 albumId 命中：albumId 通常是文件夹名 = 相册名）
        allImages = allImages.filterNot { it.albumId in names || it.albumId in ids }
        allVideos = allVideos.filterNot { it.albumId in names || it.albumId in ids }
        allPrivateImages = allPrivateImages.filterNot { it.albumId in names || it.albumId in ids }
        // 1b) 私密相册条目同步移除（避免删了又由 privateAlbums 加回来）
        privateAlbums = privateAlbums.filterNot { it.name in names || it.id in ids }
        // 2) 移除云相册条目与其云图缓存
        cloudAlbums = cloudAlbums.filterNot { it.name in names || it.id in ids }
        cloudImagesByAlbum = cloudImagesByAlbum.filterKeys { it !in ids }
        cloudImagesByName = cloudImagesByName.filterKeys { it !in names }
        cloudDriveIdByName = cloudDriveIdByName.filterKeys { it !in names }
        cloudAlbumNames = cloudAlbumNames - names
        allCloudImages = cloudImagesByAlbum.values.flatten()
        // 3) 基于已剔除的媒体重建相册列表（此时分组里不会再出现它们）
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
    
    /**
     * 扫描相册
     */
    private fun scanAlbums() {
        // 合并所有图片和视频
        val allMediaItems = allImages + allVideos

        // 虚拟相册封面一律走**用户生效的排序配置**（保存值 ?: 默认），与点进相册后网格取数同源——
        // 否则用户改了排序、网格顺序变了、封面还停在旧的写死 `SortConfig()`（"封面不是第一张"）。
        val savedSortConfigs = ConfigManager.readAlbumConfig().sortConfigs

        // 扫描相册
        val scannedAlbums = MediaManager.scanMediaFolders(context, allMediaItems)

        // 创建"所有"相册 - 使用 MediaCoverHelper 获取最佳封面
        // 计数与封面纳入云图（阶段二 T2）：本地为空时退回首张云图合成 uri，保证"所有"不空封面
        val allSortConfig = effectiveSortConfigFor(savedSortConfigs, "all")
        val (localCoverUri, _) = MediaCoverHelper.getBestCoverFromMediaList(context, allMediaItems, allSortConfig)
        val allCoverUri = localCoverUri ?: allCloudImages.firstOrNull()?.uri
        val allAlbum = Album(
            id = "all",
            name = "所有",
            coverImage = R.drawable.ic_launcher_foreground,
            coverUri = allCoverUri,
            count = allMediaItems.size + allCloudImages.size,
            type = AlbumType.MAIN,
            sortConfig = allSortConfig
        )

        // 创建"视频"相册 - 使用 MediaCoverHelper 获取最佳封面
        val videoSortConfig = effectiveSortConfigFor(savedSortConfigs, "video")
        val (videoCoverUri, _) = MediaCoverHelper.getBestCoverFromMediaList(context, allVideos, videoSortConfig)
        val videoAlbum = Album(
            id = "video",
            name = "视频",
            coverImage = R.drawable.ic_launcher_foreground,
            coverUri = videoCoverUri,
            count = allVideos.size,
            type = AlbumType.MAIN,
            sortConfig = videoSortConfig
        )

        // 筛选出相机相册
        val cameraAlbum = scannedAlbums.find { it.name == "相机" || isCameraAlbum(it.name) }

        // 分离截图和录屏文件
        val screenshotItems = allMediaItems.filter { item ->
            AlbumProjection.isScreenshotItem(item)
        }

        val screenRecordingItems = allMediaItems.filter { item ->
            AlbumProjection.isScreenRecordingItem(item)
        }

        // 创建截图相册 - 使用 MediaCoverHelper 获取最佳封面
        val screenshotsAlbum = if (screenshotItems.isNotEmpty()) {
            val cfg = effectiveSortConfigFor(savedSortConfigs, "screenshots")
            val (screenshotCoverUri, _) = MediaCoverHelper.getBestCoverFromMediaList(context, screenshotItems, cfg)
            Album(
                id = "screenshots",
                name = "截图",
                coverImage = R.drawable.ic_launcher_foreground,
                coverUri = screenshotCoverUri,
                count = screenshotItems.size,
                type = AlbumType.MAIN,
                sortConfig = cfg
            )
        } else {
            null
        }

        // 创建录屏相册 - 使用 MediaCoverHelper 获取最佳封面
        val screenRecordingAlbum = if (screenRecordingItems.isNotEmpty()) {
            val cfg = effectiveSortConfigFor(savedSortConfigs, "screen_recordings")
            val (screenRecordingCoverUri, _) = MediaCoverHelper.getBestCoverFromMediaList(context, screenRecordingItems, cfg)
            Album(
                id = "screen_recordings",
                name = "录屏",
                coverImage = R.drawable.ic_launcher_foreground,
                coverUri = screenRecordingCoverUri,
                count = screenRecordingItems.size,
                type = AlbumType.MAIN,
                sortConfig = cfg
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
        
        // 更新相册列表（附带云相册——本地重扫不应把云相册挤掉）。
        // **按名剔除与本地同名的云相册**：本地相册那张卡即代表"混合态"，详情页按名取到本地+云图。
        // 为什么这里也要剔除：setCloudContent 只在调用那一刻判同名，若它在本地相册建好之前跑过
        // （启动/释放后刷新与 scanAlbums 异步竞争），localNames 为空 → 云相册没合并 → 主页两张同名卡
        // （真机实测）。在此兜底，保证无论先后顺序都只有一张。
        val localAlbumNames = (mainAlbums + customAlbums + privateAlbums).map { it.name }.toSet()
        albums = mainAlbums + customAlbums + cloudAlbums.filterNot { it.name in localAlbumNames }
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
        val filteredImages = filterForAlbum(albumId)
        // 应用排序
        return MediaManager.sortImages(filteredImages, sortConfig)
    }

    /**
     * 云相册卡 id（`cloud_<driveId>`）对应的相册名，供 [filterForAlbum] 让详情页按云卡 id
     * 取图时也匹配到归属为该相册名的本地文件（item333 方向 A：下载完成后详情页不被清空）。
     * 只从已有映射/缓存取，不猜、不再查云端：
     * 1) 稳定的 driveId→相册名映射（cloudDriveIdByName，下载完云占位 removeCloudImage 删除后仍存活）；
     * 2) 兜底：当前缓存云图条目的 albumId 即相册名。
     * 非云卡 id 返回 null。
     */
    private fun albumNameForCardId(cardId: String): String? {
        val driveId = MediaCloudScanner.cloudDriveIdOf(cardId) ?: return null
        return cloudDriveIdByName.entries.firstOrNull { it.value == driveId }?.key
            ?: (cloudImagesByAlbum[cardId] ?: cloudImagesByName[cardId])
                ?.firstOrNull()?.albumId
    }

    /**
     * 相册过滤（**不排序**）。首页角标计数与网格取图共用同一份过滤逻辑，避免两处各写一遍导致语义分叉。
     * 参数可显式传入，供 [badgeCountsState] 在 derivedStateOf 内以快照值计算（不重复读 state）。
     */
    private fun filterForAlbum(
        albumId: String,
        images: List<ImageItem> = allImages,
        videos: List<ImageItem> = allVideos,
        privateImages: List<ImageItem> = allPrivateImages,
        cloudByAlbum: Map<String, List<ImageItem>> = cloudImagesByAlbum,
        cloudByName: Map<String, List<ImageItem>> = cloudImagesByName,
    ): List<ImageItem> {
        val allMediaItems = images + videos
        return when (albumId) {
            // "所有"聚合相册 = 本地（图+视频+私密） + 云图（阶段二 T2）。
            // 本地已有同名文件时隐藏同名云占位，避免下载过程中的暂态重复（同 else 分支）。
            // 与首页拼图封面**同源**：共用 AllAlbumCover.mergeCandidates，消除"封面不含云图 /
            // 网格含云图"的双数据源（云图封面"跳过"/空白缺陷的根因）。
            "all" -> com.example.yumoflatimagemanager.media.AllAlbumCover.mergeCandidates(
                images, videos, privateImages, allCloudImages
            )
            "video" -> videos + privateImages.filter { it.isVideo }
            "screenshots" -> {
                val normal = allMediaItems.filter { item ->
                    AlbumProjection.isScreenshotItem(item)
                }
                val private = privateImages.filter { item ->
                    AlbumProjection.isScreenshotItem(item)
                }
                normal + private
            }
            "screen_recordings" -> {
                val normal = allMediaItems.filter { item ->
                    AlbumProjection.isScreenRecordingItem(item)
                }
                val private = privateImages.filter { item ->
                    AlbumProjection.isScreenRecordingItem(item)
                }
                normal + private
            }
            else -> {
                // 先查常规相册，再查私密相册，最后并入云图。
                // 云的 key 可能是 `cloud_<driveId>`（详情页按卡 id 取）或裸相册名（按名配对）；
                // 两者都试，避免私密/本地卡吸收云图时漏取（审查 P0-2 连带）。
                // **云卡详情页的本地项对称匹配（item333 方向 A）**：详情页按云卡 id 取图，而本地
                // 文件 albumId 是相册名、与卡 id 永不相等。当 albumId 是云卡 id 时，额外按该云卡的
                // 相册名匹配本地项——否则下载完成、云占位被 removeCloudImage 删除后详情页被清空，
                // 用户误以为「下载不了」。
                val cardAlbumName = albumNameForCardId(albumId)
                val normalImages = allMediaItems.filter {
                    it.albumId == albumId || (cardAlbumName != null && it.albumId == cardAlbumName)
                }
                val privateImagesMatched = privateImages.filter {
                    it.albumId == albumId || (cardAlbumName != null && it.albumId == cardAlbumName)
                }
                val locals = normalImages + privateImagesMatched
                // 下载中暂态去重：本地已有同名文件时，隐藏同名的云占位。否则下载落盘的图（content://）
                // 与云占位（yumocloud://）uri 不同、distinctBy 合不掉，会在**下载过程中**同一张图重复
                // 显示（下载完 removeCloudImage 才合并）。按文件名即时隐藏，消除这个闪态。
                val localNames = locals.mapNotNull { it.name }.toHashSet()
                val cloudImages = (cloudByAlbum[albumId]
                    ?: cloudByName[albumId]
                    ?: emptyList())
                    .filterNot { it.name != null && it.name in localNames }
                (locals + cloudImages).distinctBy { it.uri.toString() }
            }
        }
    }

    /** 计数辅助：[filterForAlbum] 的结果 + (云图数, 总数)。云角标只需这个，不排序。 */
    private fun countForAlbum(
        albumId: String,
        images: List<ImageItem>,
        videos: List<ImageItem>,
        privateImages: List<ImageItem>,
        cloudByAlbum: Map<String, List<ImageItem>>,
        cloudByName: Map<String, List<ImageItem>>,
    ): Pair<Int, Int> {
        val items = filterForAlbum(albumId, images, videos, privateImages, cloudByAlbum, cloudByName)
        val cloudCount = items.count { it.isCloudOnly }
        return cloudCount to items.size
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
                .sortConfigs[albumId] ?: com.example.yumoflatimagemanager.data.defaultSortConfigFor(albumId)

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
                    isPrivate = true,
                    // 该私密相册若已接入云端（云端有同名目录），补上云端 driveId → 身份统一、
                    // "已接入/固定/释放"菜单与角标对合并后的单卡仍成立（审查 P0-2/P0-3）。
                    cloudDriveId = cloudDriveIdByName[albumId]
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
        val savedSortConfigs = ConfigManager.readAlbumConfig().sortConfigs
        val privateVideos = allPrivateImages.filter { it.isVideo }
        val privateScreenshots = allPrivateImages.filter {
            AlbumProjection.isScreenshotItem(it)
        }
        val privateRecordings = allPrivateImages.filter {
            AlbumProjection.isScreenRecordingItem(it)
        }
        albums = albums.map { album ->
            when (album.id) {
                "all" -> {
                    val combined = allImages + allVideos + allPrivateImages
                    val (coverUri, _) = MediaCoverHelper.getBestCoverFromMediaList(context, combined, effectiveSortConfigFor(savedSortConfigs, "all"))
                    album.copy(count = combined.size, coverUri = coverUri)
                }
                "video" -> {
                    val combined = allVideos + privateVideos
                    val (coverUri, _) = MediaCoverHelper.getBestCoverFromMediaList(context, combined, effectiveSortConfigFor(savedSortConfigs, "video"))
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
