package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.first
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.State
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import android.content.res.Configuration
import com.example.yumoflatimagemanager.ui.components.TopGradientScrim
import com.example.yumoflatimagemanager.ui.components.EmptyState
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.ui.components.AlbumCard
import com.example.yumoflatimagemanager.ui.components.CreateAlbumCard
import com.example.yumoflatimagemanager.ui.components.RenameAlbumDialog
import com.example.yumoflatimagemanager.ui.components.MenuEntry
import com.example.yumoflatimagemanager.ui.components.SelectionActionGrid
import com.example.yumoflatimagemanager.ui.components.rememberMenuOrderState
import com.example.yumoflatimagemanager.ui.components.sortByIds
import com.example.yumoflatimagemanager.ui.components.ConfirmActionDialog
import com.example.yumoflatimagemanager.ui.components.CloudAttachNoAccountDialog
import com.example.yumoflatimagemanager.ui.components.CloudAttachPickerDialog
import com.example.yumoflatimagemanager.ui.components.CloudAttachRiskConfirmDialog
import com.example.yumoflatimagemanager.ui.components.attachRiskHintFor
import com.example.yumoflatimagemanager.ui.cloud.CloudAttachDecision
import com.example.yumoflatimagemanager.ui.cloud.cloudAccountUi
import com.example.yumoflatimagemanager.ui.cloud.cloudAttachDecision
import com.example.yumoflatimagemanager.ui.components.AlbumFilterGuide
import com.example.yumoflatimagemanager.ui.components.AlbumFilterGuideLanding
import com.example.yumoflatimagemanager.ui.components.AlbumFilterGuideBar
import com.example.yumoflatimagemanager.ui.components.AlbumFilterFlashTiming
import com.example.yumoflatimagemanager.ui.components.AlbumFilterHeaderRow
import com.example.yumoflatimagemanager.ui.components.rememberReduceMotion
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.launch
import com.example.yumoflatimagemanager.data.MenuOrderLogic
import com.example.yumoflatimagemanager.data.PrefKeys
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.clickable
import com.example.yumoflatimagemanager.data.PreferencesManager


/** 列表页隐私按钮的可用态 + 当前是否全私密（原 PrivacyButtonState 四态的内联化，映射逐一对应）。 */
private data class PrivacyUi(val enabled: Boolean, val isPrivate: Boolean)

/**
 * 列表页云端相关条目的两份视图：
 * - [panel]：「更多」面板实际渲染的条目（**受业务门控**，未接入云端时只有 cloud 一项，外观与改造前一致）；
 * - [edit]：菜单整理态用的条目标签表（**不受门控**，恒含 cloud/pin/release 三项）。
 * 整理态只借 id/icon/label 铺格子、不触发真实动作，因此条目齐全才能避免持久化 layout 里的
 * pin/release 查不到而把英文 id 裸显上屏（真机缺陷：中文界面露出 "pin"/"release" 两个字）。
 */
private data class AlbumListCloudEntries(
    val entries: List<MenuEntry>,
)

/**
 * 相册列表页「更多」面板的按钮全集：云端接入状态机（一条随状态变文案/图标）+ 固定 + 释放空间。
 * 从原先内联在浮层里的实现整段搬出，逐项保持一致，两条真机缺陷修复必须继续成立：
 * 1. 忙态只对**选中的相册**生效（用全局单值会跨相册污染）；
 * 2. 接入进行中仍显示「固定/释放」（原先 `!attaching` 让整排按钮消失）。
 * 除「取消中…」外，每个动作点完都先关面板（onDismiss）。
 */
