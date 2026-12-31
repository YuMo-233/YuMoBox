package com.example.yumoflatimagemanager.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.yumoflatimagemanager.ui.theme.Elevation
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.ui.components.progress.CircularProgressIndeterminate
import com.example.yumoflatimagemanager.ui.components.progress.LinearProgress
import com.example.yumoflatimagemanager.ui.components.progress.LinearProgressIndeterminate
import com.example.yumoflatimagemanager.ui.components.progress.ProgressHeight
import com.example.yumoflatimagemanager.ui.components.progress.ProgressLabelPlacement
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.NewImagePosition
import com.example.yumoflatimagemanager.data.PreferencesManager
import com.example.yumoflatimagemanager.data.RandomConfig
import com.example.yumoflatimagemanager.data.RandomMode
import com.example.yumoflatimagemanager.data.ThemePresets
import com.example.yumoflatimagemanager.graph.GraphClientManager
import com.example.yumoflatimagemanager.graph.DriveQuotaInfo
import com.example.yumoflatimagemanager.graph.UserInfo
import com.example.yumoflatimagemanager.sync.AvatarCache
import com.example.yumoflatimagemanager.sync.OneDriveSyncWorker
import com.example.yumoflatimagemanager.sync.media.MediaActivityTracker
import com.example.yumoflatimagemanager.sync.engine.SyncEngine
import com.example.yumoflatimagemanager.sync.engine.SyncState
import com.microsoft.identity.client.IAccount
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import android.graphics.BitmapFactory

/**
 * 设置 · 6 个二级页（Item 349 方案 B）。
 *
 * 每页 = 顶部栏（返回 + 标题，56dp / 1dp 分隔）+ 原设置分区内容。顶部栏返回按钮与系统
 * 返回键都经 [SettingsSubPage] 的 BackHandler 回到一级页（`ScreenManager` 的返回决策与之同源）。
 * 原 `SettingsScreen.kt` 里堆在一列里的 7 个 Section 原样搬进来，除「云媒体」改行内删除按钮
 * 为「行内 ⋮ / 行点击 → 危险色菜单项 → 二次确认」、随机排序与回收站的状态上移到 ViewModel 外，
 * 内容与文案未改。
 */

/** 二级页外壳：顶部栏 + 可滚动内容 + 系统返回回一级页。 */
@Composable
internal fun SettingsSubPage(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    BackHandler(onBack = onBack)

    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxSize()) {
            SettingsTopBar(title = title, onBack = onBack)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState()),
                content = content,
            )
        }
    }
}

/** 二级页「账户与同步」：微软账户（登录态/配额/登出）+ 云端同步。 */
@Composable
fun SettingsAccountsScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    SettingsSubPage(
        title = SettingsEntry.ACCOUNT.title,
        onBack = { viewModel.navigateToSettings() },
        modifier = modifier,
    ) {
        MicrosoftAuthSection()
        CloudSyncSection(viewModel)
        Spacer(modifier = Modifier.height(32.dp))
    }
}

/** 二级页「云媒体」：全部已接入相册内联展示，删除云端备份走行内菜单 + 二次确认。 */
@Composable
fun SettingsCloudMediaScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    val deleting by viewModel.deletingBackups.collectAsState()
    val cloudAlbums = viewModel.mediaContentManager.cloudAlbums
    val linkedLocal = viewModel.customAlbums.filter {
        viewModel.mediaContentManager.isCloudLinked(it) && it.type != AlbumType.CLOUD
    }
    val albums = com.example.yumoflatimagemanager.media.LocalAlbumKey.withLocations(
        (linkedLocal + cloudAlbums).distinctBy { it.id }
    )
    val entries = albums.map {
        CloudMediaEntry(name = it.name, itemCount = it.count, id = it.id, location = it.locationLabel)
    }

    SettingsSubPage(
        title = SettingsEntry.CLOUD_MEDIA.title,
        onBack = { viewModel.navigateToSettings() },
        modifier = modifier,
    ) {
        CloudMediaContent(
            albums = entries,
            deleting = deleting,
            onDelete = { entry ->
                albums.singleOrNull { it.id == entry.id }?.let { viewModel.deleteCloudBackup(it) }
            },
        )
    }
}

