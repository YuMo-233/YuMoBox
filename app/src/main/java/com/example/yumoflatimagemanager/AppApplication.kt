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
     */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this)
            .components { add(CloudImageFetcher.Factory(thumbHttpClient)) }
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
