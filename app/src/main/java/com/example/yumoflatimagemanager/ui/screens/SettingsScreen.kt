package com.example.yumoflatimagemanager.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CloudSync
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.PreferencesManager
import com.example.yumoflatimagemanager.data.RandomMode
import com.example.yumoflatimagemanager.data.ThemePresets

/**
 * 设置 · 一级页（Item 349 方案 B）：纯入口列表，6 行 = 图标 + 标题 + 当前值副标题 + 右箭头。
 *
 * 本文件只放一级页、顶部栏与两条共享小件；6 个二级页与各自的内容区在
 * `SettingsSecondaryScreens.kt`。视觉 token 见 `docs/research/settings-redesign-visuals.md`：
 * 页面边距 16dp / 卡片圆角 16dp + 1dp 描边 + 无阴影 / 设置行双行 72dp / 左图标容器
 * 40dp 圆角 12dp / 右 chevron 20dp 距右边 24dp。
 */

/** 一级页的 7 个入口，声明顺序即列表行顺序（Item 377 阶段 3 增加「云盘」）。 */
enum class SettingsEntry(val title: String) {
    ACCOUNT("账户与同步"),
    CLOUD_CENTER("云盘"),
    CLOUD_MEDIA("云媒体"),
    RANDOM_SORT("随机排序"),
    TAG_RECYCLE("标签回收站"),
    PIXEL_ART("像素画兼容"),
    APPEARANCE("外观与显示"),
}

/**
 * 一级页的分组：组标题 + 组内一张卡片，组内行之间留 1dp 分隔线。
 *
 * 分组只影响一级页的视觉层次，不改变入口数量与去向（仍是 6 个二级页）。
 */
internal val SettingsGroups: List<Pair<String, List<SettingsEntry>>> = listOf(
    "账户" to listOf(SettingsEntry.ACCOUNT),
    "同步与云媒体" to listOf(SettingsEntry.CLOUD_CENTER, SettingsEntry.CLOUD_MEDIA),
    "外观与体验" to listOf(
        SettingsEntry.RANDOM_SORT,
        SettingsEntry.TAG_RECYCLE,
        SettingsEntry.PIXEL_ART,
        SettingsEntry.APPEARANCE,
    ),
)

/**
 * 一级页每行的「当前值」副标题快照。
 *
 * 做成数据类而不是在 UI 里直接读 ViewModel：一级页因此可脱离 ViewModel 渲染与断言
 * （见 `SettingsIndexScreenTest` 与 Roborazzi 基线 `settings_index.png`）。
 */
data class SettingsIndexState(
    val accountSummary: String,
    val cloudMediaSummary: String,
    val randomSortSummary: String,
    val tagRecycleSummary: String,
    val pixelArtSummary: String,
    val appearanceSummary: String,
    val cloudCenterSummary: String = "",
) {
    fun summaryOf(entry: SettingsEntry): String = when (entry) {
        SettingsEntry.ACCOUNT -> accountSummary
        SettingsEntry.CLOUD_CENTER -> cloudCenterSummary
        SettingsEntry.CLOUD_MEDIA -> cloudMediaSummary
        SettingsEntry.RANDOM_SORT -> randomSortSummary
        SettingsEntry.TAG_RECYCLE -> tagRecycleSummary
        SettingsEntry.PIXEL_ART -> pixelArtSummary
        SettingsEntry.APPEARANCE -> appearanceSummary
    }
}

@Composable
fun SettingsScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    // 一级页的返回/左上角返回 = 离开设置，回到相册列表（与改造前一致）
    BackHandler { viewModel.navigateToAlbums() }

    val state = rememberSettingsIndexState(viewModel)

    SettingsIndexContent(
        state = state,
        onBack = { viewModel.navigateToAlbums() },
        onOpen = { entry -> viewModel.navigateToSettingsEntry(entry) },
        modifier = modifier,
    )
}

/** 顶部栏：56dp 高 + 底部 1dp 分隔；返回按钮 48dp 触达 + 24dp 图标；标题 22sp/28sp。 */
@Composable
internal fun SettingsTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(start = 4.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .size(48.dp)
                    .testTag("settings_top_bar_back"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "返回",
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }

            Spacer(modifier = Modifier.width(4.dp))

            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge.copy(
                    fontSize = 22.sp,
                    lineHeight = 28.sp,
                    fontWeight = FontWeight.Bold,
                ),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.testTag("settings_top_bar_title"),
            )
        }
        HorizontalDivider(
            thickness = 1.dp,
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        )
    }
}

/** 一级页内容：顶部栏 + 1 张卡里 6 行入口（行间 1dp 分隔线，左缩进 72dp 对齐文字左缘）。 */
@Composable
internal fun SettingsIndexContent(
    state: SettingsIndexState,
    onBack: () -> Unit,
    onOpen: (SettingsEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(modifier = Modifier.fillMaxSize()) {
            SettingsTopBar(title = "设置", onBack = onBack)

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
            ) {
                SettingsGroups.forEach { (groupTitle, entries) ->
                    Text(
                        text = groupTitle,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                        modifier = Modifier
                            .padding(start = 4.dp, top = 16.dp, bottom = 8.dp)
                            .testTag("settings_group_" + groupTitle),
                    )
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            entries.forEachIndexed { index, entry ->
                                if (index > 0) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 72.dp),
                                        thickness = 1.dp,
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                                    )
                                }
                                SettingsEntryRow(
                                    entry = entry,
                                    summary = state.summaryOf(entry),
                                    onClick = { onOpen(entry) },
                                )
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }
}

