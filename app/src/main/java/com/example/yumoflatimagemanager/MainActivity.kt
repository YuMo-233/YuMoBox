package com.example.yumoflatimagemanager

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.material3.LinearProgressIndicator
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.example.yumoflatimagemanager.permissions.PermissionsManager
import com.example.yumoflatimagemanager.MainViewModel
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.ui.screens.AlbumDetailScreen
import com.example.yumoflatimagemanager.ui.components.AlbumsTopAppBar
import com.example.yumoflatimagemanager.ui.screens.AlbumsScreen
import com.example.yumoflatimagemanager.ui.screens.Screen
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
import androidx.compose.material3.CircularProgressIndicator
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
import android.app.Activity
import com.example.yumoflatimagemanager.ui.components.AlbumDetailTopAppBar
import com.example.yumoflatimagemanager.ui.components.SelectionBottomBar
import com.example.yumoflatimagemanager.ui.components.CreateAlbumDialog
import com.example.yumoflatimagemanager.ui.components.MoveDialog
import com.example.yumoflatimagemanager.ui.components.AlbumDetailLayout
import com.example.yumoflatimagemanager.ui.components.TagSelectionDialog
import com.example.yumoflatimagemanager.ui.components.MoveCopyDialog
import com.example.yumoflatimagemanager.ui.components.OperationProgressDialog
import com.example.yumoflatimagemanager.ui.components.OperationResultDialog
import com.example.yumoflatimagemanager.ui.components.DeleteConfirmDialog
import com.example.yumoflatimagemanager.ui.components.PrivateAlbumConfirmDialog
import com.example.yumoflatimagemanager.ui.screens.AlbumEditScreen
import com.example.yumoflatimagemanager.ui.screens.AlbumSelectionScreen
import com.example.yumoflatimagemanager.startup.HomeScreenSnapshotManager

// debug 下页面切换动画压到 0ms：AI 的"截图→查坐标→点击"闭环有延迟，动画中间态会让每次截图内容都不一样，无法可靠定位
private val pageSlideMillis: Int get() = if (DebugEnv.isDebug) 0 else 300
private val pageFadeMillis: Int get() = if (DebugEnv.isDebug) 0 else 200

/**
 * 应用的主Activity，使用模块化组件实现图片管理器功能
 */
class MainActivity : ComponentActivity() {
    // ViewModel实例 - 使用Compose状态变量
    private var viewModel by mutableStateOf<MainViewModel?>(null)
    
    // 侧边栏控制器
    private val drawerController = DrawerController()
    
