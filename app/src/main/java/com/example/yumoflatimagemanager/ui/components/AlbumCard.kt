package com.example.yumoflatimagemanager.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.ui.platform.LocalDensity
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
    coverImageItem: ImageItem? = album.coverItem?.takeIf { it.uri == album.coverUri },
    /** 云状态角标（阶段二）。null = 不画（纯本地未接入相册）。 */
    cloudBadge: MediaCloudBadge? = null,
    /** 云盘账号角标（阶段三）：非 null 时替换单一蓝角标，显示「服务商 + 账号」（重复副本再加「两份副本」）。 */
    cloudAccountBadge: CloudAlbumBadge? = null,
    /**
     * 封面**完全显示**回调（首页封面耗时埋点用，见 [com.example.yumoflatimagemanager.startup.HomeCoverMilestone]）。
     * 单封面卡在唯一封面加载完成时回调一次；「所有」2×2 拼图卡在**四格全部**就位时回调一次。
     * 走静态资源图（无 coverUri / 加载失败退回）的卡，视为立即完成。
     */
    onCoverLoaded: (() -> Unit)? = null,
    /** 是否允许发起新解码（首页快速甩动时 false：已解码封面直出，未缓存的等停稳再解）。 */
    allowNewDecode: Boolean = true,
    /** 当前滚动档位，仅用于解码并发限流。 */
    decodeMode: com.example.yumoflatimagemanager.ui.performance.ScrollLoadMode =
        com.example.yumoflatimagemanager.ui.performance.ScrollLoadMode.LOAD,
) {
    var imageLoadError by remember { mutableStateOf(false) }
    val hapticFeedback = LocalHapticFeedback.current

    // 封面完成只上报一次（无论哪条分支先完成）；用 remember 使同一卡片实例内幂等。
    val coverLoadedReported = remember { mutableStateOf(false) }
    val reportCoverLoadedOnce = {
        if (!coverLoadedReported.value) {
            coverLoadedReported.value = true
            onCoverLoaded?.invoke()
        }
    }
    // 封面解码失败 → 退回相册自带的静态封面图。原来失败就一直显示灰底占位，
    // 用户看到的是一块空卡；而"落定"又被算成已完成，指标好看画面却没东西。
    var coverDecodeFailed by remember { mutableStateOf(false) }
    val settleCover: (Boolean) -> Unit = { ok ->
        if (!ok) coverDecodeFailed = true
        reportCoverLoadedOnce()
    }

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
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.65f)
            ) {
                // 封面解码目标尺寸（像素）：取 Box 的长边。此前不传 targetSize → Coil 按原图尺寸
                // 整张解码去填这张小卡，是内存与冷启动耗时的浪费。Crop 显示下方格短边由长边决定。
                val coverTargetPx = with(LocalDensity.current) {
                    maxOf(maxWidth, maxHeight).roundToPx().coerceAtLeast(1)
                }
                // 2×2 拼图每格约为一半宽高
                val tileTargetPx = (coverTargetPx / 2).coerceAtLeast(1)
                if (coverImageItem != null) {
                    // 首选：调用方指定了封面项 → 走 MediaThumb 三态（视频抽帧/云图缩略图/本地图直解），
                    // 底层铺占位，失败也不黑屏。
                    // 埋点用 onSettled 而非 onLoaded：解码失败的封面不会调 onLoaded，用它会让
                    // "等全部封面"永远等不到、只能靠超时兜底，指标就变成兜底时长。
                    MediaThumb(
                        image = coverImageItem,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                        targetSize = coverTargetPx,
                        onSettled = { settleCover(it) },
                        allowNewDecode = allowNewDecode,
                        decodeMode = decodeMode,
                    )
                } else if (coverDecodeFailed || imageLoadError || (album.coverUri == null)) {
                    // 静态资源图：无异步加载，视为立即完成（LaunchedEffect 避免在组合期触发状态写入）
                    LaunchedEffect(album.id) { reportCoverLoadedOnce() }
                    Image(
                        painter = painterResource(id = album.coverImage),
                        contentDescription = album.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else if (album.id == "all") {
                    val images = allAlbumCoverImages
                    // 拼图卡：四格全部落定才上报"封面完成"。计数器不随列表对象变化重置（单调累加），
                    // 否则重组后计数归零、而 MediaThumb 的回调不会二次触发 → 埋点永不完成。
                    // 提前多报无害：reportCoverLoadedOnce 本身只生效一次。
                    val tileCount = images?.size?.coerceAtMost(4) ?: 0
                    var loadedTiles by remember { mutableStateOf(0) }
                    var failedTiles by remember { mutableStateOf(0) }
                    LaunchedEffect(loadedTiles, failedTiles, tileCount) {
                        if (tileCount > 0 && loadedTiles + failedTiles >= tileCount) reportCoverLoadedOnce()
                    }
                    // 失败格也算"落定"（否则一张坏图会让整卡永远等不到）；有失败就让整卡退回静态封面图。
                    val onTileSettled: (Boolean) -> Unit = { ok ->
                        if (ok) loadedTiles += 1 else failedTiles += 1
                    }
                    if (images != null && images.isNotEmpty()) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(modifier = Modifier.weight(1f)) {
                                if (images.isNotEmpty()) {
                                    Box(modifier = Modifier.weight(1f)) {
                                        MediaThumb(
                                            image = images[0],
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize(),
                                            targetSize = tileTargetPx,
                                            onSettled = onTileSettled,
                                            allowNewDecode = allowNewDecode,
                                            decodeMode = decodeMode,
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
                                            modifier = Modifier.fillMaxSize(),
                                            targetSize = tileTargetPx,
                                            onSettled = onTileSettled,
                                            allowNewDecode = allowNewDecode,
                                            decodeMode = decodeMode,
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
                                            modifier = Modifier.fillMaxSize(),
                                            targetSize = tileTargetPx,
                                            onSettled = onTileSettled,
                                            allowNewDecode = allowNewDecode,
                                            decodeMode = decodeMode,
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
                                            modifier = Modifier.fillMaxSize(),
                                            targetSize = tileTargetPx,
                                            onSettled = onTileSettled,
                                            allowNewDecode = allowNewDecode,
                                            decodeMode = decodeMode,
                                        )
                                    }
                                } else {
                                    Box(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    } else {
                        LaunchedEffect(album.id) { reportCoverLoadedOnce() }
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
                        modifier = Modifier.fillMaxSize(),
                        targetSize = coverTargetPx,
                        onSettled = { settleCover(it) }
                    )
                }

                // 云状态角标（左下，避开右上"私"角标）：仅联机/本地可用/固定/混合；
                // 阶段三起有云盘账号角标时优先显示「服务商 + 账号」。
                if (cloudAccountBadge != null) {
                    CloudAlbumAccountBadge(
                        badge = cloudAccountBadge,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(Spacing.xs)
                    )
                } else if (cloudBadge != null) {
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
                        text = album.countLabel,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}