/** 二级页「随机排序」。 */
@Composable
fun SettingsRandomSortScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    SettingsSubPage(
        title = SettingsEntry.RANDOM_SORT.title,
        onBack = { viewModel.navigateToSettings() },
        modifier = modifier,
    ) {
        RandomSortConfigSection(viewModel)
        Spacer(modifier = Modifier.height(32.dp))
    }
}

/** 二级页「标签回收站」。 */
@Composable
fun SettingsTagRecycleScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    SettingsSubPage(
        title = SettingsEntry.TAG_RECYCLE.title,
        onBack = { viewModel.navigateToSettings() },
        modifier = modifier,
    ) {
        DeletionTtlSection(viewModel)
        Spacer(modifier = Modifier.height(32.dp))
    }
}

/** 二级页「像素画兼容」。 */
@Composable
fun SettingsPixelArtScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    SettingsSubPage(
        title = SettingsEntry.PIXEL_ART.title,
        onBack = { viewModel.navigateToSettings() },
        modifier = modifier,
    ) {
        PixelArtConfigSection()
        Spacer(modifier = Modifier.height(32.dp))
    }
}

/** 二级页「外观与显示」= 主题 + 滚动条常驻两项。 */
@Composable
fun SettingsAppearanceScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    SettingsSubPage(
        title = SettingsEntry.APPEARANCE.title,
        onBack = { viewModel.navigateToSettings() },
        modifier = modifier,
    ) {
        ThemeSection(viewModel)
        Spacer(modifier = Modifier.height(32.dp))
    }
}

// ============================ 云媒体 ============================

/** 云媒体行数据：相册名 + 项目数（纯数据，便于二级页脱离 ViewModel 渲染与断言）。 */
data class CloudMediaEntry(val name: String, val itemCount: Int, val id: String = name, val location: String? = null)

/**
 * 云媒体内容区（纯输入）：全部相册内联展示，行高 72dp，行内**没有**并排的删除按钮——
 * 删除入口在每行的 ⋮ 菜单 / 长按菜单里，危险色 + 二次确认（确认前不执行删除）。
 */