    // 权限启动器 - 必须在onCreate中直接注册
    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val isGranted = permissions.entries.all { it.value }
        if (isGranted) {
            // 权限被授予，先重新加载配置再加载媒体数据
            lifecycleScope.launch {
                viewModel?.onStoragePermissionGranted()
                viewModel?.loadMediaData()
            }
        } else {
            // 权限被拒绝，显示提示
            Toast.makeText(
                this,
                "需要存储权限来显示图片",
                Toast.LENGTH_LONG
            ).show()
        }
    }
    
    // 管理所有文件权限启动器
    private val manageAllFilesLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (PermissionsManager.isManageAllFilesGranted()) {
            lifecycleScope.launch {
                viewModel?.onStoragePermissionGranted()
                viewModel?.loadMediaData()
            }
        } else {
            Toast.makeText(
                this,
                "需要“管理所有文件”权限以使用完整功能，请在设置中授权",
                Toast.LENGTH_LONG
            ).show()
        }
    }
    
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
        
        // debug 下屏幕常亮：AI 截图+坐标操作有延迟，防止调试中途自动锁屏打断时序
        if (DebugEnv.isDebug) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        
        drawerController.attach(this)
        
        HomeScreenSnapshotManager.initialize(this)
        val snapshotBitmap = HomeScreenSnapshotManager.loadSnapshot()
    android.util.Log.d("HomeScreenSnapshot", "onCreate: snapshotBitmap=${snapshotBitmap != null}, ${snapshotBitmap?.width}x${snapshotBitmap?.height}")
        
        com.example.yumoflatimagemanager.startup.StartupPerformanceMonitor.startStage("Activity创建")
        
        com.example.yumoflatimagemanager.startup.StartupPerformanceMonitor.startStage("ViewModel初始化")
        
        val newViewModel = MainViewModel(this@MainActivity.application, savedInstanceState == null)
        newViewModel.permissionLauncher = permissionLauncher
        viewModel = newViewModel
        
        android.util.Log.d("MainActivity", "ViewModel设置完成，触发UI更新")
        
        com.example.yumoflatimagemanager.startup.StartupPerformanceMonitor.endStage("ViewModel初始化")
        
        val contentRoot = findViewById<View>(android.R.id.content) as FrameLayout
        setContent {
            val activity = this@MainActivity
            YuMoFlatImageManagerTheme(selectedPresetId = viewModel!!.selectedThemePresetId) {
                App(viewModel, drawerController, watermarkPreviewLauncher, manageAllFilesLauncher, activity::captureHomeScreenSnapshot, snapshotBitmap)
            }
        }
        
        com.example.yumoflatimagemanager.startup.StartupPerformanceMonitor.logTotalStartupTime()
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
    }

    override fun onPause() {
        super.onPause()
        captureHomeScreenSnapshotIfOnAlbums()
    }
    
    override fun onStop() {
        super.onStop()
    }
    
    override fun onDestroy() {
        super.onDestroy()
        drawerController.detach()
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
                
                // 优先检查虚拟相册是否打开
                if (drawerController.isVirtualAlbumOpen) {
                    drawerController.closeVirtualAlbum()
                    return
                }

                // 检查子标签相册是否打开
                if (drawerController.isSubTagAlbumOpen) {
                    drawerController.closeSubTagAlbum()
                    return
                }
                
                // 优先检查删除归档覆盖层是否打开，如果打开则先关闭覆盖层
                if (drawerController.isDeletedImagesOverlayOpen) {
                    drawerController.closeDeletedImagesOverlay()
                    return
                }
                
                // 优先检查标签抽屉是否打开，如果打开则先关闭抽屉
                if (drawerController.isTagManagerOpen) {
                    drawerController.closeTagManager()
                    return
                }
                
                // 检查当前屏幕
                val currentScreen = currentViewModel.currentScreen
                
                // 如果在相册详情页
                if (currentScreen is Screen.AlbumDetail) {
                    // 直接调用 navigateToAlbums，与顶部栏返回按钮保持一致
                    currentViewModel.navigateToAlbums()
                } else {
                    // 检查是否处于多选模式
                    val wasInSelectionMode = currentViewModel.isSelectionMode
                    
                    // 如果处于多选模式，只退出多选模式，不将应用退到后台
                    if (wasInSelectionMode) {
                        currentViewModel.handleBackPress()
                        return
                    }
                    
                            // 先尝试处理应用内的返回逻辑（如关闭对话框等）
                            val initialScreen = currentViewModel.currentScreen
                            currentViewModel.handleBackPress()

                            // 只有当初始就是主页面且处理后仍在主页面时，才放到后台
                            if (initialScreen is Screen.Albums && currentViewModel.currentScreen is Screen.Albums) {
                                moveTaskToBack(true)
                            }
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
 * 标签引用提示 Snackbar
 * 与 UndoSnackbar 同风格，无撤回按钮
 */
@Composable
private fun ReferenceSnackbar(
    visible: Boolean,
    message: String,
    onDismiss: (() -> Unit)?
) {
    val countdownMillis = 4000L
    val running = remember { mutableStateOf(true) }
    val remaining = remember { mutableLongStateOf(countdownMillis) }

    LaunchedEffect(visible) {
        if (visible) {
            running.value = true
            remaining.value = countdownMillis
            // debug 下提示常驻不自动消失：AI 截图节奏慢，4 秒一闪而过的提示容易漏看；点击提示条或按钮才关闭
            if (DebugEnv.isDebug) return@LaunchedEffect
            val start = System.currentTimeMillis()
            while (running.value && System.currentTimeMillis() - start < countdownMillis) {
                remaining.value = countdownMillis - (System.currentTimeMillis() - start)
                kotlinx.coroutines.delay(16)
            }
            if (running.value) {
                running.value = false
                onDismiss?.invoke()
            }
        } else {
            running.value = false
        }
    }

    val progress = (remaining.longValue.toFloat() / countdownMillis).coerceIn(0f, 1f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(20f),
        contentAlignment = Alignment.BottomCenter
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(initialOffsetY = { it / 4 }) +
                    fadeIn(animationSpec = tween(250, easing = androidx.compose.animation.core.FastOutSlowInEasing)) +
                    scaleIn(
                        initialScale = 0.9f,
                        animationSpec = tween(250, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                    ),
            exit = slideOutVertically(targetOffsetY = { it / 4 }) +
                    fadeOut(animationSpec = tween(200, easing = androidx.compose.animation.core.FastOutSlowInEasing)) +
                    scaleOut(
                        targetScale = 0.95f,
                        animationSpec = tween(200, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                    )
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 20.dp)
                    .clickable {
                        running.value = false
                        onDismiss?.invoke()
                    },
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFF1C1C1E).copy(alpha = 0.85f),
                tonalElevation = 6.dp
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.92f)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp),
                        color = Color.White.copy(alpha = 0.5f),
                        trackColor = Color.Transparent
                    )
                }
            }
        }
    }
}

