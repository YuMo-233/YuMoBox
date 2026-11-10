package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.sync.media.MediaCloudActions

/**
 * 云媒体状态角标（阶段二）：把"这张图/这个相册在本地↔云端关系里的状态"画成一个小圆角标。
 *
 * 口径来自 `docs/cloud-media-icon-standard.md`（对齐 OneDrive Files On-Demand 的三态 + 传输态）：
 * - [CLOUD_ONLY] 仅联机 → 蓝色云朵轮廓
 * - [LOCAL_AVAILABLE] 本地可用（本地有 + 云端有）→ 绿色勾
 * - [PINNED] 始终保留（固定到本机）→ 绿色实心圆 + 白勾
 * - [SYNCING] 正在同步 → 云 + 同步箭头
 * - [ERROR] 同步错误 → 红圈 + 白叉
 * - [MIXED] 文件夹混合态（部分本地部分云端）→ 蓝云 + 角标
 *
 * 判定逻辑抽成纯函数（[badgeForImage] / [badgeForAlbum]），便于单测；绘制抽成 [CloudStatusBadge]。
 */
enum class MediaCloudBadge {
    CLOUD_ONLY,
    LOCAL_AVAILABLE,
    PINNED,
    SYNCING,
    ERROR,
    MIXED
}

/**
 * 单张图的角标判定（纯函数）。
 * @param cloudStateOfAlbum 该图所属相册的意图状态（PINNED/RELEASED/其它）
 */
fun badgeForImage(
    image: ImageItem,
    cloudStateOfAlbum: String? = null,
    syncing: Boolean = false,
    failed: Boolean = false
): MediaCloudBadge? {
    if (failed) return MediaCloudBadge.ERROR
    if (syncing) return MediaCloudBadge.SYNCING
    if (image.isCloudOnly) return MediaCloudBadge.CLOUD_ONLY
    // 本地有文件：若所属相册被"固定到本机"→ Pinned；否则若与云有关联（已下载的云图）→ 本地可用
    if (cloudStateOfAlbum == MediaCloudActions.STATE_PINNED) return MediaCloudBadge.PINNED
    return if (image.remoteId != null) MediaCloudBadge.LOCAL_AVAILABLE else null
}

/**
 * 相册卡片的角标判定（纯函数）。
 * @param localCount 相册内本地文件数
 * @param cloudCount 相册内云图（未下载）数
 * @param isLinked 是否已接入云端（**不能只看 cloudDriveId**：本地相册接入后该字段仍为空，
 *                 且全部已下载的相册云图列表为空，故由调用方用 `isCloudLinked` 判定后传入）
 */
fun badgeForAlbum(
    album: Album,
    localCount: Int,
    cloudCount: Int,
    cloudStateOfAlbum: String? = null,
    isLinked: Boolean = album.cloudDriveId != null
): MediaCloudBadge? {
    // 纯云相册（云端有、本机无同名本地目录）
    if (album.type == AlbumType.CLOUD) return MediaCloudBadge.CLOUD_ONLY
    // 本地相册：未接入云端 → 不画
    if (!isLinked) return null
    // 已接入：按子项聚合（官方无文件夹态定义，本项目自定，见标准文档 §2）
    if (cloudStateOfAlbum == MediaCloudActions.STATE_PINNED) return MediaCloudBadge.PINNED
    return when {
        localCount > 0 && cloudCount > 0 -> MediaCloudBadge.MIXED
        localCount == 0 && cloudCount > 0 -> MediaCloudBadge.CLOUD_ONLY
        else -> MediaCloudBadge.LOCAL_AVAILABLE
    }
}

/** 角标配色与图标（按状态）。 */
private fun badgeStyle(badge: MediaCloudBadge): Triple<Color, androidx.compose.ui.graphics.vector.ImageVector, Color> =
    when (badge) {
        MediaCloudBadge.CLOUD_ONLY -> Triple(Color(0xFF2B7CD3), Icons.Default.Cloud, Color.White)
        MediaCloudBadge.LOCAL_AVAILABLE -> Triple(Color(0xFF34A853), Icons.Default.Check, Color.White)
        MediaCloudBadge.PINNED -> Triple(Color(0xFF1E8E3E), Icons.Default.Star, Color.White)
        MediaCloudBadge.SYNCING -> Triple(Color(0xFF2B7CD3), Icons.Default.CloudSync, Color.White)
        MediaCloudBadge.ERROR -> Triple(Color(0xFFD93025), Icons.Default.Close, Color.White)
        MediaCloudBadge.MIXED -> Triple(Color(0xFF2B7CD3), Icons.Default.Cloud, Color.White)
    }

/**
 * 云状态角标：小圆形底 + 白色图标。挂在卡片/网格单元的一角。
 * `contentDescription` 带状态名，便于无人调试 dump 断言。
 */
@Composable
fun CloudStatusBadge(
    badge: MediaCloudBadge,
    modifier: Modifier = Modifier,
    sizeDp: Int = 18
) {
    val (bg, icon, tint) = badgeStyle(badge)
    Box(
        modifier = modifier
            .size(sizeDp.dp)
            .background(color = bg, shape = CircleShape),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = "云状态:$badge",
            tint = tint,
            modifier = Modifier.size((sizeDp - 6).dp)
        )
    }
}