@Composable
private fun rememberAlbumListCloudEntries(
    viewModel: MainViewModel,
    onDismiss: () -> Unit
): AlbumListCloudEntries {
    val attachProgress by viewModel.cloudAttachProgress.collectAsState()
    val selectedAlbums = viewModel.getSelectedAlbumsList()
    val anyLinked = selectedAlbums.isNotEmpty() && selectedAlbums.all {
        viewModel.mediaContentManager.isCloudLinked(it) || it.cloudDriveId != null
    }
    val attachUi = com.example.yumoflatimagemanager.sync.media.attachUiFor(
        attachProgress,
        selectedAlbums.map { com.example.yumoflatimagemanager.sync.media.albumKeyOf(it) }
    )
    val hasAttachable = com.example.yumoflatimagemanager.sync.media.hasAttachable(selectedAlbums)
    // 未完成接入（被杀/取消后遗留）：按钮显示"继续接入 X/Y"。
    val pendingAttach by viewModel.cloudPendingAttach.collectAsState()
    val pendingUi = com.example.yumoflatimagemanager.sync.media.pendingAttachUiFor(
        pendingAttach, selectedAlbums.map { it.id }
    )
    // 正在取消：选中相册里有任意一个在取消中 → 按钮显示"取消中…"且不可点。
    val cancelling by viewModel.cancellingAlbums.collectAsState()
    val isCancelling = selectedAlbums.any { it.id in cancelling }
    // 「释放空间」二次确认：本地照片删掉要重新下载才回来，属不可撤销动作，动手前先问一句。
    val showReleaseConfirm = remember { mutableStateOf(false) }
    // 接入云盘：动作发起那一刻读一次账号，按可用账号数决定 自动选中 / 弹选择器 / 提示去云盘中心。
    val attachScope = rememberCoroutineScope()
    var attachPicker by remember { mutableStateOf<CloudAttachDecision.PickAccount?>(null) }
    var attachPickerPrivate by remember { mutableStateOf(false) }
    var attachNoAccount by remember { mutableStateOf(false) }
    var attachRiskAccount by remember { mutableStateOf<Pair<String, String>?>(null) }
    val startCloudAttach: () -> Unit = {
        onDismiss()
        attachScope.launch {
            val accounts = viewModel.loadCloudAccountsForAttach().map { cloudAccountUi(it) }
            val privateAlbum = selectedAlbums.any { it.isPrivate }
            when (val decision = cloudAttachDecision(accounts, privateAlbum)) {
                CloudAttachDecision.NeedCloudAccount -> attachNoAccount = true
                is CloudAttachDecision.AutoSelected -> {
                    if (decision.privacyHint != null) {
                        attachRiskAccount = decision.accountId to decision.privacyHint
                    } else {
                        viewModel.attachSelectedAlbumsToCloud(decision.accountId)
                    }
                }
                is CloudAttachDecision.PickAccount -> {
                    attachPickerPrivate = privateAlbum
                    attachPicker = decision
                }
            }
        }
    }
    // 文案里的 N 只数**已接入云端**的选中项：未接入的没有云端备份，不在删除范围内。
    val linkedSelectedCount = selectedAlbums.count {
        viewModel.mediaContentManager.isCloudLinked(it) || it.cloudDriveId != null
    }

    val cloudEntry = when {
        // 取消中：按钮先变"取消中…"且禁用，收尾后自动回落（别让用户以为没点上）。
        isCancelling -> MenuEntry(
            id = MenuOrderLogic.ID_CLOUD,
            icon = Icons.Filled.CloudOff,
            label = "取消中…",
            enabled = false,
            onClick = {}
        )
        // 接入中：同一个按钮兼作"取消接入"（点了立即中止上传，已传的保留）。
        attachUi.busy -> MenuEntry(
            id = MenuOrderLogic.ID_CLOUD,
            icon = Icons.Filled.CloudOff,
            label = "取消接入 ${attachUi.done}/${attachUi.total}",
            onClick = {
                onDismiss()
                viewModel.cancelSelectedAlbumsAttach()
            }
        )
        // 未完成接入：显示"继续接入 X/Y"（用户点才续传，不自动跑）。
        pendingUi != null -> MenuEntry(
            id = MenuOrderLogic.ID_CLOUD,
            icon = Icons.Filled.CloudUpload,
            label = "继续接入 ${pendingUi.done}/${pendingUi.total}",
            onClick = {
                onDismiss()
                viewModel.attachSelectedAlbumsToCloud()
            }
        )
        // 已接入：删云端备份（原"取消接入"，改名避免与上面的"取消接入上传"混淆）。
        anyLinked -> MenuEntry(
            id = MenuOrderLogic.ID_CLOUD,
            icon = Icons.Filled.CloudOff,
            label = "删除云端备份",
            onClick = {
                onDismiss()
                viewModel.detachSelectedAlbumsFromCloud()
            }
        )
        else -> MenuEntry(
            id = MenuOrderLogic.ID_CLOUD,
            icon = Icons.Filled.CloudUpload,
            label = "接入云端",
            // 主相册/纯云/系统虚拟相册不可接入 → 变灰禁用；多选时只要有任意一个可接入就保持可点。
            enabled = attachUi.enabled && hasAttachable,
            onClick = { startCloudAttach() }
        )
    }

    // 已固定 → 显示"取消固定"；否则显示"固定到设备"。意图键=相册稳定 id（ADR 0057）。
    val anyPinned = selectedAlbums.any { alb ->
        viewModel.cloudAlbumStateFlow.value[
            com.example.yumoflatimagemanager.data.cloud.CloudIntentKeys.intentKeyOf(alb)
        ] ==
            com.example.yumoflatimagemanager.sync.media.MediaCloudActions.STATE_PINNED
    }
    val pinEntry = if (anyPinned) {
        MenuEntry(
            id = MenuOrderLogic.ID_PIN,
            icon = Icons.Filled.PushPin,
            label = "取消固定",
            // 固定/释放只对已接入云端的相册有意义；业务门控下移到 visible，
            // 这样全集自带可见性、顺序位仍被持久化（缺 id 也不会静默丢按钮）。
            visible = anyLinked,
            onClick = {
                onDismiss()
                viewModel.unpinSelectedAlbumsFromDevice()
            }
        )
    } else {
        MenuEntry(
            id = MenuOrderLogic.ID_PIN,
            icon = Icons.Filled.PushPin,
            label = "固定到设备",
            visible = anyLinked,
            onClick = {
                onDismiss()
                viewModel.pinSelectedAlbumsToDevice()
            }
        )
    }
    val releaseEntry = MenuEntry(
        id = MenuOrderLogic.ID_RELEASE_SPACE,
        icon = Icons.Filled.CloudDownload,
        label = "释放空间",
        visible = anyLinked,
        onClick = {
            // 不直接释放：先弹确认，确认后才关面板并执行。
            showReleaseConfirm.value = true
        }
    )

    if (showReleaseConfirm.value) {
        ConfirmActionDialog(
            title = "释放空间",
            message = "将删除 $linkedSelectedCount 个相册的本地照片，云端备份保留。",
            confirmLabel = "释放",
            onConfirm = {
                showReleaseConfirm.value = false
                onDismiss()
                viewModel.releaseSelectedAlbumsSpace()
            },
            onDismiss = { showReleaseConfirm.value = false },
        )
    }

    attachPicker?.let { decision ->
        CloudAttachPickerDialog(
            items = decision.items,
            hint = decision.hint,
            onConfirm = { item ->
                attachPicker = null
                val risk = attachRiskHintFor(item, attachPickerPrivate)
                if (risk != null) attachRiskAccount = item.accountId to risk
                else viewModel.attachSelectedAlbumsToCloud(item.accountId)
            },
            onDismiss = { attachPicker = null },
        )
    }
    if (attachNoAccount) {
        CloudAttachNoAccountDialog(
            onGoCloudCenter = {
                attachNoAccount = false
                onDismiss()
                viewModel.navigateToSettingsEntry(SettingsEntry.CLOUD_CENTER)
            },
            onDismiss = { attachNoAccount = false },
        )
    }
    attachRiskAccount?.let { (accountId, hint) ->
        CloudAttachRiskConfirmDialog(
            hint = hint,
            onConfirm = {
                attachRiskAccount = null
                viewModel.attachSelectedAlbumsToCloud(accountId)
            },
            onDismiss = { attachRiskAccount = null },
        )
    }

    return AlbumListCloudEntries(
        // 全集恒定；可见性由各条目的 visible 表达（pin/release 在未接入云端时 visible=false，
        // 保留顺序位不渲染）。渲染层只按 visible 过滤，缺 id 不会静默丢按钮。
        entries = listOf(cloudEntry, pinEntry, releaseEntry),
    )
}

