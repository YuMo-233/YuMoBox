package com.example.yumoflatimagemanager.startup

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.media.SizeTierTable
import com.example.yumoflatimagemanager.ui.components.prewarmFirstScreenCovers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 启动编排器（自 MainViewModel 的 init 块抽出，见 ADR 0022 ⑤1）。
 *
 * 顺序刻意固定为：缓存先行显示 → 媒体初始化 → 最新数据覆盖（消除两路并行的竞态）。
 * 与 ViewModel 的耦合通过 [StartupHost] 收口，避免十几个 lambda 参数摊成一地。
 */
class StartupCoordinator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val mediaContentManager: MediaContentManager,
    private val isColdStart: Boolean,
    private val tagsFlow: Flow<List<TagWithChildren>>,
    private val host: StartupHost
) {

    /**
     * 第零步解析出的云缓存数据（云相册 + 云图映射），备着等第三步写 UI 前一次性并入。
     * 解析失败时为 null（云卡缺席，与旧行为一致）。
     */
    private var pendingCloudAlbums: Pair<List<Album>, Map<String, List<ImageItem>>>? = null

    /** ViewModel 需要向启动流程提供的动作 */
    interface StartupHost {
        fun clearScrollPositionOnAppRestart()
        fun restoreTagStates()
        fun updateGridColumnCountForOrientation()
        /** 首页网格列数（预热封面要按列数反推格子宽度）。 */
        fun albumsGridColumnCount(): Int
        fun loadWatermarkPresets()
        fun invalidateTagStructureCache()
        suspend fun pruneStaleTagCovers()
        fun updateAlbumsFromCache(albums: List<Album>)
        /** 首帧用：把云缓存相册并入本次数据后**只写一次 UI**；其余场景传 null。 */
        fun loadAlbumData(cloudAlbums: Pair<List<Album>, Map<String, List<ImageItem>>>? = null)
        /** 同步云意图状态与未完成接入进度到 UI（角标/"继续接入"按钮首帧有值）。不触发上传、不跑 reconcile。 */
        fun refreshCloudState()
        suspend fun saveCacheAndWarmup()
    }

    fun initialize() {
        StartupPerformanceMonitor.startStage("MainViewModel初始化")

        // 初始化启动缓存管理器
        StartupCacheManager.initialize(context)

        // 尺寸档位表：必须早于任何解码调用，且只算一次。
        // 放在同步段最前面——后续网格列数计算、封面加载、预取任务全都依赖它。
        SizeTierTable.init(context)

        // 冷启动时清除滚动位置，热启动时保持
        if (isColdStart) {
            host.clearScrollPositionOnAppRestart()
        }

        // 恢复所有标签状态
        host.restoreTagStates()

        // 初始化主页面网格列数
        host.updateGridColumnCountForOrientation()

        // 初始化水印功能
        host.loadWatermarkPresets()

        // 设置媒体变化监听器
        mediaContentManager.setMediaChangeListener(object : MediaContentManager.MediaChangeListener {
            override fun onMediaChanged() {
                // 媒体内容变化时，在IO线程预加载私密内容再在主线程刷新相册数据
                scope.launch {
                    withContext(Dispatchers.IO) {
                        val privateIds = com.example.yumoflatimagemanager.secure.SecureModeManager.getPrivateAlbumIds(context)
                        if (privateIds.isNotEmpty()) {
                            mediaContentManager.loadPrivateContent(context, privateIds)
                        } else if (mediaContentManager.privateAlbums.isNotEmpty()) {
                            mediaContentManager.loadPrivateContent(context, emptyList())
                        }
                    }
                    withContext(Dispatchers.Main) {
                        host.loadAlbumData()
                    }
                }
            }
        })

        // 标签结构变化即失效结构缓存（DB 层 flow：任何增删改/引用/移动/refresh 自动触发，保证不脏读）
        scope.launch {
            try {
                tagsFlow.drop(1).collect { host.invalidateTagStructureCache() }
            } catch (e: Exception) {
                Log.e("MainViewModel", "标签结构监听失效异常: ${e.message}")
            }
        }

        // 启动后稍等标签就绪，扫一次清理残留封面 key（防 tagCoverUris 堆积）
        scope.launch(Dispatchers.IO) {
            try {
                delay(3000)
                host.pruneStaleTagCovers()
            } catch (e: Exception) {
                Log.e("MainViewModel", "启动清理过期标签封面异常: ${e.message}")
            }
        }

        // 异步初始化：串行执行 加载缓存 → 初始化媒体 → 更新UI
        // 消除原来 loadCacheDataSync 和 initialize 并行导致的竞态条件
        scope.launch(Dispatchers.IO) {
        // 第零步：**只读本地缓存文件，解析出数据先备着，但不写进 UI 状态**。
        //
        // 曾经这里是"云缓存回放 → 立刻 applyCachedForProbe() 写 UI"。但随后的两步
        // 还要各写一次 UI：updateAlbumsFromCache（缓存相册）与 loadAlbumData（最新数据，
        // 其中 sortAlbums 会按用户排序**重排**、插入"分类相册"，并把云卡并入列表）。
        // 三次写入各自触发一轮 LazyGrid 组合，卡片顺序与数量三度变化——用户在开屏消失后
        // 看到的就是"相册互相交换位置、新相册插进来再消失"。这正是场景四抓到的
        // "开屏后相册元素仍在移动"的根因：不是动画，是**首帧被写了三遍**。
        //
        // 现在把数据准备与 UI 写入分开：本步只做解析（IO 线程，纯读文件，不碰 UI 状态），
        // 统一等到 loadAlbumData 之后只写一次 UI。云缓存与本地缓存在 loadAlbumData 里
        // 合并成**同一份最终列表**，顺序唯一、卡片数量唯一，首帧即最终布局。
        // 第零步 + 第一步 + 第二步**并行**：云缓存解析（读配置 + 账本 stat，纯读不碰
        // MediaContentManager）、本地缓存解析、媒体库全扫三者互不依赖，串行曾让
        // 云解析的 ~450ms（其中账本 stat ~300ms）整体加进首帧关键路径。
        // 三路并发后取最慢一路（约等于 initialize 的耗时），首帧提前 ~400ms。
        val cloudDeferred = scope.async(Dispatchers.IO) {
            val t0 = android.os.SystemClock.uptimeMillis()
            val result = runCatching {
                com.example.yumoflatimagemanager.sync.media.MediaCloudRepository(
                    context, mediaContentManager
                ).prepareCachedForProbe()
            }
            if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
                com.example.yumoflatimagemanager.ui.performance.ChromaProbe.log(
                    "ev=startup_stage stage=cloud_cache cost=${android.os.SystemClock.uptimeMillis() - t0}"
                )
            }
            result.getOrNull()
        }

            // 第一步：解析本地缓存（**只解析、不写 UI**，UI 写入集中在第三步之后）
            var cachedAlbums: List<Album>? = null
            val t1 = android.os.SystemClock.uptimeMillis()
            try {
                cachedAlbums = StartupCacheManager.loadAlbumsCache()
                Log.d("MainViewModel", "缓存解析完成，共${cachedAlbums?.size ?: 0}个相册")
            } catch (e: Exception) {
                Log.e("MainViewModel", "加载缓存失败: ${e.message}")
            }
            if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
                com.example.yumoflatimagemanager.ui.performance.ChromaProbe.log(
                    "ev=startup_stage stage=local_cache cost=${android.os.SystemClock.uptimeMillis() - t1}"
                )
            }

            // 第二步：保证初始化媒体管理器（内部含一次同步全量扫库，是最重的一步）
            val t2 = android.os.SystemClock.uptimeMillis()
            try {
                mediaContentManager.initialize()
            } catch (e: Exception) {
                Log.e("MainViewModel", "媒体管理器初始化失败: ${e.message}")
            }
            if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
                com.example.yumoflatimagemanager.ui.performance.ChromaProbe.log(
                    "ev=startup_stage stage=initialize cost=${android.os.SystemClock.uptimeMillis() - t2}"
                )
            }

        // 云缓存解析结果（第零步与二步已并行跑完，这里只收结果）
        pendingCloudAlbums = cloudDeferred.await()

            // 第三步：合并所有数据，**只写一次 UI**（唯一一次组合）
            withContext(Dispatchers.Main) {
                Log.d("MainViewModel", "加载最新相册数据到UI")
                host.loadAlbumData(pendingCloudAlbums)

                // 首屏封面预热：主线程此刻正被首帧组合独占约 0.4s，封面格自己的解码却要等组合完
                // 才开始——三段串行。这里把解码搬到主线程背后的 IO 线程并行跑，网格组合时
                // PixelArtImage 的同步缓存已命中，封面与首帧同帧落地。不等结果、失败静默。
                cachedAlbums?.let { albums ->
                    scope.launch(Dispatchers.IO) {
                        runCatching {
                            prewarmFirstScreenCovers(context, albums, host.albumsGridColumnCount())
                        }
                    }
                }
                // 后台保存缓存
                scope.launch(Dispatchers.IO) {
                    host.saveCacheAndWarmup()
                }
            }

            // 第三步补：刷新云相册清单与意图状态。失败不影响本地流程。
            // **只刷清单 + 意图/未完成接入状态**：刻意**不触发接入上传、不跑 reconcile**——
            // 传一半被杀等同取消，必须等用户点"继续接入"（用户决策）。后台 Worker 的 reconcile 已
            // 按 pendingAttach 跳过未完成相册（MediaSyncReconciler），这里同样不擅自续传。
            //
            // 网络刷新后 applyCached 若发现云端清单变化（新云册/云图增删），才写一次 UI——
            // 这与首帧无关（首帧已用云缓存并出最终列表），只有云端真有变化时才发生。
            try {
                com.example.yumoflatimagemanager.sync.media.MediaCloudRepository(
                    context, mediaContentManager
                ).refresh()
                withContext(Dispatchers.Main) { host.refreshCloudState() }
            } catch (e: Exception) {
                Log.e("MainViewModel", "刷新云相册失败: ${e.message}")
            }
        }

        StartupPerformanceMonitor.endStage("MainViewModel初始化")
    }
}
