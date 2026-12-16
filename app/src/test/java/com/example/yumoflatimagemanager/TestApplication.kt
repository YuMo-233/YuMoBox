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
    }
}
