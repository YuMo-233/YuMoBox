package com.example.yumoflatimagemanager

import android.Manifest
import android.content.res.Configuration
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.zIndex
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.example.yumoflatimagemanager.ui.components.AppMessageBus
import com.example.yumoflatimagemanager.ui.components.AppNoticeBarHost
import com.example.yumoflatimagemanager.ui.theme.Elevation
import com.example.yumoflatimagemanager.ui.ScreenTransitions
import com.example.yumoflatimagemanager.data.ThemePresets
import com.example.yumoflatimagemanager.debug.DebugAlbumGenerator
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.example.yumoflatimagemanager.ui.components.progress.CircularProgressIndeterminate
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.core.content.ContextCompat
import androidx.core.view.doOnNextLayout
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.example.yumoflatimagemanager.update.UpdateManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.yumoflatimagemanager.permissions.PermissionsManager
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.feature.mediaops.manager.AlbumSelectionExitAnimation
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.ui.screens.AlbumDetailScreen
import com.example.yumoflatimagemanager.ui.components.AlbumsTopAppBar
import com.example.yumoflatimagemanager.ui.screens.AlbumsScreen
import com.example.yumoflatimagemanager.ui.screens.Screen
import com.example.yumoflatimagemanager.ui.screens.isSettingsDomain
import com.example.yumoflatimagemanager.ui.drawer.DrawerController
import com.example.yumoflatimagemanager.ui.drawer.TagManagerDrawer
import com.example.yumoflatimagemanager.ui.components.WatermarkPresetDialog
import com.example.yumoflatimagemanager.ui.components.WatermarkEditorDialog
import com.example.yumoflatimagemanager.ui.components.WatermarkSaveOptionDialog
import com.example.yumoflatimagemanager.ui.components.WatermarkPreviewActivity
import com.example.yumoflatimagemanager.ui.screens.TagSelectionScreen
import com.example.yumoflatimagemanager.ui.screens.AboutScreen
import com.example.yumoflatimagemanager.ui.theme.YuMoFlatImageManagerTheme

import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import android.content.Intent
import android.net.Uri
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.layout.ContentScale
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import android.app.Activity
import com.example.yumoflatimagemanager.ui.components.AlbumDetailTopAppBar
import com.example.yumoflatimagemanager.ui.components.SelectionBottomBar
import com.example.yumoflatimagemanager.ui.components.CreateAlbumDialog
import com.example.yumoflatimagemanager.ui.components.MoveDialog
import com.example.yumoflatimagemanager.ui.components.AlbumDetailLayout
import com.example.yumoflatimagemanager.ui.components.MoveCopyDialog
import com.example.yumoflatimagemanager.ui.components.OperationProgressDialog
import com.example.yumoflatimagemanager.ui.components.DeleteConfirmDialog
import com.example.yumoflatimagemanager.ui.components.PrivateAlbumConfirmDialog
import com.example.yumoflatimagemanager.ui.screens.AlbumEditScreen
import com.example.yumoflatimagemanager.ui.screens.AlbumSelectionScreen
import com.example.yumoflatimagemanager.startup.HomeScreenSnapshotManager

// debug 下页面切换动画压到 0ms：AI 的"截图→查坐标→点击"闭环有延迟，动画中间态会让每次截图内容都不一样，无法可靠定位

/**
 * 应用的主Activity，使用模块化组件实现图片管理器功能
 */
// AppCompatActivity：XXPermissions 弹权限窗走 androidx fragment 分支，要求宿主是 FragmentActivity 子类
class MainActivity : AppCompatActivity() {
    // ViewModel实例 - 使用Compose状态变量
    private var viewModel by mutableStateOf<MainViewModel?>(null)
    
    // 侧边栏控制器
    private val drawerController = DrawerController()

