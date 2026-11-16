package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

import com.example.yumoflatimagemanager.ui.theme.Radius
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.ui.theme.StatusColors
import com.example.yumoflatimagemanager.R
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ImageItem
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun AlbumCard(
    album: Album,
    onAlbumClick: (Album) -> Unit,
    onAlbumSelect: (Album) -> Unit,
    onAlbumLongClick: (Album) -> Boolean,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    allAlbumCoverImages: List<ImageItem>? = null,
    /**
     * 指定用哪张媒体作为封面（走 [MediaThumb] 三态：本地视频抽首帧 / 本地图直解 / 云图缩略图）。
     * **"视频"等可能全视频的虚拟相册必须传它**——否则退回 `album.coverUri` 走只认图片的
     * `PixelArtAsyncImage`，抽帧失败时那个 uri 是视频 `content://`，Coil 解不出 → 黑屏
     * （真机反馈："视频"相册封面始终黑）。
     */
    coverImageItem: ImageItem? = null,
    /** 云状态角标（阶段二）。null = 不画（纯本地未接入相册）。 */
    cloudBadge: MediaCloudBadge? = null
) {
    var imageLoadError by remember { mutableStateOf(false) }
    val hapticFeedback = LocalHapticFeedback.current

    val baseStrokeColor = if (album.type == AlbumType.MAIN || album.type == AlbumType.GROUPED) {
        MaterialTheme.colorScheme.secondary
    } else {
        MaterialTheme.colorScheme.tertiary
    }
    val isPrivate = album.isPrivate

    val handleClick = {
        if (isSelectionMode) {
            onAlbumSelect(album)
        } else {
            onAlbumClick(album)
        }
    }

    val handleLongPress = {
        val consumed = onAlbumLongClick(album)
        if (consumed) {
            hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(160.dp)
            .combinedClickable(
                onClick = handleClick,
                onLongClick = handleLongPress
            )
            .border(
                width = 2.dp,
                color = baseStrokeColor,
                shape = RoundedCornerShape(20.dp)
            ),
        shape = RoundedCornerShape(20.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.65f)
            ) {
                if (coverImageItem != null) {
                    // 首选：调用方指定了封面项 → 走 MediaThumb 三态（视频抽帧/云图缩略图/本地图直解），
                    // 底层铺占位，失败也不黑屏。
                    MediaThumb(
                        image = coverImageItem,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else if (imageLoadError || (album.coverUri == null)) {
                    Image(
                        painter = painterResource(id = album.coverImage),
                        contentDescription = album.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else if (album.id == "all") {
                    val images = allAlbumCoverImages
                    if (images != null && images.isNotEmpty()) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(modifier = Modifier.weight(1f)) {
                                if (images.isNotEmpty()) {
                                    Box(modifier = Modifier.weight(1f)) {
                                        MediaThumb(
                                            image = images[0],
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                } else {
                                    Box(modifier = Modifier.weight(1f))
                                }
                                if (images.size > 1) {
                                    Box(modifier = Modifier.weight(1f)) {
                                        MediaThumb(
                                            image = images[1],
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                } else {
                                    Box(modifier = Modifier.weight(1f))
                                }
                            }
                            Row(modifier = Modifier.weight(1f)) {
                                if (images.size > 2) {
                                    Box(modifier = Modifier.weight(1f)) {
                                        MediaThumb(
                                            image = images[2],
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                } else {
                                    Box(modifier = Modifier.weight(1f))
                                }
                                if (images.size > 3) {
                                    Box(modifier = Modifier.weight(1f)) {
                                        MediaThumb(
                                            image = images[3],
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                } else {
                                    Box(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    } else {
                        Image(
                            painter = painterResource(id = album.coverImage),
                            contentDescription = album.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                } else {
                    PixelArtAsyncImage(
                        model = album.coverUri,
                        contentDescription = album.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                // 云状态角标（左下，避开右上"私"角标）：仅联机/本地可用/固定/混合
                if (cloudBadge != null) {
                    CloudStatusBadge(
                        badge = cloudBadge,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(Spacing.xs)
                    )
                }

                if (isPrivate) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(Spacing.xs)
                            .size(20.dp)
                            .background(
                                color = StatusColors.PrivateBadge,
                                shape = RoundedCornerShape(Radius.sm)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "私",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1
                        )
                    }
                }

                if (isSelectionMode && isSelected) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(Spacing.xs)
                            .size(24.dp)
                            .background(
                                color = MaterialTheme.colorScheme.primary,
                                shape = RoundedCornerShape(12.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Filled.Check,
                            contentDescription = "已选中",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.35f),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = album.name,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = "${album.count} 个项目",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
