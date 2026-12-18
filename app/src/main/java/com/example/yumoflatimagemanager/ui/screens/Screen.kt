package com.example.yumoflatimagemanager.ui.screens

/**
 * 屏幕类型密封类，用于表示应用程序的不同屏幕
 */
sealed class Screen {
    /**
     * 相册列表屏幕
     */
    object Albums : Screen()
    
    /**
     * 相册详情屏幕
     */
    object AlbumDetail : Screen()

    /**
     * 设置一级页（入口列表，Item 349 方案 B）
     */
    object Settings : Screen()

    /**
     * 关于页面
     */
    object About : Screen()

    /**
     * 分类相册编辑页面
     */
    object AlbumEdit : Screen()

    /**
     * 软件内更新页面（Item 357）
     */
    object Update : Screen()

    // ---- 设置二级页（Item 349 方案 B）：每个入口一页，返回键回 [Settings] ----

    /** 账户与同步（微软账户 + 云端同步） */
    object SettingsAccounts : Screen()

    /** 云媒体（已接入云端的相册） */
    object SettingsCloudMedia : Screen()

    /** 云盘中心（多账号管理，ADR 0057 阶段 3） */
    object SettingsCloudCenter : Screen()

    /** 阿里云盘应用内登录（Item 388 第 4 步：从云盘中心进入，返回回云盘中心） */
    object SettingsAliyunLogin : Screen()

    /** 随机排序 */
    object SettingsRandomSort : Screen()

    /** 标签回收站 */
    object SettingsTagRecycle : Screen()

    /** 像素画兼容 */
    object SettingsPixelArt : Screen()

    /** 外观与显示（主题 + 滚动条常驻） */
    object SettingsAppearance : Screen()
}

/** 是否属于「设置」域（一级页 + 二级页 + 云盘登录页）：用于抽屉关闭、状态条标签等设置域判断。 */
fun Screen.isSettingsDomain(): Boolean = when (this) {
    is Screen.Settings,
    is Screen.SettingsAccounts,
    is Screen.SettingsCloudMedia,
    is Screen.SettingsCloudCenter,
    is Screen.SettingsAliyunLogin,
    is Screen.SettingsRandomSort,
    is Screen.SettingsTagRecycle,
    is Screen.SettingsPixelArt,
    is Screen.SettingsAppearance -> true
    else -> false
}

/** 是否设置域内子页（非一级页）。 */
val Screen.isSettingsSubPage: Boolean
    get() = isSettingsDomain() && this !is Screen.Settings
