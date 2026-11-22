package com.example.yumoflatimagemanager

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import androidx.annotation.VisibleForTesting
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.startup.BackgroundInitService
import com.example.yumoflatimagemanager.sync.CloudSyncForegroundTrigger
import com.example.yumoflatimagemanager.sync.media.CloudImageFetcher
import okhttp3.OkHttpClient

class AppApplication : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        appContext = this
        // 后台预热小型 JSON 配置：主线程（MainViewModel 构造期）要同步读 theme.json，
        // 首次调用要付外部存储目录解析 + Moshi 适配器反射构建，实测 371ms → 直接拖慢冷启动。
        // 这里先在后台读一遍，主线程那次就只剩内存读取（实测 1ms）。
        Thread({ ConfigManager.prewarmAll() }, "config-prewarm").apply { isDaemon = true }.start()
        // 后台预热 Coil 单例：`Coil.imageLoader(context)` 是懒加载，首次访问才构造 ImageLoader
        // （建内存缓存、打开磁盘缓存）。实测首次解码时这条构造链会占住调用线程 761ms
        // （`Long monitor contention ... coil.Coil.newImageLoader`），而那时正是首屏封面在排队。
        // 这里先把它建好，首批封面拿到的就是现成单例。
        Thread({ runCatching { coil.Coil.imageLoader(this) } }, "coil-prewarm")
            .apply { isDaemon = true }.start()
        BackgroundInitService.start(this)
        CloudSyncForegroundTrigger.register(this)
        // 进程级前台状态：MediaContentManager 用它把"后台期间的 MediaStore 变动"降级成脏标记，
        // 回前台再补扫，避免后台空转重扫（发热/耗电）。
        AppForegroundState.register(this)
        // 自建的三张位图缓存（网格清晰图/低清/长条区域）不归 Coil 管，必须自己响应内存压力：
        // 否则系统吃紧时只有 Coil 的 25% 堆被清，自建那几十 MB 一动不动，滚回时反而闪得更厉害。
        registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                // RUNNING_CRITICAL(15) 及其以上才动清晰图缓存，与详情页的分档判据保持一致
                com.example.yumoflatimagemanager.ui.components
                    .releaseImageCachesOnTrimMemory(runningCritical = level >= 15)
            }

            override fun onConfigurationChanged(newConfig: Configuration) = Unit

            override fun onLowMemory() {
                com.example.yumoflatimagemanager.ui.components
                    .releaseImageCachesOnTrimMemory(runningCritical = true)
            }
        })
    }

    /**
     * 注册云图 `yumocloud://` 的 Coil 加载器，使云图与本地图共用同一套渲染路径
     * （[com.example.yumoflatimagemanager.ui.components.PixelArtAsyncImage]），无需改网格/卡片。
     *
     * 缓存显式配置（此前全走 Coil 默认，见 docs/perf/image-loading.md）：
     * - 内存 25% 堆：比 Coil 2.5 默认 20% 多留余量，缓解大相册滚动时 LRU 逐出导致的"滚回闪白"；
     *   **红线**：内存峰值不得超过基线 120%（基线见 docs/perf），超了先回落 20%。
     * - 磁盘固定 300MB：默认是"空闲空间 2%"（存储紧张时几乎无效）；300MB 约容 5000+ 条缩略图。
     *   内存策略保持默认，不改 crossfade（自绘渲染器用 execute()，不走 Coil transition）。
     */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .components { add(CloudImageFetcher.Factory(thumbHttpClient)) }
            .memoryCache {
                coil.memory.MemoryCache.Builder(this)
                    .maxSizePercent(0.25)
                    .build()
            }
            .diskCache {
                coil.disk.DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(300L * 1024 * 1024)
                    .build()
            }
            .build()

    companion object {
        lateinit var appContext: Context
            private set

        /** 云缩略图走独立 OkHttp（短超时，缩略图小、失败可回退占位）。 */
        private val thumbHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                .build()
        }

        /**
         * 测试专用：让 TestApplication 能在不继承 AppApplication（从而避开前台 Service /
         * WorkManager 注册）的前提下，把全局 Context 指到 Robolectric 的模拟环境。
         * 生产代码永不调用；显式函数而非 internal set，便于 grep 审计与避免误写。
         */
        @VisibleForTesting
        internal fun setAppContextForTest(context: Context) {
            appContext = context
        }
    }
}