/** 入口行：72dp 双行，左图标容器 40dp 圆角 12dp（主色 12% 底 + 主色图标 20dp），右 chevron 20dp 距右边 24dp。 */
@Composable
private fun SettingsEntryRow(
    entry: SettingsEntry,
    summary: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(72.dp)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 24.dp)
            .testTag("settings_entry_row_" + entry.name),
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
                imageVector = entryIcon(entry),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp),
            )
        }

        Spacer(modifier = Modifier.width(16.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = entry.title,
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
                text = summary,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("settings_entry_subtitle_" + entry.name),
            )
        }

        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

private fun entryIcon(entry: SettingsEntry): ImageVector = when (entry) {
    SettingsEntry.ACCOUNT -> Icons.Filled.Person
    SettingsEntry.CLOUD_CENTER -> Icons.Filled.Cloud
    SettingsEntry.CLOUD_MEDIA -> Icons.Filled.CloudSync
    SettingsEntry.RANDOM_SORT -> Icons.Filled.Shuffle
    SettingsEntry.TAG_RECYCLE -> Icons.Filled.Delete
    SettingsEntry.PIXEL_ART -> Icons.Filled.PhoneAndroid
    SettingsEntry.APPEARANCE -> Icons.Filled.Palette
}

/** 设置页共用开关行：标题 + 说明 + 52×32dp 开关（Material3 Switch 默认即 52×32dp）。 */
@Composable
internal fun SettingsSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    testTag: String? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .let { base -> if (testTag != null) base.testTag(testTag) else base },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 16.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 16.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

/** 一级页 6 行副标题：全部来自真实状态，不写死。 */
@Composable
private fun rememberSettingsIndexState(viewModel: MainViewModel): SettingsIndexState {
    val context = LocalContext.current
    val prefs = remember { PreferencesManager.getInstance(context) }

    val cloudAccounts by viewModel.cloudAccounts.collectAsState()
    val cloudAlbums = viewModel.mediaContentManager.cloudAlbums
    val linkedLocal = viewModel.customAlbums.filter {
        viewModel.mediaContentManager.isCloudLinked(it) && it.type != AlbumType.CLOUD
    }
    val albumCount = (cloudAlbums + linkedLocal).distinctBy { it.name }.size
    val usedBytes = prefs.getCachedQuotaUsed()
    val cloudMediaSummary = when {
        albumCount == 0 -> "尚未接入云端相册"
        usedBytes > 0 -> albumCount.toString() + " 个相册 · 占用 " + formatByteSize(usedBytes)
        else -> albumCount.toString() + " 个相册"
    }

    val cloudCenterSummary = if (cloudAccounts.isEmpty()) "未接入云盘账号" else cloudAccounts.size.toString() + " 个云盘账号"

    val displayName = prefs.getCachedDisplayName()
    val signedIn = MsalAuthManager.defaultAccountIdSync() != null
    val autoSync = prefs.isAutoSyncEnabled()
    val accountSummary = (if (signedIn) {
        "已登录 " + displayName.ifBlank { "Microsoft 账户" }
    } else {
        "未登录 Microsoft 账户"
    }) + " · " + (if (autoSync) "自动同步已开启" else "自动同步已关闭")

    val randomConfig = viewModel.randomConfig
    val randomSortSummary = if (randomConfig.enabled) {
        "开启 · " + if (randomConfig.mode == RandomMode.FULL_RANDOM) "完全随机" else "时间相关性随机"
    } else {
        "关闭"
    }

    val ttlDays = viewModel.tagRecycleConfig.deletionRecordTtlDays
    val tagRecycleSummary = if (ttlDays <= 0) "立即解绑" else "保留 " + ttlDays.toString() + " 天"

    val threshold = remember { ConfigManager.readAlbumConfig().pixelArtThreshold }
    val pixelArtSummary = when {
        threshold > 0 -> "阈值 " + threshold.toString() + " px"
        threshold == 0 -> "全部取消抗锯齿"
        else -> "全部保留抗锯齿"
    }

    val themeName = ThemePresets.allPresets
        .firstOrNull { it.id == viewModel.selectedThemePresetId }?.name
        ?: viewModel.selectedThemePresetId
    val appearanceSummary = themeName + " · 滚动条" +
        (if (viewModel.persistentScrollThumb) "常驻" else "自动隐藏")

    return SettingsIndexState(
        accountSummary = accountSummary,
        cloudMediaSummary = cloudMediaSummary,
        randomSortSummary = randomSortSummary,
        tagRecycleSummary = tagRecycleSummary,
        pixelArtSummary = pixelArtSummary,
        appearanceSummary = appearanceSummary,
        cloudCenterSummary = cloudCenterSummary,
    )
}

private fun formatByteSize(bytes: Long): String {
    val gb = bytes / (1024.0 * 1024.0 * 1024.0)
    return if (gb >= 0.1) {
        String.format(java.util.Locale.US, "%.1f GB", gb)
    } else {
        String.format(java.util.Locale.US, "%.0f MB", bytes / (1024.0 * 1024.0))
    }
}
