package com.example.yumoflatimagemanager.macrobenchmark

/** 被测 App 的包名（benchmark 变体无 applicationIdSuffix，与 release 一致）。 */
object Targets {
    const val PACKAGE = "com.example.yumoflatimagemanager"
    /** App 冷启动主界面（唯一 Activity）。 */
    const val ACTIVITY = "com.example.yumoflatimagemanager.MainActivity"
    /** 首页「所有」相册卡片的可见文字（用于点进大相册做滚动测试）。 */
    const val ALL_ALBUM_LABEL = "所有"
}
