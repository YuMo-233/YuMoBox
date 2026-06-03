package com.example.yumoflatimagemanager

import android.app.Application
import com.example.yumoflatimagemanager.startup.BackgroundInitService

class AppApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        // 非关键初始化移到后台Service，不阻塞启动
        BackgroundInitService.start(this)
    }
}