package com.example.yumoflatimagemanager

import android.app.Application
import android.content.Context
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
    }
}
