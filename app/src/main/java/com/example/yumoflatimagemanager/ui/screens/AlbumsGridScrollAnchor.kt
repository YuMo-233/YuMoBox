package com.example.yumoflatimagemanager.ui.screens

/**
 * 主页相册网格「扁平 item 索引 ↔ 相册 id」的纯函数换算（无 Compose / 无 Android 依赖，可纯 JVM 测）。
 *
 * 为什么要这层：`LazyVerticalGrid.firstVisibleItemIndex` 是**扁平 item 下标**，它的含义随列数变化——竖屏
 * 3 列、横屏 5 列时，同一个下标在网格里指向的是不同相册。把滚动位只存成裸下标，横竖屏切换后回来就会落到
 * 另一个相册上（列数漂移）。改存「顶部可见相册的 id」即可在任意列数下稳定找回同一张卡。
 *
 * 网格 item 布局（顺序固定，见 AlbumsScreen 的 `content = { ... }`）：
 * ```
 *   0                    : 「主要相册」标题（跨整行）
 *   1 .. mainCount       : mainAlbums[0 .. mainCount-1]
 *   mainCount+1          : 「我的相册」标题（跨整行）
 *   mainCount+2 ..       : customAlbums[0 .. customCount-1]（即 visibleCustomAlbums）
 *   …（末尾可能一张「新建相册」卡，非相册、无 id）
 * ```
 * 标题项与新建卡都不对应相册，[albumIdAt] 对它们返回 null（恢复时回退到下标方案）。
 */
object AlbumsGridScrollAnchor {

    /** 扁平 item 下标 → 该位置的相册 id；落在标题项/新建卡/越界时为 null。 */
    fun albumIdAt(index: Int, mainIds: List<String>, customIds: List<String>): String? {
        if (index <= 0) return null // 0 = 「主要相册」标题
        val mainCount = mainIds.size
        if (index <= mainCount) return mainIds[index - 1] // 1..mainCount
        if (index == mainCount + 1) return null // 「我的相册」标题
        val customIndex = index - (mainCount + 2) // 0-based into customIds
        if (customIndex in customIds.indices) return customIds[customIndex]
        return null // 末尾新建卡或越界
    }

    /** 相册 id → 它在扁平 item 列表里的下标；不在列表内（被删/被过滤）时为 null。 */
    fun indexOfAlbum(albumId: String, mainIds: List<String>, customIds: List<String>): Int? {
        val mainIndex = mainIds.indexOf(albumId)
        if (mainIndex >= 0) return mainIndex + 1 // main 从下标 1 开始
        val customIndex = customIds.indexOf(albumId)
        if (customIndex >= 0) return mainIds.size + 2 + customIndex // 跳过两段标题
        return null
    }

    /**
     * 「我的相册」标题行在扁平 item 列表里的下标（= 主要相册数 + 1，跳过「主要相册」标题）。
     * 「显示全部」的回位动作用它当 `animateScrollToItem` 的目标。
     * 该行恒在两段标题之后、自定义相册之前，所以筛选态改变可见自定义相册数**不影响**本下标。
     */
    fun filterRowIndex(mainAlbumCount: Int): Int = mainAlbumCount + 1

    /**
     * 引导条（相册列表**最后一项**，Item 385）在扁平 item 列表里的下标。
     * 它是网格的最后一个 item（非相册、无 id，[albumIdAt] 对它返回 null），不是贴屏浮层。
     */
    fun filterGuideIndex(
        mainCount: Int,
        customVisibleCount: Int,
        hasCreateCard: Boolean,
    ): Int = mainCount + 2 + customVisibleCount + if (hasCreateCard) 1 else 0
}