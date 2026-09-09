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

import com.example.yumoflatimagemanager.R
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.media.SimpleImageEngine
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
    allAlbumCoverImages: List<ImageItem>? = null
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
                if (imageLoadError || (album.coverUri == null)) {
                    Image(
                        painter = painterResource(id = album.coverImage),
                        contentDescription = album.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else if (album.id == "all") {
                    val images = allAlbumCoverImages
                    if (images != null && images.isNotEmpty()) {
                        // 封面补 targetSize（ADR 0001）：此前无 size 会整图解码（封面色开内存大头）；
                        // 用小格 270、普通封面 338，与详情网格同尺寸 → 共享 Coil 磁盘/内存缓存
                        val smallCoverSize = SimpleImageEngine.getGridImageSize(5) // 270
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(modifier = Modifier.weight(1f)) {
                                if (images.isNotEmpty()) {
                                    Box(modifier = Modifier.weight(1f)) {
                                        PixelArtAsyncImage(
                                            model = images[0].uri,
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            targetSize = smallCoverSize,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                } else {
                                    Box(modifier = Modifier.weight(1f))
                                }
                                if (images.size > 1) {
                                    Box(modifier = Modifier.weight(1f)) {
                                        PixelArtAsyncImage(
                                            model = images[1].uri,
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            targetSize = smallCoverSize,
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
                                        PixelArtAsyncImage(
                                            model = images[2].uri,
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            targetSize = smallCoverSize,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    }
                                } else {
                                    Box(modifier = Modifier.weight(1f))
                                }
                                if (images.size > 3) {
                                    Box(modifier = Modifier.weight(1f)) {
                                        PixelArtAsyncImage(
                                            model = images[3].uri,
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            targetSize = smallCoverSize,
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
                    val coverSize = SimpleImageEngine.getGridImageSize(4) // 338，与 4 列详情网格共享缓存
                    PixelArtAsyncImage(
                        model = album.coverUri,
                        contentDescription = album.name,
                        contentScale = ContentScale.Crop,
                        targetSize = coverSize,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                if (isPrivate) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(20.dp)
                            .background(
                                color = Color(0xFFFF6B6B),
                                shape = RoundedCornerShape(10.dp)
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
                            .padding(6.dp)
                            .size(24.dp)
                            .background(
                                color = MaterialTheme.colorScheme.primary,
                                shape = RoundedCornerShape(12.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Check,
                            contentDescription = "已选中",
                            tint = Color.White,
                            modifier = Modifier.size(14.dp)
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