// debounce 目前仍带 @FlowPreview 标记（coroutines 1.9 亦然），此处仅用其"静默窗口"语义、
// 不依赖会变的行为，故显式 opt-in 接受该预览 API。
@OptIn(kotlinx.coroutines.FlowPreview::class)
@Composable
fun AlbumsScreen(
    onAlbumClick: (Album) -> Unit,
    onCreateAlbumClick: () -> Unit,
    viewModel: MainViewModel,
    isSelectionMode: Boolean = false,
    onAlbumSelect: (Album) -> Unit,
    onAlbumLongClick: (Album) -> Boolean,
    isAlbumSelected: (Album) -> Boolean,
    // 与相册详情页同款：把「是否接近顶部」上报给顶栏，用于透明/变色过渡
    onScrollPositionChange: (Boolean) -> Unit = {},
    // 首屏相册条目封面全部显示时回调一次（首页封面耗时埋点，见 HomeCoverMilestone）。
    onFirstScreenCoversLoaded: () -> Unit = {},
    // 外层 Scaffold 的顶部/底部 inset。内容不再整体 padding，改由网格 contentPadding 让出，
    // 这样顶部渐变遮罩才能盖到顶栏下沿（与详情页一致的层级关系）。
    outerTopInset: Dp = 0.dp,
    outerBottomInset: Dp = 0.dp,
    modifier: Modifier = Modifier
) {
    // 相册列表在**本组件内**读取（而非由 App 传入）：这样 mainAlbums/customAlbums 变化只重组
    // AlbumsScreen 子树，不牵连 MainActivity.App 那棵巨型单体的其余分支（状态隔离，见 ADR）。
    val mainAlbums = viewModel.mainAlbums
    val customAlbums = viewModel.customAlbums
    val showRenameDialog = remember { mutableStateOf(false) }
    // 云状态角标：意图状态（PINNED/RELEASED，可观察）+ 相册内本地/云图计数 → 画角标
    val cloudAlbumState by viewModel.cloudAlbumStateFlow.collectAsState()
    val cloudAlbumBadges by viewModel.cloudAlbumBadges.collectAsState()
    LaunchedEffect(Unit) { viewModel.refreshCloudAlbumBadges() }
    // Item 406 阶段 B：有重复且没提示过 → 首次弹一次（只提示不自动删），关闭即永不主动再弹。
    val duplicateHintVisible by viewModel.duplicateHintVisible.collectAsState()
    val duplicateSuggestions by viewModel.duplicateSuggestions.collectAsState()
    if (duplicateHintVisible) {
        com.example.yumoflatimagemanager.ui.cloud.DuplicateFirstHintDialog(
            groupCount = duplicateSuggestions.size,
            onDismiss = { viewModel.dismissDuplicateHint() },
        )
    }
    fun badgeFor(a: Album): com.example.yumoflatimagemanager.ui.components.MediaCloudBadge? {
        // 是否已接入云端：用 isCloudLinked（看云端目录名集合，而非 cloudDriveId/云图列表）
        val linked = a.type == AlbumType.CLOUD || viewModel.mediaContentManager.isCloudLinked(a)
        if (!linked) return null
        // 计数走 MediaContentManager 的缓存 map（媒体变化时算一次），O(1) 读取。
        // 此前每卡每次重组都 getImagesByAlbumId（全库 filter + sort）→ 相册多时主线程尖峰。
        val counts = viewModel.mediaContentManager.badgeCountsFor(a.id)
            ?: (0 to 0) // 媒体尚未加载/该相册暂无条目：给 0，badgeForAlbum 自会按空处理
        val localCount = counts.first
        val cloudCount = counts.second
        val stateKey = com.example.yumoflatimagemanager.data.cloud.CloudIntentKeys.intentKeyOf(a)
        return com.example.yumoflatimagemanager.ui.components.badgeForAlbum(
            a, localCount, cloudCount, cloudAlbumState[stateKey], isLinked = linked
        )
    }
    val albumToRename = remember { mutableStateOf<Album?>(null) }

    // ==== 首屏封面完成埋点（见 HomeCoverMilestone）====
    // 首屏候选 = 前 2 行的相册卡（列数 × 2）。等这些卡的封面全部显示后再报"封面完成"，
    // 与「开屏图消失后 500ms 内首页封面全部可见」的目标口径一致。
    val currentFirstScreenIds = remember(mainAlbums, customAlbums, viewModel.albumsGridColumnCount) {
        val perRow = viewModel.albumsGridColumnCount.coerceAtLeast(1)
        (mainAlbums + customAlbums).take(perRow * 2).map { it.id }
    }
    // **冻结首次出现的首屏集合**：相册列表在启动过程中会被改写（缓存先行 → 媒体扫描 → 云相册到达），
    // 若每变一次就重算候选集，指标会一直等"最后一批"卡片，而云端卡片可能长期不就位。
    // 用户实际看到的是第一屏，所以量第一屏。集合一经确定不再跟随列表变化。
    val firstScreenIds = remember { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(currentFirstScreenIds) {
        if (firstScreenIds.value.isEmpty() && currentFirstScreenIds.isNotEmpty()) {
            firstScreenIds.value = currentFirstScreenIds
        }
    }
    val coversLoadedIds = remember { mutableStateMapOf<String, Boolean>() }
    val onFirstScreenCoversLoadedState = rememberUpdatedState(onFirstScreenCoversLoaded)
    // 仍在列表里的候选才算"该等的"：启动期列表会被整体替换（缓存→扫描→云相册），
    // 冻结集合里已在列表消失的卡不再被组合，回调永远不会来——若仍把它算进 all()，
    // 指标只能靠 3 秒兜底，等于在量兜底时长而不是封面就位时长。
    // 这条过滤同时也是"封面解码失败不再空转"的兜底：失败卡会由 AlbumCard 退回静态封面图并上报完成。
    val visibleAlbumIds = remember(mainAlbums, customAlbums) {
        (mainAlbums + customAlbums).mapTo(HashSet()) { it.id }
    }
    LaunchedEffect(firstScreenIds.value, coversLoadedIds.size, visibleAlbumIds) {
        val ids = firstScreenIds.value
        if (ids.isNotEmpty() && ids.all { coversLoadedIds[it] == true || it !in visibleAlbumIds }) {
            onFirstScreenCoversLoadedState.value()
        }
    }
    // 兜底：个别封面失败/卡住时最多 3s 也上报一次，避免指标永不完成。
    // **计时起点绑冻结后的集合**：绑 currentFirstScreenIds 会被列表改动反复重置，兜底永不触发。
    LaunchedEffect(firstScreenIds.value) {
        if (firstScreenIds.value.isEmpty()) return@LaunchedEffect
        kotlinx.coroutines.delay(3000)
        onFirstScreenCoversLoadedState.value()
    }
    val onCoverLoaded: (Album) -> Unit = { album ->
        if (album.id in firstScreenIds.value) coversLoadedIds[album.id] = true
    }
    // “更多”浮层展开状态
    val moreExpanded = remember { mutableStateOf(false) }
    val totalAlbumCount = mainAlbums.size + customAlbums.size

    val showEditAlbum = remember {
        derivedStateOf {
            val selectedAlbums = viewModel.getSelectedAlbumsList()
            selectedAlbums.size == 1 && selectedAlbums[0].type == AlbumType.GROUPED
        }
    }

    // 菜单顺序（外层 4 项 + 抽屉），按页持久化；长按底栏任一按钮进入整理态
    val menuOrder = rememberMenuOrderState(PrefKeys.MENU_ORDER_ALBUM_LIST)

    val gridState = rememberLazyGridState()
    // 恢复期闸门：为 true 时禁止一切写盘（debounce collect / onDispose 都跳过），
    // 防止「恢复点尚未滚到位前」Lazy 报出的钳制中间值（如 0）覆盖磁盘上的正确位置。
    // 恢复完成（成功滚到目标位，或本就无需恢复）后置 false，之后恢复正常写盘。
    //
    // 用 rememberSaveable 而非 remember：进程被系统回收后回来（savedInstanceState != null →
    // isColdStart=false → 既不清盘也不清会话内存），内存里的 (0,0) 已经丢了，只剩磁盘上的旧位置
    // （用户滚回顶部时被 (0,0) 红线守卫拒绝写盘）。此时若闸门重置为 true，恢复 effect 会按磁盘
    // 旧位置把页面跳到旧底部——正是"退出再回来位置变了"的体感。记住闸门的 false 才能沿用
    // gridState 自己 saveable 还原的位置。首次进入（无 savedInstanceState）仍是 true，语义不变。
    var pendingRestore by rememberSaveable { mutableStateOf(true) }
    // 顶部渐变遮罩显隐（与 onScrollPositionChange 同步）
    val nearTopForGradient = remember { mutableStateOf(true) }
    val configuration = LocalConfiguration.current
    val screenContext = androidx.compose.ui.platform.LocalContext.current

    // 滚动加载档位：与详情页同一套检测器。首页此前没有档位门控，封面卡不管滑多快都按
    // LOAD 全速解码；相册多、封面是大图时，快速甩动会同时排进几十个解码把 UI 线程拖住。
    // 这里只是让封面也跟着"极快时先不解、停稳再解"，画质与最终结果不变。
    val albumScrollMode by
        com.example.yumoflatimagemanager.ui.performance.ScrollPerformanceManager
            .rememberScrollLoadMode(
                lazyGridState = gridState,
                spanCount = viewModel.albumsGridColumnCount,
            )
    val albumInteractive =
        albumScrollMode != com.example.yumoflatimagemanager.ui.performance.ScrollLoadMode.HOLD

    if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
        // 色度验收：注册首页网格（列数取自设置），供探针做确定性滚动与洋红清零判定。
        com.example.yumoflatimagemanager.ui.performance.ChromaProbe.registerGrid(
            gridState,
            viewModel.albumsGridColumnCount,
        )
        // 场景四：从首帧起逐帧采样可见相册卡（id + 顶部 y），判定"入场期"是否还在
        // 陆续新增/位移。这是唯一能抓到"开屏消失后页面还在组装"的观测点——
        // uiautomator dump 单次 2s 太慢，完全错过该窗口。
        androidx.compose.runtime.LaunchedEffect(Unit) {
            com.example.yumoflatimagemanager.ui.performance.ChromaProbe.beginAlbumsEnter(
                com.example.yumoflatimagemanager.ui.performance.ChromaProbe.mainResumeTag
            )
            androidx.compose.runtime.snapshotFlow {
                gridState.layoutInfo.visibleItemsInfo.map { it.key.toString() to it.offset.y }
            }.collect {
                com.example.yumoflatimagemanager.ui.performance.ChromaProbe.sampleAlbumsEnter(it)
            }
        }
    }

    // 「我的相册」三态过滤态：初值从 PreferencesManager 读，切换时写回；切页/杀进程后保留。
    // 用 rememberSaveable 兜住进程内重组，持久化兜住杀进程重启。
    val prefs = remember { PreferencesManager.getInstance(screenContext) }
    val customFilter = androidx.compose.runtime.saveable.rememberSaveable {
        mutableStateOf(CustomAlbumFilter.fromPersisted(prefs.getString("albums_custom_filter_state", CustomAlbumFilter.ALL.name)))
    }
    // 云相册判定与 badgeFor 的 linked 口径完全一致：type==CLOUD 或 isCloudLinked。
    val isCloudAlbum: (Album) -> Boolean = remember(viewModel) {
        { a -> a.type == AlbumType.CLOUD || viewModel.mediaContentManager.isCloudLinked(a) }
    }
    val visibleCustomAlbums = remember(customAlbums, customFilter.value) {
        filterCustomAlbums(customAlbums, customFilter.value, isCloudAlbum)
    }
    // 网格里一个云相册都没有 → 隐藏「/云相册」段且整行不可点。
    // 判定基于**未过滤的** customAlbums，避免过滤后自己把自己锁死（CLOUD 态下仍能切回）。
    val hasCloudAlbum = remember(customAlbums) { customAlbums.any { isCloudAlbum(it) } }
    // 三态筛选行「可点」暗示：累计点击达 3 次后不再显示（只提示头几次，教一次即可）。
    // PreferencesManager 无 getInt/putInt，故用 Long 存取计数（等价，且是它既有的能力）。
    var tabHintClicks by remember {
        mutableStateOf(prefs.getLong(com.example.yumoflatimagemanager.data.PrefKeys.TAB_CLICK_HINT_COUNT, 0L))
    }
    val showTabHint = hasCloudAlbum && tabHintClicks < 3L
    // ==== Item 354：筛选态底部引导条 + 「显示全部」回位闪光 ====
    // 引导条只在筛选态 != ALL 时出现（未筛选时整条不渲染、不留占位）；隐藏数量只算自定义相册，
    // 主要相册不受该筛选影响。状态源仍是 customFilter，不新建第二份筛选状态。
    val filterGuideVisible = AlbumFilterGuide.isVisible(customFilter.value)
    val hiddenCustomAlbumCount =
        AlbumFilterGuide.hiddenCount(customAlbums.size, visibleCustomAlbums.size)
    // 回位闪光计数器：每点一次「显示全部」、滚到筛选行后 +1；筛选行只看它递增（纯计数，不动相册数据）。
    var filterFlashCount by remember { mutableIntStateOf(0) }
    // 闪光期间才亮「筛选开关」位置提示（D4）；闪完即收回，避免常驻改变筛选行观感（D3）。
    var filterHintVisible by remember { mutableStateOf(false) }
    val reduceMotion = rememberReduceMotion()
    val showAllScope = rememberCoroutineScope()
    // 点「显示全部」的顺序（不能颠倒）：① 平滑滚回筛选行 ② 到位后闪光 ③ 最后才清筛选。
    // 先清筛选会让网格整屏重排，用户看不到「就是这个开关把相册藏起来的」。
    val onShowAllAlbums: () -> Unit = {
        showAllScope.launch {
            // 主动滚动即视为用户当前位置已确定，放闸「恢复滚动位」，否则清筛选后列表一增多
            // 可能触发恢复 effect 把页面拽回旧保存位。
            pendingRestore = false
            gridState.animateScrollToItem(AlbumsGridScrollAnchor.filterRowIndex(mainAlbums.size))
            filterFlashCount += 1
            filterHintVisible = true
            kotlinx.coroutines.delay(AlbumFilterFlashTiming.TOTAL_MILLIS)
            filterHintVisible = false
            customFilter.value = CustomAlbumFilter.ALL
            prefs.putString("albums_custom_filter_state", CustomAlbumFilter.ALL.toPersisted())
        }
    }
    // 列表末尾为提示条留滚动余量（要求 2）：提示条现在是网格**最后一项**，不再需要为「贴底浮层」预留整条高度，
    // 只额外留 [AlbumFilterGuideLanding.trailingRoomDp] 的呼吸位，保证它能完整滚进视野、不被底部按钮遮挡。
    val filterGuideTrailingPadding = if (filterGuideVisible) AlbumFilterGuideLanding.trailingRoomDp().dp else 0.dp
    // 提示条在网格里的扁平下标（列表最后一项；见 AlbumsGridScrollAnchor）。
    val guideIndex = AlbumsGridScrollAnchor.filterGuideIndex(
        mainAlbums.size,
        visibleCustomAlbums.size,
        hasCreateCard = !isSelectionMode,
    )
    // 带持久化筛选态**首屏进入**时不自动滚：用户是带着筛选态回来的，直接甩到底部反而更怪（要求 1 的「必须翻到末尾」）。
    // 只有**本次会话内筛选态发生变化**时才主动把列表滚到落点，否则提示条永远没机会被看到。
    val initialFilter = remember { customFilter.value }
    // 云相册全部消失（删除/取消接入）时回落 ALL，否则会停在 CLOUD 态看空网格且无入口切回。
    LaunchedEffect(hasCloudAlbum) {
        if (!hasCloudAlbum && customFilter.value != CustomAlbumFilter.ALL) {
            customFilter.value = CustomAlbumFilter.ALL
            prefs.putString("albums_custom_filter_state", CustomAlbumFilter.ALL.toPersisted())
        }
    }

    // "所有"相册拼图封面：与相册网格**同源**——按「所有」相册的排序设置取前 4 张，
    // 响应式更新（媒体变化经 snapshot state 重算；排序变更靠返回首页重进 composition 重算）。
    val allAlbumCoverImages = remember {
        derivedStateOf {
            val mc = viewModel.mediaContentManager
            com.example.yumoflatimagemanager.media.AllAlbumCover.tiles(
                mc.allImages,
                mc.allVideos,
                mc.allPrivateImages,
                mc.allCloudImages,
                com.example.yumoflatimagemanager.data.ConfigManager
                    .readAlbumConfig()
                    .sortConfigs[com.example.yumoflatimagemanager.media.AllAlbumCover.ALL_ALBUM_ID],
            )
        }
    }

    // "视频"等**可能全视频**的虚拟相册卡封面：走 MediaThumb 抽首帧（AlbumCard 非 all 分支原先
    // 用只认图片的加载器，抽帧失败退回的视频 uri 解不出 → 黑屏）。候选集与网格
    // getImagesByAlbumId("video") 同源（本地视频 + 私密视频），按 sortConfigs["video"] 排序取首张。
    val videoCoverItem = remember {
        derivedStateOf {
            val mc = viewModel.mediaContentManager
            val candidates = mc.allVideos + mc.allPrivateImages.filter { it.isVideo }
            com.example.yumoflatimagemanager.media.CoverPicker.pickFirstItem(
                candidates,
                com.example.yumoflatimagemanager.data.ConfigManager
                    .readAlbumConfig()
                    .sortConfigs["video"]
                    ?: com.example.yumoflatimagemanager.data.defaultSortConfigFor("video"),
            )
        }
    }

    // 恢复滚动位：**必须等**数据就绪且首帧布局算完（totalItemsCount>0）再滚。
    // 旧写法在 composition 首帧就 scrollToItem，此时 Lazy 还没测量真实条目数，
    // 会把 index 钳制到当前可见上限（常见为 0）——随后写盘逻辑把这个钳制值覆盖回去，
    // 造成「快滚后进相册、退出位置回退」。用数据作键：列表从缓存→扫描→云相册逐步到位时，
    // 每次换键都会重试，直到某次命中「已就绪 + 有可见条目」才真正滚到位并放行写盘。
    // 网格扁平 item 顺序的两段相册 id（供「索引↔id」换算；见 AlbumsGridScrollAnchor）。
    // 用 id 而非下标作锚点：列数随方向变化时，同一裸下标指向的相册会漂移（用户拍板的次因）。
    val mainAlbumIds = remember(mainAlbums) { mainAlbums.map { it.id } }
    val visibleCustomAlbumIds = remember(visibleCustomAlbums) { visibleCustomAlbums.map { it.id } }
    // 供写盘 effect 取「最新」id 列表：save effect 键是 gridState（不随列表重启），
    // 用 rememberUpdatedState 保证它读到的是当前列表而非首帧快照。
    val latestMainIds by rememberUpdatedState(mainAlbumIds)
    val latestCustomIds by rememberUpdatedState(visibleCustomAlbumIds)

    LaunchedEffect(mainAlbums, visibleCustomAlbums) {
        // **只恢复一次**：数据到位滚到位后即放闸。此后列表再变（增删相册）重启本 effect，
        // 必须直接跳过，否则会把已滚到别处的用户强拽回旧保存位。
        if (!pendingRestore) return@LaunchedEffect
        // 若 gridState 已被 rememberLazyGridState 的 saveable 还原到非顶部（典型为转屏重建），
        // 说明屏幕上已是真实位置，不该再拿磁盘旧值覆盖（否则会跳位）。直接放闸。
        if (gridState.firstVisibleItemIndex != 0 || gridState.firstVisibleItemScrollOffset != 0) {
            pendingRestore = false
            return@LaunchedEffect
        }
        val saved: com.example.yumoflatimagemanager.data.ScrollPosition = viewModel.loadGridScroll()
        if (saved.index == 0 && saved.offset == 0) {
            // 本就该在顶部：无需滚，直接放闸。
            pendingRestore = false
            return@LaunchedEffect
        }
        // 目标下标：优先按保存的相册 id 在当前列表里重算（列数/增删后仍锁定同一张卡）；
        // id 为空（顶部是标题项/旧数据）或该相册已不在列表（被删/被过滤）→ 回退到裸下标。
        val targetIndex = saved.albumId
            ?.let { AlbumsGridScrollAnchor.indexOfAlbum(it, mainAlbumIds, visibleCustomAlbumIds) }
            ?: saved.index
        // 先读保存位，再等条目数**超过**它——保证 scrollToItem 不会被 Lazy 钳制到更小 index。
        // 热启动首帧常只有表头项、相册数据随后才到；等到够数再滚，才不会先滚个钳制值又放闸。
        kotlinx.coroutines.withTimeoutOrNull(5000L) {
            androidx.compose.runtime.snapshotFlow { gridState.layoutInfo.totalItemsCount }
                .first { it > targetIndex }
        }
        val count = gridState.layoutInfo.totalItemsCount
        if (count == 0) {
            // 数据还没到（等待超时）——不放闸也不写盘：磁盘里的正确位置原样保留，
            // 等列表数据到位触发本 effect 重启再重试恢复；即使此刻离开页面也不会写坏值。
            return@LaunchedEffect
        }
        // **复检一次**：等待期间用户可能已经自己滚动了（热启动列表分批到位，常耗时数百 ms）。
        // 此时若仍 scrollToItem(saved)，会把用户刚滑动的位置强行拽回保存位——正是"回弹"体感。
        // 与 :504 同口径：屏幕已不在顶部就说明有真实位置，放闸别覆盖。
        if (gridState.firstVisibleItemIndex != 0 || gridState.firstVisibleItemScrollOffset != 0) {
            pendingRestore = false
            return@LaunchedEffect
        }
        // 目标下标超出当前条目数（相册被删）时钳制收尾，绝不把闸门永久卡死。
        gridState.scrollToItem(targetIndex.coerceIn(0, count - 1), saved.offset)
        pendingRestore = false
    }

    LaunchedEffect(configuration.orientation) {
        // 档位表是按屏宽算的，必须跟着方向重算：只在启动算一次的话，
        // 横屏后网格列数变了、每格实际更宽，却仍用竖屏推出来的解码边长 → 放大后发糊。
        com.example.yumoflatimagemanager.media.SizeTierTable.refresh(screenContext)
        viewModel.updateAlbumsGridColumnCountForOrientation()
    }

    // 「是否接近顶部」只在布尔翻转时才变：用 derivedStateOf 收口，effect 键绑这个布尔，
    // 避免每帧滚动都重启 effect（旧写法按 index/offset 作键，offset 每帧变 → 每帧重启）。
    val isNearTop by remember { derivedStateOf {
        gridState.firstVisibleItemIndex == 0 && gridState.firstVisibleItemScrollOffset < 100
    } }
    LaunchedEffect(isNearTop) {
        onScrollPositionChange(isNearTop)
        nearTopForGradient.value = isNearTop
    }

    // **滚动的写盘要防抖**：firstVisibleItemScrollOffset 每帧都变，旧写法每帧同步做
    // Moshi 序列化整份 album.json + 写文件 + rename（全在 UI 线程）→ 掉帧。
    // 改为 snapshotFlow + debounce：滚动停下 400ms 才写一次，仍写真实滚动位。
    // （saveGridScroll 内部保留「无变化不写」「(0,0) 不写」两道守卫，见 MediaActionsImpl；
    //  这两道守卫是防止默认值+mtime 覆盖云端配置的红线，本处不碰。）
    LaunchedEffect(gridState) {
        androidx.compose.runtime.snapshotFlow {
            gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset
        }
            .debounce(400)
            .collect { (index, offset) ->
                // 恢复期不写：此刻的滚动位可能是钳制中间值，写下去会覆盖正确位置。
                if (pendingRestore) return@collect
                // 一并记录顶部可见相册的 id 作稳定锚点（列数/增删后仍能锁定同一张卡）。
                val topId = AlbumsGridScrollAnchor.albumIdAt(index, latestMainIds, latestCustomIds)
                viewModel.saveGridScroll(index, offset, topId)
            }
    }
    // 离开页面时补写一次最终位置：debounce 在 400ms 内被取消的尾值不会丢，
    // 保证「快速滚一下立刻返回」也不会回退到旧位置。
    DisposableEffect(gridState) {
        onDispose {
            // 恢复尚未完成就离开（如进详情比恢复还快、或空列表）→ 不写，保住磁盘里的原位置。
            // 用 if 包住而非早退：onDispose 的 lambda 非 inline，`return@DisposableEffect` 会编译不过。
            if (!pendingRestore) {
                val index = gridState.firstVisibleItemIndex
                val topId = AlbumsGridScrollAnchor.albumIdAt(index, latestMainIds, latestCustomIds)
                viewModel.saveGridScroll(
                    index,
                    gridState.firstVisibleItemScrollOffset,
                    topId
                )
            }
        }
    }

    // 进页面先按当前状态上报一次，避免首帧顶栏颜色错
    LaunchedEffect(Unit) {
        val nearTop = gridState.firstVisibleItemIndex == 0 &&
            gridState.firstVisibleItemScrollOffset < 100
        onScrollPositionChange(nearTop)
    }

    // 隐私按钮四态：逻辑与原 PrivacyButtonState 完全一致，只是内联成数据（enabled + 当前是否全私密）
    val privacyUi = remember { derivedStateOf {
        val selectedAlbums = viewModel.getSelectedAlbumsList()
        when {
            selectedAlbums.isEmpty() ||
                selectedAlbums.any { it.type == AlbumType.MAIN } ||
                selectedAlbums.any { it.type == AlbumType.SYSTEM } ||
                selectedAlbums.any { it.type == AlbumType.GROUPED } -> PrivacyUi(enabled = false, isPrivate = false)
            selectedAlbums.all { it.isPrivate } -> PrivacyUi(enabled = true, isPrivate = true)
            selectedAlbums.all { !it.isPrivate } -> PrivacyUi(enabled = true, isPrivate = false)
            else -> PrivacyUi(enabled = false, isPrivate = false)
        }
    }}

    val canDeleteAlbums = viewModel.canDeleteSelectedAlbums()
    val canRenameAlbum = viewModel.canRenameSelectedAlbum()

    // 外层按钮（列表页）：删除 / 编辑相册（或重命名）/ 隐私；文案与可用态与原固定底栏逐项一致
    val outerEntries = remember(
        menuOrder.layout,
        showEditAlbum.value,
        privacyUi.value,
        canDeleteAlbums,
        canRenameAlbum
    ) {
        val privacy = privacyUi.value
        val editAlbumMode = showEditAlbum.value
        val all = listOf(
            MenuEntry(
                id = MenuOrderLogic.ID_DELETE,
                icon = Icons.Filled.Delete,
                label = "删除",
                enabled = canDeleteAlbums,
                onClick = { viewModel.showDeleteAlbumConfirm() }
            ),
            MenuEntry(
                id = MenuOrderLogic.ID_ALBUM_EDIT,
                icon = Icons.Filled.Edit,
                label = if (editAlbumMode) "编辑相册" else "重命名",
                // 编辑相册不受重命名条件限制；重命名才看 canRename
                enabled = if (editAlbumMode) true else canRenameAlbum,
                onClick = {
                    if (editAlbumMode) {
                        viewModel.navigateToAlbumEdit()
                    } else {
                        val album = viewModel.getSingleSelectedCustomAlbum()
                        if (album != null) {
                            albumToRename.value = album
                            showRenameDialog.value = true
                        }
                    }
                }
            ),
            MenuEntry(
                id = MenuOrderLogic.ID_PRIVACY,
                icon = if (privacy.isPrivate) Icons.Filled.LockOpen else Icons.Filled.Lock,
                label = if (privacy.isPrivate) "取消私密" else "设为私密",
                enabled = privacy.enabled,
                onClick = { viewModel.toggleSelectedAlbumsPrivacy() }
            )
        )
        sortByIds(all, menuOrder.layout.outer)
    }

    // 抽屉（更多面板）按钮：云端接入状态机 + 固定 + 释放空间
    val cloudEntries = rememberAlbumListCloudEntries(
        viewModel = viewModel,
        onDismiss = { moreExpanded.value = false }
    )
    // 抽屉排序现由 SelectionActionGrid 内部按 menuOrder.layout 完成，不再需要预排序副本。

    Scaffold(
        // 内层 Scaffold：inset 已由外层（MainActivity 的 Scaffold + innerPadding）消费，
        // 这里置零，避免 edge-to-edge 下状态栏/导航栏留白被算两遍（顶部大空白）。
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        // 透明容器：顶栏渐变遮罩要盖在内容上，Scaffold 若铺不透明底会挡住遮罩（白条）
        containerColor = Color.Transparent,
        bottomBar = {
            AnimatedVisibility(
                visible = isSelectionMode,
                enter = slideInVertically(
                    initialOffsetY = { it },
                    animationSpec = tween(durationMillis = 300)
                ) + fadeIn(
                    animationSpec = tween(durationMillis = 200)
                ),
                exit = slideOutVertically(
                    targetOffsetY = { it },
                    animationSpec = tween(durationMillis = 300)
                ) + fadeOut(
                    animationSpec = tween(durationMillis = 150)
                )
            ) {
                SelectionActionGrid(
                    outerEntries = outerEntries,
                    drawerEntries = cloudEntries.entries,
                    menuOrder = menuOrder,
                    expanded = moreExpanded.value,
                    onToggleMore = { moreExpanded.value = !moreExpanded.value },
                    onExpandedChange = { moreExpanded.value = it },
                    // 抽屉可见项为空（未接入云端且无固定/释放）时「更多」置灰
                    moreEnabled = cloudEntries.entries.any { it.visible }
                )
            }

            if (showRenameDialog.value && albumToRename.value != null) {
                RenameAlbumDialog(
                    album = albumToRename.value!!,
                    onRename = { newName ->
                        viewModel.renameAlbum(albumToRename.value!!, newName)
                        showRenameDialog.value = false
                    },
                    onCancel = { showRenameDialog.value = false }
                )
            }
        },
        topBar = {
        }
    ) { paddingValues ->
        Box(modifier = Modifier.fillMaxSize()) {
        // 滚动落点（要求 5）：提示条是列表最后一项，要看到它必须滚到列表末尾。
        // 筛选态在本次会话内发生变化时，页面主动把列表滚到「最佳阅读位」：
        //   - 已经停在最佳阅读位（完整可见 + 与底部按钮留呼吸位 + 中心在阅读带内）→ 不打扰用户；
        //   - 只是「露出一半」或「贴死底部被遮挡」→ 滚到落点；
        //   reduceMotion 时改用瞬间跳转，不播滚动动画。
        // LocalDensity 是 @Composable，只能在组合期读；先取出来，协程里用。
        val guideDensity = androidx.compose.ui.platform.LocalDensity.current.density
        LaunchedEffect(customFilter.value) {
            if (!filterGuideVisible) return@LaunchedEffect
            if (customFilter.value == initialFilter) return@LaunchedEffect // 首屏带着持久化筛选态：不自动滚
            pendingRestore = false
            val layout = gridState.layoutInfo
            val viewportHeightDp = layout.viewportSize.height / guideDensity
            val bottomInsetDp =
                (outerBottomInset.coerceAtLeast(paddingValues.calculateBottomPadding())).value
            val guideItem = layout.visibleItemsInfo.firstOrNull { it.index == guideIndex }
            if (guideItem != null) {
                val topDp = guideItem.offset.y / guideDensity
                val heightDp = guideItem.size.height / guideDensity
                if (AlbumFilterGuideLanding.isBestReadingPosition(
                        topDp, heightDp, viewportHeightDp, bottomInsetDp
                    )
                ) {
                    return@LaunchedEffect
                }
            }
            if (reduceMotion) {
                gridState.scrollToItem(guideIndex)
            } else {
                gridState.animateScrollToItem(guideIndex)
            }
        }
        // 空态：一个相册都没有时不留白屏
        if (totalAlbumCount == 0) {
            EmptyState(
                icon = Icons.Filled.Dashboard,
                title = "还没有相册",
                message = "点击右下角按钮创建第一个相册"
            )
        }
        LazyVerticalGrid(
            state = gridState,
            columns = GridCells.Fixed(viewModel.albumsGridColumnCount),
            // 惯性收尾截断：与详情页同一个组件，砍掉甩动末尾那几个像素的蠕动
            flingBehavior =
                com.example.yumoflatimagemanager.ui.performance.rememberTruncatingFlingBehavior(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            // 顶部让出「状态栏 + 顶栏」高度（来自外层 Scaffold），底部让出导航栏；
            // 不用整体 padding，否则遮罩会被推到顶栏下方、盖不到顶栏。
            contentPadding = PaddingValues(
                top = outerTopInset + 12.dp,
                // 底部让位跟随内层 Scaffold 的实际 padding：多选菜单是单容器可折叠的，
                // 展开「更多」时 bottomBar 变高，这里必须同步跟着变，否则抽屉会盖住内容。
                // 非多选态 bottomBar 为空、内层 padding 为 0，故与外层导航栏 inset 取较大值，
                // 避免内容钻到导航栏下面（收起态取到的就是 outerBottomInset，与改动前等价）。
                // 末尾留呼吸位（要求 2）：提示条是最后一项，它自身的滚动由末尾留白保证能完整滚进视野。
                bottom = outerBottomInset.coerceAtLeast(paddingValues.calculateBottomPadding()) + 12.dp + filterGuideTrailingPadding
            ),
            modifier = modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp),
            content = {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        modifier = Modifier.padding(bottom = 12.dp, top = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Dashboard,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "主要相册",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }

                items(mainAlbums, key = { it.id }, contentType = { "album" }) {
                    // 增删/重排时平滑过渡，避免相册列表整屏闪变
                    Box(modifier = Modifier.animateItem()) {
                        AlbumCard(
                            album = it,
                            onAlbumClick = onAlbumClick,
                            onAlbumSelect = onAlbumSelect,
                            onAlbumLongClick = onAlbumLongClick,
                            isSelectionMode = isSelectionMode,
                            isSelected = isAlbumSelected(it),
                            allAlbumCoverImages = if (it.id == "all") allAlbumCoverImages.value else null,
                            // "视频"卡借 MediaThumb 抽首帧，消除黑屏（详见 videoCoverItem 注释）
                            coverImageItem = if (it.id == "video") videoCoverItem.value else null,
                            cloudBadge = badgeFor(it),
                            cloudAccountBadge = cloudAlbumBadges[it.name],
                            onCoverLoaded = { onCoverLoaded(it) },
                            allowNewDecode = albumInteractive,
                            decodeMode = albumScrollMode,
                        )
                    }
                }

                item(span = { GridItemSpan(maxLineSpan) }) {
                    // 三态筛选行（Item 354 抽成组件，行为/位置不变）：整行可点切下一态；
                    // flashCount 由「显示全部」的回位流程 +1，触发一次强调色描边脉冲。
                    AlbumFilterHeaderRow(
                        state = customFilter.value,
                        hasCloudAlbum = hasCloudAlbum,
                        showToggleHint = showTabHint,
                        flashCount = filterFlashCount,
                        showFilterHint = filterHintVisible,
                        reduceMotion = reduceMotion,
                        onToggle = {
                            val next = nextCustomAlbumFilter(customFilter.value, hasCloudAlbum)
                            customFilter.value = next
                            prefs.putString("albums_custom_filter_state", next.toPersisted())
                            // 每点一次计一次，满 3 次后暗示不再出现（持久化）。
                            if (tabHintClicks < 3L) {
                                val n = tabHintClicks + 1
                                tabHintClicks = n
                                prefs.putLong(PrefKeys.TAB_CLICK_HINT_COUNT, n)
                            }
                        },
                        // 位置与内边距与抽出前逐字一致（top 24 / bottom 12）
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp, top = 24.dp),
                    )
                }

                items(visibleCustomAlbums, key = { it.id }, contentType = { "album" }) {
                    Box(modifier = Modifier.animateItem()) {
                        AlbumCard(
                            album = it,
                            onAlbumClick = onAlbumClick,
                            onAlbumSelect = onAlbumSelect,
                            onAlbumLongClick = onAlbumLongClick,
                            isSelectionMode = isSelectionMode,
                            isSelected = isAlbumSelected(it),
                            cloudBadge = badgeFor(it),
                            cloudAccountBadge = cloudAlbumBadges[it.name],
                            onCoverLoaded = { onCoverLoaded(it) },
                            allowNewDecode = albumInteractive,
                            decodeMode = albumScrollMode,
                        )
                    }
                }

                if (!isSelectionMode) {
                    item {
                        CreateAlbumCard {
                            onCreateAlbumClick()
                        }
                    }
                }

                // Item 385：引导条是相册列表内容的**最后一项**（不是贴屏浮层，要求 1）。
                // 占满整行、作为最后一个 item 参与滚动；末尾留白由 contentPadding 的底部呼吸位提供（要求 2）。
                if (filterGuideVisible) {
                    item(key = "album_filter_guide", span = { GridItemSpan(maxLineSpan) }) {
                        AlbumFilterGuideBar(
                            state = customFilter.value,
                            hiddenCount = hiddenCustomAlbumCount,
                            onShowAll = onShowAllAlbums,
                            reduceMotion = reduceMotion,
                            modifier = Modifier.padding(top = 12.dp),
                        )
                    }
                }
            }
        )



            // 与相册详情页同款的顶部渐变遮罩（共用 TopGradientScrim，参数完全一致）
            TopGradientScrim(isNearTop = nearTopForGradient.value)

            // 旧的「更多」浮层 / 整理浮层已并入 bottomBar 的单容器 SelectionActionGrid，
            // 这里不再有独立浮层（收起时点「更多」向上展开，长按任一按钮进入拖拽）。
        }
    }
}
