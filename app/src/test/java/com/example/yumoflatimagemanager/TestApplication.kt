package com.example.yumoflatimagemanager

import android.app.Application

/**
 * 测试用 Application（ADR 0029）。
 *
 * 刻意**不继承 [AppApplication]**：一旦继承，Robolectric 实例化时会执行其 onCreate，
 * 触发 BackgroundInitService（前台服务 + 通知）与 CloudSyncForegroundTrigger（WorkManager 注册）。
 * 这里只复刻文件层真正依赖的唯一副作用——注入全局 appContext。
 *
 * 全局启用见 app/src/test/resources/robolectric.properties。
 */
class TestApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        AppApplication.setAppContextForTest(this)
        if (java.io.File.separatorChar == '\\') {
            // Windows JDK 的 fileKey 为空。用测试缓存里的硬链接比对 NTFS 文件身份，
            // 不写入测试媒体，不以名称、时间或大小猜测身份。
            com.example.yumoflatimagemanager.sync.media.CloudRemovalLedger.testFileKey = ::volumeKey
        }
    }

    private val keys = mutableListOf<java.nio.file.Path>()

    @Synchronized
    private fun volumeKey(file: java.io.File): String {
        val source = file.toPath()
        val key = keys.firstOrNull { java.nio.file.Files.isSameFile(it, source) } ?: run {
            val alias = cacheDir.toPath().resolve(java.util.UUID.randomUUID().toString())
            java.nio.file.Files.createLink(alias, source).also { keys.add(it) }
        }
        return key.fileName.toString()
    }
}
