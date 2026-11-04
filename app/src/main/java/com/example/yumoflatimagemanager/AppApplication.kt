package com.example.yumoflatimagemanager

import android.app.Application
import android.content.Context
import androidx.annotation.VisibleForTesting
import com.example.yumoflatimagemanager.startup.BackgroundInitService
import com.example.yumoflatimagemanager.sync.CloudSyncForegroundTrigger

class AppApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        appContext = this
        BackgroundInitService.start(this)
        CloudSyncForegroundTrigger.register(this)
    }

    companion object {
        lateinit var appContext: Context
            private set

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
