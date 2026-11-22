package com.example.yumoflatimagemanager.ui.components

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.ui.theme.YuMoFlatImageManagerTheme
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.permissions.PartialMediaAccessHelper
import com.example.yumoflatimagemanager.permissions.PermissionsManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 自建图片选择器（保留自建枚举/多选能力，不换系统 PickVisualMedia）。
 *
 * 继承 [AppCompatActivity]（= FragmentActivity）：Android 14 部分授权下要提供「管理/重新选择照片」
 * 入口，跳系统权限页必须走 [PermissionsManager.openMediaPermissionSettings]，而它的宿主要求
 * FragmentActivity（见 ADR 0054 的宿主基类约束）。
 */
class ImagePickerActivity : AppCompatActivity() {
    
    companion object {
        const val RESULT_IMAGE_URI = "result_image_uri"
        
        fun start(
            context: Context,
            launcher: ActivityResultLauncher<Intent>
        ) {
            val intent = Intent(context, ImagePickerActivity::class.java)
            launcher.launch(intent)
        }
    }
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            // 主题是独立 Activity：切主题发生在主屏，故在 onResume 重新取一次最新值，
            // 避免停留在打开时的快照（ADR 0033）。
            val themeState = remember { mutableStateOf(ConfigManager.readThemeConfig().selectedPresetId) }
            val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
            DisposableEffect(lifecycleOwner) {
                val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                    if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                        themeState.value = ConfigManager.readThemeConfig().selectedPresetId
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }
            YuMoFlatImageManagerTheme(
                selectedPresetId = themeState.value
            ) {
                // Android 14 部分授权检测：每次回到前台（ON_RESUME 后主题态刷新）都会重组，
                // 这里读一次当前授权态。用户从系统权限页改完授权返回时，Activity 会 onResume → 重组，
                // 从而刷新该值（配合下方 LaunchedEffect 重扫，见 ImagePickerScreen）。
                val partialAccess = PartialMediaAccessHelper.isPartialAccess(this@ImagePickerActivity)
                ImagePickerScreen(
                    partialAccess = partialAccess,
                    onImageSelected = { uri ->
                        val resultIntent = Intent().apply {
                            putExtra(RESULT_IMAGE_URI, uri.toString())
                        }
                        setResult(Activity.RESULT_OK, resultIntent)
                        finish()
                    },
                    onCancel = { finish() },
                    // 跳系统媒体权限页：用户在页内改成「全部允许」或重新勾选照片，返回后本页重扫。
                    onManageAccess = {
                        PermissionsManager.openMediaPermissionSettings(this@ImagePickerActivity)
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImagePickerScreen(
    onImageSelected: (Uri) -> Unit,
    onCancel: () -> Unit,
    partialAccess: Boolean = false,
    onManageAccess: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    // 直接使用 MediaContentManager，避免 ViewModel 初始化问题
    val mediaManager = remember {
        com.example.yumoflatimagemanager.media.MediaContentManager(context.applicationContext)
    }

    var mainAlbums by remember { mutableStateOf<List<Album>>(emptyList()) }
    var customAlbums by remember { mutableStateOf<List<Album>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var selectedAlbum by remember { mutableStateOf<Album?>(null) }
    // 扫描触发键：自增会让下方 LaunchedEffect 重跑。首次为 0；从系统权限页返回(ON_RESUME)时 +1 触发重扫。
    var loadKey by remember { mutableStateOf(0) }

    // 网格滚动状态提升到 isLoading 分支之外：回前台重扫会把整棵网格子树卸载再重建，
    // 若状态留在网格内部 remember，重建后滚动位置会归零（体感倒退）。提升到这里即可跨重扫存活。
    val albumGridState = rememberLazyGridState()
    val imageGridState = rememberLazyGridState()

    // 扫描逻辑：部分授权下 MediaStore 只返回被勾选条目，扫描"不报错、也偏少"，故不会误报，
    // 只是结果不全。这里把扫描放在 loadKey 依赖的 LaunchedEffect 里，便于返回权限页后重跑，
    // 让「部分授权→全部」或重勾照片立即反映到列表。
    //
    // 注意：initialize() 内部会新建并 register() 一个 MediaContentObserver，且自带一次 loadAllMedia()。
    // 若每次回前台都调 initialize()，旧观察者从不 unregister，会随回前台次数线性泄漏，且重扫两遍。
    // 故首次 initialize()（内含首次扫描），之后只调 loadAllMedia() 重扫。
    LaunchedEffect(loadKey) {
        isLoading = true
        withContext(Dispatchers.IO) {
            if (mediaManager.isInitialized()) {
                mediaManager.loadAllMedia()
            } else {
                mediaManager.initialize()
            }
        }
        // 加载完成后更新相册列表
        val allAlbums = mediaManager.albums
        mainAlbums = allAlbums.filter { it.type == com.example.yumoflatimagemanager.data.AlbumType.MAIN }
        customAlbums = allAlbums.filter { it.type == com.example.yumoflatimagemanager.data.AlbumType.CUSTOM }
        isLoading = false
    }

    // 每次从后台/系统权限页返回（ON_RESUME）都 bump loadKey 触发重扫：用户改完授权后回到本页，
    // 列表会刷新；同时 onCreate 处读到的 partialAccess 也会在 Activity 重组时同步刷新。
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                loadKey++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    
    Scaffold(
        topBar = {
            TopAppBar(
                title = { 
                    Text(selectedAlbum?.name ?: "选择图片") 
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (selectedAlbum != null) {
                            selectedAlbum = null
                        } else {
                            onCancel()
                        }
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                }
            )
        }
    ) { paddingValues ->
        Column(modifier = Modifier.fillMaxSize().padding(paddingValues)) {
            // Android 14 部分授权提示条：只展示了用户勾选的照片，给「管理/重新选择」入口，
            // 避免用户以为照片丢失。加载中不显示，避免与转圈叠加。
            if (partialAccess && !isLoading) {
                PartialAccessBanner(onManageAccess = onManageAccess)
            }
            Box(modifier = Modifier.fillMaxSize()) {
                // 显示加载状态
                if (isLoading) {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                } else if (selectedAlbum == null) {
                    // 显示相册列表
                    ImagePickerAlbumList(
                        mainAlbums = mainAlbums,
                        customAlbums = customAlbums,
                        onAlbumClick = { album ->
                            selectedAlbum = album
                        },
                        gridState = albumGridState
                    )
                } else {
                    // 显示图片网格
                    ImagePickerImageGrid(
                        album = selectedAlbum!!,
                        mediaManager = mediaManager,
                        onImageClick = { image ->
                            onImageSelected(image.uri)
                        },
                        gridState = imageGridState
                    )
                }
            }
        }
    }
}

/**
 * 「仅可访问所选照片」提示条（Android 14 部分授权）。
 * 点击「管理」跳系统权限页重新选择；文案直白，不误导读成"没有照片"。
 */
@Composable
fun PartialAccessBanner(onManageAccess: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Spacing.md, vertical = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "仅可访问你选择的照片",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onManageAccess) {
                Text("管理")
            }
        }
    }
}

@Composable
fun ImagePickerAlbumList(
    mainAlbums: List<Album>,
    customAlbums: List<Album>,
    onAlbumClick: (Album) -> Unit,
    modifier: Modifier = Modifier,
    // 滚动状态由调用方持有，跨 isLoading 卸载/重建存活，避免回前台重扫后滚动位置归零
    gridState: LazyGridState = rememberLazyGridState()
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        state = gridState,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        // 主要相册
        item(span = { GridItemSpan(maxLineSpan) }) {
            Text("主要相册", fontWeight = FontWeight.Bold)
        }
        items(mainAlbums) { album ->
            AlbumCard(
                album = album,
                onAlbumClick = onAlbumClick,
                onAlbumSelect = {},
                onAlbumLongClick = { false },
                isSelectionMode = false,
                isSelected = false
            )
        }
        
        // 自定义相册
        if (customAlbums.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text("我的相册", fontWeight = FontWeight.Bold)
            }
            items(customAlbums) { album ->
                AlbumCard(
                    album = album,
                    onAlbumClick = onAlbumClick,
                    onAlbumSelect = {},
                    onAlbumLongClick = { false },
                    isSelectionMode = false,
                    isSelected = false
                )
            }
        }
    }
}

@Composable
fun ImagePickerImageGrid(
    album: Album,
    mediaManager: com.example.yumoflatimagemanager.media.MediaContentManager,
    onImageClick: (ImageItem) -> Unit,
    modifier: Modifier = Modifier,
    // 滚动状态由调用方持有，跨 isLoading 卸载/重建存活，避免回前台重扫后滚动位置归零
    gridState: LazyGridState = rememberLazyGridState()
) {
    // 直接从 MediaContentManager 获取相册图片
    val images = remember(album.id) {
        mediaManager.getImagesByAlbumId(album.id, album.sortConfig)
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        state = gridState,
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
        verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        modifier = modifier.fillMaxSize()
    ) {
        itemsIndexed(images) { _, image ->
            SimplifiedImageCard(
                image = image,
                isSelected = false,
                isSelectionMode = false,
                onImageClick = { onImageClick(image) },
                onImageLongClick = { false }
            )
        }
    }
}
