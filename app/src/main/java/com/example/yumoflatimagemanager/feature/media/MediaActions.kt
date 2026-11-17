package com.example.yumoflatimagemanager.feature.media

/**
 * 媒体域对外契约：整库刷新、存储权限、网格列数、滚动位置与"移动/待操作"标记。
 *
 * 由 MainViewModel 以 Kotlin 接口委托（`by`）持有；实现见
 * [com.example.yumoflatimagemanager.feature.media.manager.MediaActionsImpl]。
 *
 * 约定（ADR 0023）：媒体域新增能力一律先加到本接口，不再直接往 MainViewModel 里加方法。
 */
interface MediaActions {

    // ── 整库刷新 ────────────────────────────────────────────────────
    /** 重载媒体库与相册数据；[onDone] 在主线程回调（UI 可据此收起下拉刷新） */
    fun refreshMedia(onDone: (() -> Unit)? = null)

    /** 权限变更后重新加载媒体（等价于 refreshMedia，语义更明确） */
    fun loadMediaData()

    /**
     * 回到前台（RESUMED）时的刷新：已加载过则只重算相册快照、不重扫全库。
     * 避免"每次回前台都全量查 MediaStore"拖慢热启动/返回首页（MediaStore 变化有 Observer 兜底）。
     */
    fun refreshOnResumeIfLoaded()

    /** 手动刷新随机排序（同步全局随机配置到当前相册后重排） */
    fun triggerRandomRefresh()

    // ── 存储权限 ────────────────────────────────────────────────────
    fun hasRequiredPermissions(): Boolean
    fun requestPermission()

    /** 用户授予存储权限后的收尾：清配置缓存、恢复标签状态、重算网格列数 */
    fun onStoragePermissionGranted()

    // ── 网格列数与滚动 ──────────────────────────────────────────────
    /** 按当前屏幕方向重算主页面（相册列表）网格列数 */
    fun updateAlbumsGridColumnCountForOrientation()
    fun saveGridScroll(firstIndex: Int, firstOffset: Int)
    fun loadGridScroll(): Pair<Int, Int>
    fun clearSavedScrollPosition()
    fun clearScrollPositionOnAppRestart()
    fun updateScrollPosition(isNearTop: Boolean)

    // ── 移动/待操作标记 ─────────────────────────────────────────────
    fun addMovedImageName(name: String)
    fun clearMovedImages()
}
