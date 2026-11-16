package com.example.yumoflatimagemanager

import android.app.Application
import android.content.Context
import androidx.annotation.VisibleForTesting
import coil.ImageLoader
import coil.ImageLoaderFactory
import com.example.yumoflatimagemanager.startup.BackgroundInitService
import com.example.yumoflatimagemanager.sync.CloudSyncForegroundTrigger
import com.example.yumoflatimagemanager.sync.media.CloudImageFetcher
import okhttp3.OkHttpClient

class AppApplication : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        appContext = this
        BackgroundInitService.start(this)
        CloudSyncForegroundTrigger.register(this)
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