    // 水印预览启动器 - 必须作为成员变量注册
    private val watermarkPreviewLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        android.util.Log.d("MainActivity", "watermarkPreviewLauncher 回调触发, resultCode=${result.resultCode}")
        if (result.resultCode == Activity.RESULT_OK) {
            val data = result.data
            android.util.Log.d("MainActivity", "result.data=${data != null}")
            if (data != null) {
                val watermarkParams = data.getParcelableArrayListExtra<com.example.yumoflatimagemanager.data.ImageWatermarkParams>(
                    WatermarkPreviewActivity.RESULT_WATERMARK_PARAMS
                )
                
                android.util.Log.d("MainActivity", "watermarkParams=${watermarkParams?.size ?: 0} 个")
                
                if (watermarkParams != null && watermarkParams.isNotEmpty()) {
                    val currentViewModel = viewModel
                    android.util.Log.d("MainActivity", "currentViewModel=${currentViewModel != null}, currentWatermarkState=${currentViewModel?.currentWatermarkState != null}")
                    if (currentViewModel?.currentWatermarkState != null) {
                        val currentState = currentViewModel.currentWatermarkState!!
                        android.util.Log.d("MainActivity", "准备调用 confirmWatermarkPositionWithParams, paramsList.size=${watermarkParams.size}")
                        // 传递完整的参数列表，而不是只用第一张的参数
                        currentViewModel.confirmWatermarkPositionWithParams(
                            paramsList = watermarkParams,
                            preset = currentState.preset
                        )
                    } else {
                        android.util.Log.e("MainActivity", "currentViewModel 或 currentWatermarkState 为 null!")
                    }
                } else {
                    android.util.Log.e("MainActivity", "watermarkParams 为 null 或 empty!")
                }
            }
        }
    }
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 统一边到边：系统栏透明、内容延伸到栏后，系统栏图标按明暗自动取反色。
        // 各 Composable 负责消费 inset（Scaffold / navigationBarsPadding / statusBarsPadding）。
        enableEdgeToEdge()
        
        // debug 下屏幕常亮：AI 截图+坐标操作有延迟，防止调试中途自动锁屏打断时序
        if (DebugEnv.isDebug) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        
        drawerController.attach(this)
        
        HomeScreenSnapshotManager.initialize(this)
        // 快照解码挪到 IO 线程，避免整屏 JPEG 主线程解码拖慢冷启动首帧。
        // 用 mutableStateOf 承载：异步就绪后 App 重组补显（配合 windowBackground/主题底色防白闪）。
        val snapshotBitmapState = mutableStateOf<Bitmap?>(null)
        lifecycleScope.launch {
            val metrics = resources.displayMetrics
            val bmp = withContext(Dispatchers.IO) {
                HomeScreenSnapshotManager.loadSnapshot(metrics.widthPixels, metrics.heightPixels)
            }
            snapshotBitmapState.value = bmp
            android.util.Log.d("HomeScreenSnapshot", "异步快照就绪: ${bmp != null}, ${bmp?.width}x${bmp?.height}")
        }
        
        com.example.yumoflatimagemanager.startup.StartupPerformanceMonitor.startStage("Activity创建")
        
        com.example.yumoflatimagemanager.startup.StartupPerformanceMonitor.startStage("ViewModel初始化")
        
        val newViewModel = MainViewModel(this@MainActivity.application, savedInstanceState == null)
        // 启动初始化从 ViewModel 的 init 块移到构造之后（见 ADR 0023）：
        // initialize() 会同步回调委托方法，构造期间实例引用尚未就绪
        newViewModel.start()
        viewModel = newViewModel
        
        android.util.Log.d("MainActivity", "ViewModel设置完成，触发UI更新")
        
        com.example.yumoflatimagemanager.startup.StartupPerformanceMonitor.endStage("ViewModel初始化")
        
        val contentRoot = findViewById<View>(android.R.id.content) as FrameLayout
        setContent {
            val activity = this@MainActivity
            // onDestroy 会 release 并置空 viewModel，若同帧还有一次待处理重组，
            // 这里可能读到 null；兜底到默认主题（Theme.kt 内部同样以 lavenderDream 兜底）。
            YuMoFlatImageManagerTheme(selectedPresetId = viewModel?.selectedThemePresetId ?: ThemePresets.lavenderDream.id) {
                Box {
                    App(viewModel, drawerController, watermarkPreviewLauncher, activity::captureHomeScreenSnapshot, snapshotBitmapState)
                    if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
                        // 色度验收专用：胶囊路径程序化调试浮层（置顶，避开手势区）
                        androidx.compose.foundation.layout.Column(
                            modifier = androidx.compose.ui.Modifier
                                .align(androidx.compose.ui.Alignment.TopStart)
                                .padding(top = 48.dp)
                        ) {
                            com.example.yumoflatimagemanager.ui.performance.CapsuleDebugOverlay()
                        }
                    }
                }
            }
        }
        
        com.example.yumoflatimagemanager.startup.StartupPerformanceMonitor.logTotalStartupTime()

        // 按开关落地/取消周期同步（ADR 0028）。放在这里而不是 Application：
        // Application.onCreate 在 WorkManager 冷启进程时也会执行，会去 UPDATE 正在跑的任务；
        // 用户真正打开 App 才是纠正开关状态（尤其是"已关闭"要取消任务）的确定时机。
        // 放后台线程：首次读 SharedPreferences 要等整个 XML 反序列化完成（本机实测能卡住主线程
        // 数百毫秒，栈停在 SharedPreferencesImpl.awaitLoadedLocked），而这件事对首帧没有任何影响。
        Thread({
            runCatching {
                com.example.yumoflatimagemanager.sync.OneDriveSyncWorker.apply(
                    this,
                    com.example.yumoflatimagemanager.data.PreferencesManager.getInstance(this).isAutoSyncEnabled()
                )
            }
        }, "sync-toggle-apply").apply { isDaemon = true }.start()
    }
    
    fun captureHomeScreenSnapshot() {
        android.util.Log.d("HomeScreenSnapshot", "captureHomeScreenSnapshot触发")
        HomeScreenSnapshotManager.captureSnapshot(this)
    }
    
    override fun onResume() {
        super.onResume()
        // 切回前台时主动隐藏输入法，避免残留焦点把键盘带回来
        WindowCompat.getInsetsController(window, window.decorView)
            .hide(WindowInsetsCompat.Type.ime())
        if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
            // 色度验收：首次进前台=冷启动臂（起点取进程启动时刻），此后按来路分流热启动/返回首页臂。
            com.example.yumoflatimagemanager.ui.performance.ChromaProbe.onMainResume()
        }
    }

    override fun onPause() {
        super.onPause()
        captureHomeScreenSnapshotIfOnAlbums()
    }
    
    override fun onStop() {
        super.onStop()
        // 退到后台（含打开独立大图 PhotoViewerActivity）即离开当前界面：只清"已移动"角标。
        // 多选刻意保留——打开大图也走 onStop，在这里清多选会让"勾选后点开大图再返回"丢勾选。
        // 幂等，正常使用无副作用（前台内操作不会触发 onStop）。
        viewModel?.clearTransientViewStateForLeave()
    }
    
    /**
     * 转屏/分屏等屏幕尺寸变化时重算解码档位。
     *
     * 为什么必须在这里做：Manifest 给 MainActivity 声明了 `configChanges`（避免每次旋转
     * 重建 Activity、净增 ContentObserver），旋转后 Activity **不再重建**。而档位表
     * [SizeTierTable] 是进程级单例、`init()` 有 `if (initialized) return` 守卫，唯一重算
     * 入口是 `AlbumsScreen.kt:310` 的 `LaunchedEffect(configuration.orientation)`——停在
     * 详情页/标签页时 `MainActivity:535` 的 `AnimatedVisibility(currentScreen is Screen.Albums)`
     * 为 false，AlbumsScreen 根本不参与组合，那个 effect 永不执行。
     * 结果：列数跟着横屏切了（AlbumLoadManager:323），解码边长却还是竖屏档 → 放大后明显发糊。
     *
     * 一处覆盖相册/详情/标签/设置：`refresh()` 按当前 displayMetrics 重算全局档位。
     * [SizeTierTable.refresh] 自带"尺寸没变则不重算"守卫，只改 density/字体等非尺寸变化
     * 不会造成无谓的缓存失效；`!initialized` 时它内部会先 init，无需额外判空。
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        com.example.yumoflatimagemanager.media.SizeTierTable.refresh(this)
    }

    override fun onDestroy() {
        super.onDestroy()
        drawerController.detach()
        // ViewModel 是裸构造、不走 ViewModelProvider，故 onCleared 永不回调：
        // 在此显式释放，避免每次旋转/重建净增 3 个 ContentObserver 并全量重扫（LK-1）。
        // release 已幂等，未初始化/重复调用安全。
        viewModel?.mediaContentManager?.release()
        viewModel = null
    }
    
    private fun captureHomeScreenSnapshotIfOnAlbums() {
        val currentScreen = viewModel?.currentScreen
        android.util.Log.d("HomeScreenSnapshot", "onPause触发截屏, currentScreen=$currentScreen, viewModel=${viewModel != null}")
        if (currentScreen is Screen.Albums) {
            android.util.Log.d("HomeScreenSnapshot", "在Albums页面,执行截屏")
            HomeScreenSnapshotManager.captureSnapshot(this)
        } else {
            android.util.Log.d("HomeScreenSnapshot", "当前不在Albums页面,不截屏")
        }
    }
    
    /**
     * 处理返回按钮按下事件
     */
    fun setBackPressedCallback(callback: () -> Boolean) {
        // 注意：这里应该使用官方推荐的OnBackPressedDispatcher
        // 为了保持功能不变，暂时保留这个方法
    }
    
    /**
     * 设置返回按钮的处理逻辑
     */
    private fun setupBackPressHandler() {
        // 创建返回按钮回调
        val callback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                // 如果ViewModel还未初始化，直接返回
                val currentViewModel = viewModel ?: return

                // 统一返回优先级（ADR 0035/0037）：优先级由纯函数决策，ViewModel 侧动作在
                // NavigationCoordinator 内执行，UI 侧动作（关抽屉 / 退后台）在此分派。
                val atRoot = currentViewModel.currentScreen is Screen.Albums
                val action = currentViewModel.handleBackPress(
                    com.example.yumoflatimagemanager.feature.nav.NavigationCoordinator.BackLayerState(
                        isVirtualAlbumOpen = drawerController.isVirtualAlbumOpen,
                        isSubTagAlbumOpen = drawerController.isSubTagAlbumOpen,
                        isTagManagerOpen = drawerController.isTagManagerOpen,
                        isAtRootScreen = atRoot,
                    )
                )
                when (action) {
                    com.example.yumoflatimagemanager.ui.BackAction.CLOSE_VIRTUAL_ALBUM ->
                        drawerController.closeVirtualAlbum()
                    com.example.yumoflatimagemanager.ui.BackAction.CLOSE_SUB_TAG_ALBUM ->
                        drawerController.closeSubTagAlbum()
                    com.example.yumoflatimagemanager.ui.BackAction.CLOSE_TAG_MANAGER ->
                        drawerController.closeTagManager()
                    com.example.yumoflatimagemanager.ui.BackAction.EXIT_TO_BACKGROUND ->
                        moveTaskToBack(true)
                    // CLOSE_CREATE_ALBUM_DIALOG / EXIT_SELECTION / SCREEN_BACK：
                    // 动作已在 NavigationCoordinator 内执行，这里无需再处理。
                    else -> Unit
                }
            }
        }
        
        // 将回调添加到返回按钮分发器
        onBackPressedDispatcher.addCallback(this, callback)
    }
    
    // 在Activity创建时设置返回按钮处理器
    init {
        setupBackPressHandler()
    }
    
    /**
     * 处理从浏览器返回的身份验证结果
     * MSAL 5.x+ 不再需要手动处理 onActivityResult
     */
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
    }
}

