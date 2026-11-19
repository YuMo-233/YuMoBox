package com.example.yumoflatimagemanager.startup

import android.content.Context
import android.util.Log
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.local.TagWithChildren
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.media.SizeTierTable
import com.example.yumoflatimagemanager.ui.components.prewarmFirstScreenCovers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
        fun loadAlbumData()
        /** 同步云意图状态与未完成接入进度到 UI（角标/"继续接入"按钮首帧有值）。不触发上传、不跑 reconcile。 */
        fun refreshCloudState()
        suspend fun saveCacheAndWarmup()
    }

    fun initialize() {
        StartupPerformanceMonitor.startStage("MainViewModel初始化")

        // 初始化启动缓存管理器
        StartupCacheManager.initialize(context)

        // 尺寸档位表（性能规范 §5.7）：必须早于任何解码调用，且只算一次。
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
            // 第一步：加载缓存（快速显示）
            try {
                val cachedAlbums = StartupCacheManager.loadAlbumsCache()
                if (cachedAlbums != null && cachedAlbums.isNotEmpty()) {
                    // 首屏封面预热（性能规范 §4.16 启动预热）：主线程此刻正被首帧组合独占约 0.4s，
                    // 封面格自己的解码却要等组合完才开始——三段串行。这里把解码搬到主线程背后的
                    // IO 线程并行跑，网格组合时 PixelArtImage 的同步缓存已命中，封面与首帧同帧落地。
                    // 不等结果、失败静默：没抢到就退回原来的异步路径，行为与预热前一致。
                    if (android.provider.Settings.Global.getInt(
                            context.contentResolver, "yumo_cover_prewarm", 1
                        ) != 0
                    ) {
                        scope.launch(Dispatchers.IO) {
                            runCatching {
                                prewarmFirstScreenCovers(context, cachedAlbums, host.albumsGridColumnCount())
                            }
                        }
                    }
                    withContext(Dispatchers.Main) {
                        host.updateAlbumsFromCache(cachedAlbums)
                    }
                    Log.d("MainViewModel", "缓存加载并显示成功，共${cachedAlbums.size}个相册")
                } else {
                    Log.d("MainViewModel", "没有可用的缓存数据")
                }
            } catch (e: Exception) {
                Log.e("MainViewModel", "加载缓存失败: ${e.message}")
            }

            // 第二步：保证初始化媒体管理器
            try {
                mediaContentManager.initialize()
            } catch (e: Exception) {
                Log.e("MainViewModel", "媒体管理器初始化失败: ${e.message}")
            }

            // 第三步：始终用最新数据更新UI（覆盖缓存，消除竞态）
            withContext(Dispatchers.Main) {
                Log.d("MainViewModel", "加载最新相册数据到UI")
                host.loadAlbumData()

                // 后台保存缓存 + 预热
                scope.launch(Dispatchers.IO) {
                    host.saveCacheAndWarmup()
                }
            }

            // 第三步补：刷新云相册（先出缓存，再后台拉云端）。失败不影响本地流程。
            // **只刷清单 + 意图/未完成接入状态**：刻意**不触发接入上传、不跑 reconcile**——
            // 传一半被杀等同取消，必须等用户点"继续接入"（用户决策）。后台 Worker 的 reconcile 已
            // 按 pendingAttach 跳过未完成相册（MediaSyncReconciler），这里同样不擅自续传。
            //
            // **必须排在 loadAlbumData 之后且不阻塞它**：云刷新是一次真实网络往返（弱网/断网下
            // 数秒到超时），曾排在本地数据之前，导致"明明本地有数据，首页却要等云端回来才刷新"。
            // 本地相册与封面是第一优先，云端清单到了再增量覆盖。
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
