package com.example.yumoflatimagemanager.ui.screens

/**
 * 「我的相册」分区标题三态过滤（ALL/LOCAL/CLOUD）的纯逻辑。
 * 不放进 Composable 是为了让单测不依赖 Compose 环境。
 */
enum class CustomAlbumFilter {
    ALL,
    LOCAL,
    CLOUD;

    /** 持久化值：与 PreferencesManager 键 albums_custom_filter_state 同存，非法值由 [fromPersisted] 回落 [ALL]。 */
    fun toPersisted(): String = name

    companion object {
        fun fromPersisted(value: String): CustomAlbumFilter =
            runCatching { valueOf(value) }.getOrDefault(ALL)
    }
}

/**
 * 按当前过滤态筛「我的相册」网格。云相册判定口径与 AlbumsScreen.badgeFor 的 linked 完全一致：
 * type == CLOUD 或已接入云端（isCloudLinked）。
 * 已接入云的混合相册算云相册（LOCAL 态下消失）。
 */
fun filterCustomAlbums(
    albums: List<com.example.yumoflatimagemanager.data.Album>,
    state: CustomAlbumFilter,
    isCloud: (com.example.yumoflatimagemanager.data.Album) -> Boolean,
): List<com.example.yumoflatimagemanager.data.Album> = when (state) {
    CustomAlbumFilter.ALL -> albums
    CustomAlbumFilter.LOCAL -> albums.filterNot { isCloud(it) }
    CustomAlbumFilter.CLOUD -> albums.filter { isCloud(it) }
}

/**
 * 整行点击切到下一态。没有云相册（hasCloudAlbum=false）时标题整行不可点，恒回 [CustomAlbumFilter.ALL]。
 */
fun nextCustomAlbumFilter(state: CustomAlbumFilter, hasCloudAlbum: Boolean): CustomAlbumFilter =
    if (!hasCloudAlbum) CustomAlbumFilter.ALL else when (state) {
        CustomAlbumFilter.ALL -> CustomAlbumFilter.LOCAL
        CustomAlbumFilter.LOCAL -> CustomAlbumFilter.CLOUD
        CustomAlbumFilter.CLOUD -> CustomAlbumFilter.ALL
    }
