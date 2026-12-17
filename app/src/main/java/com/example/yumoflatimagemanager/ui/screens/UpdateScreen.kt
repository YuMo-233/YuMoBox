package com.example.yumoflatimagemanager.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.ui.components.progress.LinearProgress
import com.example.yumoflatimagemanager.ui.components.progress.ProgressHeight
import com.example.yumoflatimagemanager.ui.components.progress.ProgressLabelPlacement
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.collectAsState
import com.example.yumoflatimagemanager.BuildConfig
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.update.ApkInstaller
import com.example.yumoflatimagemanager.update.ReleaseInfo
import com.example.yumoflatimagemanager.update.UpdateDownloadController
import com.example.yumoflatimagemanager.update.UpdateManager
import com.example.yumoflatimagemanager.update.Version
import kotlinx.coroutines.launch

/**
 * 软件内更新页（Compose 原生，不走浏览器）。
 *
 * 设计口径（大厂规范，见 docs/design 约定）：层次靠留白与材质而非描边（Apple HIG）、
 * 颜色全部取自 M3 语义角色（surface / onSurfaceVariant / primary）、触控目标 >= 24dp、
 * 正文字号 >= 13sp、动效短促（默认 AnimatedVisibility 时长）。
 * 进度条复用 Item 358 的统一进度组件 [LinearProgress]。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdateScreen(viewModel: MainViewModel, modifier: Modifier = Modifier) {
    BackHandler { viewModel.navigateToSettings() }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val downloader = remember { UpdateDownloadController(context) }
    val downloadState by downloader.state.collectAsState()
    var releases by remember { mutableStateOf<List<ReleaseInfo>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    suspend fun reload() {
        loading = true
        errorMessage = null
        val list = UpdateManager.loadReleaseDetails(context)
        if (list.isEmpty()) errorMessage = "暂时拉不到更新日志，请检查网络后重试"
        releases = list
        loading = false
    }

    LaunchedEffect(Unit) { reload() }

    UpdateScreenContent(
        currentVersion = BuildConfig.VERSION_NAME,
        releases = releases,
        loading = loading,
        errorMessage = errorMessage,
        downloadState = downloadState,
        onBack = { viewModel.navigateToSettings() },
        onRefresh = { scope.launch { reload() } },
        onDownload = { releases.firstOrNull()?.let { downloader.start(it, scope) } },
        onPause = { downloader.pause() },
        onResume = { downloader.resume(scope) },
        onCancel = { downloader.cancel() },
        onInstall = {
            val snapshot = downloadState
            if (snapshot is UpdateDownloadController.State.Done) ApkInstaller.install(context, snapshot.file)
        },
        modifier = modifier
    )
}

/** 纯展示层（无网络、无副作用），视觉基线与预览直接渲染这一层。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun UpdateScreenContent(
    currentVersion: String,
    releases: List<ReleaseInfo>,
    loading: Boolean,
    errorMessage: String?,
    downloadState: UpdateDownloadController.State,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onInstall: () -> Unit,
    modifier: Modifier = Modifier
) {
    val latest = releases.firstOrNull()
    val hasNewer = latest != null && Version.isNewer(latest.version, currentVersion)
    val expanded = remember(releases) { mutableStateListOf<String>() }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        TopAppBar(
            title = { Text("软件更新", fontWeight = FontWeight.SemiBold) },
            navigationIcon = {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.surface,
                titleContentColor = MaterialTheme.colorScheme.onSurface
            )
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 20.dp, end = 20.dp, top = 16.dp, bottom = 32.dp
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item { VersionSummaryCard(currentVersion, latest?.version, hasNewer, loading, onRefresh) }

            if (hasNewer) {
                item {
                    DownloadSection(
                        release = latest,
                        state = downloadState,
                        onDownload = onDownload,
                        onPause = onPause,
                        onResume = onResume,
                        onCancel = onCancel,
                        onInstall = onInstall
                    )
                }
            }

            if (errorMessage != null) {
                item {
                    Text(
                        text = errorMessage,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            if (latest != null) {
                item { SectionTitle("更新日志") }
                item { ReleaseNotesCard(latest, expanded = true) }
            }

            val history = releases.drop(1)
            if (history.isNotEmpty()) {
                item { SectionTitle("历史版本") }
                items(history, key = { it.version }) { release ->
                    HistoryReleaseRow(
                        release = release,
                        expanded = expanded.contains(release.version),
                        onToggle = {
                            if (expanded.contains(release.version)) expanded.remove(release.version)
                            else expanded.add(release.version)
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp)
    )
}

@Composable
private fun VersionSummaryCard(
    currentVersion: String,
    latestVersion: String?,
    hasNewer: Boolean,
    loading: Boolean,
    onRefresh: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
    ) {
        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            VersionRow("当前版本", currentVersion)
            VersionRow("最新版本", latestVersion ?: if (loading) "检查中…" else "未知")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = when {
                        loading -> "正在检查更新…"
                        hasNewer -> "发现新版本，可下载安装"
                        latestVersion != null -> "已是最新版本"
                        else -> "暂时无法检查"
                    },
                    fontSize = 13.sp,
                    color = if (hasNewer) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.weight(1f))
                TextButton(onClick = onRefresh) { Text("重新检查", fontSize = 13.sp) }
            }
        }
    }
}

@Composable
private fun VersionRow(label: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(modifier = Modifier.weight(1f))
        Text(value, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun DownloadSection(
    release: ReleaseInfo?,
    state: UpdateDownloadController.State,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onInstall: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("下载更新包", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            when (state) {
                is UpdateDownloadController.State.Downloading -> {
                    UpdateProgressBar(fraction = state.fraction)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = formatPercent(state.fraction) + "  " + formatBytes(state.bytes) + " / " + formatBytes(state.total),
                            fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        TextButton(onClick = onPause) { Text("暂停", fontSize = 13.sp) }
                        TextButton(onClick = onCancel) { Text("取消", fontSize = 13.sp) }
                    }
                }
                is UpdateDownloadController.State.Paused -> {
                    UpdateProgressBar(fraction = state.fraction)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("已暂停", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(modifier = Modifier.weight(1f))
                        TextButton(onClick = onResume) { Text("继续", fontSize = 13.sp) }
                        TextButton(onClick = onCancel) { Text("取消", fontSize = 13.sp) }
                    }
                }
                is UpdateDownloadController.State.Done -> {
                    Text(
                        text = "已下载 " + formatBytes(state.bytes) + "，点击安装",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Button(onClick = onInstall, modifier = Modifier.fillMaxWidth()) { Text("安装更新") }
                }
                is UpdateDownloadController.State.Failed -> {
                    Text(state.message, fontSize = 13.sp, color = MaterialTheme.colorScheme.error)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = onDownload) { Text("重试") }
                    }
                }
                is UpdateDownloadController.State.Cancelled -> {
                    Text("已取消下载", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = onDownload) { Text("重新下载") }
                }
                else -> {
                    val sizeText = if (release != null && release.apkSizeBytes > 0) "（" + formatBytes(release.apkSizeBytes) + "）" else ""
                    Button(onClick = onDownload, modifier = Modifier.fillMaxWidth()) {
                        Text("下载更新 " + (release?.version ?: "") + sizeText)
                    }
                }
            }
        }
    }
}

/** 走 Item 358 的统一进度组件（禁止另造进度体系）。 */
@Composable
private fun UpdateProgressBar(fraction: Float) {
    LinearProgress(
        progress = fraction,
        height = ProgressHeight.Standard,
        labelPlacement = ProgressLabelPlacement.None
    )
}

@Composable
private fun ReleaseNotesCard(release: ReleaseInfo, expanded: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(release.title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text(release.publishedAt.take(10), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (release.notes.isBlank()) {
                Text("该版本没有填写更新说明", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text(release.notes, fontSize = 13.sp, lineHeight = 20.sp, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun HistoryReleaseRow(release: ReleaseInfo, expanded: Boolean, onToggle: () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onToggle),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(modifier = Modifier.padding(vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(release.version, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(modifier = Modifier.weight(1f))
                Text(release.publishedAt.take(10), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Icon(
                    imageVector = if (expanded) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                    contentDescription = if (expanded) "收起" else "展开",
                    modifier = Modifier.size(20.dp).padding(start = 6.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            AnimatedVisibility(visible = expanded) {
                Text(
                    text = if (release.notes.isBlank()) "（无更新说明）" else release.notes,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

private fun formatPercent(fraction: Float): String = ((fraction.coerceIn(0f, 1f)) * 100).toInt().toString() + "%"

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(java.util.Locale.ROOT, "%.0f KB", kb)
    val mb = kb / 1024.0
    return String.format(java.util.Locale.ROOT, "%.1f MB", mb)
}