/**
     * 应用的主Compose组件
     */
    @Composable
    fun App(viewModel: MainViewModel?, drawerController: DrawerController, watermarkPreviewLauncher: ActivityResultLauncher<Intent>, manageAllFilesLauncher: ActivityResultLauncher<Intent>, onSnapshotCapture: () -> Unit, snapshotBitmap: Bitmap?) {
        // 如果ViewModel还未初始化，显示加载界面
        if (viewModel == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    color = MaterialTheme.colorScheme.primary
                )
            }
            return
        }
        
        // debug 触摸点回显：记录最后一次按下的屏幕坐标，供 AI 截图核对点击位置
        var debugLastTouch by remember { mutableStateOf<Offset?>(null) }

        // 获取当前屏幕状态
        val currentScreen = viewModel.currentScreen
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
        CheckAndRequestPermissions(viewModel, manageAllFilesLauncher)
    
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
    android.util.Log.d("HomeScreenSnapshot", "Compose: snapshotBitmap存在=${snapshotBitmap != null}, snapshotVisible=$snapshotVisible")
    val snapshotImageBitmap = remember(snapshotBitmap) {
        snapshotBitmap?.asImageBitmap()
    }
    
    // 快照显示时预加载首屏可见量缩略图（约16张），让快照消失后缩略图已就绪
    var thumbnailPreloadTriggered by remember { mutableStateOf(false) }
    val context = LocalContext.current
    LaunchedEffect(snapshotVisible) {
        if (snapshotVisible && !thumbnailPreloadTriggered) {
            thumbnailPreloadTriggered = true
            android.util.Log.d("HomeScreenSnapshot", "快照显示，开始预加载首屏缩略图")
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                val allImages = viewModel.mediaContentManager.allImages
                val allVideos = viewModel.mediaContentManager.allVideos
                val firstScreenImages = (allImages + allVideos).take(16)
                if (firstScreenImages.isNotEmpty()) {
                    val uris = firstScreenImages.map { it.uri }
                    com.example.yumoflatimagemanager.media.SimplifiedImageLoaderHelper.preloadImages(
                        context = context,
                        uris = uris,
                        isFastScrolling = false
                    )
                    android.util.Log.d("HomeScreenSnapshot", "预加载${uris.size}张首屏缩略图")
                }
            }
        }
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
        Scaffold(
            topBar = {
                if (currentScreen is Screen.Albums) {
                    AlbumsTopAppBar(
                        viewModel = viewModel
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
                    FloatingActionButton(
                        onClick = { showCreateAlbumDialog = true },
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = Color.White,
                        shape = androidx.compose.foundation.shape.CircleShape,
                        elevation = FloatingActionButtonDefaults.elevation(6.dp)
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "添加")
                    }
                }
            }
        ) { innerPadding ->
            // 移除重复的BackHandler，使用Activity级别的OnBackPressedCallback统一处理
            // 根据当前屏幕显示不同内容，使用AnimatedVisibility添加切换动画
            
            // 相册列表屏幕 - 添加进入和退出动画
            AnimatedVisibility(
                visible = currentScreen is Screen.Albums,
                enter = slideInHorizontally(
                    initialOffsetX = { -it },
                    animationSpec = tween(durationMillis = pageSlideMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                ) + fadeIn(
                    animationSpec = tween(durationMillis = pageFadeMillis)
                ),
                exit = slideOutHorizontally(
                    targetOffsetX = { -it },
                    animationSpec = tween(durationMillis = pageSlideMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                ) + fadeOut(
                    animationSpec = tween(durationMillis = pageFadeMillis)
                ),
                modifier = Modifier.fillMaxSize()
            ) {
                AlbumsScreen(
                    mainAlbums = viewModel.mainAlbums,
                    customAlbums = viewModel.customAlbums,
                    onAlbumClick = { viewModel.onAlbumClick(it) },
                    onCreateAlbumClick = { showCreateAlbumDialog = true },
                    viewModel = viewModel,
                    isSelectionMode = viewModel.isSelectionMode,
                    onAlbumSelect = { viewModel.onAlbumSelect(it) },
                    onAlbumLongClick = { viewModel.onAlbumLongClick(it) },
                    isAlbumSelected = { viewModel.isAlbumSelected(it) },
                    modifier = Modifier.padding(innerPadding)
                )
            }
            
            // 设置页面
            AnimatedVisibility(
                visible = currentScreen is Screen.Settings,
                enter = slideInHorizontally(
                    initialOffsetX = { it },
                    animationSpec = tween(durationMillis = pageSlideMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                ) + fadeIn(
                    animationSpec = tween(durationMillis = pageFadeMillis)
                ),
                exit = slideOutHorizontally(
                    targetOffsetX = { it },
                    animationSpec = tween(durationMillis = pageSlideMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                ) + fadeOut(
                    animationSpec = tween(durationMillis = pageFadeMillis)
                ),
                modifier = Modifier.fillMaxSize()
            ) {
                com.example.yumoflatimagemanager.ui.screens.SettingsScreen(
                    viewModel = viewModel,
                    modifier = Modifier.padding(innerPadding)
                )
            }
            // 关于页面
            AnimatedVisibility(
                visible = currentScreen is Screen.About,
                enter = slideInHorizontally(
                    initialOffsetX = { it },
                    animationSpec = tween(durationMillis = pageSlideMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                ) + fadeIn(
                    animationSpec = tween(durationMillis = pageFadeMillis)
                ),
                exit = slideOutHorizontally(
                    targetOffsetX = { it },
                    animationSpec = tween(durationMillis = pageSlideMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                ) + fadeOut(
                    animationSpec = tween(durationMillis = pageFadeMillis)
                ),
                modifier = Modifier.fillMaxSize()
            ) {
                AboutScreen(
                    viewModel = viewModel,
                    modifier = Modifier.padding(innerPadding)
                )
            }
            // 相册详情页布局 - 添加进入和退出动画
            AnimatedVisibility(
                visible = currentScreen is Screen.AlbumDetail,
                enter = slideInHorizontally(
                    initialOffsetX = { it },
                    animationSpec = tween(durationMillis = pageSlideMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                ) + fadeIn(
                    animationSpec = tween(durationMillis = pageFadeMillis)
                ),
                exit = slideOutHorizontally(
                    targetOffsetX = { it },
                    animationSpec = tween(durationMillis = pageSlideMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                ) + fadeOut(
                    animationSpec = tween(durationMillis = pageFadeMillis)
                ),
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
            
            // 显示私有相册确认对话框
            if (viewModel.showPrivateAlbumConfirmDialog) {
                com.example.yumoflatimagemanager.ui.components.PrivateAlbumConfirmDialog(
                    albumsInfo = viewModel.privateAlbumConfirmAlbumsInfo,
                    onConfirm = {
                        viewModel.privateAlbumConfirmAction?.invoke()
                        viewModel.hidePrivateAlbumConfirmDialog()
                    },
                    onDismiss = {
                        viewModel.hidePrivateAlbumConfirmDialog()
                    }
                )
            }
            
            
            // 分类相册编辑页面
            AnimatedVisibility(
                visible = currentScreen is Screen.AlbumEdit,
                enter = slideInHorizontally(
                    initialOffsetX = { it },
                    animationSpec = tween(durationMillis = pageSlideMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                ) + fadeIn(
                    animationSpec = tween(durationMillis = pageFadeMillis)
                ),
                exit = slideOutHorizontally(
                    targetOffsetX = { it },
                    animationSpec = tween(durationMillis = pageSlideMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                ) + fadeOut(
                    animationSpec = tween(durationMillis = pageFadeMillis)
                ),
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
            WatermarkPresetDialog(
                presets = viewModel.watermarkPresets,
                onSelectPreset = { preset -> viewModel.selectWatermarkPreset(preset) },
                onCreatePreset = { viewModel.createWatermarkPreset() },
                onEditPreset = { preset -> viewModel.editWatermarkPreset(preset) },
                onDeletePreset = { preset -> viewModel.deleteWatermarkPreset(preset) },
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
                        watermarkSize = state.preset.textSize,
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
                viewModel.currentScreen is Screen.Settings ||
                viewModel.currentScreen is Screen.About) {
                drawerController.closeTagManager()
            }
        }
        
        // 标签管理侧边栏 - 移到Scaffold外部确保最高层级
        TagManagerDrawer(
            viewModel = viewModel,
            drawerController = drawerController,
            isOpen = drawerController.isTagManagerOpen,
            onClose = { drawerController.closeTagManager() }
        )
        
        // 删除归档覆盖层 - 全屏覆盖，层级高于标签抽屉，带动画
        AnimatedVisibility(
            visible = drawerController.isDeletedImagesOverlayOpen,
            enter = slideInHorizontally(
                initialOffsetX = { it },
                animationSpec = tween(durationMillis = pageSlideMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)
            ) + fadeIn(
                animationSpec = tween(durationMillis = pageFadeMillis)
            ),
            exit = slideOutHorizontally(
                targetOffsetX = { it },
                animationSpec = tween(durationMillis = pageSlideMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)
            ) + fadeOut(
                animationSpec = tween(durationMillis = pageFadeMillis)
            ),
            modifier = Modifier
                .fillMaxSize()
                .zIndex(100f)
        ) {
            val deletedImagesVm = androidx.lifecycle.viewmodel.compose.viewModel<com.example.yumoflatimagemanager.ui.viewmodel.DeletedImagesViewModel>()
            com.example.yumoflatimagemanager.ui.screens.DeletedImagesScreen(
                onBack = { drawerController.closeDeletedImagesOverlay() },
                viewModel = deletedImagesVm
            )
        }
        
        // 子标签相册全屏页面 - 叠加层，从右侧滑入滑出
        AnimatedVisibility(
            visible = drawerController.isSubTagAlbumOpen,
            enter = slideInHorizontally(
                initialOffsetX = { it },
                animationSpec = tween(durationMillis = pageSlideMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)
            ) + fadeIn(animationSpec = tween(durationMillis = pageFadeMillis)),
            exit = slideOutHorizontally(
                targetOffsetX = { it },
                animationSpec = tween(durationMillis = pageSlideMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)
            ) + fadeOut(animationSpec = tween(durationMillis = pageFadeMillis)),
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
            enter = slideInHorizontally(
                initialOffsetX = { it },
                animationSpec = tween(durationMillis = pageSlideMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)
            ) + fadeIn(animationSpec = tween(durationMillis = pageFadeMillis)),
            exit = slideOutHorizontally(
                targetOffsetX = { it },
                animationSpec = tween(durationMillis = pageSlideMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)
            ) + fadeOut(animationSpec = tween(durationMillis = pageFadeMillis)),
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
            enter = slideInHorizontally(
                initialOffsetX = { -it },
                animationSpec = tween(durationMillis = pageSlideMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)
            ) + fadeIn(
                animationSpec = tween(durationMillis = pageFadeMillis)
            ),
            exit = when (viewModel.albumSelectionExitAnimation) {
                AlbumSelectionExitAnimation.SLIDE_OUT -> slideOutHorizontally(
                    targetOffsetX = { -it },
                    animationSpec = tween(durationMillis = pageSlideMillis, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                ) + fadeOut(
                    animationSpec = tween(durationMillis = pageFadeMillis)
                )
                AlbumSelectionExitAnimation.FADE_OUT -> fadeOut(
                    animationSpec = tween(durationMillis = 250, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                )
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
                drawerController = drawerController
            )
        }

        // Snackbar显示 - 移到最外层确保最高层级
    var undoMessageId by remember { mutableLongStateOf(0L) }
    var snackbarTrigger by remember { mutableStateOf(false) }

    LaunchedEffect(viewModel.tagViewModel.showUndoDeleteMessage, viewModel.tagViewModel.deletedTagName) {
        if (viewModel.tagViewModel.showUndoDeleteMessage && viewModel.tagViewModel.deletedTagName.isNotEmpty()) {
            undoMessageId++
            snackbarTrigger = true
        }
    }

    LaunchedEffect(tagViewModel.showUndoDeleteTagGroupMessage, tagViewModel.deletedTagGroupName) {
        if (tagViewModel.showUndoDeleteTagGroupMessage && tagViewModel.deletedTagGroupName.isNotEmpty()) {
            undoMessageId++
            snackbarTrigger = true
        }
    }

    UndoSnackbar(
        messageId = undoMessageId,
        visible = snackbarTrigger,
        message = when {
            viewModel.tagViewModel.showUndoDeleteMessage && viewModel.tagViewModel.deletedTagName.isNotEmpty() -> "已删除 ${viewModel.tagViewModel.deletedTagName}"
            tagViewModel.showUndoDeleteTagGroupMessage && tagViewModel.deletedTagGroupName.isNotEmpty() -> "已删除标签组 ${tagViewModel.deletedTagGroupName}"
            else -> ""
        },
        onUndo = {
            when {
                viewModel.tagViewModel.showUndoDeleteMessage -> viewModel.undoDeleteTag()
                tagViewModel.showUndoDeleteTagGroupMessage -> tagViewModel.undoDeleteTagGroup()
            }
        },
        onDismiss = {
            snackbarTrigger = false
            viewModel.tagViewModel.hideUndoDeleteMessage()
            tagViewModel.hideUndoDeleteTagGroupMessage()
        }
    )

    ReferenceSnackbar(
        visible = viewModel.tagViewModel.showTagReferenceMessage,
        message = viewModel.tagViewModel.tagReferenceMessage,
        onDismiss = { tagViewModel.hideTagReferenceMessage() }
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
            Screen.DeletedImages -> "已删除"
            Screen.AlbumEdit -> "分类编辑"
            else -> currentScreen.toString()
        }
        val overlays = buildList {
            if (drawerController.isTagManagerOpen) add("标签抽屉")
            if (drawerController.isDeletedImagesOverlayOpen) add("删除归档")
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

    // debug 触摸点回显：红圈+实心点+坐标标注最后点击位置，让 AI 截图后能核对自己实际点到了哪
    if (DebugEnv.isDebug) {
        debugLastTouch?.let { p ->
            val px = p.x.roundToInt()
            val py = p.y.roundToInt()
            // 外圈（半透明描边，复杂背景上也好定位）
            Box(
                modifier = Modifier
                    .offset { IntOffset(px - 24, py - 24) }
                    .size(48.dp)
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
 * 简约风格撤回 Snackbar
 * 悬浮圆角卡片，深色半透明，带 4 秒倒计时进度条，弹出/关闭有缩放+滑入滑出动画
 */
@Composable
private fun UndoSnackbar(
    messageId: Long,
    visible: Boolean,
    message: String,
    onUndo: (() -> Unit)?,
    onDismiss: (() -> Unit)?
) {
    val countdownMillis = 4000L
    val running = remember { mutableStateOf(true) }
    val remaining = remember { mutableLongStateOf(countdownMillis) }

    LaunchedEffect(visible) {
        if (visible) {
            running.value = true
            remaining.value = countdownMillis
            // debug 下提示常驻不自动消失：AI 截图节奏慢，4 秒一闪而过的提示容易漏看；点击提示条或按钮才关闭
            if (DebugEnv.isDebug) return@LaunchedEffect
            val start = System.currentTimeMillis()
            while (running.value && System.currentTimeMillis() - start < countdownMillis) {
                remaining.value = countdownMillis - (System.currentTimeMillis() - start)
                kotlinx.coroutines.delay(16)
            }
            if (running.value) {
                running.value = false
                onDismiss?.invoke()
            }
        } else {
            running.value = false
        }
    }

    LaunchedEffect(messageId) {
        running.value = true
        remaining.value = countdownMillis
    }

    val progress = (remaining.longValue.toFloat() / countdownMillis).coerceIn(0f, 1f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .zIndex(20f),
        contentAlignment = Alignment.BottomCenter
    ) {
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(initialOffsetY = { it / 4 }) +
                    fadeIn(animationSpec = tween(250, easing = androidx.compose.animation.core.FastOutSlowInEasing)) +
                    scaleIn(
                        initialScale = 0.9f,
                        animationSpec = tween(250, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                    ),
            exit = slideOutVertically(targetOffsetY = { it / 4 }) +
                    fadeOut(animationSpec = tween(200, easing = androidx.compose.animation.core.FastOutSlowInEasing)) +
                    scaleOut(
                        targetScale = 0.95f,
                        animationSpec = tween(200, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                    )
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 20.dp)
                    .clickable {
                        running.value = false
                        onDismiss?.invoke()
                    },
                shape = RoundedCornerShape(14.dp),
                color = Color(0xFF1C1C1E).copy(alpha = 0.85f),
                tonalElevation = 6.dp
            ) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.92f),
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        TextButton(
                            onClick = {
                                running.value = false
                                onUndo?.invoke()
                                onDismiss?.invoke()
                            },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "撤回",
                                style = MaterialTheme.typography.labelLarge,
                                color = Color.White.copy(alpha = 0.85f)
                            )
                        }
                    }
                    LinearProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                            .padding(top = 8.dp),
                        color = Color.White.copy(alpha = 0.5f),
                        trackColor = Color.Transparent
                    )
                }
            }
        }
    }
}

/**
 * 检查并请求必要的权限
 */
@Composable
private fun CheckAndRequestPermissions(
    viewModel: MainViewModel,
    manageAllFilesLauncher: ActivityResultLauncher<Intent>
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    
    // 当组件生命周期进入ON_RESUME状态时检查权限
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // 安全模式同化检查（应用切回前台时触发，防抖内部处理）
            com.example.yumoflatimagemanager.secure.SecureModeManager.requestAssimilation(context)
            
            // 检查是否需要管理所有文件权限
            val needsManageAllFilesPermission = PermissionsManager.needsManageAllFilesPermission(context)
            
            if (needsManageAllFilesPermission) {
                // 需要管理所有文件权限，引导用户到设置页面
                Toast.makeText(
                    context,
                    "请授予管理所有文件权限以获得完整功能",
                    Toast.LENGTH_LONG
                ).show()
                // 打开系统设置页面
                val activity = context as? ComponentActivity
                if (activity != null) {
                    PermissionsManager.requestManageAllFilesPermission(activity, manageAllFilesLauncher)
                } else {
                    PermissionsManager.openManageAllFilesPermissionSettings(context)
                }
            } else {
                // 不需要管理所有文件权限，但可能需要其他媒体权限
                android.util.Log.d("MainActivity", "检查权限状态...")
                if (!viewModel.hasRequiredPermissions()) {
                    android.util.Log.d("MainActivity", "缺少权限，请求权限")
                    // 请求媒体权限
                    viewModel.requestPermission()
                } else {
                    android.util.Log.d("MainActivity", "已有权限，加载媒体数据")
                    // 已经有权限，直接加载媒体数据
                    viewModel.loadMediaData()
                }
            }
        }
    }
}