@Composable
internal fun CloudMediaContent(
    albums: List<CloudMediaEntry>,
    deleting: Set<String>,
    onDelete: (CloudMediaEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth().padding(16.dp)) {
        Text(
            text = "云媒体",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "已接入云端的相册。删除云端备份会取消该相册的接入，本地文件保留。" +
                "点相册行（或长按）打开操作菜单。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(12.dp))

        if (albums.isEmpty()) {
            Text(
                text = "暂无已接入云端的相册",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    albums.forEachIndexed { index, entry ->
                        if (index > 0) {
                            HorizontalDivider(
                                modifier = Modifier.padding(start = 72.dp),
                                thickness = 1.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            )
                        }
                        CloudMediaRow(
                            entry = entry,
                            isDeleting = entry.id in deleting,
                            onDelete = { onDelete(entry) },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun CloudMediaRow(
    entry: CloudMediaEntry,
    isDeleting: Boolean,
    onDelete: () -> Unit,
) {
    var menuOpen by remember(entry.id) { mutableStateOf(false) }
    var confirmOpen by remember(entry.id) { mutableStateOf(false) }

    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(72.dp)
                .combinedClickable(
                    enabled = !isDeleting,
                    onClick = { menuOpen = true },
                    onLongClick = { menuOpen = true },
                )
                .padding(start = 16.dp, end = 8.dp)
                .testTag("cloud_media_row_" + entry.name),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Cloud,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.name,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = 16.sp,
                        lineHeight = 24.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = if (isDeleting) "正在核对并取消接入…" else
                        listOfNotNull("${entry.itemCount} 个项目", entry.location).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Box {
                IconButton(
                    onClick = { menuOpen = true },
                    enabled = !isDeleting,
                    modifier = Modifier.size(40.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = "管理 " + entry.name,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "删除云端备份",
                                color = MaterialTheme.colorScheme.error,
                            )
                        },
                        onClick = {
                            menuOpen = false
                            confirmOpen = true
                        },
                        modifier = Modifier.testTag("cloud_media_delete_menu_item"),
                    )
                }
            }
        }
    }

    // 二次确认：确认前不调用 onDelete
    if (confirmOpen) {
        AlertDialog(
            onDismissRequest = { confirmOpen = false },
            title = { Text("删除云端备份") },
            text = { Text("将先补齐「${entry.name}」的本机副本，再逐项删除云端照片和视频。无法补齐时保留云端备份。确定取消接入吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmOpen = false
                        onDelete()
                    },
                    modifier = Modifier.testTag("cloud_media_delete_confirm"),
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { confirmOpen = false },
                    modifier = Modifier.testTag("cloud_media_delete_cancel"),
                ) { Text("取消") }
            },
        )
    }
}

// ============================ 随机排序 ============================

@Composable
private fun RandomSortConfigSection(viewModel: MainViewModel) {
    val config = viewModel.randomConfig

    Column(modifier = Modifier.padding(16.dp).fillMaxWidth().animateContentSize()) {
        // 随机排序总开关（Item 349）：关闭后相册排序菜单里的「随机排序」入口不再应用随机排序。
        SettingsSwitchRow(
            title = "随机排序",
            subtitle = if (config.enabled) {
                "相册排序菜单里的「随机排序」可用"
            } else {
                "已关闭：相册排序菜单不再应用随机排序"
            },
            checked = config.enabled,
            onCheckedChange = { enabled ->
                viewModel.updateRandomConfig(config.copy(enabled = enabled))
            },
            testTag = "settings_random_sort_switch",
        )

        if (config.enabled) {
            Spacer(modifier = Modifier.height(12.dp))

            // 随机模式已从相册排序二级菜单移到此处（全局配置），相册单击「随机排序」时采用当前模式
            Text(
                text = "随机模式",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SortModeChip(
                    label = "完全随机",
                    selected = config.mode == RandomMode.FULL_RANDOM,
                    onClick = { viewModel.updateRandomConfig(config.copy(mode = RandomMode.FULL_RANDOM)) },
                )
                SortModeChip(
                    label = "时间相关性随机",
                    selected = config.mode == RandomMode.RELEVANCE_RANDOM,
                    onClick = { viewModel.updateRandomConfig(config.copy(mode = RandomMode.RELEVANCE_RANDOM)) },
                )
            }

            // 时间窗口仅对「时间相关性随机」有意义，完全随机模式下隐藏
            if (config.mode == RandomMode.RELEVANCE_RANDOM) {
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "时间窗口（小时）",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(4.dp))
                OutlinedTextField(
                    value = config.timeWindowHours.toString(),
                    onValueChange = { value ->
                        val hours = value.toIntOrNull()
                        if (hours != null && hours > 0) {
                            viewModel.updateRandomConfig(config.copy(timeWindowHours = hours))
                        }
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.width(120.dp),
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Text(
                text = "新增图片位置",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SortModeChip(
                    label = "顶部",
                    selected = config.newImagePosition == NewImagePosition.TOP,
                    onClick = { viewModel.updateRandomConfig(config.copy(newImagePosition = NewImagePosition.TOP)) },
                )
                SortModeChip(
                    label = "底部",
                    selected = config.newImagePosition == NewImagePosition.BOTTOM,
                    onClick = { viewModel.updateRandomConfig(config.copy(newImagePosition = NewImagePosition.BOTTOM)) },
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Button(
                onClick = { viewModel.triggerRandomRefresh() },
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
            ) {
                Icon(
                    Icons.Filled.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("重新随机排序")
            }
        }
    }
}

@Composable
private fun SortModeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
    )
}

// ============================ 标签回收站 ============================

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun DeletionTtlSection(viewModel: MainViewModel) {
    val config = viewModel.tagRecycleConfig
    val ttlDays = config.deletionRecordTtlDays
    val debugMinutes = config.deletionRecordTtlDebugMinutes
    val dayOptions = listOf(0 to "立即", 1 to "1天", 3 to "3天", 7 to "7天", 30 to "30天")
    val minuteOptions = listOf(1 to "1分", 5 to "5分", 10 to "10分", 30 to "30分")

    Column(modifier = Modifier.padding(16.dp)) {
        Text(
            text = "标签回收站",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "删除图片后，其标签关联会保留一段时间：期间图片重新出现（重新导入/复制品/云同步恢复）标签自动恢复，超过时间仍不存在则自动从标签移除。设为\"立即\"则删除图片时直接解绑标签。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(12.dp))

        Text(
            text = "图片哈希失效时间",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(8.dp))
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            dayOptions.forEach { (days, label) ->
                FilterChip(
                    // 天级选中：未启用分钟调试档且天数匹配
                    selected = debugMinutes == 0 && ttlDays == days,
                    onClick = {
                        viewModel.updateTagRecycleConfig(
                            config.copy(deletionRecordTtlDays = days, deletionRecordTtlDebugMinutes = 0)
                        )
                    },
                    label = { Text(label) },
                )
            }
        }

        // debug 调试：分钟级档位，用于快速验证时间窗口逻辑（分钟档优先于天档）
        if (com.example.yumoflatimagemanager.DebugEnv.isDebug) {
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "调试：失效时间（分钟，优先于天）",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(8.dp))
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                minuteOptions.forEach { (minutes, label) ->
                    FilterChip(
                        selected = debugMinutes == minutes,
                        onClick = {
                            viewModel.updateTagRecycleConfig(config.copy(deletionRecordTtlDebugMinutes = minutes))
                        },
                        label = { Text(label) },
                    )
                }
            }
        }
    }
}

@Composable
private fun PixelArtConfigSection() {
    var threshold by remember { mutableStateOf(ConfigManager.readAlbumConfig().pixelArtThreshold) }

    Column(modifier = Modifier.padding(16.dp)) {
        Text(
            text = "像素画兼容",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "设置负数则全部保留抗锯齿，设为0则全部取消抗锯齿，设为正数则最短边小于等于该值的图片禁用抗锯齿",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(12.dp))

        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "像素画判断阈值",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = threshold.toString(),
                onValueChange = { value ->
                    val v = value.toIntOrNull()
                    if (v != null) {
                        threshold = v
                        val config = ConfigManager.readAlbumConfig()
                        config.pixelArtThreshold = v
                        ConfigManager.writeAlbumConfig(config)
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                modifier = Modifier.width(100.dp),
                suffix = { Text("px") }
            )
        }
    }
}

@Composable
private fun ThemeSection(viewModel: MainViewModel) {
    Column(modifier = Modifier.padding(16.dp)) {
        Text(
            text = "外观主题",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(12.dp))

        LazyVerticalGrid(
            columns = GridCells.Fixed(3),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
            modifier = Modifier.heightIn(max = 360.dp)
        ) {
            items(ThemePresets.allPresets, contentType = { "themePreset" }) { preset ->
                val isSelected = viewModel.selectedThemePresetId == preset.id

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.changeThemePreset(preset.id) },
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isSelected) {
                            preset.backgroundColor
                        } else {
                            MaterialTheme.colorScheme.surface
                        }
                    ),
                    border = if (isSelected) {
                        CardDefaults.outlinedCardBorder()
                    } else {
                        null
                    },
                    elevation = CardDefaults.cardElevation(
                        defaultElevation = Elevation.Flat
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(Spacing.sm)
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(24.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(preset.primaryStrokeColor)
                            )
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(24.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(preset.secondaryStrokeColor)
                            )
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(24.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(preset.accentColor)
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = preset.name,
                            style = MaterialTheme.typography.labelMedium,
                            color = preset.textColor,
                            maxLines = 1
                        )
                        if (isSelected) {
                            Spacer(modifier = Modifier.height(4.dp))
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "当前主题",
                                tint = preset.accentColor,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))
        HorizontalDivider()
        Spacer(modifier = Modifier.height(12.dp))

        // 滚动条常驻：长列表右侧的拖拽快滚胶囊是否一直显示（默认关闭，保持原观感）
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "滚动条常驻",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "长列表右侧的快滚胶囊一直显示，不用等滚动才出现。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = viewModel.persistentScrollThumb,
                onCheckedChange = { viewModel.changePersistentScrollThumb(it) }
            )
        }

        // 编辑标签自动聚焦搜索（item348）：打开编辑标签页时自动聚焦搜索栏并弹键盘（默认关闭，老用户无感）
        Spacer(modifier = Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "编辑标签自动聚焦搜索",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "打开编辑标签页时自动聚焦搜索栏并弹出键盘。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = viewModel.tagSelectionAutoFocus,
                onCheckedChange = { viewModel.changeTagSelectionAutoFocus(it) }
            )
        }
    }
}

