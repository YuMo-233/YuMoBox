package com.example.yumoflatimagemanager.ui.screens

import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.flow.debounce
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.remember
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
import com.example.yumoflatimagemanager.ui.theme.Elevation
import com.example.yumoflatimagemanager.ui.theme.Radius
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.ui.components.AlbumCard
import com.example.yumoflatimagemanager.ui.components.CreateAlbumCard
import com.example.yumoflatimagemanager.ui.components.RenameAlbumDialog
import com.example.yumoflatimagemanager.ui.components.SelectionBottomBar
import com.example.yumoflatimagemanager.ui.components.SelectionActionButton
import com.example.yumoflatimagemanager.ui.components.SelectionMoreOverlay
import com.example.yumoflatimagemanager.ui.components.PrivacyButtonState
import com.example.yumoflatimagemanager.ui.components.SelectionPageType
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.clickable
import com.example.yumoflatimagemanager.data.PreferencesManager

/**
 * 景深标题字：颜色恒定，只用缩放表现远近。
 * 缩放由调用方按三态算好传入（都开=1.0，只开一个=1.16 突出 + 另一个 0.82），
 * 切换走 spring 带回弹，像从屏幕里弹出来。
 * 用 graphicsLayer（不是改 fontSize），文字占位不变，两段位置不会左右跳。
 */
