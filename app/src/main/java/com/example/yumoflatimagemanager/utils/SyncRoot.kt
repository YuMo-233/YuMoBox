package com.example.yumoflatimagemanager.utils

import com.example.yumoflatimagemanager.DebugEnv

/**
 * 云同步根目录名的唯一出口。
 *
 * 为什么存在：本地 `/sdcard/<名字>/` 与云端 OneDrive 根下的同名目录，是同一套同步布局的两端，
 * 必须取同一个名字。Debug 版用 `YuMoBox_Debug` 与正式版 `YuMoBox` 彻底隔离——两版的本地路径、
 * 配置、缓存、DB、日志互不读写（DB/SharedPreferences 已由 applicationIdSuffix 自动隔离，本地目录名
 * 与云端目录名靠这里收口）。
 *
 * release 下 [DebugEnv.isDebug] 恒为 false，故发布版行为零变化。
 */
object SyncRoot {
    const val RELEASE_ROOT = "YuMoBox"
    const val DEBUG_ROOT = "YuMoBox_Debug"

    /** 本地外部存储下的目录名，同时也是云端同名根目录名。 */
    val ROOT_NAME: String get() = if (DebugEnv.isDebug) DEBUG_ROOT else RELEASE_ROOT
}
