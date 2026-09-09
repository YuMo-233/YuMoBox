package com.example.yumoflatimagemanager

import android.app.Application
import android.content.Context
import com.example.yumoflatimagemanager.startup.BackgroundInitService

class AppApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        appContext = this
        BackgroundInitService.start(this)
    }

    companion object {
        lateinit var appContext: Context
            private set
    }
}