@Composable
private fun DepthTitleText(
    label: String,
    targetScale: Float,
    baseStyle: TextStyle,
    color: Color
) {
    val scale by animateFloatAsState(
        targetValue = targetScale,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "depthTitleScale"
    )
    // graphicsLayer 缩放不参与布局，放大后会压到邻居。这里同步补等量横向 padding 预留空间，
    // 让「/」和相邻段自动让位（放大越多，两侧留白越多）。
    val reserve = ((scale - 1f).coerceAtLeast(0f) * 30f).dp
    Text(
        text = label,
        color = color,
        style = baseStyle,
        fontWeight = FontWeight.Medium,
        maxLines = 1,
        modifier = Modifier
            .padding(horizontal = reserve)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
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
        val stateKey = a.name // 意图键统一用相册名（与 MediaCloudActions/reconcile 一致，见 P0-3）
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

    val gridState = rememberLazyGridState()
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

    LaunchedEffect(Unit) {
        val (firstIndex, firstOffset) = viewModel.loadGridScroll()
        if (firstIndex > 0 || firstOffset > 0) {
            gridState.scrollToItem(firstIndex, firstOffset)
        }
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
            .collect { (index, offset) -> viewModel.saveGridScroll(index, offset) }
    }
    // 离开页面时补写一次最终位置：debounce 在 400ms 内被取消的尾值不会丢，
    // 保证「快速滚一下立刻返回」也不会回退到旧位置。
    DisposableEffect(gridState) {
        onDispose {
            viewModel.saveGridScroll(
                gridState.firstVisibleItemIndex,
                gridState.firstVisibleItemScrollOffset
            )
        }
    }

    // 进页面先按当前状态上报一次，避免首帧顶栏颜色错
    LaunchedEffect(Unit) {
        val nearTop = gridState.firstVisibleItemIndex == 0 &&
            gridState.firstVisibleItemScrollOffset < 100
        onScrollPositionChange(nearTop)
    }

    val privacyButtonState = remember { derivedStateOf {
        val selectedAlbums = viewModel.getSelectedAlbumsList()

        if (selectedAlbums.isEmpty() || selectedAlbums.any { it.type == AlbumType.MAIN } || selectedAlbums.any { it.type == AlbumType.SYSTEM } || selectedAlbums.any { it.type == AlbumType.GROUPED }) {
            return@derivedStateOf PrivacyButtonState.DISABLED
        }

        val allPrivate = selectedAlbums.all { it.isPrivate }
        val allPublic = selectedAlbums.all { !it.isPrivate }

        if (allPrivate) {
            PrivacyButtonState.REMOVE_PRIVATE
        } else if (allPublic) {
            PrivacyButtonState.SET_TO_PRIVATE
        } else {
            PrivacyButtonState.DISABLED
        }
    }}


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
                SelectionBottomBar(
                    onShare = { },
                    onAddTo = { },
                    onDelete = { viewModel.showDeleteAlbumConfirm() },
                    onTag = { },
                    onMore = { },
                    onRename = {
                        val album = viewModel.getSingleSelectedCustomAlbum()
                        if (album != null) {
                            albumToRename.value = album
                            showRenameDialog.value = true
                        }
                    },
                    onEditAlbum = {
                        viewModel.navigateToAlbumEdit()
                    },
                    canRename = viewModel.canRenameSelectedAlbum(),
                    canDelete = viewModel.canDeleteSelectedAlbums(),
                    showEditAlbum = showEditAlbum.value,
                    onTogglePrivacy = { viewModel.toggleSelectedAlbumsPrivacy() },
                    privacyButtonState = privacyButtonState.value,
                    pageType = SelectionPageType.ALBUM_LIST,
                    moreExpanded = moreExpanded.value,
                    onToggleMore = { moreExpanded.value = !moreExpanded.value }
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
                bottom = outerBottomInset + 12.dp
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
                            onCoverLoaded = { onCoverLoaded(it) },
                            allowNewDecode = albumInteractive,
                            decodeMode = albumScrollMode,
                        )
                    }
                }

                item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 12.dp, top = 24.dp)
                            .then(
                                // 有云相册才可点：整行切三态；无云相册时不设 clickable（标题保持静态）
                                if (hasCloudAlbum) {
                                    Modifier.clickable {
                                        val next = nextCustomAlbumFilter(customFilter.value, hasCloudAlbum)
                                        customFilter.value = next
                                        prefs.putString("albums_custom_filter_state", next.toPersisted())
                                    }
                                } else Modifier
                            )
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Image,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        if (!hasCloudAlbum) {
                            // 无云相册：标题保持现样式（单段「我的相册」，onSurfaceVariant 灰）。
                            Text(
                                text = "我的相册",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = FontWeight.Medium
                            )
                        } else {
                            // 三态过滤：整行可点循环 ALL→LOCAL→CLOUD。
                            // 沿用「我的相册 / 云相册」样式，两段颜色完全一致，只靠字号区分远近：
                            // 启用段大（贴近屏幕）、关闭段小（远离屏幕），切换时 spring 回弹。
                            val titleColor = MaterialTheme.colorScheme.onSurface
                            val titleStyle = MaterialTheme.typography.titleSmall
                            val strongOn = customFilter.value == CustomAlbumFilter.ALL || customFilter.value == CustomAlbumFilter.LOCAL
                            val strongCloud = customFilter.value == CustomAlbumFilter.ALL || customFilter.value == CustomAlbumFilter.CLOUD
                            // 都开启 = 默认大小(1.0)；只有一个开启时，开启的那个放大突出(1.16)，另一个缩小。
                            val onlyOne = customFilter.value != CustomAlbumFilter.ALL
                            val onScale = if (onlyOne && strongOn) 1.16f else if (strongOn) 1f else 0.82f
                            val cloudScale = if (onlyOne && strongCloud) 1.16f else if (strongCloud) 1f else 0.82f
                            Row(
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                DepthTitleText("我的相册", onScale, titleStyle, titleColor)
                                DepthTitleText("/", 0.76f, titleStyle, titleColor)
                                DepthTitleText("云相册", cloudScale, titleStyle, titleColor)
                            }
                        }
                    }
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
            }
        )

            // 与相册详情页同款的顶部渐变遮罩（共用 TopGradientScrim，参数完全一致）
            TopGradientScrim(isNearTop = nearTopForGradient.value)

            // “更多”浮层：淡遮罩 + 悬浮于底部操作栏上方
            SelectionMoreOverlay(
                expanded = moreExpanded.value,
                selectionActive = isSelectionMode,
                bottomBarInset = paddingValues.calculateBottomPadding(),
                onDismiss = { moreExpanded.value = false }
            ) { panelModifier ->
                Surface(
                    // 与底部主操作栏区分：左右各缩 24dp、描边 + 更高阴影，视觉上"浮起"且更扁
                    modifier = panelModifier.padding(horizontal = 24.dp),
                    shape = RoundedCornerShape(Radius.lg),
                    color = MaterialTheme.colorScheme.surface,
                    shadowElevation = Elevation.Overlay
                ) {
                    // 浮层只放**云相关动作**（接入/取消接入、固定到设备、释放空间）一行。
                    // 「删除/重命名/设为私密」底栏已有，不在此重复。
                    // 与底栏区分：更窄（左右各缩）、更扁（上下/图标/字号收紧）、加描边+升阴影。
                    Column(modifier = Modifier.fillMaxWidth().padding(vertical = Spacing.xs)) {
                        val attachProgress by viewModel.cloudAttachProgress.collectAsState()
                        // 选中相册是否**已接入云端**：已接入则菜单切为"取消接入"、并显示固定/释放
                        val selectedAlbums = viewModel.getSelectedAlbumsList()
                        val anyLinked = selectedAlbums.isNotEmpty() && selectedAlbums.all {
                            viewModel.mediaContentManager.isCloudLinked(it) || it.cloudDriveId != null
                        }
                        // 忙态只对「选中的相册」生效：选 B 时 A 在接入，B 仍显示"接入云端"且可点，
                        // 也不再显示 A 的进度（真机实测缺陷：此前全局单值污染所有相册）。
                        val attachUi = com.example.yumoflatimagemanager.sync.media.attachUiFor(
                            attachProgress,
                            selectedAlbums.map { com.example.yumoflatimagemanager.sync.media.albumKeyOf(it) }
                        )
                        val hasAttachable = com.example.yumoflatimagemanager.sync.media.hasAttachable(selectedAlbums)
                        // 未完成接入（被杀/取消后遗留）：按钮显示"继续接入 X/Y"。
                        val pendingAttach by viewModel.cloudPendingAttach.collectAsState()
                        val pendingUi = com.example.yumoflatimagemanager.sync.media.pendingAttachUiFor(
                            pendingAttach, selectedAlbums.map { it.name }
                        )
                        // 正在取消：选中相册里有任意一个在取消中 → 按钮显示"取消中…"且不可点。
                        val cancelling by viewModel.cancellingAlbums.collectAsState()
                        val isCancelling = selectedAlbums.any { it.name in cancelling }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 32.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            when {
                                // 取消中：按钮先变"取消中…"且禁用，收尾后自动回落（别让用户以为没点上）。
                                isCancelling -> SelectionActionButton(
                                    icon = Icons.Filled.CloudOff,
                                    label = "取消中…",
                                    compact = true,
                                    enabled = false,
                                    onClick = {}
                                )
                                // 接入中：同一个按钮兼作"取消接入"（点了立即中止上传，已传的保留）。
                                attachUi.busy -> SelectionActionButton(
                                    icon = Icons.Filled.CloudOff,
                                    label = "取消接入 ${attachUi.done}/${attachUi.total}",
                                    compact = true,
                                    enabled = true,
                                    onClick = {
                                        moreExpanded.value = false
                                        viewModel.cancelSelectedAlbumsAttach()
                                    }
                                )
                                // 未完成接入：显示"继续接入 X/Y"（用户点才续传，不自动跑）。
                                pendingUi != null -> SelectionActionButton(
                                    icon = Icons.Filled.CloudUpload,
                                    label = "继续接入 ${pendingUi.done}/${pendingUi.total}",
                                    compact = true,
                                    enabled = true,
                                    onClick = {
                                        moreExpanded.value = false
                                        viewModel.attachSelectedAlbumsToCloud()
                                    }
                                )
                                // 已接入：删云端备份（原"取消接入"，改名避免与上面的"取消接入上传"混淆）。
                                anyLinked -> SelectionActionButton(
                                    icon = Icons.Filled.CloudOff,
                                    label = "删除云端备份",
                                    compact = true,
                                    onClick = {
                                        moreExpanded.value = false
                                        viewModel.detachSelectedAlbumsFromCloud()
                                    }
                                )
                                else -> SelectionActionButton(
                                    icon = Icons.Filled.CloudUpload,
                                    label = "接入云端",
                                    compact = true,
                                    // 主相册/纯云/系统虚拟相册不可接入 → 变灰禁用（真机反馈：原来亮着点了才提示）。
                                    // 多选时混入主相册不阻挡：只要有任意一个可接入就保持可点。
                                    enabled = attachUi.enabled && hasAttachable,
                                    onClick = {
                                        moreExpanded.value = false
                                        viewModel.attachSelectedAlbumsToCloud()
                                    }
                                )
                            }
                            // 固定/取消固定 + 释放空间：仅对**已接入云端**的相册显示（相册级，持续生效）。
                            // **接入进行中仍显示且可点**：接入的锁只挡"重复接入"，不阻塞对其他相册的
                            // 固定/释放（真机反馈：原来此处 `!attaching` 让这排按钮整个消失，用户无法操作）。
                            if (anyLinked) {
                                // 已固定 → 显示"取消固定"；否则显示"固定到设备"
                                val anyPinned = selectedAlbums.any { alb ->
                                    val k = alb.name // 意图键统一用相册名（见 P0-3）
                                    viewModel.cloudAlbumStateFlow.value[k] ==
                                        com.example.yumoflatimagemanager.sync.media.MediaCloudActions.STATE_PINNED
                                }
                                if (anyPinned) {
                                    SelectionActionButton(
                                        icon = Icons.Filled.PushPin,
                                        label = "取消固定",
                                        compact = true,
                                        onClick = {
                                            moreExpanded.value = false
                                            viewModel.unpinSelectedAlbumsFromDevice()
                                        }
                                    )
                                } else {
                                    SelectionActionButton(
                                        icon = Icons.Filled.PushPin,
                                        label = "固定到设备",
                                        compact = true,
                                        onClick = {
                                            moreExpanded.value = false
                                            viewModel.pinSelectedAlbumsToDevice()
                                        }
                                    )
                                }
                                SelectionActionButton(
                                    icon = Icons.Filled.CloudDownload,
                                    label = "释放空间",
                                    compact = true,
                                    onClick = {
                                        moreExpanded.value = false
                                        viewModel.releaseSelectedAlbumsSpace()
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
