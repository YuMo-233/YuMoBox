package com.example.yumoflatimagemanager

import android.app.Application
import android.content.Context
import coil.Coil
import coil.ImageLoader
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.example.yumoflatimagemanager.media.ThumbnailCache
import com.example.yumoflatimagemanager.startup.BackgroundInitService

class AppApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        appContext = this

        // 网格/封面的清晰图缓存预算（ADR 0001）：内存 25%→30%，磁盘 500MB 上限。
        // 原先用 Coil 默认缓存（~25% 堆 + 存储 2% 随空间），大相册穿越大时被 LRU 逐出，
        // 滚回旧区域重新整图解码 → "闪白"。固定预算 + 提升到 30%，与缩略图层级配合。
        Coil.setImageLoader(
            ImageLoader.Builder(this)
                .memoryCache {
                    MemoryCache.Builder(this)
                        .maxSizePercent(0.30)
                        .build()
                }
                .diskCache {
                    DiskCache.Builder()
                        .directory(cacheDir.resolve("coil_cache"))
                        .maxSizeBytes(500L * 1024 * 1024)
                        .build()
                }
                .build()
        )

        // 统一缩略图缓存（第一层显示机制，见 docs/adr/0001）
        ThumbnailCache.initialize(this)

        BackgroundInitService.start(this)
    }

    companion object {
        lateinit var appContext: Context
            private set
    }
}
