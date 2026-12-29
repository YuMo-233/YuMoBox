package com.example.yumoflatimagemanager.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.yumoflatimagemanager.ui.screens.SettingsEntry
import com.example.yumoflatimagemanager.ui.screens.Screen

/** 本次页面切换的导航方向，决定 ScreenTransitions 用哪一组转场。 */
enum class NavDirection {
    /** 进入更深层级：新页从右入、旧页向左出 */
    Forward,
    /** 返回上层：新页从左入、旧页向右出 */
    Back,
}

/**
 * 屏幕管理器，负责处理屏幕导航相关的逻辑
 */
interface ScreenManager {
    // 当前显示的屏幕
    var currentScreen: Screen

    // 本次导航方向（与 currentScreen 同一次写入，供 AnimatedVisibility 选择转场）
    val navDirection: NavDirection
    
    // 切换到相册列表屏幕
    fun navigateToAlbums()
    
    // 切换到相册详情屏幕
    fun navigateToAlbumDetail()

    // 切换到设置一级页（入口列表）
    fun navigateToSettings()

    // 切换到设置二级页（Item 349 方案 B）
    fun navigateToSettingsEntry(entry: SettingsEntry)

    // 从云盘中心进阿里云盘应用内登录页（Item 388 第 4 步）
    fun navigateToAliyunLogin()
    
    // 切换到关于页面
    fun navigateToAbout()
    
    // 切换到分类相册编辑页面
    fun navigateToAlbumEdit()

    // 切换到软件内更新页面
    fun navigateToUpdate()
    
    // 处理返回按钮点击
    fun handleBackPress()
}

/**
 * ScreenManager的具体实现
 */
class ScreenManagerImpl : ScreenManager {
    override var currentScreen: Screen by mutableStateOf(Screen.Albums)

    override var navDirection: NavDirection by mutableStateOf(NavDirection.Forward)
        private set

    /**
     * 屏幕层级深度：方向由「目标比当前深 = 前进，否则 = 返回」推出。
     * 不按 navigateToXxx 方法名硬编码，因为 navigateToSettings / navigateToAlbums / navigateToAbout
     * 既可前进也可返回（设置二级页回一级页、更新页回关于页、相册详情回相册列表等）。
     */
    private fun depthOf(screen: Screen): Int = when (screen) {
        is Screen.Albums -> 0
        is Screen.AlbumDetail, is Screen.Settings, is Screen.About, is Screen.AlbumEdit -> 1
        is Screen.Update -> 2
        is Screen.SettingsAliyunLogin -> 3
        is Screen.SettingsAccounts,
        is Screen.SettingsCloudMedia,
        is Screen.SettingsCloudCenter,
        is Screen.SettingsRandomSort,
        is Screen.SettingsTagRecycle,
        is Screen.SettingsPixelArt,
        is Screen.SettingsAppearance -> 2
    }

    /** 方向先写、屏幕后写：同一次状态更新里提交，AnimatedVisibility 读到的就是本次方向。 */
    private fun navigate(target: Screen) {
        navDirection = if (depthOf(target) >= depthOf(currentScreen)) {
            NavDirection.Forward
        } else {
            NavDirection.Back
        }
        currentScreen = target
    }
    
    override fun navigateToAlbums() {
        navigate(Screen.Albums)
    }
    
    override fun navigateToAlbumDetail() {
        navigate(Screen.AlbumDetail)
    }

    /** 进入设置的默认落地页 = 一级页入口列表（Item 349 方案 B） */
    override fun navigateToSettings() {
        navigate(Screen.Settings)
    }

    override fun navigateToSettingsEntry(entry: SettingsEntry) {
        navigate(
            when (entry) {
                SettingsEntry.ACCOUNT -> Screen.SettingsAccounts
                SettingsEntry.CLOUD_CENTER -> Screen.SettingsCloudCenter
                SettingsEntry.CLOUD_MEDIA -> Screen.SettingsCloudMedia
                SettingsEntry.RANDOM_SORT -> Screen.SettingsRandomSort
                SettingsEntry.TAG_RECYCLE -> Screen.SettingsTagRecycle
                SettingsEntry.PIXEL_ART -> Screen.SettingsPixelArt
                SettingsEntry.APPEARANCE -> Screen.SettingsAppearance
            }
        )
    }

    override fun navigateToAliyunLogin() {
        navigate(Screen.SettingsAliyunLogin)
    }
    
    override fun navigateToAbout() {
        navigate(Screen.About)
    }
    
    override fun navigateToAlbumEdit() {
        navigate(Screen.AlbumEdit)
    }

    override fun navigateToUpdate() {
        navigate(Screen.Update)
    }

    override fun handleBackPress() {
        // 根据当前屏幕决定返回行为
        when (currentScreen) {
            is Screen.SettingsAliyunLogin -> {
                // 阿里云盘登录页返回云盘中心（比回设置一级页更贴近入口）
                navigate(Screen.SettingsCloudCenter)
            }
            is Screen.AlbumDetail -> {
                // 从相册详情页返回相册列表
                navigateToAlbums()
            }
            is Screen.SettingsAccounts, is Screen.SettingsCloudMedia, is Screen.SettingsCloudCenter,
            is Screen.SettingsRandomSort, is Screen.SettingsTagRecycle, is Screen.SettingsPixelArt,
            is Screen.SettingsAppearance -> {
                // 设置二级页：返回一级页入口列表（Item 349）
                navigateToSettings()
            }
            is Screen.Settings -> {
                // 从设置一级页返回相册列表
                navigateToAlbums()
            }
            is Screen.About -> {
                // 从关于页返回相册列表
                navigateToAlbums()
            }
            is Screen.AlbumEdit -> {
                navigateToAlbums()
            }
            is Screen.Update -> {
                // 从更新页返回关于页（入口在「关于」页）
                navigate(Screen.About)
            }
            is Screen.Albums -> {
                // 在相册列表页，通常是退出应用或执行其他操作
                // 这里我们只记录日志，实际的退出应用逻辑应该在Activity中处理
                println("Back pressed on Albums screen")
            }
        }
    }
}

/**
 * 在Compose中创建ScreenManager实例的辅助函数
 */
fun createScreenManager(): ScreenManager {
    return ScreenManagerImpl()
}