/**
 * 微软账户身份验证部分
 */
@Composable
private fun MicrosoftAuthSection() {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val prefs = remember { PreferencesManager.getInstance(context) }

    val currentAccount = remember { mutableStateOf<IAccount?>(null) }
    val accessToken = remember { mutableStateOf<String?>(null) }

    // 首帧直接用上次缓存的真值，避免"先显示假数字/空值 → 网络回来再跳"的观感。
    val driveQuota = remember {
        val total = prefs.getCachedQuotaTotal()
        val used = prefs.getCachedQuotaUsed()
        mutableStateOf(if (total > 0) DriveQuotaInfo(totalBytes = total, usedBytes = used) else null)
    }
    val userPhoto = remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    val displayName = remember { mutableStateOf(prefs.getCachedDisplayName()) }
    val quotaError = remember { mutableStateOf<String?>(null) }

    // 缓存头像：从 Base64 解回 Bitmap（解码放 IO，脏数据静默忽略）
    LaunchedEffect(Unit) {
        val b64 = prefs.getCachedAvatarBase64()
        if (b64.isNotBlank()) {
            val bitmap = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = android.util.Base64.decode(b64, android.util.Base64.NO_WRAP)
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                }.getOrNull()
            }
            if (bitmap != null) userPhoto.value = bitmap
        }
    }

    LaunchedEffect(Unit) {
        MsalAuthManager.getCurrentAccount { account ->
            currentAccount.value = account
            if (account != null) {
                MsalAuthManager.acquireTokenSilent {
                    if (it != null) accessToken.value = it
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        coroutineScope.launch {
            MsalAuthManager.authResultFlow.collect { result ->
                when (result) {
                    is MsalAuthManager.AuthResultWrapper.Success -> {
                        currentAccount.value = result.result.account
                        accessToken.value = result.result.accessToken
                    }
                    is MsalAuthManager.AuthResultWrapper.Error -> {
                        println("身份验证失败: ${result.exception.message}")
                    }
                    is MsalAuthManager.AuthResultWrapper.Cancelled -> {
                        println("身份验证已取消")
                    }
                }
            }
        }
    }

    // 进设置页自动刷新：token 从 null 变为有值即触发（AnimatedVisibility 退出后离开组合树，
    // 再次进入会重新组合）。网络返回后写缓存，下次进页面首帧就是这份数据。
    LaunchedEffect(accessToken.value) {
        val token = accessToken.value ?: return@LaunchedEffect
        quotaError.value = null

        try {
            // 配额/账号信息改走 OneDrive CloudDriveClient（读取链路统一入口）；
            // 头像二进制在 CloudDriveAccountInfo 中只有 URL、无二进制能力，保留 Graph 读取。
            val oneDriveClient = com.example.yumoflatimagemanager.sync.media.OneDriveCloudDriveClient(
                "",
                object : com.example.yumoflatimagemanager.sync.media.CloudDriveTokenSource {
                    override suspend fun accessToken(accountId: String) =
                        com.example.yumoflatimagemanager.auth.TokenOutcome.Success(token)
                    override suspend fun refreshAccessToken(
                        accountId: String,
                        provider: com.example.yumoflatimagemanager.data.cloud.CloudProvider
                    ) = com.example.yumoflatimagemanager.auth.TokenOutcome.Success(token)
                }
            )
            val quota = (oneDriveClient.quota() as? com.example.yumoflatimagemanager.sync.media.CloudDriveResult.Ok<com.example.yumoflatimagemanager.sync.media.CloudDriveQuota>)
                ?.value?.let { DriveQuotaInfo(totalBytes = it.totalBytes, usedBytes = it.usedBytes) }
            val photoBytes = GraphClientManager.getUserPhoto(token)
            val info = (oneDriveClient.accountInfo() as? com.example.yumoflatimagemanager.sync.media.CloudDriveResult.Ok<com.example.yumoflatimagemanager.sync.media.CloudDriveAccountInfo>)
                ?.value?.let { UserInfo(displayName = it.displayName.orEmpty()) }

            if (quota != null) {
                driveQuota.value = quota
                prefs.putCachedQuota(quota.totalBytes, quota.usedBytes)
            }

            val name = info?.displayName.orEmpty()
            if (name.isNotBlank()) {
                displayName.value = name
                prefs.putCachedDisplayName(name)
            }

            if (photoBytes != null) {
                val bitmap = withContext(Dispatchers.IO) {
                    BitmapFactory.decodeByteArray(photoBytes, 0, photoBytes.size)
                }
                if (bitmap != null) {
                    userPhoto.value = bitmap
                    // 头像通常几十 KB；超过上限不缓存，防止把 SharedPreferences 撑大
                    if (AvatarCache.shouldCache(photoBytes.size)) {
                        prefs.putCachedAvatarBase64(
                            android.util.Base64.encodeToString(photoBytes, android.util.Base64.NO_WRAP)
                        )
                    }
                }
            }
        } catch (e: Exception) {
            quotaError.value = "获取数据失败"
            println("获取数据失败: ${e.message}")
        }
    }
    
    Column(modifier = Modifier.fillMaxWidth()) {
        if (currentAccount.value == null) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                shape = MaterialTheme.shapes.medium
            ) {
                Column(
                    modifier = Modifier
                        .padding(24.dp)
                        .fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = "连接 Microsoft 主账号",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    Text(
                        text = "主账号是配置同步（标签、标签组、回收站、水印等）的唯一绑定对象。第一次登录的微软账号自动成为主账号；更多微软账号在云盘中心「添加账号」。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 24.dp),
                        textAlign = TextAlign.Center
                    )
                    Button(
                        onClick = {
                            val activity = context as? android.app.Activity
                            if (activity != null) {
                                MsalAuthManager.signIn(activity)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        elevation = ButtonDefaults.buttonElevation()
                    ) {
                        Text(text = "使用微软账户登录")
                    }
                }
            }
        } else {
            val account = currentAccount.value!!
            // 优先用 /me 拉到的真实姓名；拉不到才退回邮箱 @ 前缀
            val username = displayName.value.ifBlank {
                account.username?.split("@")?.first() ?: "Microsoft账户"
            }
            val email = account.username ?: ""

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                shape = MaterialTheme.shapes.medium,
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(modifier = Modifier.padding(24.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(64.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer),
                                contentAlignment = Alignment.Center
                            ) {
                                val photoValue = userPhoto.value
                                if (photoValue != null) {
                                    Image(
                                        bitmap = photoValue.asImageBitmap(),
                                        contentDescription = "用户头像",
                                        modifier = Modifier
                                            .size(64.dp)
                                            .clip(CircleShape)
                                            .fillMaxSize()
                                    )
                                } else {
                                    Text(
                                        text = username.firstOrNull()?.uppercase() ?: "M",
                                        style = MaterialTheme.typography.headlineLarge,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.width(16.dp))

                            Column {
                                Text(
                                    text = username,
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = email,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Microsoft 存储",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            // 有数字就一直显示数字（缓存或已加载），网络回来淡入替换；全程不转圈。
                            // 拉取失败但有旧数字时保留数字，只用一个小图标提示。
                            val quotaValue = driveQuota.value
                            when {
                                quotaValue != null -> Row(
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    AnimatedContent(
                                        targetState = "${GraphClientManager.formatBytes(quotaValue.usedBytes)} / " +
                                            GraphClientManager.formatBytes(quotaValue.totalBytes),
                                        transitionSpec = { fadeIn(tween(500)) togetherWith fadeOut(tween(500)) },
                                        label = "quotaText"
                                    ) { text ->
                                        Text(
                                            text = text,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (quotaError.value != null) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Icon(
                                            imageVector = Icons.Filled.Warning,
                                            contentDescription = "刷新失败",
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                quotaError.value != null -> Text(
                                    text = quotaError.value!!,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                                else -> Text(
                                    text = "—",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        val targetProgress = driveQuota.value?.usagePercentage ?: 0f
                        LinearProgress(
                            progress = targetProgress,
                            modifier = Modifier.fillMaxWidth(),
                            height = ProgressHeight.Standard,
                            labelPlacement = ProgressLabelPlacement.Trailing
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    Text(
                        text = "配置同步只绑定主账号；主账号在云盘中心设置/切换，更多微软账号也在云盘中心「添加账号」。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.height(12.dp))

                    Button(
                        onClick = {
                            MsalAuthManager.signOut()
                            prefs.clearCloudAccountCache()
                            currentAccount.value = null
                            accessToken.value = null
                            driveQuota.value = null
                            userPhoto.value = null
                            displayName.value = ""
                        },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error
                        ),
                        shape = MaterialTheme.shapes.medium,
                        elevation = ButtonDefaults.buttonElevation()
                    ) {
                        Text(text = "登出")
                    }
                }
            }
        }
    }
}

/**
 * 云端同步（ADR 0030）：把本地标签、标签组、回收站、水印、核心配置与 OneDrive 的
 * SyncRoot（debug=YuMoBox_Debug / release=YuMoBox）**双向**同步。支持手动与后台自动两种触发。
 * 状态订阅 [SyncEngine] 的 StateFlow，不放在本页的 remember 里——同步长于页面停留，
 * rememberCoroutineScope 会在离开设置页时取消任务。
 */
@Composable
private fun CloudSyncSection(viewModel: MainViewModel) {
    val context = LocalContext.current
    val state by SyncEngine.state.collectAsState()
    val isBusy = state is SyncState.Running || state is SyncState.Preparing
    // 云媒体活动（接入/固定/下载/同步/释放前上传）：只要应用确实在跟 OneDrive 传数据就显示进度。
    val mediaActivity by MediaActivityTracker.activity.collectAsState()
    var autoSync by remember {
        mutableStateOf(PreferencesManager.getInstance(context).isAutoSyncEnabled())
    }

    Column(modifier = Modifier.padding(16.dp).fillMaxWidth()) {
        Text(
            text = "云端同步",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "把本地标签、标签组、回收站、水印、核心配置与 OneDrive 双向同步。" +
                "本地与云端哪边改了就同步哪边；两边都改时以修改时间较新的一方为准。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "自动同步",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium
                )
                Text(
                    text = "约每 15 分钟自动同步一次，打开 App 时补跑。关闭后仍可手动同步。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(
                checked = autoSync,
                onCheckedChange = { enabled ->
                    autoSync = enabled
                    PreferencesManager.getInstance(context).putAutoSyncEnabled(enabled)
                    OneDriveSyncWorker.apply(context, enabled)
                }
            )
        }

        Spacer(modifier = Modifier.height(12.dp))

        Button(
            onClick = {
                SyncEngine.start()
                // 同时刷新媒体云端清单并重载云相册（手动同步 = 配置 + 媒体一起拉）
                viewModel.refreshCloudMedia()
            },
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium
        ) {
            val label = if (isBusy) "同步中…" else "立即同步"
            Text(text = label)
        }

        // 云媒体活动进度（接入/固定/下载/同步/释放前上传）——只要确实在跟 OneDrive 传数据就显示。
        // 异类分行（下载 + 同步各自一条，不串味）；同类已在 tracker 内相加成一条。
        if (mediaActivity.isNotEmpty()) {
            Spacer(modifier = Modifier.height(8.dp))
            mediaActivity.forEach { act ->
                Text(
                    text = "正在${act.label}媒体：${act.done}/${act.total}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                val p = act.progress
                if (p != null) {
                    LinearProgress(
                        progress = p,
                        modifier = Modifier.fillMaxWidth(),
                        height = ProgressHeight.Standard,
                        labelPlacement = ProgressLabelPlacement.Trailing
                    )
                } else {
                    // 总量未知（如双向同步）：画不定长进度条。
                    LinearProgressIndeterminate(
                        modifier = Modifier.fillMaxWidth(),
                        height = ProgressHeight.Standard
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
            }
        }

        when (val s = state) {
            is SyncState.Preparing -> {
                Spacer(modifier = Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndeterminate(size = 20.dp, strokeWidth = 2.dp)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "正在连接 OneDrive…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            is SyncState.Running -> {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "第 ${s.done}/${s.total}，${s.current ?: ""}" +
                        "（上传 ${s.uploaded}，下载 ${s.downloaded}，删除 ${s.deleted}，失败 ${s.failed}）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                LinearProgress(
                    progress = if (s.total > 0) s.done.toFloat() / s.total else 0f,
                    modifier = Modifier.fillMaxWidth(),
                    height = ProgressHeight.Standard,
                    labelPlacement = ProgressLabelPlacement.Trailing
                )
            }
            is SyncState.Finished -> {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = "已同步：上传 ${s.uploaded}，下载 ${s.downloaded}，删除 ${s.deleted}，" +
                        "失败 ${s.failed.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
                if (s.failed.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "${s.failed.size} 个文件失败：${s.failed.take(3).joinToString("、")}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { SyncEngine.start(force = true) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium
                    ) {
                        Text(text = "重试失败项")
                    }
                }
            }
            is SyncState.Failed -> {
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = s.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
                if (s.retryable) {
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = { SyncEngine.start(force = true) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium
                    ) {
                        Text(text = "重试")
                    }
                }
            }
            SyncState.Idle -> Unit
        }
    }
}