/**
     * 应用的主Compose组件
     */
    @Composable
    fun App(viewModel: MainViewModel?, drawerController: DrawerController, watermarkPreviewLauncher: ActivityResultLauncher<Intent>, onSnapshotCapture: () -> Unit, snapshotBitmapState: androidx.compose.runtime.State<Bitmap?>) {
        val snapshotBitmap = snapshotBitmapState.value
        // 如果ViewModel还未初始化，显示加载界面
        if (viewModel == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndeterminate(
                    size = 40.dp,
                    strokeWidth = 4.dp
                )
            }
            return
        }
        
        // debug 触摸点回显：记录最后一次按下的屏幕坐标，供 AI 截图核对点击位置
        var debugLastTouch by remember { mutableStateOf<Offset?>(null) }

        // 供首页封面埋点回调 reportFullyDrawn（App 不直接持有 Activity 实例，从 Context 取）
        val hostActivity = LocalContext.current as? android.app.Activity

        // 获取当前屏幕状态
        val currentScreen = viewModel.currentScreen
        // 本次导航方向：所有屏幕的 enter/exit 都按它从 ScreenTransitions 取
        val navDirection = viewModel.navDirection
        // 获取是否处于相册详情页顶部的状态
        val isAlbumDetailNearTop = viewModel.isAlbumDetailNearTop
        // 获取是否处于选择模式的状态
        val isSelectionMode = viewModel.isSelectionMode
        // 获取选中的图片数量
        val selectedImagesCount = viewModel.selectedImages.size
        
        // 添加调试日志
        android.util.Log.d("MainActivity", "App组件重新组合 - currentScreen: $currentScreen, mainAlbums: ${viewModel.mainAlbums.size}, customAlbums: ${viewModel.customAlbums.size}")
        // 创建相册对话框显示状态
    var showCreateAlbumDialog by remember { mutableStateOf(false) }
    // 移动对话框显示状态
    var showMoveDialog by remember { mutableStateOf(false) }
    val tagViewModel = viewModel.tagViewModel

    val undoMessageState = remember { mutableStateOf("") }
    val undoAction = remember { mutableStateOf<(() -> Unit)?>(null) }
    val undoHideCallback = remember { mutableStateOf<(() -> Unit)?>(null) }
    
        // 检查并请求权限
        CheckAndRequestPermissions(viewModel)
    
    // 主页首次加载完成时触发快照截屏
    val hasAlbums = viewModel.mainAlbums.isNotEmpty() || viewModel.customAlbums.isNotEmpty()
    var snapshotTriggered by remember { mutableStateOf(false) }
    LaunchedEffect(hasAlbums) {
        android.util.Log.d("HomeScreenSnapshot", "LaunchedEffect hasAlbums=$hasAlbums, snapshotTriggered=$snapshotTriggered, hasExistingSnapshot=${HomeScreenSnapshotManager.hasSnapshot()}")
        if (hasAlbums && !snapshotTriggered && !HomeScreenSnapshotManager.hasSnapshot()) {
            snapshotTriggered = true
            android.util.Log.d("HomeScreenSnapshot", "触发首次截屏")
            onSnapshotCapture()
        }
    }
    
    var snapshotVisible by remember { mutableStateOf(snapshotBitmap != null) }
    // 快照异步就绪（IO 解码完成）后补显，直到相册数据就绪再淡出（与下面的淡出条件配合）。
    LaunchedEffect(snapshotBitmap) {
        if (snapshotBitmap != null) snapshotVisible = true
    }
    android.util.Log.d("HomeScreenSnapshot", "Compose: snapshotBitmap存在=${snapshotBitmap != null}, snapshotVisible=$snapshotVisible")
    val snapshotImageBitmap = remember(snapshotBitmap) {
        snapshotBitmap?.asImageBitmap()
    }
    
    // 构建应用UI
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(
                // debug 下在最外层监听指针按下坐标（不消费事件，不影响任何点击行为）
                if (DebugEnv.isDebug) {
                    Modifier.pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                event.changes.firstOrNull { it.pressed }?.let { c ->
                                    debugLastTouch = c.position
                                }
                            }
                        }
                    }
                } else Modifier
            )
    ) {
        android.util.Log.d("HomeScreenSnapshot", "Compose渲染: snapshotVisible=$snapshotVisible, hasImageBitmap=${snapshotImageBitmap != null}")
        
        LaunchedEffect(hasAlbums, snapshotVisible) {
            android.util.Log.d("HomeScreenSnapshot", "LaunchedEffect: hasAlbums=$hasAlbums, snapshotVisible=$snapshotVisible")
            if (hasAlbums && snapshotVisible) {
                android.util.Log.d("HomeScreenSnapshot", "相册数据就绪，立即隐藏快照")
                // 开屏图开始淡出 → 埋点起点（首页封面耗时指标从这里算，见 HomeCoverMilestone）
                com.example.yumoflatimagemanager.startup.HomeCoverMilestone.onSnapshotFadeStart()
                snapshotVisible = false
            }
        }
        
        val snapshotAlpha by animateFloatAsState(
            targetValue = if (snapshotVisible) 1f else 0f,
            animationSpec = tween(durationMillis = 300)
        )

        if (snapshotVisible || snapshotAlpha > 0f) {
            if (snapshotImageBitmap != null) {
                Image(
                    painter = BitmapPainter(snapshotImageBitmap),
                    contentDescription = null,
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(1f)
                        .alpha(snapshotAlpha),
                    contentScale = ContentScale.FillBounds
                )
            }
        }
        // 主页顶栏透明过渡：与相册详情页同款，由主页网格上报「是否接近顶部」
        var isAlbumsNearTop by remember { mutableStateOf(true) }

        // 全应用**唯一**提示条（AppNoticeBar 议题）：业务层一律走 AppMessageBus，UI 只在这里渲染一次。
        val appNotice by AppMessageBus.notice.collectAsState()
        Scaffold(
            topBar = {
                if (currentScreen is Screen.Albums) {
                    AlbumsTopAppBar(
                        viewModel = viewModel,
                        isAlbumsNearTop = isAlbumsNearTop
                    )
                } else if (currentScreen is Screen.AlbumDetail) {
                    AlbumDetailTopAppBar(
                        viewModel = viewModel,
                        isAlbumDetailNearTop = isAlbumDetailNearTop,
                        drawerController = drawerController
                    )
                }
            },
            floatingActionButton = {
                if (!isSelectionMode && currentScreen is Screen.Albums) {
                    // 主 FAB（创建相册）：标准尺寸 + 圆形 + primary。
                    // 方向 B 的"主"侧；左下标签入口是同一形态的 Small 版本。
                    FloatingActionButton(
                        onClick = { showCreateAlbumDialog = true },
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        shape = androidx.compose.foundation.shape.CircleShape,
                        elevation = FloatingActionButtonDefaults.elevation(Elevation.Overlay)
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "添加")
                    }
                }
            }
        ) { innerPadding ->
            // 移除重复的BackHandler，使用Activity级别的OnBackPressedCallback统一处理
            // 根据当前屏幕显示不同内容，使用AnimatedVisibility添加切换动画
            
            // 更新检查：进相册时先弹上次留下的结果，再低优先级后台查一次
            // （结果本轮不弹，写进 pending，下次进入相册才提示一次，见 UpdateManager）
            val updateContext = LocalContext.current
            val updateScope = rememberCoroutineScope()
            LaunchedEffect(currentScreen) {
                if (currentScreen is Screen.Albums) {
                    // 后台更新检查属尽力而为：任何失败（含初始化异常）都不得拖垮主应用
                    runCatching {
                        UpdateManager.presentPending(updateContext) { viewModel.navigateToUpdate() }
                        UpdateManager.checkInBackground(updateContext, updateScope)
                    }
                }
            }

            // 相册列表屏幕 - 添加进入和退出动画
            AnimatedVisibility(
                visible = currentScreen is Screen.Albums,
                enter = ScreenTransitions.enter(navDirection),
                exit = ScreenTransitions.exit(navDirection),
                modifier = Modifier.fillMaxSize()
            ) {
                AlbumsScreen(
                    onAlbumClick = { viewModel.onAlbumClick(it) },
                    onCreateAlbumClick = { showCreateAlbumDialog = true },
                    viewModel = viewModel,
                    isSelectionMode = viewModel.isSelectionMode,
                    onAlbumSelect = { viewModel.onAlbumSelect(it) },
                    onAlbumLongClick = { viewModel.onAlbumLongClick(it) },
                    isAlbumSelected = { viewModel.isAlbumSelected(it) },
                    onScrollPositionChange = { isAlbumsNearTop = it },
                    // 首屏封面全部显示 → 收尾埋点并 reportFullyDrawn（驱动 StartupTimingMetric）
                    onFirstScreenCoversLoaded = {
                        com.example.yumoflatimagemanager.startup.HomeCoverMilestone
                            .onFirstScreenCoversLoaded { hostActivity?.reportFullyDrawn() }
                    },
                    outerTopInset = innerPadding.calculateTopPadding(),
                    outerBottomInset = innerPadding.calculateBottomPadding()
                )
            }
            
            // 设置页面
            AnimatedVisibility(
                visible = currentScreen is Screen.Settings,
                enter = ScreenTransitions.enter(navDirection),
                exit = ScreenTransitions.exit(navDirection),
                modifier = Modifier.fillMaxSize()
            ) {
                com.example.yumoflatimagemanager.ui.screens.SettingsScreen(
                    viewModel = viewModel,
                    modifier = Modifier.padding(innerPadding)
                )
            }

            // 设置二级页（Item 349 方案 B）：6 个入口各一页，返回键/左上角返回回一级页
            AnimatedVisibility(
                visible = currentScreen is Screen.SettingsAccounts,
                enter = ScreenTransitions.enter(navDirection),
                exit = ScreenTransitions.exit(navDirection),
                modifier = Modifier.fillMaxSize()
            ) {
                com.example.yumoflatimagemanager.ui.screens.SettingsAccountsScreen(
                    viewModel = viewModel,
                    modifier = Modifier.padding(innerPadding)
                )
            }
            AnimatedVisibility(
                visible = currentScreen is Screen.SettingsCloudMedia,
                enter = ScreenTransitions.enter(navDirection),
                exit = ScreenTransitions.exit(navDirection),
                modifier = Modifier.fillMaxSize()
            ) {
                com.example.yumoflatimagemanager.ui.screens.SettingsCloudMediaScreen(
                    viewModel = viewModel,
                    modifier = Modifier.padding(innerPadding)
                )
            }
            AnimatedVisibility(
                visible = currentScreen is Screen.SettingsCloudCenter,
                enter = ScreenTransitions.enter(navDirection),
                exit = ScreenTransitions.exit(navDirection),
                modifier = Modifier.fillMaxSize()
            ) {
                com.example.yumoflatimagemanager.ui.screens.SettingsCloudCenterScreen(
                    viewModel = viewModel,
                    modifier = Modifier.padding(innerPadding)
                )
            }
            AnimatedVisibility(
                visible = currentScreen is Screen.SettingsAliyunLogin,
                enter = ScreenTransitions.enter(navDirection),
                exit = ScreenTransitions.exit(navDirection),
                modifier = Modifier.fillMaxSize()
            ) {
                com.example.yumoflatimagemanager.ui.screens.OpenListScreen(
                    onExit = { viewModel.navigateToSettingsEntry(com.example.yumoflatimagemanager.ui.screens.SettingsEntry.CLOUD_CENTER) },
                    modifier = Modifier.padding(innerPadding)
                )
            }
            AnimatedVisibility(
                visible = currentScreen is Screen.SettingsRandomSort,
                enter = ScreenTransitions.enter(navDirection),
                exit = ScreenTransitions.exit(navDirection),
                modifier = Modifier.fillMaxSize()
            ) {
                com.example.yumoflatimagemanager.ui.screens.SettingsRandomSortScreen(
                    viewModel = viewModel,
                    modifier = Modifier.padding(innerPadding)
                )
            }
            AnimatedVisibility(
                visible = currentScreen is Screen.SettingsTagRecycle,
                enter = ScreenTransitions.enter(navDirection),
                exit = ScreenTransitions.exit(navDirection),
                modifier = Modifier.fillMaxSize()
            ) {
                com.example.yumoflatimagemanager.ui.screens.SettingsTagRecycleScreen(
                    viewModel = viewModel,
                    modifier = Modifier.padding(innerPadding)
                )
            }
            AnimatedVisibility(
                visible = currentScreen is Screen.SettingsPixelArt,
                enter = ScreenTransitions.enter(navDirection),
                exit = ScreenTransitions.exit(navDirection),
                modifier = Modifier.fillMaxSize()
            ) {
                com.example.yumoflatimagemanager.ui.screens.SettingsPixelArtScreen(
                    viewModel = viewModel,
                    modifier = Modifier.padding(innerPadding)
                )
            }
            AnimatedVisibility(
                visible = currentScreen is Screen.SettingsAppearance,
                enter = ScreenTransitions.enter(navDirection),
                exit = ScreenTransitions.exit(navDirection),
                modifier = Modifier.fillMaxSize()
            ) {
                com.example.yumoflatimagemanager.ui.screens.SettingsAppearanceScreen(
                    viewModel = viewModel,
                    modifier = Modifier.padding(innerPadding)
                )
            }
            // 关于页面
            AnimatedVisibility(
                visible = currentScreen is Screen.About,
                enter = ScreenTransitions.enter(navDirection),
                exit = ScreenTransitions.exit(navDirection),
                modifier = Modifier.fillMaxSize()
            ) {
                AboutScreen(
                    viewModel = viewModel,
                    modifier = Modifier.padding(innerPadding)
                )
            }
            // 软件内更新页（GitHub Releases 详情 + APK 下载安装）
            AnimatedVisibility(
                visible = currentScreen is Screen.Update,
                enter = ScreenTransitions.enter(navDirection),
                exit = ScreenTransitions.exit(navDirection),
                modifier = Modifier.fillMaxSize()
            ) {
                com.example.yumoflatimagemanager.ui.screens.UpdateScreen(
                    viewModel = viewModel,
                    modifier = Modifier.padding(innerPadding)
                )
            }
            // 相册详情页布局 - 添加进入和退出动画
            AnimatedVisibility(
                visible = currentScreen is Screen.AlbumDetail,
                enter = ScreenTransitions.enter(navDirection),
                exit = ScreenTransitions.exit(navDirection),
                modifier = Modifier.fillMaxSize()
            ) {
                AlbumDetailLayout(
                    viewModel = viewModel,
                    isAlbumDetailNearTop = isAlbumDetailNearTop,
                    drawerController = drawerController
                )
            }
            
            // 显示创建新相册对话框
            if (showCreateAlbumDialog) {
                CreateAlbumDialog(
                    onCreate = { albumName ->
                        viewModel.createNewAlbum(albumName)
                        showCreateAlbumDialog = false
                    },
                    onCancel = { showCreateAlbumDialog = false }
                )
            }
            
            // 显示操作进度对话框
            if (viewModel.showOperationProgressDialog) {
                OperationProgressDialog(
                    progress = viewModel.operationProgress,
                    total = viewModel.operationTotal,
                    currentFileName = viewModel.currentOperationFileName,
                    operationType = "处理",
                    onCancel = {
                        viewModel.cancelCurrentOperation()
                    }
                )
            }
            
            // 显示删除确认对话框
            DeleteConfirmDialog(
                showDialog = viewModel.showDeleteConfirmDialog,
                message = viewModel.deleteConfirmMessage,
                onConfirm = {
                    viewModel.confirmDeleteSelectedImages()
                },
                onDismiss = {
                    viewModel.hideDeleteConfirmDialog()
                }
            )

            // 相册删除确认对话框（与图片删除分开）
            DeleteConfirmDialog(
                showDialog = viewModel.showDeleteAlbumConfirmDialog,
                message = viewModel.deleteAlbumConfirmMessage,
                onConfirm = {
                    viewModel.confirmDeleteSelectedAlbums()
                },
                onDismiss = {
                    viewModel.hideDeleteAlbumConfirm()
                }
            )
            
            // 显示私有相册确认对话框
            if (viewModel.showPrivateAlbumConfirmDialog) {
                com.example.yumoflatimagemanager.ui.components.PrivateAlbumConfirmDialog(
                    albumsInfo = viewModel.privateAlbumConfirmAlbumsInfo,
                    onConfirm = {
                        viewModel.privateAlbumConfirmAction?.invoke()
                        viewModel.hidePrivateAlbumConfirmDialog()
                    },
                    onDismiss = {
                        // 用户关掉确认框 = 放弃本次设为私密：撤掉乐观态并从磁盘重刷（不静默留脏状态）
                        viewModel.privateAlbumConfirmCancelAction?.invoke()
                        viewModel.hidePrivateAlbumConfirmDialog()
                    }
                )
            }
            
            
            // 分类相册编辑页面
            AnimatedVisibility(
                visible = currentScreen is Screen.AlbumEdit,
                enter = ScreenTransitions.enter(navDirection),
                exit = ScreenTransitions.exit(navDirection),
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(1000f)
            ) {
                AlbumEditScreen(
                    viewModel = viewModel,
                    onNavigateBack = { viewModel.navigateToAlbums() },
                    onSave = { ids ->
                        viewModel.saveGroupedAlbumChildIds(ids)
                    }
                )
            }
        }
        
        if (!isSelectionMode && currentScreen is Screen.Albums) {
            FloatingActionButton(
                onClick = { drawerController.openTagManager() },
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(16.dp),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                contentColor = MaterialTheme.colorScheme.onSurface
            ) {
                Icon(
                    imageVector = Icons.Filled.Menu,
                    contentDescription = "标签抽屉",
                    modifier = Modifier.size(24.dp)
                )
            }
        }
        
        // 水印相关对话框
        if (viewModel.showWatermarkPresetDialog) {
            val watermarkImportLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
            ) { uri ->
                uri?.let { viewModel.importWatermarkPreset(it) }
            }
            WatermarkPresetDialog(
                presets = viewModel.watermarkPresets,
                onSelectPreset = { preset -> viewModel.selectWatermarkPreset(preset) },
                onCreatePreset = { viewModel.createWatermarkPreset() },
                onEditPreset = { preset -> viewModel.editWatermarkPreset(preset) },
                onDeletePreset = { preset -> viewModel.deleteWatermarkPreset(preset) },
                onSharePreset = { preset -> viewModel.shareWatermarkPreset(preset) },
                onImportPreset = { watermarkImportLauncher.launch(arrayOf("*/*")) },
                onDismiss = { viewModel.dismissWatermarkDialogs() }
            )
        }
        
        if (viewModel.showWatermarkEditor) {
            WatermarkEditorDialog(
                preset = viewModel.editingPreset,
                onSave = { preset -> viewModel.saveWatermarkPreset(preset) },
                onDismiss = { viewModel.dismissWatermarkDialogs() }
            )
        }
        
        if (viewModel.showWatermarkSaveOption) {
            WatermarkSaveOptionDialog(
                imageCount = viewModel.selectedImages.size,
                onConfirm = { option -> viewModel.confirmWatermarkSaveOption(option) },
                onDismiss = { viewModel.dismissWatermarkDialogs() }
            )
        }
        
        // 处理水印预览
        val context = LocalContext.current
        LaunchedEffect(viewModel.watermarkPreviewTrigger) {
            if (viewModel.showWatermarkPreview && viewModel.currentWatermarkState != null) {
                val state = viewModel.currentWatermarkState!!
                val selectedImages = viewModel.selectedImages
                if (selectedImages.isNotEmpty()) {
                    val imageUris = selectedImages.map { it.uri }
                    WatermarkPreviewActivity.start(
                        context = context,
                        imageUris = imageUris,
                        currentIndex = 0,
                        watermarkText = state.preset.text ?: "",
                        watermarkTextSizePct = state.preset.textSizePct,
                        watermarkAlpha = state.currentAlpha,
                        watermarkX = state.currentX,
                        watermarkY = state.currentY,
                        preset = state.preset,  // 传递完整的 preset
                        launcher = watermarkPreviewLauncher
                    )
                }
            }
        }
        
        // 监听屏幕变化，切换到特定页面时自动关闭抽屉
        LaunchedEffect(viewModel.currentScreen) {
            if (viewModel.currentScreen is Screen.AlbumDetail ||
                viewModel.currentScreen.isSettingsDomain() ||
                viewModel.currentScreen is Screen.About) {
                drawerController.closeTagManager()
            }
        }

        // 「相册详情 → 首页」返回耗时埋点：返回是纯状态翻转（不重载数据，封面位图在内存缓存），
        // 段跨"状态切换 → 下一帧渲染完成"，即真实返回观感延迟。供 macrobenchmark 的
        // TraceSectionMetric("yumo_back_to_home") 采集（验收「返回首页 ≤50ms」）。
        var prevScreenForTrace by remember { mutableStateOf<Screen?>(null) }
        LaunchedEffect(viewModel.currentScreen) {
            val cur = viewModel.currentScreen
            if (prevScreenForTrace is Screen.AlbumDetail && cur is Screen.Albums) {
                android.os.Trace.beginSection("yumo_back_to_home")
                androidx.compose.runtime.withFrameNanos { }
                android.os.Trace.endSection()
            }
            prevScreenForTrace = cur
        }
        
        // 标签管理侧边栏 - 移到Scaffold外部确保最高层级
        TagManagerDrawer(
            viewModel = viewModel,
            drawerController = drawerController,
            isOpen = drawerController.isTagManagerOpen,
            onClose = { drawerController.closeTagManager() }
        )
        
        // 子标签相册全屏页面 - 叠加层：打开按前进从右入，关闭按返回向右出
        AnimatedVisibility(
            visible = drawerController.isSubTagAlbumOpen,
            enter = ScreenTransitions.enter(drawerController.subTagAlbumNavDirection),
            exit = ScreenTransitions.exit(drawerController.subTagAlbumNavDirection),
            modifier = Modifier
                .fillMaxSize()
                .zIndex(200f)
        ) {
            drawerController.subTagAlbumParentId?.let { parentTagId ->
                com.example.yumoflatimagemanager.ui.screens.SubTagAlbumScreen(
                    viewModel = viewModel,
                    drawerController = drawerController,
                    initialParentTagId = parentTagId,
                    initialParentTagName = drawerController.subTagAlbumParentName ?: "",
                    onDismiss = { drawerController.closeSubTagAlbum() }
                )
            }
        }

        // 虚拟相册全屏页面 - 叠加在子标签相册之上，独立标签抽屉
        AnimatedVisibility(
            visible = drawerController.isVirtualAlbumOpen,
            enter = ScreenTransitions.enter(drawerController.virtualAlbumNavDirection),
            exit = ScreenTransitions.exit(drawerController.virtualAlbumNavDirection),
            modifier = Modifier
                .fillMaxSize()
                .zIndex(250f)
        ) {
            drawerController.virtualAlbumTagId?.let { tagId ->
                com.example.yumoflatimagemanager.ui.screens.TagVirtualAlbumScreen(
                    viewModel = viewModel,
                    drawerController = drawerController,
                    tagId = tagId,
                    tagName = drawerController.virtualAlbumTagName ?: "",
                    onDismiss = { drawerController.closeVirtualAlbum() }
                )
            }
        }

        // 相册选择全屏页面 - 放在外层 Box 确保覆盖虚拟相册
        AnimatedVisibility(
            visible = viewModel.showAlbumSelectionScreen,
            enter = ScreenTransitions.backEnter,
            exit = when (viewModel.albumSelectionExitAnimation) {
                AlbumSelectionExitAnimation.SLIDE_OUT -> ScreenTransitions.backExit
                AlbumSelectionExitAnimation.FADE_OUT -> ScreenTransitions.fadeExit
            },
            modifier = Modifier
                .fillMaxSize()
                .zIndex(300f)
        ) {
            AlbumSelectionScreen(
                albums = viewModel.albums,
                onAlbumSelected = { album ->
                    viewModel.selectTargetAlbum(album)
                },
                onCancel = {
                    viewModel.hideAlbumSelection()
                }
            )
        }

        // 移动/复制选择对话框 - 放在外层 Box 确保覆盖虚拟相册
        if (viewModel.showMoveCopyDialog && viewModel.selectedTargetAlbum != null) {
            MoveCopyDialog(
                targetAlbum = viewModel.selectedTargetAlbum!!,
                selectedCount = viewModel.selectedImages.size,
                onMove = {
                    viewModel.performMoveOperation()
                },
                onCopy = {
                    viewModel.performCopyOperation()
                },
                onCancel = {
                    viewModel.hideMoveCopyDialog()
                }
            )
        }

        // 标签选择全屏页面 - 放在外层 Box 确保覆盖虚拟相册
        AnimatedVisibility(
            visible = viewModel.tagViewModel.showTagSelectionDialog,
            enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
            exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
            modifier = Modifier
                .fillMaxSize()
                .zIndex(300f)
        ) {
            TagSelectionScreen(
                tagsFlow = viewModel.tagsFlow,
                selectedTagIds = viewModel.tagViewModel.selectedTagIdsForOperation,
                onToggleTag = { viewModel.tagViewModel.toggleTagSelection(it) },
                onConfirm = { viewModel.addSelectedTagsToImages() },
                onRemove = { viewModel.removeSelectedTagsFromImages() },
                onCancel = { viewModel.tagViewModel.hideTagSelectionDialog() },
                onCreateTag = {}, // 不再使用，直接在组件内处理
                viewModel = viewModel,
                autoFocusSearch = viewModel.tagSelectionAutoFocus,
                drawerController = drawerController
            )
        }

        // ===== 统一提示条（全应用唯一，取代旧 UndoSnackbar/ReferenceSnackbar） =====
        // 撤销类反馈统一走 AppMessageBus.showAction；各来源仍在自家状态里维护"能否撤销"。
        LaunchedEffect(viewModel.tagViewModel.showUndoDeleteMessage, viewModel.tagViewModel.deletedTagName) {
            if (viewModel.tagViewModel.showUndoDeleteMessage && viewModel.tagViewModel.deletedTagName.isNotEmpty()) {
                val tagId = viewModel.tagViewModel.recentlyDeletedTag?.tag?.id
                AppMessageBus.showAction(
                    "已删除 ${viewModel.tagViewModel.deletedTagName}", "撤回",
                    opToken = tagId?.let { "del-tag:$it" }
                ) { viewModel.undoDeleteTag() }
            }
        }
        LaunchedEffect(tagViewModel.showUndoDeleteTagGroupMessage, tagViewModel.deletedTagGroupName) {
            if (tagViewModel.showUndoDeleteTagGroupMessage && tagViewModel.deletedTagGroupName.isNotEmpty()) {
                val groupId = tagViewModel.recentlyDeletedTagGroup?.tagGroupData?.id
                AppMessageBus.showAction(
                    "已删除标签组 ${tagViewModel.deletedTagGroupName}", "撤回",
                    opToken = groupId?.let { "del-tag-group:$it" }
                ) { tagViewModel.undoDeleteTagGroup() }
            }
        }
        // 移除引用撤回条（Item 461 / I6）：opToken 含父/子 id，父 id 重复删时仍能重启 effect。
        LaunchedEffect(tagViewModel.showUndoDeleteReferenceMessage, tagViewModel.deletedReferenceName) {
            if (tagViewModel.showUndoDeleteReferenceMessage && tagViewModel.deletedReferenceName.isNotEmpty()) {
                val parentTagId = tagViewModel.recentlyDeletedTagReference?.snapshot?.parentTagId
                val childTagId = tagViewModel.recentlyDeletedTagReference?.snapshot?.childTagId
                AppMessageBus.showAction(
                    "已移除引用 ${tagViewModel.deletedReferenceName}", "撤回",
                    opToken = childTagId?.let { "del-tag-ref:$parentTagId:$it" }
                ) { tagViewModel.undoDeleteTagReference() }
            }
        }
        // 照片/云图删除：删除后立即弹「撤回」条（窗口内可恢复，时长见 NoticeDurations）。
        //
        // **按批次序号驱动**（缺陷③修复）：旧实现把三个**不可观察的普通 getter** 当 effect 键，
        // 连续删两批时键值完全相同（true / 1 / "已删除1张图片"）→ 无 State 变更 → effect 不重启
        // → 第二批「撤回」条永不弹出，用户点不到撤回。现在订阅可观察的 PendingDeleteSnapshot，
        // 每次 schedule 都推一个自增 batchId，不同批次各弹一次。
        //
        // 用 batchId 而不是 opToken 当键：token 是图片 id 的稳定哈希，撤销后再删同一张图会得到
        // 相同 token；若拿 token 当键，这种情况下 effect 也不会重启（同批图片重复删的回溯路径）。
        val pendingDeleteSnapshot by viewModel.pendingDeleteSnapshot.collectAsState()
        LaunchedEffect(pendingDeleteSnapshot?.batchId) {
            val snapshot = pendingDeleteSnapshot ?: return@LaunchedEffect
            if (snapshot.count > 0) {
                AppMessageBus.showAction(
                    snapshot.message, "撤回",
                    opToken = snapshot.opToken
                ) { viewModel.undoDeletePhotos() }
            }
        }
        // 标签引用提示（无动作）。
        LaunchedEffect(viewModel.tagViewModel.showTagReferenceMessage, viewModel.tagViewModel.tagReferenceMessage) {
            if (viewModel.tagViewModel.showTagReferenceMessage && viewModel.tagViewModel.tagReferenceMessage.isNotEmpty()) {
                AppMessageBus.show(viewModel.tagViewModel.tagReferenceMessage)
            }
        }

        // 唯一渲染点。
        // 三条消失路径分开路由，只有"用户点整条"才可能登记同操作链抑制：
        // 超时(TIMEOUT)/动作按钮(ACTION)/程序性(PROGRAMMATIC) 都不抑制后继成功提示。
        val onNoticeGone: (AppMessageBus.DismissReason) -> Unit = { reason ->
            AppMessageBus.dismiss(reason)
            // 清掉各页面"待撤销"的源状态，避免下次组合又弹一次。
            viewModel.tagViewModel.hideUndoDeleteMessage()
            tagViewModel.hideUndoDeleteTagGroupMessage()
            tagViewModel.hideUndoDeleteReferenceMessage()
            tagViewModel.hideTagReferenceMessage()
        }
        AppNoticeBarHost(
            notice = appNotice,
            onTimeout = { onNoticeGone(AppMessageBus.DismissReason.TIMEOUT) },
            onUserDismiss = { onNoticeGone(AppMessageBus.DismissReason.USER_CLICK) },
            onAction = {
                AppMessageBus.invokeAction()
                onNoticeGone(AppMessageBus.DismissReason.ACTION)
            }
        )

    // debug 相册生成器：一键生成指定张数的测试相册（右下角悬浮按钮，AI 可通过语义标签发现）
    if (DebugEnv.isDebug && currentScreen is Screen.Albums) {
        DebugAlbumGeneratorUi(viewModel)
    }

    // debug 状态条：常驻底部，报告当前页面/选中数/相册数/已打开的覆盖层，供 AI 截图即读
    if (DebugEnv.isDebug) {
        val screenLabel = when (currentScreen) {
            Screen.Albums -> "相册"
            Screen.AlbumDetail -> "相册详情"
            Screen.Settings -> "设置"
            Screen.About -> "关于"
            Screen.Update -> "更新"
            Screen.AlbumEdit -> "分类编辑"
            else -> currentScreen.toString()
        }
        val overlays = buildList {
            if (drawerController.isTagManagerOpen) add("标签抽屉")
            if (drawerController.isSubTagAlbumOpen) add("子标签")
            if (drawerController.isVirtualAlbumOpen) add("虚拟相册")
        }.joinToString("+")
        val statusText = buildString {
            append(screenLabel)
            append(" | 选中").append(selectedImagesCount)
            append(" | 相册").append(viewModel.mainAlbums.size + viewModel.customAlbums.size)
            if (overlays.isNotEmpty()) append(" | ").append(overlays)
        }
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 8.dp)
                .zIndex(9997f),
            color = Color(0xFF1C1C1E).copy(alpha = 0.85f),
            shape = RoundedCornerShape(10.dp)
        ) {
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
            )
        }
    }

    // debug 触摸点回显：红圈+实心点+坐标标注最后点击位置，让 AI 截图后能核对自己实际点到了哪。
    // 仅 BuildConfig.DEBUG 包可见（DebugEnv.isDebug），正式视觉不含此红框。
    if (DebugEnv.isDebug) { // DEBUG
        debugLastTouch?.let { p ->
            val px = p.x.roundToInt()
            val py = p.y.roundToInt()
            // 外圈（半透明描边，复杂背景上也好定位）
            Box(
                modifier = Modifier
                    .offset { IntOffset(px - 24, py - 24) }
                    .size(48.dp) // DEBUG 定位框外圈
                    .border(2.dp, Color.Red.copy(alpha = 0.9f), CircleShape)
                    .zIndex(9998f)
            )
            // 中心实心点，标定精确位置
            Box(
                modifier = Modifier
                    .offset { IntOffset(px - 3, py - 3) }
                    .size(6.dp)
                    .background(Color.Red, CircleShape)
                    .zIndex(9999f)
            )
            // 坐标文本：显示在红点右下，AI 可直接读数值校准点击偏差
            Surface(
                modifier = Modifier
                    .offset { IntOffset(px + 12, py + 12) }
                    .zIndex(9999f),
                color = Color(0xFF1C1C1E).copy(alpha = 0.85f),
                shape = RoundedCornerShape(6.dp)
            ) {
                Text(
                    text = "$px,$py",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
    }
    }
}

/**
 * debug 相册生成器入口：右下角悬浮按钮（带"生成测试相册"语义标签，AI 用 list_elements_on_screen 可发现），
 * 点击弹出张数档位选择，生成后触发媒体重载，新相册自动出现在列表里。
 */
@Composable
private fun DebugAlbumGeneratorUi(viewModel: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showDialog by remember { mutableStateOf(false) }

    Box(modifier = Modifier.fillMaxSize()) {
        FloatingActionButton(
            onClick = { showDialog = true },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 170.dp)
                .semantics { contentDescription = "生成测试相册" },
            containerColor = MaterialTheme.colorScheme.tertiary,
            contentColor = Color.White
        ) {
            Text("AI", style = MaterialTheme.typography.labelLarge)
        }

        if (showDialog) {
            AlertDialog(
                onDismissRequest = { showDialog = false },
                title = { Text("生成测试相册") },
                text = {
                    Column {
                        // 预设档位：AI 点按钮比输入数字更可靠，避免 type_keys 输入的不确定性
                        listOf(50, 200, 500, 1000).forEach { n ->
                            TextButton(
                                onClick = {
                                    showDialog = false
                                    scope.launch {
                                        val name = "DebugAlbum_${n}_${System.currentTimeMillis() / 1000}"
                                        withContext(Dispatchers.IO) {
                                            DebugAlbumGenerator.generate(context, name, n)
                                        }
                                        viewModel.loadMediaData()
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("$n 张")
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { showDialog = false }) { Text("取消") }
                }
            )
        }
    }
}

/**
 * 检查并请求必要的权限
 */
@Composable
private fun CheckAndRequestPermissions(
    viewModel: MainViewModel
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    // 当组件生命周期进入ON_RESUME状态时检查权限
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // 「后台切回前台」首帧耗时埋点（RESUMED 是切回前台唯一入口，Activity 不重建）：
            // 段跨"resume 回调 → 下一帧渲染完成"，即用户点图标/切换器的感知延迟。
            // 供 macrobenchmark TraceSectionMetric("yumo_resume_to_frame") 采集（验收「热启动返回 ≤100ms」）。
            val resumeTraceBegin = System.nanoTime()
            android.os.Trace.beginSection("yumo_resume_to_frame")
            androidx.compose.runtime.withFrameNanos { }
            android.os.Trace.endSection()
            // 用 Log.w 而非 d：release 的 R8 规则删 v/i/d（app/proguard-rules.pro），
            // 那样只能在 benchmark 变体上靠 macrobenchmark 量这条指标。w 每次 resume 一行。
            android.util.Log.w("PerfMark", "resume_to_frame_ms=${(System.nanoTime() - resumeTraceBegin) / 1_000_000}")

            // 安全模式同化检查（应用切回前台时触发，防抖内部处理）
            com.example.yumoflatimagemanager.secure.SecureModeManager.requestAssimilation(context)
            
            // 检查是否需要管理所有文件权限
            val needsManageAllFilesPermission = PermissionsManager.needsManageAllFilesPermission(context)
            
            if (needsManageAllFilesPermission) {
                // 需要管理所有文件权限，引导用户到设置页面（框架内部跳系统设置页，返回后回调结果）
                AppMessageBus.show("请授予管理所有文件权限以获得完整功能")
                val activity = context as? androidx.fragment.app.FragmentActivity
                if (activity != null) {
                    PermissionsManager.requestManageAllFilesPermission(activity) { granted, never ->
                        scope.launch {
                            if (granted) {
                                viewModel.onStoragePermissionGranted()
                                viewModel.loadMediaData()
                            } else if (never) {
                                AppMessageBus.showAction("需要“管理所有文件”权限以使用完整功能", "去设置") {
                                    PermissionsManager.openManageAllFilesPermissionSettings(context)
                                }
                            } else {
                                AppMessageBus.show("需要“管理所有文件”权限以使用完整功能，请在设置中授权")
                            }
                        }
                    }
                } else {
                    PermissionsManager.openManageAllFilesPermissionSettings(context)
                }
            } else {
                // 不需要管理所有文件权限，但可能需要其他媒体权限
                android.util.Log.d("MainActivity", "检查权限状态...")
                if (!viewModel.hasRequiredPermissions()) {
                    android.util.Log.d("MainActivity", "缺少权限，请求权限")
                    // 媒体权限走框架请求：框架内部记录本次运行已申请状态，
                    // 永久拒绝（不再询问）才能被正确判定（见 PermissionsManager.requestMediaPermissions）。
                    val activity = context as? androidx.fragment.app.FragmentActivity
                    if (activity != null) {
                        PermissionsManager.requestMediaPermissions(activity) { granted, never ->
                            scope.launch {
                                when {
                                    granted -> {
                                        viewModel.onStoragePermissionGranted()
                                        viewModel.loadMediaData()
                                    }
                                    never -> AppMessageBus.showAction("需要存储权限来显示图片", "去设置") {
                                        PermissionsManager.openMediaPermissionSettings(activity)
                                    }
                                    else -> AppMessageBus.show("需要存储权限来显示图片")
                                }
                            }
                        }
                    } else {
                        AppMessageBus.show("需要存储权限来显示图片")
                    }
                } else {
                    android.util.Log.d("MainActivity", "已有权限，刷新相册快照")
                    // 已有权限：已加载过就只重算相册快照（不重扫全库，避免热启动/返回首页被全表查询拖慢）。
                    // 真正的新增/删除由 MediaContentManager 的 ContentObserver 兜底触发重扫。
                    viewModel.refreshOnResumeIfLoaded()
                }
            }
        }
    }
}
