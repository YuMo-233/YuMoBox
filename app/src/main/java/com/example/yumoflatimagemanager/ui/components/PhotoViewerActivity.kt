package com.example.yumoflatimagemanager.ui.components

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.util.LruCache
import android.view.GestureDetector
import android.view.GestureDetector.SimpleOnGestureListener
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import coil.load
import com.example.yumoflatimagemanager.R
import com.example.yumoflatimagemanager.BuildConfig
import com.example.yumoflatimagemanager.feature.viewer.BlurPolicy
import com.example.yumoflatimagemanager.feature.viewer.CanvasTransitionPlan
import com.example.yumoflatimagemanager.feature.viewer.HdCanvasTransition
import com.example.yumoflatimagemanager.feature.viewer.PlaceholderBlur
import com.example.yumoflatimagemanager.feature.viewer.RegionTileLoader
import com.example.yumoflatimagemanager.feature.viewer.TileGeometry
import com.example.yumoflatimagemanager.feature.viewer.TileKey
import com.example.yumoflatimagemanager.feature.viewer.ViewerDecodeQueue
import com.example.yumoflatimagemanager.feature.viewer.ViewerLevelPolicy
import com.example.yumoflatimagemanager.feature.viewer.ViewerPlaceholderPolicy
import com.example.yumoflatimagemanager.feature.viewer.ViewerProgressOverlay
import com.example.yumoflatimagemanager.feature.viewer.ViewerTrimPolicy
import com.example.yumoflatimagemanager.feature.viewer.WritingWindowPolicy
import com.example.yumoflatimagemanager.media.LargeImageGate
import com.example.yumoflatimagemanager.media.SimplifiedImageLoaderHelper
import com.github.chrisbanes.photoview.PhotoView
import com.github.chrisbanes.photoview.PhotoViewAttacher
import java.util.ArrayList
import com.google.android.exoplayer2.SimpleExoPlayer
import com.google.android.exoplayer2.MediaItem
import com.google.android.exoplayer2.ui.PlayerView
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.Color
import com.example.yumoflatimagemanager.data.ConfigManager
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.view.isVisible
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.gif.GifDrawable
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.math.abs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.exifinterface.media.ExifInterface

private fun View.isAttachedToWindowCompat(): Boolean =
    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.KITKAT) isAttachedToWindow else windowToken != null

/**
 * 图片信息数据类
 */
data class ImageInfo(
    val width: Int,
    val height: Int,
    val mimeType: String
)

/**
 * 图片详细信息数据类
 */
data class ImageDetailInfo(
    val fileName: String,
    val fileSize: Long,
    val filePath: String,
    val captureTime: Long?,
    /** 文件修改时间（毫秒）。排序口径为"修改时间"时信息面板展示它。 */
    val modifyTime: Long? = null,
    /** 创建时间（MediaStore DATE_ADDED，毫秒）。 */
    val createTime: Long? = null,
    val width: Int,
    val height: Int,
    val cameraMake: String?,
    val cameraModel: String?,
    val focalLength: String?,
    val aperture: String?,
    val shutterSpeed: String?,
    val iso: String?,
    val latitude: Double?,
    val longitude: Double?,
    val address: String = "",
    val tags: List<String> = emptyList()
    // 直方图不再随信息一起返回：它由 startHistogram() 异步补算到视图上（见该类注释）
)

/**
 * 基于PhotoView库的图片查看器Activity
 * 实现大图浏览、缩放、平移和滑动切换等功能
 */
class PhotoViewerActivity : AppCompatActivity() {
    private lateinit var viewPager: ViewPager2
    private lateinit var imageUris: List<Uri>
    private var currentPosition: Int = 0

    /** 本实例认领的列表版本（见 `PhotoViewerActivity.pendingToken` 的说明） */
    private var myPendingToken: Int = 0
    private lateinit var adapter: PhotoPagerAdapter
    private val playbackPositions = hashMapOf<String, Long>()

    // === 超限放大区的每页状态（随 ViewHolder 复用重置）===
    // 值 = floatArrayOf(双击上限, 捏合硬上限)
    private val zoomCeilings = HashMap<PhotoView, FloatArray>()
    // 当前是否"完全方块化"（过渡中为 false）
    private val pixelMode = HashMap<PhotoView, Boolean>()
    // 源图真实尺寸与地址：超限顶点与深度解码都要用源图尺寸，不能用解码位图尺寸
    private val sourceMeta = HashMap<PhotoView, SourceMeta>()
    private val deepDecodeInFlight = HashSet<PhotoView>()
    // 防止"替换 drawable → 矩阵变化 → 再次求值"的递归
    private val pixelModeGuard = HashSet<PhotoView>()

    private data class SourceMeta(val uri: Uri, val width: Int, val height: Int)

    /** 色度验收：整页红色底是否还挂着（仅 chroma 变体读写，其余变体恒为 false）。 */
    private var chromaRedArmed = false

    /** 后台探测到的一张图的全部信息（尺寸/占位位图/写盘时间）。 */
    private class ViewerProbe(
        val width: Int,
        val height: Int,
        val mimeType: String,
        /**
         * 已按视口精确预演好的占位位图（必要时已"先缩后糊"过），取不到为 null。
         *
         * 之所以把模糊算在后台做完再交给主线程：盒式模糊是 O(像素数) 的纯 CPU 计算，
         * 放在主线程会直接吃掉首帧预算，与"进入即刻有内容"背道而驰。
         */
        val placeholder: Bitmap?,
        /** 占位位图应当锁定的 intrinsic 尺寸（与源图等比适配视口），null 表示不锁。 */
        val placeholderSize: IntArray?,
        /** 源文件最后修改时间（毫秒），用于"刚拍完正在写盘"判定。 */
        val modifyTime: Long,
    )

    // Info panel
    private var isInfoPanelVisible = false
    private var infoPanelJob: Job? = null
    private var histogramJob: Job? = null
    private val infoScope = CoroutineScope(Dispatchers.Main)

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putSerializable("playback_positions", HashMap(playbackPositions))
    }

    companion object {
        // 大图列表不再走 Intent extras：Binder 事务有 ~1MB 上限（系统各处共享），
        // 大相册（数千张）会把 extras 撑到 215KB+ 并最终触发 TransactionTooLargeException 崩溃。
        // 改为进程内持有同一份列表引用（调用方本来就持有，不复制），Intent 只传起始位置。
        const val EXTRA_CURRENT_POSITION = "extra_current_position"

        /** 本次启动认领的是 [pendingImageUris] 的哪一版（见 [pendingToken]） */
        private const val EXTRA_PENDING_TOKEN = "extra_pending_token"
        const val SWIPE_THRESHOLD_PERCENTAGE = 0.3f // 切换阈值为30%

        // === 超限放大区（ADR 0016）===
        // 顶点锚：到达上限时屏幕横向铺开的源图像素数。64 个 ≈ 每个源像素占 16.9 个屏幕像素
        // （约 1690%，绘画软件的常态上限档），同时天然挡住"整屏只剩一两个像素"。
        const val ULTRA_VISIBLE_PIXELS = 64f
        // 抗锯齿过渡带（ADR 0016 修订三）：按"捏合硬上限的百分比"定，并且**在上限之前就完成**。
        // 若全方块只在最顶出现，用户停在"想看局部"的倍率时就永远只能看到半糊；
        // 区间也不能拉长——半糊的中间态越久，越像"不人不鬼"，所以只用上限 50%→65% 这一小段。
        const val PIXEL_FADE_FROM_RATIO = 0.50f
        const val PIXEL_FADE_TO_RATIO = 0.65f
        // 调试按钮的步进：1.3 让一次点击也能看到 2–3 个中间态
        const val DEBUG_ZOOM_STEP = 1.3f
        // 调试缩放面板配色（仅 debug 包可见，不进正式 UI；提取为具名常量便于识别与清理）
        const val DEBUG_PANEL_SCRIM = 0x99000000.toInt()
        const val DEBUG_BUTTON_SCRIM = 0x33FFFFFF
        // 深度解码护栏：解码大小超过它就不再追求原图（沿用 ADR 0010 的保真档阈值）
        const val DEEP_DECODE_MAX_BYTES = 128L * 1024 * 1024

        // 当前待展示的图片列表（进程内静态引用，避免大相册把 Intent extras 撑爆）。
        // 归属判定与交错防护见 [PendingListHolder]：start() 写、onDestroy() 清，两者分属不同实例。
        private val pendingImages = PendingListHolder<Uri>()

        /**
         * 打开查看器时所在相册的排序类型（进程内引用，随 [pendingImageUris] 同生命周期）。
         * 信息面板"时间"行据此择一展示：按修改时间排序 → 显示修改时间，按创建 → 创建时间，
         * 其余（拍摄/名称/大小/随机）→ 拍摄时间。null 时按拍摄时间（旧行为）。
         */
        @Volatile
        private var pendingSortType: com.example.yumoflatimagemanager.data.SortType? = null

        /**
         * 云图原图解析器（阶段二 P3）：当查看器里显示的是**云图缩略图**（1024 大档）时，
         * 用户放大进入超限区会触发 [requestDeepDecode]；此时若本解析器能给出该 uri 对应的
         * **原图本地文件**（阻塞下载/已缓存），就改用原图解码，实现"两档 → 放大超档拉原图"。
         *
         * 由调用方（相册详情打开云图时）注入；未注入/返回 null 时退回缩略图解码。
         * 解析器在后台 Thread 调用，可安全做阻塞网络 IO。
         */
        @Volatile
        var cloudOriginalResolver: ((Uri) -> java.io.File?)? = null

        /**
         * 启动图片查看器
         * @param activity 当前Activity
         * @param uris 图片URI列表（进程内引用，不序列化进 Intent）
         * @param position 当前要显示的图片位置
         */
        fun start(
            activity: Activity,
            uris: List<Uri>,
            position: Int,
            sortType: com.example.yumoflatimagemanager.data.SortType? = null
        ) {
            val token = pendingImages.publish(uris)
            pendingSortType = sortType
            val intent = Intent(activity, PhotoViewerActivity::class.java)
            intent.putExtra(EXTRA_CURRENT_POSITION, position)
            intent.putExtra(EXTRA_PENDING_TOKEN, token)
            if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
                // 色度验收：t0 记在这里而不是 onCreate——start() 是点击的最近收口点，
                // onCreate 还要等活动调度，会少算几毫秒且口径不稳。
                com.example.yumoflatimagemanager.ui.performance.ChromaProbe.onViewerStart()
            }
            activity.startActivity(intent)
        }

        /** 查看器 onCreate 取列表；取不到时回退空列表（进程被杀后冷恢复场景，与旧 Intent 时代行为等价） */
        private fun peekPendingImageUris(): List<Uri> = pendingImages.peek()

        /**
         * 查看器真退出时清空引用。
         *
         * 只有"我拿的就是当前这一份"才清（判定在 [PendingListHolder.release]）：
         * 若期间又有人 [start] 了一份新列表，那份属于后来的实例，不能由我先抹掉。
         */
        private fun clearPendingImageUris(ownerToken: Int) {
            if (pendingImages.release(ownerToken)) {
                pendingSortType = null
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_photo_viewer)
        if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
            // 色度验收：整页背景先刷成纯红，任何一帧内容上屏时再换回正常底色。
            // 红→正常色的时刻就是"点击到第一帧有效内容"的观感时间，可被探针精确记录。
            // 只改内存里的 View 背景，不触碰文件。
            chromaRedArmed = true
            findViewById<View>(android.R.id.content).setBackgroundColor(
                com.example.yumoflatimagemanager.ui.performance.ChromaProbe.CHROMA_RED
            )
        }
        // 仅 debug 包：模拟器上没法做双指捏合，用两个按钮代替（见 setupDebugZoomControls）
        setupDebugZoomControls()

        if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
            com.example.yumoflatimagemanager.ui.performance.ChromaProbe.onViewerStage("create")
        }
        @Suppress("UNCHECKED_CAST")
        (savedInstanceState?.getSerializable("playback_positions") as? HashMap<String, Long>)?.let {
            playbackPositions.putAll(it)
        }

        // 获取传递的参数（列表走进程内引用，见 companion.pendingImageUris）
        imageUris = peekPendingImageUris()
        currentPosition = intent.getIntExtra(EXTRA_CURRENT_POSITION, 0)
        myPendingToken = intent.getIntExtra(EXTRA_PENDING_TOKEN, 0)
        // 列表为空时位置必须归零：进程被杀后冷恢复只带回 position，空列表 + 非零位置
        // 会让计数器显示成 "5/0" 这种自相矛盾的状态，也让信息面板的裸下标越界。
        if (imageUris.isEmpty()) currentPosition = 0

        // 初始化ViewPager2
        viewPager = findViewById(R.id.pager)
        setupViewPager()

        // 设置页面切换监听器
        setupPageChangeCallback()

        // 设置初始位置 - 禁用动画
        viewPager.setCurrentItem(currentPosition, false)

        // 更新图片计数器
        updateImageCounter()

        // 入场动画 - 参考PictureSelector的右边滑入效果
        overridePendingTransition(R.anim.slide_in_right, R.anim.fade_out)

        // 操作栏（photoviewer-incremental）
        // 顶部左上角的返回/计数已移除：退出走上系统返回键与下滑关闭手势。
        // 「信息」详情入口在右上角圆钮（btn_info）；底部只留「分享」与「标签」（标签纯视觉占位）。
        findViewById<ImageButton>(R.id.btn_info).setOnClickListener { toggleInfoPanel() }
        findViewById<ImageButton>(R.id.btn_share).setOnClickListener { shareCurrentImage() }

        // 下滑关闭手势（dragToDismiss：与 ViewPager2 左右翻页并存，只处理纵向手势）
        setupDragToDismiss()
    }

    /** 当前顶/底栏是否被隐藏（放大看细节 或 视频全屏）。 */
    private var chromeHidden = false
    /** 视频是否处于全屏（横屏沉浸式）。与图片缩放共同决定顶/底栏显隐。 */
    private var isVideoFullscreen = false
    /** 最近一次上报的图片缩放倍率；非图片页恒为 1f。 */
    private var lastZoomScale = 1f

    /**
     * 根据当前状态决定 chrome 显隐。
     * 底部分享/标签栏 + 底部计数器：视频全屏 或 图片缩放到 >1.02（看细节）任一成立即隐藏
     * （判定在 [ViewerChromePolicy.shouldHideChrome]），只在状态翻转时改 visibility，避免每帧重复设置。
     * 右上角信息钮（btn_info）独立处理：仅视频全屏时隐藏，图片放大时始终可见
     * （判定在 [ViewerChromePolicy.shouldHideInfoButton]）。
     */
    private fun updateChromeVisibilityForZoom(scale: Float) {
        lastZoomScale = scale
        refreshChromeVisibility()
    }

    /** 汇总两个隐藏来源，应用到 chrome。信息钮只在视频全屏时隐藏，图片放大时始终可见。 */
    private fun refreshChromeVisibility() {
        // 信息钮的可见性独立于底部栏：纯图片放大时底部隐藏但信息钮保留，只有视频全屏才隐藏。
        // 必须放在早退守卫之前，否则"仅信息钮需要变"的场景会被跳过。
        val infoTarget = if (com.example.yumoflatimagemanager.feature.viewer.ViewerChromePolicy
            .shouldHideInfoButton(isVideoFullscreen)
        ) View.GONE else View.VISIBLE
        findViewById<View?>(R.id.btn_info)?.visibility = infoTarget

        val hide = com.example.yumoflatimagemanager.feature.viewer.ViewerChromePolicy
            .shouldHideChrome(isVideoFullscreen, lastZoomScale)
        if (hide == chromeHidden) return
        chromeHidden = hide
        val target = if (hide) View.GONE else View.VISIBLE
        findViewById<View?>(R.id.viewer_bottom_bar)?.visibility = target
        findViewById<View?>(R.id.image_counter)?.visibility = target
    }

    /** 分享当前图（只加 UI 入口，复用系统分享，不改解码/缩放） */
    private fun shareCurrentImage() {
        val uri = imageUris.getOrNull(currentPosition) ?: return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(Intent.createChooser(intent, "分享图片")) }
    }

    // ===== 下滑关闭（dragToDismiss 手势，photoviewer-incremental）=====
    private var dragStartY = 0f
    private var dragTracking = false
    private var dragDy = 0f

    // 纵向手势识别（等价 detectVerticalDrag）：纵向为主才进入拖拽关闭，横向交给 ViewPager2
    private fun setupDragToDismiss() {
        val pagerView = findViewById<View>(R.id.pager)
        // 用 ViewPager2 的 touch 监听旁路拦截：仅当手势以纵向为主且超过阈值时视为"下滑关闭"，
        // 横向手势完全不拦截，交给 ViewPager2 翻页。
        pagerView.setOnTouchListener(object : View.OnTouchListener {
            private val touchSlop = ViewConfiguration.get(this@PhotoViewerActivity).scaledTouchSlop
            private var downX = 0f

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.x
                        dragStartY = event.y
                        dragTracking = false
                        dragDy = 0f
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = kotlin.math.abs(event.x - downX)
                        val dy = event.y - dragStartY
                        // 纵向位移明显大于横向，才进入"下滑关闭"判定
                        if (!dragTracking && dy > touchSlop && dy > dx) {
                            dragTracking = true
                        }
                        if (dragTracking) {
                            dragDy = dy.coerceAtLeast(0f)
                            // 透明度跟随：越往下越透，给出"即将关闭"的反馈
                            val maxDrag = v.height.coerceAtLeast(1)
                            v.alpha = (1f - dragDy / maxDrag).coerceIn(0.3f, 1f)
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        if (dragTracking) {
                            val threshold = v.height * 0.2f
                            if (dragDy > threshold) {
                                finish()
                            } else {
                                v.animate().alpha(1f).setDuration(150).start()
                            }
                        }
                        dragTracking = false
                        dragDy = 0f
                    }
                }
                // 不消费事件：让 ViewPager2 继续处理横向翻页与 PhotoView 缩放
                return false
            }
        })
    }

    private fun toggleInfoPanel() {
        if (isInfoPanelVisible) {
            hideInfoPanel()
        } else {
            showInfoPanel()
        }
    }

    private fun showInfoPanel() {
        isInfoPanelVisible = true
        val overlay = findViewById<View>(R.id.info_overlay)
        overlay.visibility = View.VISIBLE
        overlay.alpha = 0f
        overlay.animate()
            .alpha(0.5f)
            .setDuration(250)
            .start()

        val container = findViewById<View>(R.id.info_panel_container)
        container.visibility = View.VISIBLE
        container.translationY = -12f
        container.scaleX = 0.85f
        container.scaleY = 0.85f
        container.alpha = 0f
        container.animate()
            .translationY(0f)
            .scaleX(1f)
            .scaleY(1f)
            .alpha(1f)
            .setDuration(300)
            .start()

        loadInfoForCurrentImage()
    }

    private fun hideInfoPanel() {
        isInfoPanelVisible = false
        infoPanelJob?.cancel()
        infoPanelJob = null

        val container = findViewById<View>(R.id.info_panel_container)
        container.animate()
            .translationY(-12f)
            .scaleX(0.85f)
            .scaleY(0.85f)
            .alpha(0f)
            .setDuration(200)
            .withEndAction {
                container.visibility = View.GONE
                container.translationY = 0f
                container.scaleX = 1f
                container.scaleY = 1f

                val overlay = findViewById<View>(R.id.info_overlay)
                overlay.animate()
                    .alpha(0f)
                    .setDuration(200)
                    .withEndAction {
                        overlay.visibility = View.GONE
                    }
                    .start()
            }
            .start()
    }

    private fun loadInfoForCurrentImage() {
        infoPanelJob?.cancel()
        infoPanelJob = infoScope.launch {
            // 空列表（进程被杀后冷恢复）时没有任何可显示的信息；裸下标会直接抛异常
            val uri = imageUris.getOrNull(currentPosition) ?: return@launch
            val info = withContext(Dispatchers.IO) {
                buildImageInfo(uri)
            }
            if (isInfoPanelVisible && currentPosition == imageUris.indexOf(uri)) {
                populateInfoPanel(info)
                startHistogram(uri)
            }
        }
    }

    /**
     * 直方图异步补算：文本信息先上屏，直方图算完再补一行。
     *
     * 直方图是信息面板里唯一需要"再解码一次图片"的项目；即便已用 inSampleSize 降到 ~200px，
     * 取像素仍要一次真实解码。放到首帧里，一张大图就能把整个面板拖住，所以拆到后台。
     */
    private fun startHistogram(uri: Uri) {
        histogramJob?.cancel()
        // 先隐藏，避免显示上一张图的直方图
        findViewById<LinearLayout>(R.id.row_histogram).isVisible = false
        histogramJob = infoScope.launch {
            val bins = withContext(Dispatchers.IO) { computeHistogram(uri) } ?: return@launch
            if (!isInfoPanelVisible || currentPosition != imageUris.indexOf(uri)) return@launch
            findViewById<HistogramView>(R.id.histogram_view).setHistogram(bins[0], bins[1], bins[2])
            findViewById<LinearLayout>(R.id.row_histogram).isVisible = true
        }
    }

    /**
     * 计算直方图（64 桶 × RGB）。失败返回 null —— 直方图缺失不影响面板其余信息。
     * 先 inJustDecodeBounds 读尺寸（零像素内存），再按 maxDim 降采样解码。
     */
    private fun computeHistogram(uri: Uri): Array<IntArray>? {
        return try {
            val boundsOpts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { stream ->
                android.graphics.BitmapFactory.decodeStream(stream, null, boundsOpts)
            }
            val bw = boundsOpts.outWidth
            val bh = boundsOpts.outHeight
            if (bw <= 0 || bh <= 0) return null

            val maxDim = 200
            val sampleSize = maxOf(1, kotlin.math.ceil(kotlin.math.max(bw.toDouble(), bh.toDouble()) / maxDim).toInt())
            val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sampleSize }
            val bitmap = contentResolver.openInputStream(uri)?.use { stream ->
                android.graphics.BitmapFactory.decodeStream(stream, null, opts)
            } ?: return null

            try {
                val pixels = IntArray(bitmap.width * bitmap.height)
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                val r = IntArray(256)
                val g = IntArray(256)
                val b = IntArray(256)
                for (p in pixels) {
                    r[Color.red(p)]++
                    g[Color.green(p)]++
                    b[Color.blue(p)]++
                }
                val bins = 64
                val rB = IntArray(bins)
                val gB = IntArray(bins)
                val bB = IntArray(bins)
                val binSize = 256 / bins
                for (i in 0 until bins) {
                    for (j in 0 until binSize) {
                        val idx = i * binSize + j
                        if (idx < 256) {
                            rB[i] += r[idx]
                            gB[i] += g[idx]
                            bB[i] += b[idx]
                        }
                    }
                }
                arrayOf(rB, gB, bB)
            } finally {
                if (!bitmap.isRecycled) bitmap.recycle()
            }
        } catch (e: Throwable) {
            // 用 try/catch(Throwable)：解码大图时 OutOfMemoryError 是 Error，catch(Exception) 接不住
            android.util.Log.w("PhotoViewer", "直方图计算失败（不影响其余信息）：${e.message}")
            null
        }
    }

    private suspend fun buildImageInfo(uri: Uri): ImageDetailInfo {
        var fileName = ""
        var fileSize = 0L
        var filePath = ""
        var captureTime: Long? = null
        var modifyTime: Long? = null
        var createTime: Long? = null
        var width = 0
        var height = 0
        var cameraMake: String? = null
        var cameraModel: String? = null
        var focalLength: String? = null
        var aperture: String? = null
        var shutterSpeed: String? = null
        var iso: String? = null
        var latitude: Double? = null
        var longitude: Double? = null
        var tags: List<String> = emptyList()

        try {
            if (uri.scheme == "file") {
                // file:// URI（私密相册）→ 直接读文件系统
                val file = java.io.File(uri.path!!)
                fileName = file.name
                fileSize = file.length()
                filePath = file.absolutePath
                // 私密文件不在 MediaStore，只有文件系统时间：lastModified 是**修改时间**（原来误当作拍摄时间）。
                modifyTime = file.lastModified()
                createTime = file.lastModified()
                // 图片尺寸通过 BitmapFactory 读取
                try {
                    val opts = android.graphics.BitmapFactory.Options()
                    opts.inJustDecodeBounds = true
                    contentResolver.openInputStream(uri)?.use { stream ->
                        android.graphics.BitmapFactory.decodeStream(stream, null, opts)
                        width = opts.outWidth
                        height = opts.outHeight
                    }
                } catch (_: Exception) {}
            } else {
                val projection = arrayOf(
                    android.provider.MediaStore.Images.Media.DISPLAY_NAME,
                    android.provider.MediaStore.Images.Media.SIZE,
                    android.provider.MediaStore.Images.Media.RELATIVE_PATH,
                    android.provider.MediaStore.Images.Media.DATA,
                    android.provider.MediaStore.Images.Media.DATE_TAKEN,
                    android.provider.MediaStore.Images.Media.DATE_ADDED,
                    android.provider.MediaStore.Images.Media.DATE_MODIFIED,
                    android.provider.MediaStore.Images.Media.WIDTH,
                    android.provider.MediaStore.Images.Media.HEIGHT,
                    android.provider.MediaStore.Images.Media.LATITUDE,
                    android.provider.MediaStore.Images.Media.LONGITUDE
                )
                contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Images.Media.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Images.Media.SIZE)
                        val dataIdx = cursor.getColumnIndex(android.provider.MediaStore.Images.Media.DATA)
                        val relativePathIdx = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q)
                            cursor.getColumnIndex(android.provider.MediaStore.Images.Media.RELATIVE_PATH) else -1
                        val dateTakenIdx = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Images.Media.DATE_TAKEN)
                        val dateAddedIdx = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Images.Media.DATE_ADDED)
                        val dateModifiedIdx = cursor.getColumnIndex(android.provider.MediaStore.Images.Media.DATE_MODIFIED)
                        val wIdx = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Images.Media.WIDTH)
                        val hIdx = cursor.getColumnIndexOrThrow(android.provider.MediaStore.Images.Media.HEIGHT)
                        val latIdx = cursor.getColumnIndex(android.provider.MediaStore.Images.Media.LATITUDE)
                        val lonIdx = cursor.getColumnIndex(android.provider.MediaStore.Images.Media.LONGITUDE)

                        fileName = cursor.getString(nameIdx) ?: ""
                        fileSize = cursor.getLong(sizeIdx)
                        val dataPath = if (dataIdx >= 0) cursor.getString(dataIdx) else null
                        if (dataPath != null) {
                            filePath = dataPath
                        } else if (relativePathIdx >= 0) {
                            val relPath = cursor.getString(relativePathIdx)
                            val displayName = cursor.getString(nameIdx)
                            if (relPath != null && displayName != null) {
                                filePath = "${com.example.yumoflatimagemanager.utils.StoragePathCompat.getExternalStorageDirectory(this@PhotoViewerActivity).absolutePath}/$relPath/$displayName"
                            }
                        }
                        val dateTakenMs = cursor.getLong(dateTakenIdx)
                        val dateAddedMs = cursor.getLong(dateAddedIdx) * 1000L
                        val dateModifiedMs = if (dateModifiedIdx >= 0) cursor.getLong(dateModifiedIdx) * 1000L else 0L
                        // 三个时间各自独立，供信息面板按当前相册排序口径择一展示（原来只留了 captureTime）。
                        captureTime = if (dateTakenMs > 0) dateTakenMs else null
                        createTime = dateAddedMs.takeIf { it > 0 }
                        modifyTime = dateModifiedMs.takeIf { it > 0 }
                        width = cursor.getInt(wIdx)
                        height = cursor.getInt(hIdx)
                        if (latIdx >= 0) latitude = cursor.getDouble(latIdx).takeIf { it != 0.0 }
                        if (lonIdx >= 0) longitude = cursor.getDouble(lonIdx).takeIf { it != 0.0 }
                    }
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("PhotoViewer", "Failed to query media store: ${e.message}")
        }

        // Read EXIF
        try {
            contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                val exif = ExifInterface(pfd.fileDescriptor)
                if (cameraMake == null) cameraMake = exif.getAttribute(ExifInterface.TAG_MAKE)
                if (cameraModel == null) cameraModel = exif.getAttribute(ExifInterface.TAG_MODEL)
                val fl = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH)
                if (fl != null) focalLength = "${fl}mm"
                aperture = exif.getAttribute(ExifInterface.TAG_F_NUMBER)?.let { "f/$it" }
                val et = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME)
                if (et != null) {
                    val t = et.toFloatOrNull()
                    if (t != null && t > 0) {
                        shutterSpeed = if (t < 1) "1/${Math.round(1f / t)}s" else "${t}s"
                    }
                }
                iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)

                val lat = exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE)
                val latRef = exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE_REF)
                val lon = exif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE)
                val lonRef = exif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF)

                if (lat != null && latRef != null && lon != null && lonRef != null) {
                    latitude = parseGps(lat, latRef)
                    longitude = parseGps(lon, lonRef)
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("PhotoViewer", "EXIF read failed: ${e.message}", e)
        }

        // 查询标签：优先用哈希匹配（新方式），回退到路径匹配（旧方式）
        if (filePath.isNotEmpty()) {
            tags = try {
                val db = com.example.yumoflatimagemanager.data.local.AppDatabase.get(this)
                kotlinx.coroutines.runBlocking {
                    val allTags = com.example.yumoflatimagemanager.data.repo.FileTagRepositoryImpl(
                        db.tagDao(), this@PhotoViewerActivity
                    ).getAllTagData()

                    // 新方式：通过哈希匹配
                    val hash = com.example.yumoflatimagemanager.utils.ImageHashCalculator.calculateImageHash(this@PhotoViewerActivity, uri)
                    if (hash != null) {
                        val hashMatchedTags = allTags.filter { tag ->
                            tag.images.containsKey(hash)
                        }
                        if (hashMatchedTags.isNotEmpty()) {
                            hashMatchedTags.map { it.name }
                        } else {
                            // 回退到旧方式：路径匹配
                            val refs = db.tagDao().getTagsByMediaPath(filePath)
                            refs.mapNotNull { ref ->
                                allTags.find { it.id == ref.tagId }?.name
                            }
                        }
                    } else {
                        // 哈希计算失败，回退到路径匹配
                        val refs = db.tagDao().getTagsByMediaPath(filePath)
                        refs.mapNotNull { ref ->
                            allTags.find { it.id == ref.tagId }?.name
                        }
                    }
                }
            } catch (e: Throwable) {
                // 只降级 OutOfMemoryError（Error，catch(Exception) 接不住；这正是详情页 4 次闪退的机制）
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (e is OutOfMemoryError) {
                    android.util.Log.w("PhotoViewer", "标签查询内存不足，退化为路径匹配：${e.message}")
                    emptyList()
                } else throw e
            }
        }

        // Resolve address from GPS
        var address = ""
        if (latitude != null && longitude != null && latitude != 0.0 && longitude != 0.0) {
            try {
                val geocoder = android.location.Geocoder(this)
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    address = resolveAddressGeocoder(geocoder, latitude, longitude)
                } else {
                    @Suppress("DEPRECATION")
                    val results = geocoder.getFromLocation(latitude, longitude, 1)
                    if (results?.isNotEmpty() == true) {
                        address = formatAddress(results[0])
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("PhotoViewer", "Geocoder failed: ${e.message}")
            }
        }

        // Histogram：不在这里算。它是唯一需要"再解码一次图片"的项目，大图（解码可达数百 MB）
        // 即便已降采样到 ~200px 也仍要一次真实解码；放进首帧会让整个信息面板被一张大图拖住。
        // 改为 populateInfoPanel 之后由 startHistogram() 后台补（用户要求：先显示能显示的，直方图慢慢生成）。

        return ImageDetailInfo(
            fileName = fileName,
            fileSize = fileSize,
            filePath = filePath,
            captureTime = captureTime,
            modifyTime = modifyTime,
            createTime = createTime,
            width = width,
            height = height,
            cameraMake = cameraMake,
            cameraModel = cameraModel,
            focalLength = focalLength,
            aperture = aperture,
            shutterSpeed = shutterSpeed,
            iso = iso,
            latitude = latitude,
            longitude = longitude,
            address = address,
            tags = tags
        )
    }

    private fun parseGps(coord: String, ref: String): Double? {
        return try {
            val parts = coord.split(",")
            if (parts.size == 3) {
                val d = parseRational(parts[0])
                val m = parseRational(parts[1])
                val s = parseRational(parts[2])
                if (d != null && m != null && s != null) {
                    var decimal = d + m / 60.0 + s / 3600.0
                    if (ref == "S" || ref == "W") decimal = -decimal
                    decimal
                } else null
            } else null
        } catch (e: Exception) {
            null
        }
    }

    private fun parseRational(value: String): Double? {
        return try {
            if (value.contains("/")) {
                val (num, den) = value.split("/")
                num.toDouble() / den.toDouble()
            } else {
                value.toDouble()
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun populateInfoPanel(info: ImageDetailInfo) {
        // Name
        val rowName = findViewById<LinearLayout>(R.id.row_name)
        val nameWithoutExt = info.fileName.substringBeforeLast('.')
        findViewById<TextView>(R.id.value_name).text = nameWithoutExt
        rowName.isVisible = info.fileName.isNotEmpty()

        // Time：按打开查看器时所在相册的排序口径择一展示（与网格排序一致）——
        // 修改时间排序→修改时间；创建时间排序→创建时间；其余→拍摄时间。标签同步写明是哪种时间。
        val rowTime = findViewById<LinearLayout>(R.id.row_time)
        val (timeValue, timeKind) = com.example.yumoflatimagemanager.feature.viewer.ViewerTimePolicy.resolve(
            pendingSortType, info.captureTime, info.modifyTime, info.createTime
        )
        val timeStr = timeValue?.let {
            SimpleDateFormat("yyyy/MM/dd HH:mm:ss", Locale.getDefault()).format(Date(it))
        }
        findViewById<TextView>(R.id.label_time).text = when (timeKind) {
            com.example.yumoflatimagemanager.feature.viewer.ViewerTimePolicy.TimeKind.CAPTURE -> getString(R.string.label_time_capture)
            com.example.yumoflatimagemanager.feature.viewer.ViewerTimePolicy.TimeKind.MODIFY -> getString(R.string.label_time_modify)
            com.example.yumoflatimagemanager.feature.viewer.ViewerTimePolicy.TimeKind.CREATE -> getString(R.string.label_time_create)
        }
        findViewById<TextView>(R.id.value_time).text = timeStr ?: ""
        rowTime.isVisible = timeStr != null

        // Size
        val rowSize = findViewById<LinearLayout>(R.id.row_size)
        val sizeStr = buildString {
            append(formatFileSize(info.fileSize))
            if (info.width > 0 && info.height > 0) {
                append("  ${info.width} × ${info.height}")
            }
        }
        findViewById<TextView>(R.id.value_size).text = sizeStr.trim()
        rowSize.isVisible = info.fileSize > 0

        // Params (camera)
        val rowParams = findViewById<LinearLayout>(R.id.row_params)
        val paramStr = buildString {
            if (info.cameraModel != null) append(info.cameraModel)
            if (info.cameraMake != null) {
                if (isNotEmpty()) append(", ")
                append(info.cameraMake)
            }
            if (isEmpty()) append(getString(R.string.no_camera_info))
        }
        findViewById<TextView>(R.id.value_params).text = paramStr
        rowParams.isVisible = info.cameraMake != null || info.cameraModel != null

        // Histogram：本帧先隐藏，由 startHistogram() 后台算完再补上
        val rowHistogram = findViewById<LinearLayout>(R.id.row_histogram)
        rowHistogram.isVisible = false

        // EXIF params row
        // 原来这一行被嵌在 hasHistogram 里：直方图缺失时，连焦距/光圈/快门/ISO 都不显示。
        // 两者本无关系，拆出来。
        val rowExif = findViewById<LinearLayout>(R.id.row_exif_params)
        val hasExifData = info.focalLength != null || info.aperture != null ||
            info.shutterSpeed != null || info.iso != null
        rowExif.isVisible = hasExifData
        if (hasExifData) {
            findViewById<TextView>(R.id.exif_focal_length).text = info.focalLength ?: "-"
            findViewById<TextView>(R.id.exif_aperture).text = info.aperture ?: "-"
            findViewById<TextView>(R.id.exif_shutter).text = info.shutterSpeed ?: "-"
            findViewById<TextView>(R.id.exif_iso).text = info.iso?.let { "ISO $it" } ?: "-"
            findViewById<TextView>(R.id.exif_ev).text = "EV 0"
        }

        // Path
        val rowPath = findViewById<LinearLayout>(R.id.row_path)
        findViewById<TextView>(R.id.value_path).text = info.filePath
        rowPath.isVisible = info.filePath.isNotEmpty()

        // Location
        val rowLocation = findViewById<LinearLayout>(R.id.row_location)
        val locStr = when {
            info.address.isNotBlank() -> info.address
            info.latitude != null && info.longitude != null ->
                "${String.format("%.4f", info.latitude)}, ${String.format("%.4f", info.longitude)}"
            else -> null
        }
        findViewById<TextView>(R.id.value_location).text = locStr ?: ""
        rowLocation.isVisible = locStr != null

        // Tags
        val rowTags = findViewById<LinearLayout>(R.id.row_tags)
        val tagsContainer = findViewById<LinearLayout>(R.id.tags_container)
        if (info.tags.isNotEmpty()) {
            tagsContainer.removeAllViews()
            val density = resources.displayMetrics.density
            val typedValue = android.util.TypedValue()
            theme.resolveAttribute(R.attr.colorOnPrimaryContainer, typedValue, true)
            val chipTextColor = getThemeColor(typedValue)
            val alphaBg = android.graphics.drawable.GradientDrawable().apply {
                setColor(android.graphics.Color.argb(31, android.graphics.Color.red(chipTextColor), android.graphics.Color.green(chipTextColor), android.graphics.Color.blue(chipTextColor)))
                cornerRadius = 12f * density
            }
            info.tags.forEach { tag ->
                val chip = TextView(this).apply {
                    text = tag
                    textSize = 11f
                    background = alphaBg.mutate()
                    setTextColor(chipTextColor)
                    setPadding(
                        (6 * density).toInt(),
                        (2 * density).toInt(),
                        (6 * density).toInt(),
                        (2 * density).toInt()
                    )
                }
                val params = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    setMargins(0, 0, (6 * density).toInt(), 0)
                }
                tagsContainer.addView(chip, params)
            }
            rowTags.isVisible = true
        } else {
            tagsContainer.removeAllViews()
            rowTags.isVisible = false
        }
    }

    private fun formatAddress(addr: android.location.Address): String {
        return buildString {
            var first = true
            addr.countryName?.takeIf { it.isNotBlank() }?.let { append(it); first = false }
            addr.adminArea?.takeIf { it.isNotBlank() }?.let {
                if (!first) append("-")
                append(it)
                first = false
            }
            addr.locality?.takeIf { it.isNotBlank() }?.let {
                if (!first) append("-")
                append(it)
            }
        }.takeIf { it.isNotBlank() } ?: "${String.format("%.4f", addr.latitude)}, ${String.format("%.4f", addr.longitude)}"
    }

    private suspend fun resolveAddressGeocoder(geocoder: android.location.Geocoder, lat: Double, lon: Double): String {
        return suspendCancellableCoroutine { cont ->
            geocoder.getFromLocation(lat, lon, 1, object : android.location.Geocoder.GeocodeListener {
                override fun onGeocode(geocodes: MutableList<android.location.Address>) {
                    if (!cont.isCompleted) {
                        val result = if (geocodes.isNotEmpty()) formatAddress(geocodes[0]) else ""
                        cont.resume(result) {}
                    }
                }
                override fun onError(errorMessage: String?) {
                    if (!cont.isCompleted) {
                        android.util.Log.w("PhotoViewer", "Geocoder error: $errorMessage")
                        cont.resume("") {}
                    }
                }
            })
        }
    }

    /**
     * 从 TypedValue 解析颜色值（处理 reference 和 direct color 两种情况）
     */
    private fun getThemeColor(typedValue: android.util.TypedValue): Int {
        return if (typedValue.type >= android.util.TypedValue.TYPE_FIRST_COLOR_INT &&
            typedValue.type <= android.util.TypedValue.TYPE_LAST_COLOR_INT) {
            // 直接颜色值
            typedValue.data
        } else {
            // 颜色引用，使用 ContextCompat 解析
            androidx.core.content.ContextCompat.getColor(this, typedValue.resourceId)
        }
    }

    private fun updateLocationInPanel(address: String) {
        runOnUiThread {
            val tv = findViewById<TextView>(R.id.value_location)
            val row = findViewById<LinearLayout>(R.id.row_location)
            tv.text = address
            row.visibility = android.view.View.VISIBLE
        }
    }

    private fun formatFileSize(size: Long): String {
        return when {
            size < 1024 -> "${size} B"
            size < 1024 * 1024 -> String.format("%.1f KB", size / 1024.0)
            size < 1024 * 1024 * 1024 -> String.format("%.2f MB", size / (1024.0 * 1024.0))
            else -> String.format("%.2f GB", size / (1024.0 * 1024.0 * 1024.0))
        }
    }

    /**
     * 设置ViewPager2的属性和适配器
     */
    private fun setupViewPager() {
        // 设置滑动方向为水平
        viewPager.orientation = ViewPager2.ORIENTATION_HORIZONTAL
        
        // 设置边缘阻力效果
        viewPager.getChildAt(0)?.overScrollMode = RecyclerView.OVER_SCROLL_ALWAYS
        
        // 设置适当的预加载页数，ViewPager2要求必须大于0
        viewPager.offscreenPageLimit = 1
        
        // 创建并设置适配器（入场页位置用于"仅入场页自动播放"判定）
        adapter = PhotoPagerAdapter(imageUris, currentPosition)
        viewPager.adapter = adapter
        
        // 设置页面切换动画 - 参考PictureSelector的优化策略
        viewPager.setPageTransformer(PhotoPageTransformer())
    }

    /**
     * 设置页面切换监听器
     */
    private fun setupPageChangeCallback() {
        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                currentPosition = position
                updateImageCounter()

                // 记录是否已滑离入场页（离开后视频不再自动播放）
                adapter.onPageSelected(position)
                
                // 当页面切换完成时，重置上一个页面的缩放状态
                adapter.resetPreviousPhotoViewZoom()
                
                // 暂停非当前页面的视频播放
                pauseAllVideosExcept(position)

                // 如果信息面板可见，刷新当前图片的信息
                if (isInfoPanelVisible) {
                    loadInfoForCurrentImage()
                }
            }
            
            override fun onPageScrollStateChanged(state: Int) {
                super.onPageScrollStateChanged(state)
                when (state) {
                    ViewPager2.SCROLL_STATE_DRAGGING -> {
                        // 当开始滑动时，暂停所有视频和GIF播放，避免滑动过程中多个媒体同时播放
                        pauseAllVideos()
                    }
                    ViewPager2.SCROLL_STATE_IDLE -> {
                        // 滑动完全结束后，确保当前页面的媒体正常播放
                        pauseAllVideosExcept(currentPosition)
                    }
                }
            }
        })
    }
    
    /**
     * 暂停除指定位置外的所有视频和 GIF 播放，并隐藏非当前页面的视频容器
     */
    private fun pauseAllVideosExcept(position: Int) {
        val recyclerView = viewPager.getChildAt(0) as? RecyclerView
        recyclerView?.let {
            for (i in 0 until it.childCount) {
                val child = it.getChildAt(i)
                val viewHolder = it.getChildViewHolder(child)
                when (viewHolder) {
                    is PhotoPagerAdapter.VideoViewHolder -> {
                        if (viewHolder.adapterPosition != position) {
                            viewHolder.player?.playWhenReady = false
                            viewHolder.setVideoContainerVisible(false)
                            viewHolder.exitFullscreenSilent() // 页面切换时退出全屏
                        } else {
                            viewHolder.setVideoContainerVisible(true)
                        }
                    }
                    is GifViewHolder -> {
                        if (viewHolder.adapterPosition != position) {
                            viewHolder.playGif(false)
                        }
                    }
                }
            }
        }
        
        // 确保当前页面的视频或 GIF 在页面切换后可以正常播放
        //（仅入场页且从未滑离过才自动播放，滑动到达的视频保持暂停等手动播放）
        val currentViewHolder = findViewHolderForPosition(position)
        when (currentViewHolder) {
            is PhotoPagerAdapter.VideoViewHolder -> {
                // 邻页 bind 期故意没建播放器（见 ensurePlayer 注释）：它现在成了当前页，
                // 在这里补建，之后照旧按"仅入场页自动播放"决定 playWhenReady。
                adapter.ensurePlayerForPosition(position, currentViewHolder)
                currentViewHolder.player?.playWhenReady = adapter.shouldAutoPlay(position)
                currentViewHolder.setVideoContainerVisible(true)
            }
            is GifViewHolder -> {
                currentViewHolder.playGif(true)
            }
        }
    }
    
    /**
     * 查找指定位置的ViewHolder
     */
    private fun findViewHolderForPosition(position: Int): RecyclerView.ViewHolder? {
        val recyclerView = viewPager.getChildAt(0) as? RecyclerView
        recyclerView?.let {
            for (i in 0 until it.childCount) {
                val child = it.getChildAt(i)
                val viewHolder = it.getChildViewHolder(child)
                if (viewHolder.adapterPosition == position) {
                    return viewHolder
                }
            }
        }
        return null
    }

    /**
     * 更新图片计数器显示
     */
    private fun updateImageCounter() {
        val imageCounter = findViewById<TextView>(R.id.image_counter)
        // 空列表时显示 "0/0"：不能出现 "5/0" 这种位置大于总数的组合，
        // 那意味着位置和列表不是同一次启动的，用户看到只会以为是应用坏了。
        imageCounter.text = if (imageUris.isEmpty()) "0/0" else "${currentPosition + 1}/${imageUris.size}"
    }

    /**
     * 设置沉浸式全屏模式
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemUI()
        }
    }

    override fun onPause() {
        super.onPause()
        // Activity暂停时，暂停所有视频播放
        pauseAllVideos()
    }

    override fun onStop() {
        super.onStop()
        // Activity停止时，释放所有视频播放器资源
        releaseAllPlayers()
    }

    /**
     * 系统内存压力分级回收。
     *
     * 只丢**重建代价低**的东西：区域解码器、瓦片缓存、图片库内存缓存。
     * 当前正在显示的那张位图始终保留——那是用户正看着的画面，扔掉等于功能退化。
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when (ViewerTrimPolicy.releaseLevelFor(level)) {
            ViewerTrimPolicy.LEVEL_RELEASE_ALL -> {
                RegionTileLoader.releaseAll()
                releaseAllTiles()
                coil.Coil.imageLoader(this).memoryCache?.clear()
            }
            ViewerTrimPolicy.LEVEL_RELEASE_TILES -> {
                // 解码器全关 + 瓦片全丢：重开一个解码器只要几毫秒，比长期占着 4 个句柄划算
                RegionTileLoader.releaseAll()
                releaseAllTiles()
            }
            else -> Unit
        }
    }

    /**
     * 丢掉所有页的瓦片位图，**并且**让它们的请求状态作废。
     *
     * 只清 [tileBitmaps] 是不够的：`maybeLoadTiles` 在"层号与块集都没变"时直接返回，
     * 所以清了位图却没清状态的话，回到同一个视口就再也不会补回来——用户会看到
     * "内存紧张过一次之后，放大永远是糊的"。这里连 drawable 上挂的瓦片一起清，
     * 否则位图仍被 drawable 强引用，等于没释放。
     */
    private fun releaseAllTiles() {
        tileStates.keys.toList().forEach { pv ->
            (pv.drawable as? FilterCrossfadeBitmapDrawable)?.clearTiles()
        }
        tileStates.clear()
        tileBitmaps.clear()
    }

    override fun onDestroy() {
        super.onDestroy()
        // 所有在途解码作废（翻页会作废各自的，这里收网 Activity 级）
        ViewerDecodeQueue.cancelAll()
        // 区域解码器与瓦片缓存全部释放；不解则一张图的解码器会活到进程结束
        RegionTileLoader.releaseAll()
        tileStates.clear()
        tileBitmaps.clear()
        // 画布过渡动画全部收网（翻页/换图各自已经收过自己的）
        pendingCanvasSwaps.keys.toList().forEach { cancelCanvasSwap(it) }
        // 确保在Activity销毁时完全释放所有资源
        releaseAllPlayers()
        // 清理高分辨率图片缓存
        clearHighResolutionCache()
        // 真退出（非旋转等配置变更）时清空进程内列表引用，避免常驻泄漏
        if (!isChangingConfigurations) {
            clearPendingImageUris(myPendingToken)
        }
    }
    
    /**
     * 清理高分辨率图片缓存。
     *
     * 这里**不调 `System.gc()`**：显式 GC 会让正在等待回收的位图在同一帧内集中释放，
     * 主线程被拖住、下一帧超时，退出详情页反而更卡；而且 ART 的 GC 策略本来就会按内存压力
     * 自己决定何时回收，手动触发只是把成本提前。真正需要交还内存时应该走 [onTrimMemory]。
     */
    private fun clearHighResolutionCache() {
        try {
            RegionTileLoader.releaseAll()
            tileBitmaps.clear()
            android.util.Log.d("PhotoViewer", "High resolution cache cleared")
        } catch (e: Exception) {
            android.util.Log.e("PhotoViewer", "Error clearing cache: ${e.message}")
        }
    }

    override fun finish() {
        super.finish()
        // 退出动画 - 参考PictureSelector的右边滑出效果
        overridePendingTransition(R.anim.fade_in, R.anim.slide_out_right)
    }

    /**
     * 暂停所有视频播放和GIF动画
     */
    private fun pauseAllVideos() {
        val recyclerView = viewPager.getChildAt(0) as? RecyclerView
        recyclerView?.let {
            for (i in 0 until it.childCount) {
                val child = it.getChildAt(i)
                val viewHolder = it.getChildViewHolder(child)
                when (viewHolder) {
                    is PhotoPagerAdapter.VideoViewHolder -> {
                        viewHolder.player?.playWhenReady = false
                    }
                    is GifViewHolder -> {
                        viewHolder.playGif(false)
                    }
                }
            }
        }
    }

    /**
     * 释放所有视频播放器资源和GIF
     */
    private fun releaseAllPlayers() {
        adapter?.let {
            // 让适配器释放所有播放器资源
            val recyclerView = viewPager.getChildAt(0) as? RecyclerView
            recyclerView?.let { rv ->
                for (i in 0 until rv.childCount) {
                    val child = rv.getChildAt(i)
                    val viewHolder = rv.getChildViewHolder(child)
                    when (viewHolder) {
                        is PhotoPagerAdapter.VideoViewHolder -> {
                            viewHolder.releasePlayer()
                        }
                        is GifViewHolder -> {
                            viewHolder.release()
                        }
                    }
                }
            }
        }
    }
    
    /**
     * 全屏状态改变时的回调方法
     * @param isFullscreen 是否进入全屏模式
     */
    fun onFullscreenChanged(isFullscreen: Boolean) {
        // 全屏（横屏）时隐藏顶/底栏（信息钮 + 底部分享/标签栏 + 底部计数器 "1/8"），退出全屏恢复。
        // 与"图片放大隐藏"共用同一套判定（refreshChromeVisibility），避免两条显隐路径互不感知。
        isVideoFullscreen = isFullscreen
        if (isFullscreen) {
            // 进入全屏时若信息面板开着，先收起（否则面板浮在全屏视频上，且退出时不还原）
            if (isInfoPanelVisible) hideInfoPanel()
        }
        refreshChromeVisibility()

        if (isFullscreen) {
            // 进入全屏时，设置为横屏
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            // 退出全屏时，恢复为竖屏
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    /**
     * 隐藏系统UI（状态栏和导航栏）
     */
    private fun hideSystemUI() {
        // 统一走 WindowInsetsControllerCompat：R+ 内部转调 insetsController，R 以下转调
        // systemUiVisibility，一套代码覆盖 26~36。
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            // behavior 必须按版本分流：Compat 在 API<30 的 Impl20 里把
            // BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE 映射成 SYSTEM_UI_FLAG_IMMERSIVE_STICKY（粘性），
            // 而原实现在 API<30 用的是 IMMERSIVE（非粘性，轻扫边缘即退出影院）。
            // 低版本沿用 BEHAVIOR_DEFAULT（Impl20 里等价于设 IMMERSIVE(2048) 非粘性标志，与原实现手感一致），
            // 而 BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE 在 Impl20 会落 IMMERSIVE_STICKY(4096) 粘性，
            // 残留后退出影院系统栏唤不出来，故低版本不用它。
            systemBarsBehavior = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            } else {
                WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
            }
        }
    }

    /**
     * 图片查看器的适配器
     */
    inner class PhotoPagerAdapter(
        private val imageUris: List<Uri>,
        private val entryPageIndex: Int
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private var lastPosition = -1

        // 是否已滑离过入场页。初始 false＝允许入场页自动播放；
        // 一旦滑到其它页（onPageSelected 非入场页）置 true，此后任何视频页（含滑回入场页）都不再自动播放。
        private var hasLeftEntryPage = false

        /** 页面切换回调：离开入场页即锁定"不再自动播放" */
        fun onPageSelected(position: Int) {
            if (position != entryPageIndex) hasLeftEntryPage = true
        }

        /**
         * 为某个位置上的视频页建播放器（bind 期与"成为当前页"期共用）。
         *
         * 为什么要有这个方法：ExoPlayer 的 build + prepare 会在主线程上准备渲染器与
         * MediaCodec，几十到上百毫秒。offscreenPageLimit=1 时入场一次就 bind 三页，
         * 原来在 onBindViewHolder 里无条件建 → 邻页的播放器也压在主线程首帧上。
         * 现在邻页只记 pendingUri，等 bind 的 itemView.post（首帧之后的消息循环）再建；
         * 极窄窗口下（post 还没跑就滑到了）由 ensurePlayerForPosition 补建。
         * 自动播放语义仍由 shouldAutoPlay 决定（ADR 0003：仅入场页且从未滑离过才自动播放）。
         */
        private fun ensurePlayer(holder: VideoViewHolder, uri: Uri, position: Int) {
            holder.pendingUri = null
            holder.pendingPosition = RecyclerView.NO_POSITION
            val existing = holder.player
            if (existing != null && holder.boundUri == uri) return // 已有同一媒体的播放器，别重建成"从头开始"
            holder.releasePlayer()
            val player = SimpleExoPlayer.Builder(this@PhotoViewerActivity).build().apply {
                setMediaItem(MediaItem.Builder().setUri(uri).build())
                prepare()
                playWhenReady = shouldAutoPlay(position)
                val key = uri.toString()
                val last = playbackPositions[key] ?: 0L
                if (last > 0L) seekTo(last)
            }
            holder.boundUri = uri
            holder.player = player
            holder.playerView.player = player
        }

        /**
         * 某页刚成为当前页：若它是被延后建播放器的视频页，现在补建。
         * 由 [pauseAllVideosExcept]（onPageSelected 与 SCROLL_STATE_IDLE 两处）调用。
         */
        fun ensurePlayerForPosition(position: Int, holder: VideoViewHolder) {
            val pending = holder.pendingUri ?: return
            if (holder.pendingPosition != position) return
            ensurePlayer(holder, pending, position)
        }

        /** 自动播放判定：仅入场页且从未滑离过时才自动播放（严格一次）。策略在 ViewerPolicy。 */
        fun shouldAutoPlay(position: Int): Boolean =
            com.example.yumoflatimagemanager.feature.viewer.ViewerPolicy
                .shouldAutoPlay(position, entryPageIndex, hasLeftEntryPage)

        private val VIEW_TYPE_PHOTO = 1
        private val VIEW_TYPE_VIDEO = 2
        private val VIEW_TYPE_GIF = 3

        /**
         * MIME 类型缓存。
         *
         * getItemViewType 会先问 isVideo 再问 isGif，两处各打一次 contentResolver.getType()
         * ——这是跨进程 ContentProvider IPC，offscreenPageLimit=1 时入场一次就 3 页齐 bind，
         * 直接压在主线程首帧上。同一页的 mime 只需查一次，且它在一个页面生命周期内不会变。
         *
         * 用哨兵对象缓存"查过但没有 mime"的结果：LruCache 无法区分"没缓存"与"缓存值为 null"，
         * 不这样做，没有 mime 的页（如云端 http 直链）每次都会重查。
         */
        private val mimeTypeCache = LruCache<String, Any>(256)
        private val noMimeType = Any()

        private fun mimeTypeOf(uri: Uri): String? {
            val key = uri.toString()
            val cached = mimeTypeCache.get(key)
            if (cached != null) return if (cached === noMimeType) null else cached as String
            // 必须区分"查到了，确实没有 mime"与"这次查询失败"：
            // getType 会跨进程调 ContentProvider，Binder 抖动、云端 uri 未就绪时都可能抛异常。
            // 前者可以永久缓存（该 uri 的类型在页面生命周期内不会变），
            // 后者只是一次瞬时失败，若也落成 noMimeType 就会被永久缓存成"无 mime"，
            // 该 uri 在 Activity 余下生命周期里永远当图片处理，视频/GIF 判定全部失效。
            // 故失败时不写缓存，下次调用重试。
            val result = runCatching { contentResolver.getType(uri) }
            if (result.isFailure) return null
            val type = result.getOrNull()
            mimeTypeCache.put(key, type ?: noMimeType)
            return type
        }

        private fun isVideo(uri: Uri): Boolean {
            // 云端视频直链末段无扩展名：靠打开前登记的"视频"标记判定
            if (com.example.yumoflatimagemanager.sync.media.CloudViewUriMap.isVideo(uri.toString())) return true
            val type = mimeTypeOf(uri)
            if (type?.startsWith("video") == true) return true
            // file:// 与 http(s)（云端视频直链）→ 走扩展名检测
            if (uri.scheme == "file" || uri.scheme == "http" || uri.scheme == "https") {
                val ext = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase().orEmpty()
                return ext in setOf("mp4", "3gp", "webm", "mkv", "m4v", "mov", "avi")
            }
            return false
        }

        private fun isGif(uri: Uri): Boolean {
            val type = mimeTypeOf(uri)
            if (type == "image/gif") return true
            // file:// URI → 走扩展名检测
            if (uri.scheme == "file") {
                val ext = uri.lastPathSegment?.substringAfterLast('.', "")?.lowercase()
                return ext == "gif"
            }
            return false
        }

        override fun getItemViewType(position: Int): Int {
            val uri = imageUris[position]
            return when {
                isVideo(uri) -> VIEW_TYPE_VIDEO
                isGif(uri) -> VIEW_TYPE_GIF
                else -> VIEW_TYPE_PHOTO
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return when (viewType) {
                VIEW_TYPE_VIDEO -> {
                    val view = layoutInflater.inflate(R.layout.item_video_view, parent, false)
                    VideoViewHolder(view)
                }
                VIEW_TYPE_GIF -> {
                    val view = layoutInflater.inflate(R.layout.item_gif_view, parent, false)
                    GifViewHolder(view)
                }
                else -> {
                    val view = layoutInflater.inflate(R.layout.item_photo_view, parent, false)
                    PhotoViewHolder(view)
                }
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            // 用方法参数 position，不用 holder.adapterPosition：预取/滚动期间后者可能是
            // NO_POSITION(-1)，`imageUris[-1]` 会直接抛 IndexOutOfBoundsException。
            val adapterPosition = position
            val uri = imageUris[adapterPosition]
            when (holder) {
                is PhotoViewHolder -> {
                    if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
                        com.example.yumoflatimagemanager.ui.performance.ChromaProbe.onViewerStage("bind")
                    }
                    holder.bindStartUptimeMs = android.os.SystemClock.uptimeMillis()
                    // 注入翻页目标：EdgeSwipeFrameLayout 在「图已放大且横向顶到边缘」时接管横滑翻页
                    (holder.itemView as? EdgeSwipeFrameLayout)?.pager = viewPager
                    setupPhotoView(holder.photoView)
                    holder.setCurrentUri(uri)
                    loadImageWithDynamicResolution(holder.photoView, uri, holder)
                }
                is VideoViewHolder -> {
                    holder.releasePlayer()
                    // 设置视频容器的可见性
                    holder.setVideoContainerVisible(adapterPosition == viewPager.currentItem)
                    if (adapterPosition == viewPager.currentItem) {
                        ensurePlayer(holder, uri, adapterPosition)
                    } else {
                        // 预绑的邻页：先只记下"到我这页该播什么"，不在 bind 里同步建播放器
                        // （build+prepare 会初始化 MediaCodec，压在首帧主线程上）。
                        // 但也不能一律等到 onPageSelected 才建——那会让滑入瞬间现做 codec 初始化，
                        // 出现可见黑屏（旧版无此问题）。折中：post 到消息队列，等本次布局/首帧
                        // 画完之后再建；真滑过去时 player 已经 prepare 完，首帧即可显示。
                        holder.pendingUri = uri
                        holder.pendingPosition = adapterPosition
                        holder.itemView.post {
                            // holder 可能已被回收复用（甚至换到别的 uri / 别的位置），页面也可能
                            // 已经关掉：这些校验全过才动播放器，否则会给错误页建播放器、
                            // 或在 Activity 销毁后建出一个再也没人释放的播放器。
                            val stillBoundHere = holder.pendingUri == uri &&
                                holder.pendingPosition == adapterPosition &&
                                holder.bindingAdapterPosition == adapterPosition &&
                                !this@PhotoViewerActivity.isFinishing &&
                                !this@PhotoViewerActivity.isDestroyed
                            if (stillBoundHere) {
                                // 也可能 onPageSelected → ensurePlayerForPosition 已经先建好了：
                                // ensurePlayer 对"同一 uri 已有播放器"会早退，不会重建、不丢进度。
                                if (holder.player == null) {
                                    ensurePlayer(holder, uri, adapterPosition)
                                }
                                // 关键：这里必须按**执行时刻**的最新状态重判，不能沿用 bind 时刻
                                // 算好的 shouldAutoPlay —— post 期间用户可能已经滑走，
                                // hasLeftEntryPage 已变 true。非当前页、或已滑离入场页 → 强制暂停
                                // （ADR 0003：仅入场页且未滑离才自动播放）；其余情况交给
                                // onPageSelected 的既有逻辑接管，不在这里抢着 play。
                                if (adapterPosition != viewPager.currentItem ||
                                    !shouldAutoPlay(adapterPosition)
                                ) {
                                    holder.player?.playWhenReady = false
                                }
                            }
                        }
                    }
                    // 移除自定义点击事件，让 ExoPlayer 的默认控制器处理播放/暂停
                    // 确保进度条和控制按钮可以正常工作
                    holder.playerView.setShowFastForwardButton(false)
                    holder.playerView.setShowRewindButton(false)
                    holder.playerView.setShowNextButton(false)
                    holder.playerView.setShowPreviousButton(false)
                    holder.playerView.setControllerShowTimeoutMs(3000) // 3 秒后自动隐藏控制器
                }
                is GifViewHolder -> {
                    holder.setCurrentUri(uri)
                    // GIF自动播放
                    holder.playGif(adapterPosition == viewPager.currentItem)
                }
            }
            lastPosition = adapterPosition
        }

        override fun getItemCount(): Int {
            return imageUris.size
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            when (holder) {
                is PhotoViewHolder -> {
                    // 回收：在途解码作废 + 进度层立刻隐藏（否则复用后会闪一下进度圈）
                    ViewerDecodeQueue.cancel(holder)
                    ViewerProgressOverlay.hideNow(holder.progressView)
                    viewerTokens.remove(holder.photoView)
                    // 该 View 会被复用给另一张图：瓦片状态与位图必须跟着作废
                    tileStates.remove(holder.photoView)
                    tileBitmaps.remove(holder.photoView)
                }
                is VideoViewHolder -> {
                    holder.player?.let { p ->
                        val pos = p.currentPosition
                        val uri = imageUris[holder.bindingAdapterPosition.takeIf { it >= 0 } ?: 0]
                        playbackPositions[uri.toString()] = pos
                    }
                    holder.releasePlayer()
                }
                is GifViewHolder -> {
                    holder.release()
                }
            }
            super.onViewRecycled(holder)
        }

        /**
         * 设置PhotoView的属性，针对高分辨率图片优化缩放倍率
         */
        private fun setupPhotoView(photoView: PhotoView) {
            // 先设置基本的PhotoView功能，避免延迟
            photoView.setZoomable(true)
            photoView.isEnabled = true
            photoView.setZoomTransitionDuration(300)

            // 设置默认缩放倍率，避免用户缩放时回弹 - 参考PictureSelector
            photoView.minimumScale = 1.0f
            photoView.mediumScale = 1.75f // 参考PictureSelector的DEFAULT_MID_SCALE
            photoView.maximumScale = 10.0f

            // 显式固定「到边缘时允许父级（ViewPager2）拦截」的语义。
            // PhotoView 2.0.0 构造里默认即 true，此处写出防止日后升级库改变默认值。
            // 注意：它只覆盖 scale≈1 / 已贴边后重新按下两种子场景；
            // 「稍微放大、图宽超视口但未到边界」(EDGE_NONE) 由 EdgeSwipeFrameLayout 接管。
            photoView.setAllowParentInterceptOnEdge(true)

            // 换页时清掉上一张图的超限区状态
            resetUltraZoomState(photoView)

            // 任何矩阵变化（捏合、双击动画、程序化 setScale）都重新判定像素模式
            val attacher = photoView.getAttacher()
            if (attacher is PhotoViewAttacher) {
                attacher.setOnMatrixChangeListener {
                    evaluatePixelMode(photoView)
                    // 放大到"一源像素铺开成多个屏幕像素"时补可见区域的清晰瓦片。
                    // 内部按"跨块/换层"去重，拖动过程中不会每帧投递。
                    maybeLoadTiles(photoView)
                    // 放大时让位给图片：缩放 > 1.02 视为"用户在看细节"，隐藏顶/底操作栏；
                    // 回到接近 1x（最小化态）再显示。阈值留 2% 余量避免手指微抖导致闪烁。
                    updateChromeVisibilityForZoom(photoView.scale)
                }
            }

            // 延迟设置精确的缩放参数，避免与用户操作冲突
            photoView.post {
                setupPhotoViewScaling(photoView)
            }
        }
        
        private fun setupPhotoViewScaling(photoView: PhotoView) {
            val drawable = photoView.drawable
            val imageWidth = drawable?.intrinsicWidth ?: 0
            val imageHeight = drawable?.intrinsicHeight ?: 0

            if (drawable != null && imageWidth > 0 && imageHeight > 0) {
                applyPixelArtFilter(drawable, minOf(imageWidth, imageHeight))
            }

            // 双击上限：沿用既有口径（按当次解码位图估），保证双击手感与升级前一致
            val doubleTapCeiling = if (imageWidth > 0 && imageHeight > 0) {
                // max/min 恒 >= 1，所以长图只可能是"横长"这一侧
                val aspectRatio = maxOf(imageWidth, imageHeight).toFloat() / minOf(imageWidth, imageHeight).toFloat()
                val isLongImage = aspectRatio > 3.0f
                val displayMetrics = resources.displayMetrics
                calculateOptimalMaxScale(
                    imageWidth, imageHeight,
                    displayMetrics.widthPixels, displayMetrics.heightPixels,
                    isLongImage
                )
            } else {
                10.0f
            }

            // 捏合硬上限：超限顶点（一屏可见像素锚定）与双击上限取大。
            // 源图比锚点还小的时候（典型像素画），顶点会低于双击上限，取大后等同于"没有超限区"。
            val ultraCeiling = sourceMeta[photoView]?.let { meta ->
                computeUltraPinchScale(photoView, meta.width, meta.height)
            } ?: 0f
            val pinchCeiling = maxOf(doubleTapCeiling, ultraCeiling)

            zoomCeilings[photoView] = floatArrayOf(doubleTapCeiling, pinchCeiling)
            photoView.maximumScale = pinchCeiling

            android.util.Log.d(
                "PhotoViewer",
                "Image: ${imageWidth}x${imageHeight}, doubleTapMax: $doubleTapCeiling, pinchMax: $pinchCeiling"
            )

            // 设置双击缩放行为 - 使用简化的逻辑
            val attacher = photoView.getAttacher()
            if (attacher is PhotoViewAttacher) {
                attacher.setOnDoubleTapListener(object : GestureDetector.OnDoubleTapListener {
                    override fun onDoubleTap(e: MotionEvent): Boolean {
                        try {
                            val x = e.x
                            val y = e.y
                            
                            // 3级循环缩放: 1x -> mediumScale -> maxScale -> 1x
                            when {
                                photoView.scale < photoView.mediumScale - 0.01f -> {
                                    // 1级 -> 2级
                                    photoView.setScale(photoView.mediumScale, x, y, true)
                                }
                                photoView.scale <= photoView.mediumScale + 0.01f -> {
                                    // 2级 -> 3级（双击上限）。刻意不用 maximumScale：
                                    // 后者是捏合硬上限，双击若指向它会一步跨进超限放大区（ADR 0016）
                                    photoView.setScale(doubleTapCeilingOf(photoView), x, y, true)
                                }
                                else -> {
                                    // 3级 -> 回到1级
                                    photoView.setScale(1.0f, x, y, true)
                                }
                            }
                        } catch (ex: Exception) {
                            // 异常处理
                            photoView.setScale(1.0f, true)
                        }
                        return true
                    }
                    
                    override fun onDoubleTapEvent(e: MotionEvent): Boolean {
                        return false
                    }
                    
                    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                        // 如果详情页打开，先关闭详情页
                        if (isInfoPanelVisible) {
                            hideInfoPanel()
                        } else {
                            // 否则退出
                            finish()
                        }
                        return true
                    }
                })
            }
        }
        
        /**
         * 检测当前设备是否运行HarmonyOS系统
         * 通过检查系统属性来判断
         */
        private fun isHarmonyOS(): Boolean {
            return try {
                val buildExClass = Class.forName("com.huawei.system.BuildEx")
                val osBrandField = buildExClass.getDeclaredField("OS_BRAND")
                osBrandField.isAccessible = true
                val brand = osBrandField.get(null).toString()
                "harmony".equals(brand, ignoreCase = true)
            } catch (e: Exception) {
                // 没有找到HarmonyOS特有的类，不是HarmonyOS
                false
            }
        }
        
        /**
         * 检测图片是否为长条状
         * 长条状图片定义为宽高比大于2:1或小于1:2的图片
         */
        private fun isLongImage(photoView: PhotoView): Boolean {
            return try {
                val drawable = photoView.drawable
                if (drawable != null) {
                    val width = drawable.intrinsicWidth
                    val height = drawable.intrinsicHeight
                    
                    if (width > 0 && height > 0) {
                        val aspectRatio = width.toFloat() / height.toFloat()
                        // 宽高比大于3:1或小于1:3认为是长条状
                        aspectRatio > 2.0f || aspectRatio < 1.0f / 2.0f
                    } else {
                        false
                    }
                } else {
                    false
                }
            } catch (e: Exception) {
                // 如果检测失败，默认不是长条状
                false
            }
        }
        
        /**
         * 获取长条图片的缩放倍率
         * 根据图片的宽高比动态计算合适的最大缩放倍率
         */
        private fun getLongImageZoomScale(photoView: PhotoView): Float {
            return try {
                val drawable = photoView.drawable
                if (drawable != null) {
                    val width = drawable.intrinsicWidth
                    val height = drawable.intrinsicHeight
                    
                    if (width > 0 && height > 0) {
                        val aspectRatio = width.toFloat() / height.toFloat()
                        
                        // 根据宽高比计算缩放倍率
                        when {
                            aspectRatio > 5.0f || aspectRatio < 1.0f / 5.0f -> {
                                // 极长条图片：允许更大的缩放倍率
                                12.0f
                            }
                            aspectRatio > 3.0f || aspectRatio < 1.0f / 3.0f -> {
                                // 长条图片：较大的缩放倍率
                                8.0f
                            }
                            aspectRatio > 2.0f || aspectRatio < 1.0f / 2.0f -> {
                                // 中等长条图片：适中的缩放倍率
                                6.0f
                            }
                            else -> {
                                // 普通图片：标准缩放倍率
                                3.0f
                            }
                        }
                    } else {
                        3.0f
                    }
                } else {
                    3.0f
                }
            } catch (e: Exception) {
                3.0f
            }
        }
        
        /**
         * 获取长条图片的中间缩放级别
         * 用于双击缩放时的中间状态
         */
        private fun getLongImageMidScale(photoView: PhotoView): Float {
            return try {
                val drawable = photoView.drawable
                if (drawable != null) {
                    val width = drawable.intrinsicWidth
                    val height = drawable.intrinsicHeight
                    
                    if (width > 0 && height > 0) {
                        val aspectRatio = width.toFloat() / height.toFloat()
                        
                        // 根据宽高比计算中间缩放级别
                        when {
                            aspectRatio > 5.0f || aspectRatio < 1.0f / 5.0f -> {
                                // 极长条图片：较大的中间缩放
                                4.0f
                            }
                            aspectRatio > 3.0f || aspectRatio < 1.0f / 3.0f -> {
                                // 长条图片：适中的中间缩放
                                3.0f
                            }
                            aspectRatio > 2.0f || aspectRatio < 1.0f / 2.0f -> {
                                // 中等长条图片：标准中间缩放
                                2.5f
                            }
                            else -> {
                                // 普通图片：标准中间缩放
                                2.0f
                            }
                        }
                    } else {
                        2.0f
                    }
                } else {
                    2.0f
                }
            } catch (e: Exception) {
                2.0f
            }
        }

        /**
         * 加载图片
         */
        private fun loadImage(photoView: PhotoView, uri: Uri) {
            // 使用Coil加载图片
            photoView.load(uri) {
                crossfade(true)
                error(R.drawable.media_placeholder) // 设置错误图片
                placeholder(R.drawable.media_placeholder) // 设置占位图片
            }
        }
        
        /**
         * 高分辨率图片加载方法，支持渐进式加载和内存优化
         */
        private fun loadImageWithDynamicResolution(photoView: PhotoView, uri: Uri, holder: PhotoViewHolder) {
            // 探测一律在后台线程做：改造前它在主线程 openInputStream + decodeStream(inJustDecodeBounds)，
            // 冷启动/首帧时这一步能把掉几毫秒到几十毫秒的主线程时间，直接表现为"点进去白一下"。
            // 顺手把缩略图与 mtime 一起取回来，省一次跨线程往返。
            val metrics = resources.displayMetrics
            val viewWidth = photoView.width.takeIf { it > 0 } ?: metrics.widthPixels
            val viewHeight = photoView.height.takeIf { it > 0 } ?: metrics.heightPixels
            // 首帧占位探测的优先级：**用户正盯着看的那一页**走交互优先通道，
            // ViewPager2 预绑的相邻页走普通通道。原来是三页一起挤 2 线程的普通池，
            // 当前页的缩略图探测排在自己邻页后面，直接吃掉几十毫秒首帧预算。
            // 只改调度优先级，不减少任何探测内容，邻页照样预热（只是稍慢）。
            val isCurrentPage = imageUris.getOrNull(viewPager.currentItem) == uri
            ViewerDecodeQueue.submit(holder.decodeToken, interactive = isCurrentPage, onResult = { probe: ViewerProbe? ->
                if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
                    com.example.yumoflatimagemanager.ui.performance.ChromaProbe.onViewerStage("probe_done")
                }
                if (probe == null) return@submit
                val imageInfo = ImageInfo(probe.width, probe.height, probe.mimeType)

                val hasPlaceholder = probe.placeholder != null
                if (imageInfo.width > 0 && imageInfo.height > 0) {
                    // 超限顶点与深度解码都要用源图尺寸：解码位图尺寸随采样率变，不能当基准
                    sourceMeta[photoView] = SourceMeta(uri, imageInfo.width, imageInfo.height)
                    // 占位精确预演：位图与目标尺寸都已在后台算好，这里只贴上去
                    probe.placeholder?.let { placeholder ->
                        showPlaceholder(photoView, placeholder, probe.placeholderSize)
                        // 占位已上屏 = 用户已经看到内容。进度层到此为止，后续换清晰图是静默的。
                        ViewerProgressOverlay.fadeOut(holder.progressView)
                        if (holder.bindStartUptimeMs > 0L) {
                            com.example.yumoflatimagemanager.ui.performance.PerfCellLog.log {
                                "detail_first_frame_ms=${android.os.SystemClock.uptimeMillis() - holder.bindStartUptimeMs} path=placeholder"
                            }
                        }
                    }
                    setupPhotoViewScaling(photoView)
                }

                val isHighResolution = com.example.yumoflatimagemanager.feature.viewer.ViewerPolicy
                    .isHighResolution(imageInfo.width, imageInfo.height)
                val isUltraHighResolution = com.example.yumoflatimagemanager.feature.viewer.ViewerPolicy
                    .isUltraHighResolution(imageInfo.width, imageInfo.height)

                if (isHighResolution) {
                    // 刚拍完/刚写入：文件可能还没写完，此刻解高清只会读到半张图。
                    // 先让缩略图顶着，等过了写盘窗口再解。推迟量取剩余窗口时间。
                    val delayMs = WritingWindowPolicy.delayBeforeShowMs(
                        System.currentTimeMillis(), probe.modifyTime
                    )
                    if (delayMs > 0L) {
                        android.util.Log.d(
                            "PhotoViewer",
                            "Source written ${System.currentTimeMillis() - probe.modifyTime}ms ago, delay hi-res by ${delayMs}ms"
                        )
                        photoView.postDelayed({
                            if (holder.currentUriForCheck() == uri) {
                                loadHighResolutionImage(
                                    photoView, uri, imageInfo, isUltraHighResolution, holder, hasPlaceholder
                                )
                            }
                        }, delayMs)
                    } else {
                        loadHighResolutionImage(
                            photoView, uri, imageInfo, isUltraHighResolution, holder, hasPlaceholder
                        )
                    }
                } else {
                    // 普通分辨率图片：直接加载
                    loadStandardImage(
                        photoView, uri, holder.progressView, holder.bindStartUptimeMs, hasPlaceholder
                    )
                }
            }) {
                probeBlocking(uri, viewWidth, viewHeight)
            }
        }

        /**
         * 后台探测：读尺寸 + 取系统缩略图 + 读 mtime。全部失败也只返回一个"未知尺寸"的探测结果，
         * 让上层退回改造前的行为（照常加载），不会因为探测失败而白屏。
         */
        private fun probeBlocking(uri: Uri, viewWidth: Int, viewHeight: Int): ViewerProbe {
            var width = 0
            var height = 0
            var mime = "image/jpeg"
            try {
                contentResolver.openInputStream(uri)?.use { stream ->
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeStream(stream, null, options)
                    width = options.outWidth
                    height = options.outHeight
                    mime = options.outMimeType ?: "image/jpeg"
                }
            } catch (e: Exception) {
                android.util.Log.e("PhotoViewer", "Failed to get image info: ${e.message}")
            }

            // 占位框尺寸先算：缩略图要多大取决于适配后的实际占位框，而不是屏幕长边。
            // 原来这里拿 `maxOf(宽,高)` 同时当宽高用（正方形视口），竖屏下横图算出的框会
            // 比真实适配大一半以上，锁给 drawable 的 intrinsic 也跟着偏大 → 真图上屏仍会跳。
            val fitted = if (width > 0 && height > 0) {
                ViewerPlaceholderPolicy.fitSize(width, height, viewWidth, viewHeight)
            } else {
                null
            }

            // 缩略图只用于首帧占位：按适配后短边要，夹 [128, 1024]。尺寸未知时退回按视口短边估。
            val thumbEdge = if (fitted != null) {
                ViewerPlaceholderPolicy.thumbnailEdge(fitted[0], fitted[1])
            } else {
                ViewerPlaceholderPolicy.thumbnailEdge(
                    minOf(viewWidth, viewHeight).coerceAtLeast(ViewerPlaceholderPolicy.MIN_THUMB_EDGE),
                    minOf(viewWidth, viewHeight).coerceAtLeast(ViewerPlaceholderPolicy.MIN_THUMB_EDGE),
                )
            }
            val thumb = try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    contentResolver.loadThumbnail(uri, android.util.Size(thumbEdge, thumbEdge), null)
                } else {
                    null
                }
            } catch (e: Exception) {
                // 云端未下载项、损坏文件等都可能抛；占位没有就算了，不影响后续加载
                null
            }

            // 占位位图在后台一次算完：模糊是纯 CPU 活，搬到主线程会直接吃掉首帧预算
            var placeholder: Bitmap? = null
            var placeholderSize: IntArray? = null
            if (thumb != null && fitted != null) {
                // 判断"要不要糊"必须同量纲比：占位框的**短边**对缩略图的**短边**。
                // 原来拿占位框长边去比缩略图短边，横图会被判成"放大了很多倍"而过度模糊。
                val displayShort = minOf(fitted[0], fitted[1])
                val thumbShort = minOf(thumb.width, thumb.height)
                placeholder = if (BlurPolicy.shouldBlur(thumbShort, displayShort)) {
                    // 模糊失败就用原缩略图：宁可略锐也不要没有占位
                    PlaceholderBlur.blurForPlaceholder(thumb, displayShort) ?: thumb
                } else {
                    thumb
                }
                // 模糊产出的是新位图、模糊失败回退用的是 thumb 本体，两种情况都要能锁尺寸
                if (placeholder !== thumb) thumb.recycle()
                placeholderSize = fitted
            }

            return ViewerProbe(width, height, mime, placeholder, placeholderSize, queryModifyTime(uri))
        }

        /** 源文件 mtime；查不到返回 0（[WritingWindowPolicy] 会把 0 视为"未命中"）。 */
        private fun queryModifyTime(uri: Uri): Long {
            if (uri.scheme != "content") return 0L
            return try {
                contentResolver.query(
                    uri, arrayOf(MediaStore.MediaColumns.DATE_MODIFIED), null, null, null
                )?.use { cursor ->
                    if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) * 1000L else 0L
                } ?: 0L
            } catch (e: Exception) {
                0L
            }
        }

        /**
         * 用系统缩略图铺一张"精确预演"的占位：尺寸按源图等比适配视口并**锁成最终显示尺寸**。
         *
         * 锁尺寸的意义：高清图到位后 intrinsic 不变 → 不触发 requestLayout → PhotoView 不会
         * 二次 update() 清掉缩放；用户也不会看到"先小后大"的跳变。
         * 缩略图明显小于显示尺寸时先缩到约 300px 再糊，否则整幅模糊的计算量会随
         * 显示尺寸线性上涨，反而拖慢首帧。
         */
        private fun showPlaceholder(photoView: PhotoView, bitmap: Bitmap, lockSize: IntArray?) {
            val placeholder = FilterCrossfadeBitmapDrawable(resources, bitmap).apply {
                // 占位：双线性放大（最近邻会让低清图变成马赛克块，观感更像"坏了"）
                forceNearest = false
                lockSize?.let { lockIntrinsicSize(it[0], it[1]) }
            }
            withViewportPreserved(photoView) {
                photoView.setImageDrawable(placeholder)
            }
            if (this@PhotoViewerActivity.chromaRedArmed) {
                // 模糊占位也算"有效内容"：红色背景到此撤掉（色度验收口径：模糊/低清/清晰都算非红）。
                this@PhotoViewerActivity.chromaRedArmed = false
                this@PhotoViewerActivity.findViewById<View>(android.R.id.content)
                    .setBackgroundColor(android.graphics.Color.BLACK)
                com.example.yumoflatimagemanager.ui.performance.ChromaProbe
                    .onViewerFirstContent("placeholder")
            }
        }
        
        /**
         * 加载高分辨率图片
         */
        private fun loadHighResolutionImage(
            photoView: PhotoView,
            uri: Uri,
            imageInfo: ImageInfo,
            isUltraHigh: Boolean,
            holder: PhotoViewHolder,
            hasPlaceholder: Boolean = false,
        ) {
            // 检查内存使用情况，决定加载策略
            val memoryUsage = getMemoryUsage()
            val shouldLoadHighRes = memoryUsage < 0.8f // 内存使用率低于80%时才加载高分辨率

            // 先加载低分辨率预览图
            photoView.load(uri) {
                // 不设 placeholder：此刻屏幕上已经是我们贴好的模糊占位，
                // 若让 Coil 再塞一张灰色占位图，等于把刚铺好的内容擦掉重来一次，白闪。
                // crossfade 也关掉——换图统一走 FilterCrossfadeBitmapDrawable 自带的淡入，
                // 否则 Coil 的 setImageDrawable 会连带清掉 PhotoView 的缩放矩阵。
                crossfade(false)
                error(R.drawable.media_placeholder)
                // 已经有占位时不再设占位图：Coil 会在请求开始时把占位贴上去，
                // 那会把刚铺好的模糊占位擦掉重来一次（白闪）。
                if (!hasPlaceholder) {
                    placeholder(R.drawable.media_placeholder)
                }
                // 根据内存情况调整初始分辨率
                val initialSize = com.example.yumoflatimagemanager.feature.viewer.ViewerPolicy
                    .initialDecodeSize(memoryUsage)
                size(initialSize, initialSize)
                // 使用内存优化配置
                memoryCachePolicy(coil.request.CachePolicy.ENABLED)
                diskCachePolicy(coil.request.CachePolicy.ENABLED)
                // 根据内存情况调整图片质量
                val quality = when {
                    memoryUsage > 0.9f -> 0.6f
                    memoryUsage > 0.8f -> 0.7f
                    isUltraHigh -> 0.8f
                    else -> 0.9f
                }
                // 注意：Coil的quality方法可能需要不同的调用方式
                // 这里暂时注释掉，使用默认质量
                // this.quality(quality)
                
                listener(
                    onSuccess = { _, _ ->
                        val d = photoView.drawable
                        if (d != null && d.intrinsicWidth > 0 && d.intrinsicHeight > 0) {
                            applyPixelArtFilter(d, minOf(d.intrinsicWidth, d.intrinsicHeight))
                        }
                        // 预览图已上屏 = 用户已经看到内容，进度层即刻淡出；后续高清替换是静默的。
                        com.example.yumoflatimagemanager.feature.viewer.ViewerProgressOverlay
                            .fadeOut(holder.progressView)
                        if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
                            com.example.yumoflatimagemanager.ui.performance.ChromaProbe
                                .onViewerSharp("preview")
                        }
                        if (holder.bindStartUptimeMs > 0L) {
                            com.example.yumoflatimagemanager.ui.performance.PerfCellLog.log {
                                "detail_first_frame_ms=${android.os.SystemClock.uptimeMillis() - holder.bindStartUptimeMs} path=preview"
                            }
                        }
                        photoView.postDelayed({
                            setupPhotoViewScaling(photoView)
                        }, 100)

                    },
                    onError = { _, _ ->
                        android.util.Log.e("PhotoViewer", "Failed to load preview image: $uri")
                    }
                )
            }

            if (shouldLoadHighRes) {
                // 与上面的预览解码并行开跑：整幅高清解码是本方法里最长的任务，它的结果
                // 不依赖 Coil 预览是否已落地（只用到 photoView / uri / imageInfo / holder），
                // 挂在预览的 onSuccess 里只会白等一整个预览解码时长。
                // 内存判定 shouldLoadHighRes 仍在发起前算好，落地仍走 swapBitmapKeepViewport + 交叉淡入。
                loadHighResolutionVersion(photoView, uri, imageInfo, holder)
            } else {
                android.util.Log.d("PhotoViewer", "Skipping high resolution load due to memory constraints")
            }
        }
        
        /**
         * 获取当前内存使用情况
         */
        private fun getMemoryUsage(): Float {
            val runtime = Runtime.getRuntime()
            val maxMemory = runtime.maxMemory()
            val usedMemory = runtime.totalMemory() - runtime.freeMemory()
            return usedMemory.toFloat() / maxMemory.toFloat()
        }
        
        /**
         * 异步加载高分辨率版本
         */
        private fun loadHighResolutionVersion(photoView: PhotoView, uri: Uri, imageInfo: ImageInfo, holder: PhotoViewHolder) {
            // 记录高分辨率加载开始时间
            holder.highResLoadStartTime = System.currentTimeMillis()

            // 走统一的解码队列（可取消 + 并发上限 2 + OOM 兜底）。翻页离开后结果自动丢弃。
            // interactive 与上面的首帧探测保持一致：当前页的高清整幅解码走交互优先通道，
            // 不要排在预绑邻页的探测后面（原来这里漏传，落 2 线程普通池）。
            val isCurrentPage = imageUris.getOrNull(viewPager.currentItem) == uri
            val startTime = System.currentTimeMillis()
            ViewerDecodeQueue.submit(holder.decodeToken, interactive = isCurrentPage, onResult = { highResBitmap: Bitmap? ->
                if (photoView.isAttachedToWindowCompat()) {
                    // 换图会让 PhotoView 把缩放重置为 1.0，这里按"画面中心对应的图片坐标"
                    // 复位倍率与平移，避免正在看的像素跳走（ADR 0016）
                    swapBitmapKeepViewport(photoView, highResBitmap)
                    if (highResBitmap != null) {
                        // 清晰图已上屏，进度层 200ms 淡出
                        ViewerProgressOverlay.fadeOut(holder.progressView)
                        if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
                            com.example.yumoflatimagemanager.ui.performance.ChromaProbe
                                .onViewerSharp("highres")
                        }
                    }
                    val loadTime = System.currentTimeMillis() - startTime
                    val memoryUsage = getMemoryUsage()
                    android.util.Log.d("PhotoViewer",
                        "High resolution image loaded successfully in ${loadTime}ms, " +
                        "Memory usage: ${(memoryUsage * 100).toInt()}%, " +
                        "Image size: ${imageInfo.width}x${imageInfo.height}"
                    )
                }
            }) {
                loadHighResolutionBitmap(uri, imageInfo)
            }
        }
        
        /**
         * 加载高分辨率位图 - 优化版本，提供更高质量
         */
        private fun loadHighResolutionBitmap(uri: Uri, imageInfo: ImageInfo): Bitmap? {
            return try {
                val inputStream = contentResolver.openInputStream(uri)
                val options = BitmapFactory.Options().apply {
                    // 检测是否为长条图片
                    val aspectRatio = maxOf(imageInfo.width, imageInfo.height).toFloat() / minOf(imageInfo.width, imageInfo.height).toFloat()
                    val isLongImage = aspectRatio > 3.0f || aspectRatio < 1.0f / 3.0f

                    // 目标长边由纯策略给出（ViewerLevelPolicy，数值等价原实现）
                    val maxDimension = maxOf(imageInfo.width, imageInfo.height)
                    val targetSize = ViewerLevelPolicy.baseDecodeEdge(imageInfo.width, imageInfo.height)

                    // 采样率 = max(按画质档算出的目标采样, 按内存预算算出的安全采样)。
                    // 安全下限来自 LargeImageGate（大文件硬门槛）：宁可少解一点，
                    // 也不能因为一张超大图被系统 OOM 杀掉。普通照片两者相同，不会降质。
                    val qualitySample = calculateOptimalSampleSize(imageInfo.width, imageInfo.height, targetSize)
                    val safeSample = LargeImageGate.sampleSizeFor(
                        LargeImageGate.Size(imageInfo.width, imageInfo.height)
                    )
                    inSampleSize = maxOf(qualitySample, safeSample)
                    inJustDecodeBounds = false
                    
                    // 根据图片类型选择配置 - 优先使用高质量
                    inPreferredConfig = when {
                        isLongImage && maxDimension > 12288 -> Bitmap.Config.RGB_565 // 超长条图片使用内存优化
                        isLongImage -> Bitmap.Config.ARGB_8888 // 长条图片使用高质量
                        else -> Bitmap.Config.ARGB_8888 // 普通图片使用最高质量
                    }
                    
                    inDither = true
                    inScaled = !isPixelArt(minOf(imageInfo.width, imageInfo.height))
                }
                
                // ?.use{} 保证异常路径（HEIF 不支持的参数、解码中途 IOException 等）也会关流，
                // 快速翻页时不会攒下未关闭的文件句柄。
                val bitmap = inputStream?.use { BitmapFactory.decodeStream(it, null, options) }
                
                // 记录加载信息
                if (bitmap != null) {
                    val aspectRatio = maxOf(imageInfo.width, imageInfo.height).toFloat() / minOf(imageInfo.width, imageInfo.height).toFloat()
                    android.util.Log.d("PhotoViewer", 
                        "High-res bitmap loaded: ${bitmap.width}x${bitmap.height}, " +
                        "Original: ${imageInfo.width}x${imageInfo.height}, " +
                        "AspectRatio: $aspectRatio, " +
                        "Config: ${bitmap.config}"
                    )
                }
                
                bitmap
            } catch (e: Exception) {
                android.util.Log.e("PhotoViewer", "Error loading high resolution bitmap: ${e.message}")
                null
            }
        }
        
        /**
         * 计算最优采样率
         */
        private fun calculateOptimalSampleSize(width: Int, height: Int, targetSize: Int): Int {
            // 如果targetSize为0，表示使用原始分辨率
            if (targetSize <= 0) return 1
            
            var sampleSize = 1
            val maxDimension = maxOf(width, height)
            
            while (maxDimension / sampleSize > targetSize) {
                sampleSize *= 2
            }
            
            return sampleSize
        }
        
        /**
         * 计算最优最大缩放倍率 - 直接使用设置的最大值
         */
        private fun calculateOptimalMaxScale(imageWidth: Int, imageHeight: Int, screenWidth: Int, screenHeight: Int, isLongImage: Boolean): Float {
            val maxImageDimension = maxOf(imageWidth, imageHeight)
            
            return when {
                maxImageDimension >= 7680 -> {
                    if (isLongImage) 20.0f else 16.0f
                }
                maxImageDimension >= 3840 -> {
                    if (isLongImage) 15.0f else 12.0f
                }
                maxImageDimension >= 2048 -> {
                    if (isLongImage) 12.0f else 10.0f
                }
                maxImageDimension >= 1920 -> {
                    if (isLongImage) 10.0f else 8.0f
                }
                maxImageDimension >= 1280 -> {
                    if (isLongImage) 8.0f else 6.0f
                }
                else -> {
                    if (isLongImage) 6.0f else 5.0f
                }
            }
        }
        
        /**
         * 加载标准分辨率图片
         */
        private fun loadStandardImage(
            photoView: PhotoView,
            uri: Uri,
            progressView: View? = null,
            bindStartUptimeMs: Long = 0L,
            hasPlaceholder: Boolean = false,
        ) {
                    photoView.load(uri) {
                        // 占位已上屏时关掉 Coil 的交叉淡入与占位图，避免把它擦掉重贴（白闪）
                        crossfade(!hasPlaceholder)
                        error(R.drawable.media_placeholder)
                        if (!hasPlaceholder) {
                            placeholder(R.drawable.media_placeholder)
                        }
                listener(
                    onSuccess = { _, _ ->
                        // 关键：把 Coil 的 drawable 换成自绘的 FilterCrossfadeBitmapDrawable。
                        // 不换的话 photoView.drawable 是 Coil 自己的类型，`maybeLoadTiles` 第一行
                        // 的类型判断会把这类图挡在区域解码门外——于是"2048 宽的标准图放大到 4 倍"
                        // 这种最需要瓦片的场景，反而永远拿不到瓦片。
                        val bitmap = (photoView.drawable as? android.graphics.drawable.BitmapDrawable)
                            ?.bitmap
                        if (bitmap != null && !bitmap.isRecycled) {
                            setPhotoViewBitmap(photoView, bitmap)
                        } else {
                            val d = photoView.drawable
                            if (d != null && d.intrinsicWidth > 0 && d.intrinsicHeight > 0) {
                                applyPixelArtFilter(d, minOf(d.intrinsicWidth, d.intrinsicHeight))
                            }
                        }
                        // 标准图一条路到底：上屏即完成，进度层淡出
                        com.example.yumoflatimagemanager.feature.viewer.ViewerProgressOverlay
                            .fadeOut(progressView)
                        if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
                            com.example.yumoflatimagemanager.ui.performance.ChromaProbe
                                .onViewerSharp("standard")
                        }
                        if (bindStartUptimeMs > 0L) {
                            com.example.yumoflatimagemanager.ui.performance.PerfCellLog.log {
                                "detail_first_frame_ms=${android.os.SystemClock.uptimeMillis() - bindStartUptimeMs} path=standard"
                            }
                        }
                        photoView.postDelayed({
                            setupPhotoViewScaling(photoView)
                        }, 100)
                    },
                    onError = { _, _ ->
                        android.util.Log.e("PhotoViewer", "Failed to load standard image: $uri")
                    }
                )
            }
        }
        

        /**
         * 重置上一个页面的缩放状态
         */
        fun resetPreviousPhotoViewZoom() {
            val recyclerView = viewPager.getChildAt(0) as? RecyclerView
            recyclerView?.let {
                val previousHolder = it.findViewHolderForAdapterPosition(lastPosition)
                if (previousHolder is PhotoViewHolder && previousHolder.adapterPosition != viewPager.currentItem) {
                    previousHolder.photoView.scale = 1.0f // 恢复默认缩放
                }
            }
        }

        /**
         * 图片ViewHolder
         */
        inner class PhotoViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            val photoView: PhotoView = itemView.findViewById(R.id.photo_view)
            /** 内联加载态（进度层）。 */
            val progressView: View? = itemView.findViewById(R.id.viewer_progress)
            /**
             * 本 holder 的解码令牌。**每次绑定新 uri 都换新令牌**，旧令牌随即失效：
             * 翻页/复用后上一张的所有在途解码自动作废，不会解完再刷到这张图上。
             */
            var decodeToken: com.example.yumoflatimagemanager.feature.viewer.ViewerDecodeQueue.Token =
                com.example.yumoflatimagemanager.feature.viewer.ViewerDecodeQueue.newToken(this)
                private set
            private var currentUri: Uri? = null

            /** 当前绑定的 uri；被复用成另一张图后返回 null，供延迟任务校验"这张图还是不是我"。 */
            fun currentUriForCheck(): Uri? = currentUri
            private var lastLoadedScale = 0f
            internal var userHasZoomed = false
            internal var highResLoadStartTime = 0L
            /** bind 开始时刻：用于量「进入详情页 → 首图上屏」到底多久。 */
            internal var bindStartUptimeMs = 0L
            
            init {
                // 确保PhotoView的基本功能正常
                photoView.setZoomable(true)
                photoView.isEnabled = true
                // 设置缩放监听器，实现动态分辨率切换
                setupZoomListener()
                // 这里刻意**不再**挂"进入 N 秒后自动解超清"的定时器。
                // 原先它有两个问题：① 按 holder 构造时刻计时，而 holder 会被复用，
                // 于是早建的 holder 为后来绑上的图过早触发、晚绑的图永远等不到；
                // ② 它在整幅高清（3072 档）之后再解一遍更大的全图，一次进入至少两次全幅解码，
                // 而适配缩放下 3072 档已远超屏幕像素，多解那一遍对观感没有增益。
                // 现在超清只在真正需要时按需触发：缩放接近过渡带时由 requestDeepDecode 补，
                // 它带"已够清晰就不重复解""在途去重""大图硬门槛"三道闸。
            }
            
            /** 画布换成高清图的真实尺寸后，双击/捏合上限要按新尺寸重算。 */
            fun refreshScalingForNewCanvas() {
                setupPhotoViewScaling(photoView)
            }

            /**
             * 设置缩放监听器 - 记录用户是否主动缩放过
             */
            private fun setupZoomListener() {
                val attacher = photoView.getAttacher()
                if (attacher is PhotoViewAttacher) {
                    attacher.setOnScaleChangeListener { scaleFactor, focusX, focusY ->
                        lastLoadedScale = scaleFactor
                        // 画布过渡和手势抢同一帧会顿一下：手指一动就收尾，画面直接停在新画布上
                        cancelCanvasSwap(photoView)
                        // 标记用户已经手动缩放（缩放过就不再自动升级整幅，
                        // 改由 requestDeepDecode 按"需要多清晰"决定，避免与用户意图打架）
                        userHasZoomed = true
                        // 放大/还原会改变「边缘翻页是否生效」→ 同步系统返回手势排除区：
                        // 放大且横向可平移时排除左右窄边（边缘横滑=翻页而非返回），
                        // 还原成 scale≈1 时清空排除区，恢复系统默认「边缘侧滑=返回」。
                        (itemView as? EdgeSwipeFrameLayout)?.refreshSystemGestureExclusion()
                    }
                }
            }


            /**
             * 长条图片实时分辨率切换
             */
            private fun loadLongImageWithRealTimeResolution(currentScale: Float) {
                currentUri?.let { uri ->
                    val drawable = photoView.drawable
                    if (drawable != null) {
                        val width = drawable.intrinsicWidth
                        val height = drawable.intrinsicHeight
                        if (width > 0 && height > 0) {
                            val aspectRatio = width.toFloat() / height.toFloat()
                            
                            // 根据当前缩放级别实时加载对应分辨率的图片
                            SimplifiedImageLoaderHelper.loadLongImageWithRealTimeResolution(
                                this@PhotoViewerActivity,
                                uri,
                                aspectRatio,
                                currentScale,
                                onSuccess = { bitmap ->
                                    // 平滑切换图片，保持缩放状态
                                    val currentScaleX = photoView.scaleX
                                    val currentScaleY = photoView.scaleY
                                    val currentTranslationX = photoView.translationX
                                    val currentTranslationY = photoView.translationY
                                    
                                    setPhotoViewBitmap(photoView, bitmap)
                                    
                                    // 恢复缩放和平移状态
                                    photoView.scaleX = currentScaleX
                                    photoView.scaleY = currentScaleY
                                    photoView.translationX = currentTranslationX
                                    photoView.translationY = currentTranslationY
                                },
                                onError = { error ->
                                    android.util.Log.e("PhotoViewer", "Failed to load long image with real-time resolution: $error")
                                }
                            )
                        }
                    }
                }
            }
            
            /**
             * 加载高分辨率图片
             */
            private fun loadHighResolutionImage(uri: Uri) {
                SimplifiedImageLoaderHelper.loadImageWithDynamicResolution(
                    this@PhotoViewerActivity,
                    uri,
                    photoView.scale,
                    onSuccess = { bitmap ->
                        // 在主线程更新图片
                        setPhotoViewBitmap(photoView, bitmap)
                    },
                    onError = { error ->
                        // 如果加载失败，保持当前图片不变
                        android.util.Log.e("PhotoViewer", "Failed to load high resolution image: $error")
                    }
                )
            }
            
            /**
             * 设置当前URI
             */
            fun setCurrentUri(uri: Uri) {
                // 换图 = 上一张的所有在途解码立即作废（翻页/复用最关键的一步）
                // 画布过渡属于上一张图：换图立刻收掉，否则新的一张会被上一张的过渡拽着走
                cancelCanvasSwap(photoView)
                decodeToken = com.example.yumoflatimagemanager.feature.viewer.ViewerDecodeQueue
                    .newToken(this)
                // 深解码按 PhotoView 找令牌，这里同步登记
                viewerTokens[photoView] = decodeToken
                currentUri = uri
                lastLoadedScale = 0f // 重置缩放级别记录
                userHasZoomed = false // 重置用户缩放标记
                // 复用 View 上可能还挂着上一张图：立刻换成中性占位，避免翻页时闪一下别人的照片。
                // 真正的占位（系统缩略图 + 模糊）由后台探测返回后再贴，两者不会冲突。
                photoView.setImageDrawable(
                    // 走 AppCompatResources：能正确处理主题属性化 drawable，context.getDrawable 在部分 ROM 上解析不稳
                    androidx.appcompat.content.res.AppCompatResources.getDrawable(
                        itemView.context, R.drawable.media_placeholder
                    )
                )
                // 新图开始加载：进度层立刻出现（淡出由图片上屏时触发）
                com.example.yumoflatimagemanager.feature.viewer.ViewerProgressOverlay.show(progressView)
            }
        }

        // 当前全屏的视频 ViewHolder（用于状态管理）
        private var currentFullscreenVideoHolder: VideoViewHolder? = null

        inner class VideoViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            val playerView: PlayerView = itemView.findViewById(R.id.player_view)
            val videoContainer: FrameLayout = itemView.findViewById(R.id.video_container)
            val fullscreenButton: ImageButton = itemView.findViewById(R.id.fullscreen_button)
            var player: SimpleExoPlayer? = null

            /**
             * 播放器延后创建用：预绑（非当前页）时只记下"该页要播什么"，由 bind 里
             * itemView.post 在首帧之后建；成为当前页时若 post 尚未执行，
             * PhotoPagerAdapter.ensurePlayerForPosition 会立刻补建（兜底，避免黑屏）。
             * 免得 offscreenPageLimit=1 时邻页的 ExoPlayer build+prepare 压在首帧主线程上。
             */
            var pendingUri: Uri? = null
            var pendingPosition: Int = RecyclerView.NO_POSITION

            /** 当前 player 绑的是哪个 uri，避免同一页重复 bind 时把播放进度重建回起点 */
            var boundUri: Uri? = null

            private var _isFullscreen = false

            // === 滑动手势状态 ===
            private val cancelIndicator: View = itemView.findViewById(R.id.cancel_indicator)
            private var seekStartX = 0f
            private var seekStartY = 0f
            private var seekStartPositionMs = 0L
            private var isSeeking = false
            private var isInCancelZone = false
            private val touchSlop = ViewConfiguration.get(this@PhotoViewerActivity).scaledTouchSlop
            // 左上角取消区域阈值（dp）
            private val cancelThresholdPx by lazy {
                (100f * itemView.resources.displayMetrics.density).toInt()
            }

            // === 音量手势状态（视频全屏，右侧 1/3 垂直滑动） ===
            private var isVolumeAdjusting = false
            private var volumeStartY = 0f
            private var volumeStartVolume = 0
            private val audioManager by lazy {
                itemView.context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            }
            private val volumeIndicator: View = itemView.findViewById(R.id.volume_indicator)
            private val volumePercentText: TextView = itemView.findViewById(R.id.volume_percent_text)
            private val volumeTrack: View = itemView.findViewById(R.id.volume_track)
            private val volumeFill: View = itemView.findViewById(R.id.volume_fill)

            // 双击手势检测器
            private val gestureDetector: GestureDetector by lazy {
                GestureDetector(this@PhotoViewerActivity, object : SimpleOnGestureListener() {
                    override fun onDoubleTap(e: MotionEvent): Boolean {
                        toggleFullscreen()
                        return true
                    }
                })
            }

            init {
                // 按钮点击事件
                fullscreenButton.setOnClickListener {
                    toggleFullscreen()
                }

                // 触摸处理：双击 + 全屏手势（水平 seek / 右侧垂直音量）
                playerView.setOnTouchListener { _, event ->
                    gestureDetector.onTouchEvent(event)

                    if (!_isFullscreen) return@setOnTouchListener false

                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            seekStartX = event.x
                            seekStartY = event.y
                            seekStartPositionMs = player?.currentPosition ?: 0L
                            isSeeking = false
                            isVolumeAdjusting = false
                            // 全屏时阻止父容器（ViewPager2）拦截触摸，防止滑动切图干扰
                            playerView.parent?.requestDisallowInterceptTouchEvent(true)
                            return@setOnTouchListener false
                        }
                        MotionEvent.ACTION_MOVE -> {
                            if (!isSeeking && !isVolumeAdjusting) {
                                val dx = abs(event.x - seekStartX)
                                val dy = abs(event.y - seekStartY)
                                // 右侧 1/3 屏 + 垂直位移主导 → 音量手势
                                val isRightZone = seekStartX > itemView.width * 2f / 3f
                                if (isRightZone && dy > touchSlop && dy > dx * 1.5f) {
                                    isVolumeAdjusting = true
                                    volumeStartY = seekStartY
                                    volumeStartVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                                    showVolumeIndicator()
                                    return@setOnTouchListener true
                                }
                                // 水平位移主导 → seek 手势（跟手跳转，不再弹独立浮层进度条，改为驱动底部控制器进度条）
                                if (dx > touchSlop && dx > dy * 1.5f) {
                                    isSeeking = true
                                    playerView.showController()
                                    return@setOnTouchListener true
                                }
                                return@setOnTouchListener false
                            }
                            if (isVolumeAdjusting) {
                                updateVolume(event.y)
                                return@setOnTouchListener true
                            }
                            if (isSeeking) {
                                updateSeekLive(event.x, event.y)
                                return@setOnTouchListener true
                            }
                            return@setOnTouchListener false
                        }
                        MotionEvent.ACTION_UP -> {
                            if (isVolumeAdjusting) {
                                hideVolumeIndicator()
                                isVolumeAdjusting = false
                                return@setOnTouchListener true
                            }
                            if (isSeeking) {
                                // 取消区松手 → 回跳本次拖动起始位置（撤销本次调整），否则保持已跟手跳转的位置
                                if (isInCancelZone) {
                                    seekToStartPosition()
                                }
                                hideCancelIndicator()
                                isSeeking = false
                                isInCancelZone = false
                                return@setOnTouchListener true
                            }
                            return@setOnTouchListener false
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            if (isVolumeAdjusting) {
                                hideVolumeIndicator()
                                isVolumeAdjusting = false
                                return@setOnTouchListener true
                            }
                            if (isSeeking) {
                                hideCancelIndicator()
                                isSeeking = false
                                isInCancelZone = false
                                return@setOnTouchListener true
                            }
                            return@setOnTouchListener false
                        }
                    }
                    false
                }
            }

            // ==================== 音量手势控制 ====================

            private fun showVolumeIndicator() {
                volumeIndicator.visibility = View.VISIBLE
            }

            private fun hideVolumeIndicator() {
                volumeIndicator.visibility = View.GONE
            }

            /**
             * 垂直滑动调音量：上滑增大、下滑减小，跟手实时生效
             */
            private fun updateVolume(currentY: Float) {
                val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                val screenHeight = itemView.height.toFloat().coerceAtLeast(1f)
                val deltaFraction = (volumeStartY - currentY) / screenHeight
                val target = (volumeStartVolume + deltaFraction * maxVol).toInt().coerceIn(0, maxVol)
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)

                volumePercentText.text = "${target * 100 / maxVol}%"
                // 量筒式竖直填充：高度按音量比例从底部向上
                val trackHeight = volumeTrack.height.coerceAtLeast(1)
                volumeFill.layoutParams = volumeFill.layoutParams.apply {
                    height = trackHeight * target / maxVol
                }
                volumeFill.requestLayout()
            }

            // ==================== Seek 跟手控制 ====================

            /**
             * 更新 seek：跟手实时跳转 + 左上角取消区检测
             * 不再弹独立的迷你进度条浮层——直接驱动 player seekTo，ExoPlayer 底部控制器进度条随即实时变化
             */
            private fun updateSeekLive(currentX: Float, currentY: Float) {
                val p = player ?: return
                val duration = p.duration
                if (duration <= 0L) return

                val screenWidth = itemView.width.toFloat().coerceAtLeast(1f)
                val deltaX = currentX - seekStartX
                // 偏移量 ÷ 屏幕宽 × 总时长 = 跳转偏移（线性映射）
                val seekDelta = ((deltaX / screenWidth) * duration).toLong()
                val targetPos = (seekStartPositionMs + seekDelta).coerceIn(0L, duration)
                p.seekTo(targetPos)

                // 检测是否进入左上角取消区域
                val inCancel = currentX < cancelThresholdPx && currentY < cancelThresholdPx
                if (inCancel && !isInCancelZone) {
                    isInCancelZone = true
                    showCancelIndicator()
                } else if (!inCancel && isInCancelZone) {
                    isInCancelZone = false
                    hideCancelIndicator()
                }
            }

            /** 取消区松手：回跳本次拖动起始位置 */
            private fun seekToStartPosition() {
                player?.seekTo(seekStartPositionMs)
            }

            // ==================== 手势指示器控制 ====================

            /**
             * 显示取消指示器
             */
            private fun showCancelIndicator() {
                cancelIndicator.visibility = View.VISIBLE
            }

            /**
             * 隐藏取消指示器
             */
            private fun hideCancelIndicator() {
                cancelIndicator.visibility = View.GONE
            }

            /**
             * 设置视频容器的可见性
             */
            fun setVideoContainerVisible(visible: Boolean) {
                videoContainer.visibility = if (visible) View.VISIBLE else View.INVISIBLE
            }

            /**
             * 切换全屏状态（按钮+手势双入口）
             */
            private fun toggleFullscreen() {
                _isFullscreen = !_isFullscreen
                applyFullscreen()
            }

            /**
             * 应用全屏状态
             */
            private fun applyFullscreen() {
                val activity = this@PhotoViewerActivity
                val window = activity.window

                if (_isFullscreen) {
                    currentFullscreenVideoHolder = this
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                        @Suppress("DEPRECATION")
                        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                    }
                    hideSystemUI()
                    fullscreenButton.setImageResource(R.drawable.ic_fullscreen_exit)
                    activity.onFullscreenChanged(true)
                } else {
                    currentFullscreenVideoHolder = null
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                        @Suppress("DEPRECATION")
                        window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                    }
                    showSystemUI()
                    fullscreenButton.setImageResource(R.drawable.ic_fullscreen_enter)
                    activity.onFullscreenChanged(false)
                }
            }

            fun exitFullscreenSilent() {
                if (_isFullscreen) {
                    _isFullscreen = false
                    currentFullscreenVideoHolder = null
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                        @Suppress("DEPRECATION")
                        this@PhotoViewerActivity.window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                    }
                    fullscreenButton.setImageResource(R.drawable.ic_fullscreen_enter)
                    // 页面切换强制退出全屏时同步恢复计数器显示
                    this@PhotoViewerActivity.onFullscreenChanged(false)
                }
            }

            fun releasePlayer() {
                // 播放器没了，"等成为当前页再建"的记录也必须一起作废：
                // 否则这个 holder 被复用给别的页时，onPageSelected 会拿旧的 uri 建播放器。
                pendingUri = null
                pendingPosition = RecyclerView.NO_POSITION
                boundUri = null
                if (_isFullscreen) {
                    _isFullscreen = false
                    currentFullscreenVideoHolder = null
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                        @Suppress("DEPRECATION")
                        this@PhotoViewerActivity.window.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
                    }
                    // 全屏中释放（滑动回收/销毁）时同步恢复计数器显示
                    this@PhotoViewerActivity.onFullscreenChanged(false)
                }
                playerView.player = null
                player?.release()
                player = null
            }
        }
    }

    /**
     * 隐藏系统UI（沉浸式影院模式）
     */
    private fun showSystemUI() {
        // 同 hideSystemUI：一套 compat 调用即覆盖全版本（R+ 转 insetsController，R 以下转 systemUiVisibility）。
        WindowCompat.getInsetsController(window, window.decorView)
            .show(WindowInsetsCompat.Type.systemBars())
    }

    // ==== 仅 debug 包：缩放替身按钮 ====
    // 模拟器上 adb 只有单点触控，做不出双指捏合，所以给一个走 setScale 的替代入口。
    // 走的是与捏合相同的矩阵通道，像素模式的判定/滞回/交叉淡入都会照常触发。
    private var debugZoomLabel: TextView? = null

    private fun setupDebugZoomControls() {
        if (!BuildConfig.DEBUG) return
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(DEBUG_PANEL_SCRIM)
            setPadding(dp(6), dp(6), dp(6), dp(6))
        }

        val label = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 11f
            gravity = Gravity.CENTER
            text = "—"
        }
        debugZoomLabel = label

        val buttonIn = TextView(this).apply {
            text = "＋"
            setTextColor(Color.WHITE)
            textSize = 22f
            gravity = Gravity.CENTER
            setBackgroundColor(DEBUG_BUTTON_SCRIM)
            setOnClickListener { debugZoomBy(DEBUG_ZOOM_STEP) }
        }
        val buttonOut = TextView(this).apply {
            text = "－"
            setTextColor(Color.WHITE)
            textSize = 22f
            gravity = Gravity.CENTER
            setBackgroundColor(DEBUG_BUTTON_SCRIM)
            setOnClickListener { debugZoomBy(1f / DEBUG_ZOOM_STEP) }
        }

        panel.addView(label, LinearLayout.LayoutParams(dp(64), LinearLayout.LayoutParams.WRAP_CONTENT))
        panel.addView(buttonIn, LinearLayout.LayoutParams(dp(56), dp(56)).apply { topMargin = dp(6) })
        panel.addView(buttonOut, LinearLayout.LayoutParams(dp(56), dp(56)).apply { topMargin = dp(6) })

        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.END or Gravity.CENTER_VERTICAL
        ).apply { marginEnd = dp(12) }
        findViewById<ViewGroup>(android.R.id.content)?.addView(panel, params)
        updateDebugZoomLabel()
    }

    private fun debugZoomBy(factor: Float) {
        val photoView = currentPhotoView() ?: return
        val target = (photoView.scale * factor)
            .coerceIn(photoView.minimumScale, photoView.maximumScale)
        if (abs(target - photoView.scale) < 0.001f) return
        try {
            photoView.setScale(target, photoView.width / 2f, photoView.height / 2f, true)
        } catch (e: Exception) {
            android.util.Log.w("PhotoViewer", "debugZoomBy failed: ${e.message}")
        }
        updateDebugZoomLabel()
    }

    private fun currentPhotoView(): PhotoView? {
        // 控件面板在 onCreate 里就建好了，此时 viewPager 还没绑定
        if (!::viewPager.isInitialized) return null
        val recyclerView = viewPager.getChildAt(0) as? RecyclerView ?: return null
        val holder = recyclerView.findViewHolderForAdapterPosition(viewPager.currentItem) ?: return null
        // 视频/整页 GIF 的 itemView 里没有 photo_view，findViewById 自然返回 null
        return holder.itemView.findViewById(R.id.photo_view)
    }

    private fun updateDebugZoomLabel() {
        val label = debugZoomLabel ?: return
        val photoView = currentPhotoView()
        if (photoView == null) {
            label.text = "—"
            return
        }
        val ceilings = zoomCeilings[photoView]
        val drawable = photoView.drawable as? FilterCrossfadeBitmapDrawable
        val mix = if (drawable?.forceNearest == true) 1f else (drawable?.nearestMix ?: 0f)
        val mode = when {
            // 像素画恒定最近邻
            drawable?.forceNearest == true -> "pixelart"
            mix <= 0.002f -> "smooth"
            mix >= 0.998f -> "PIXEL"
            else -> "pixel ${(mix * 100).toInt()}%"
        }
        label.text = String.format(
            Locale.US,
            "%.1f×\ndt %.1f\nmax %.1f\n%.1fpx\n%s",
            photoView.scale,
            ceilings?.get(0) ?: 0f,
            ceilings?.get(1) ?: 0f,
            currentPixelRatio(photoView),
            mode
        )
    }

    private fun setPhotoViewBitmap(photoView: PhotoView, bitmap: Bitmap?) {
        if (bitmap == null) return
        if (chromaRedArmed) {
            // 第一帧有效内容即将上屏：撤掉整页红色，恢复正常底色并记录"红消失"时刻。
            chromaRedArmed = false
            findViewById<View>(android.R.id.content)
                .setBackgroundColor(android.graphics.Color.BLACK)
            com.example.yumoflatimagemanager.ui.performance.ChromaProbe
                .onViewerFirstContent("standard")
        }
        val pixelArt = isPixelArt(minOf(bitmap.width, bitmap.height))

        // 画布比例要变（云图预览是方形缩略图、原图是另一个比例）→ 走画布切换那条路：
        // 光原位换图救不了，旧画布会把高清图按自身尺寸裁成左上角一块。
        val plan = planCanvasSwap(photoView, bitmap)
        if (plan != null && plan.canvasChanged) {
            startCanvasSwap(photoView, bitmap, pixelArt, plan)
            return
        }

        // 已经是我们的 drawable：原地换位图，绝不碰 ImageView。
        // 走 setImageDrawable 会让 PhotoView 同步 update() 清空缩放，且尺寸变化触发的布局
        // 会再清一次（setFrame → update），表现为"画面缩一下再弹回"。这条路径彻底不存在。
        val existing = photoView.drawable as? FilterCrossfadeBitmapDrawable
        if (existing != null) {
            existing.forceNearest = pixelArt
            existing.replaceBitmap(bitmap)
            android.util.Log.d(
                "PhotoViewer",
                "Bitmap replaced in place: ${bitmap.width}x${bitmap.height}, scale=${photoView.scale}"
            )
            evaluatePixelMode(photoView)
            return
        }

        // 第一次：把 Coil 的 drawable 换成我们的。这一步绕不开 setImageDrawable，
        // 所以再上两道保险：①锁住旧 intrinsic 尺寸，避免 requestLayout → setFrame → 二次 update；
        // ②换完立刻按"画面中心对应的图片坐标"把倍率和平移摆回去。
        val oldWidth = photoView.drawable?.intrinsicWidth ?: 0
        val oldHeight = photoView.drawable?.intrinsicHeight ?: 0
        val drawable = FilterCrossfadeBitmapDrawable(resources, bitmap).apply {
            forceNearest = pixelArt
            lockIntrinsicSize(oldWidth, oldHeight)
        }
        withViewportPreserved(photoView) {
            photoView.setImageDrawable(drawable)
        }
        evaluatePixelMode(photoView)
    }

    // === 画布换尺寸（高清图比例与预览不一致时） ===

    /**
     * 待落地的画布切换守卫。只在该 PhotoView 自己换图 / 复用时移除，
     * 翻页不清就会把上一张的过渡带到新的一页。
     */
    private val pendingCanvasSwaps = java.util.WeakHashMap<PhotoView, View.OnLayoutChangeListener>()

    /**
     * 换图前后的画布几何方案。
     *
     * 旧画布尺寸取 drawable 的 **intrinsic**（这才是 ImageView 实际用的画布尺寸），不是位图真实尺寸：
     * 两者在"尺寸锁"期间故意不一致，用错会把没变化的场景也判成"画布变了"。
     */
    private fun planCanvasSwap(photoView: PhotoView, bitmap: Bitmap): CanvasTransitionPlan? {
        val oldWidth = photoView.drawable?.intrinsicWidth ?: 0
        val oldHeight = photoView.drawable?.intrinsicHeight ?: 0
        if (oldWidth <= 0 || oldHeight <= 0) return null
        return HdCanvasTransition.plan(
            oldImageWidth = oldWidth,
            oldImageHeight = oldHeight,
            oldScale = photoView.scale,
            anchorX = photoView.width / 2f,
            anchorY = photoView.height / 2f,
            newImageWidth = bitmap.width,
            newImageHeight = bitmap.height,
            viewWidth = photoView.width,
            viewHeight = photoView.height,
            minScale = photoView.minimumScale,
            maxScale = photoView.maximumScale,
        )
    }

    /**
     * 把画布切到高清图的真实尺寸，并让"用户正看着的那一点"屏幕坐标不动。
     *
     * 老做法是"锁住旧 intrinsic、原地换位图"，前提是换进来的图与旧图比例一致；比例一变，
     * 新图就按自身尺寸铺进旧画布，只剩左上角。这里反过来：画布**立刻**换成新尺寸，
     * 旧画布在屏幕上的样子作为 [FilterCrossfadeBitmapDrawable.startShapeMorph] 的起点复现出来，
     * 240ms 匀到新画布；倍率与捏合焦点由 [HdCanvasTransition] 反解，一次摆到位。
     */
    private fun startCanvasSwap(
        photoView: PhotoView,
        bitmap: Bitmap,
        pixelArt: Boolean,
        plan: CanvasTransitionPlan,
    ) {
        // planCanvasSwap 已保证新旧画布与视口都有正尺寸，这里可以直接量矩形。
        val oldWidth = photoView.drawable?.intrinsicWidth
        val oldHeight = photoView.drawable?.intrinsicHeight
        val oldScreenRect = RectF(0f, 0f, oldWidth!!.toFloat(), oldHeight!!.toFloat())
        val oldOnScreen = RectF()
        photoView.imageMatrix.mapRect(oldOnScreen, oldScreenRect)

        cancelCanvasSwap(photoView)

        val target = FilterCrossfadeBitmapDrawable(resources, bitmap).apply {
            forceNearest = pixelArt
            setIntrinsicSize(bitmap.width, bitmap.height)
        }
        // setImageDrawable 会同步 update()：基础矩阵按新画布尺寸重算、用户倍率归 1。
        // 这一步在这里是**必须的**——基础矩阵还按旧画布算的话，画布换了比例也白换。
        // 紧跟其后的 setScale 立刻把目标倍率摆上去，中间不留一帧空档；
        // 旧画布的样子由 drawable 自己的变形动画接住，所以看不到跳变。
        photoView.setImageDrawable(target)
        applyCanvasSwapMatrix(photoView, plan)
        startCanvasMorph(photoView, target, oldOnScreen)
        evaluatePixelMode(photoView)

        // 画布尺寸变了，ImageView 会 requestLayout。万一真又来一次布局把矩阵重置了，
        // 这里再摆一次（同样的数字，幂等），并按新尺寸重算缩放上限。
        val guard = object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View,
                left: Int,
                top: Int,
                right: Int,
                bottom: Int,
                oldLeft: Int,
                oldTop: Int,
                oldRight: Int,
                oldBottom: Int,
            ) {
                if (pendingCanvasSwaps[photoView] !== this) return
                pendingCanvasSwaps.remove(photoView)
                photoView.removeOnLayoutChangeListener(this)
                if (abs(photoView.scale - plan.target.scale) > 0.01f) {
                    applyCanvasSwapMatrix(photoView, plan)
                }
                refreshScalingForNewCanvas(photoView)
            }
        }
        pendingCanvasSwaps[photoView] = guard
        photoView.addOnLayoutChangeListener(guard)
        // 布局不一定来（画布比例变了但视图尺寸没变），过一帧再兜一次上限重算。
        photoView.post { refreshScalingForNewCanvas(photoView) }
    }

    /** 落一次目标变换；越界在纯函数侧已经夹好，这里只在真抛异常时兜底。 */
    private fun applyCanvasSwapMatrix(photoView: PhotoView, plan: CanvasTransitionPlan) {
        try {
            photoView.setScale(plan.target.scale, plan.target.focusX, plan.target.focusY, false)
        } catch (e: Exception) {
            // setScale 对越界倍率直接抛 IllegalArgumentException：宁可回到适配，也不要崩
            android.util.Log.w("PhotoViewer", "canvas swap setScale failed: ${e.message}")
        }
    }

    /**
     * 变形起点：把"旧画布在屏幕上的样子"反投影到新画布自己的坐标系里。
     * drawable 只在起点矩形和最终 bounds 之间插值，视图矩阵全程不动。
     */
    private fun startCanvasMorph(
        photoView: PhotoView,
        target: FilterCrossfadeBitmapDrawable,
        oldOnScreen: RectF,
    ) {
        val startRect = RectF()
        val inverse = android.graphics.Matrix()
        if (!photoView.imageMatrix.invert(inverse)) return
        if (!inverse.mapRect(startRect, oldOnScreen)) return
        target.startShapeMorph(startRect, FilterCrossfadeBitmapDrawable.DEFAULT_SHAPE_MORPH_MS)
    }

    /** 画布过渡收尾：动画器停掉、守卫摘掉，画面直接停在新画布上（不留半截状态）。 */
    private fun cancelCanvasSwap(photoView: PhotoView) {
        pendingCanvasSwaps.remove(photoView)?.let { photoView.removeOnLayoutChangeListener(it) }
        (photoView.drawable as? FilterCrossfadeBitmapDrawable)?.cancelShapeMorph()
    }

    /**
     * 画布尺寸变了以后按新尺寸重算缩放上限（双击上限是按画布尺寸估的）。
     * 找不到持有它的 holder 就跳过：上限维持旧值，不影响画布本身。
     */
    private fun refreshScalingForNewCanvas(photoView: PhotoView) {
        if (!::viewPager.isInitialized) return
        val recyclerView = viewPager.getChildAt(0) as? RecyclerView ?: return
        for (i in 0 until recyclerView.childCount) {
            val holder = recyclerView.getChildViewHolder(recyclerView.getChildAt(i))
            if (holder is PhotoPagerAdapter.PhotoViewHolder && holder.photoView === photoView) {
                holder.refreshScalingForNewCanvas()
                return
            }
        }
    }

    /**
     * 像素画判定 + 滤镜落地。优先走可交叉淡入的 drawable，退化为直接改 paint
     * （Coil 出来的 drawable 可能不是 BitmapDrawable，此时只能放弃渐变）。
     */
    private fun applyPixelArtFilter(drawable: Drawable, shortestSide: Int) {
        val pixelArt = isPixelArt(shortestSide)
        when (drawable) {
            is FilterCrossfadeBitmapDrawable -> {
                drawable.forceNearest = pixelArt
                if (pixelArt) drawable.nearestMix = 1f
            }
            is BitmapDrawable -> drawable.paint.isFilterBitmap = !pixelArt
        }
    }

    private fun doubleTapCeilingOf(photoView: PhotoView): Float =
        zoomCeilings[photoView]?.get(0) ?: photoView.maximumScale

    private fun resetUltraZoomState(photoView: PhotoView) {
        pixelMode[photoView] = false
        deepDecodeInFlight.remove(photoView)
        pixelModeGuard.remove(photoView)
    }

    /**
     * 超限顶点：到达时屏幕横向恰好铺开 [ULTRA_VISIBLE_PIXELS] 个源图像素。
     *
     * PhotoView 的 scale 恒相对"适配尺寸"，所以适配宽度 = 当前显示宽度 / 当前倍率。
     * 用源图宽度（不是解码位图宽度）做基准：解码位图尺寸随采样率漂移，做锚点会让同一张图
     * 在不同内存状态下给出不同上限。
     */
    private fun computeUltraPinchScale(photoView: PhotoView, sourceWidth: Int, sourceHeight: Int): Float {
        if (sourceWidth <= 0 || sourceHeight <= 0) return 0f
        val rect = photoView.displayRect ?: return 0f
        val scale = photoView.scale
        if (scale <= 0f || rect.width() <= 0f) return 0f
        val fitWidth = rect.width() / scale
        val fitPxPerSourcePx = fitWidth / sourceWidth.toFloat()
        if (fitPxPerSourcePx <= 0f) return 0f
        val targetPxPerSourcePx = resources.displayMetrics.widthPixels / ULTRA_VISIBLE_PIXELS
        return targetPxPerSourcePx / fitPxPerSourcePx
    }

    /**
     * 像素化程度由**倍率相对捏合上限的位置**连续驱动（ADR 0016 修订三）。
     *
     * 上限的 [PIXEL_FADE_FROM_RATIO] → [PIXEL_FADE_TO_RATIO] 之间从双线性匀到最近邻，
     * 到 `上限 × 0.65` 就完全方块，之后保持到顶 —— 这样"停在看得见局部的倍率"也能拿到干净像素。
     *
     * 为什么不用"阈值 + 200ms 时间动画 + 3% 滞回"：时间动画只有一瞬间，眼睛来不及分辨；
     * 位置驱动把过渡摊在一段放大距离上，捏到哪就是哪。mix 是 scale 的连续函数，
     * 来回微抖只会让 mix 抖动千分之几 —— 滞回那套防抖手段自然就不需要了。
     */
    private fun evaluatePixelMode(photoView: PhotoView) {
        val controllable = photoView.drawable as? FilterCrossfadeBitmapDrawable
        if (controllable?.forceNearest == true) {
            // 像素画本来就恒定最近邻，不参与过渡
            pixelMode[photoView] = true
            controllable.nearestMix = 1f
            return
        }
        if (!pixelModeGuard.add(photoView)) return
        try {
            // 过渡带锚在捏合硬上限的一小段行程上，且在上限之前就收尾：
            // 50% → 65% 上限之间完成方块化，之后直到上限都保持全方块（还有余量可继续放大）。
            val ceiling = zoomCeilings[photoView]?.get(1) ?: 1f
            val fadeStart = ceiling * PIXEL_FADE_FROM_RATIO
            val fadeEnd = ceiling * PIXEL_FADE_TO_RATIO
            val mix = com.example.yumoflatimagemanager.feature.viewer.ViewerPolicy
                .pixelMixFor(isPixelArt = false, scale = photoView.scale, ceiling = ceiling)
            controllable?.nearestMix = mix

            val fullyPixel = mix >= 0.999f
            if ((pixelMode[photoView] ?: false) != fullyPixel) {
                pixelMode[photoView] = fullyPixel
                android.util.Log.d(
                    "PhotoViewer",
                    "Pixelation ${if (fullyPixel) "FULL" else "partial"} at scale=${photoView.scale} " +
                        "mix=$mix (ceiling=$ceiling, fade=[$fadeStart, $fadeEnd])"
                )
            }

            // 接近过渡带就提前深度解码：让"换图"发生在方块观感变化之前（换图本身是原地 + 渐隐）
            if (com.example.yumoflatimagemanager.feature.viewer.ViewerPolicy
                    .shouldDeepDecode(photoView.scale, fadeStart)) {
                sourceMeta[photoView]?.let { meta ->
                    requestDeepDecode(photoView, meta, force = controllable == null)
                }
            }
        } finally {
            pixelModeGuard.remove(photoView)
            // 仅 debug 才真正更新（release 下 label 为 null，直接返回）
            updateDebugZoomLabel()
        }
    }

    /** 当前"一个源图像素占几个屏幕像素"。显示宽度 ÷ 源图宽度，与是否缩放无关。 */
    private fun currentPixelRatio(photoView: PhotoView): Float {
        val meta = sourceMeta[photoView] ?: return 0f
        if (meta.width <= 0) return 0f
        val rect = photoView.displayRect ?: return 0f
        if (rect.width() <= 0f) return 0f
        return rect.width() / meta.width
    }

    /**
     * 执行一次"会重置缩放"的操作（换 drawable / 换位图），并尽量把画面中心落回原处。
     * PhotoView 的 update() 会把 suppMatrix 清空（倍率回到 1.0），所以换完必须自己复位。
     */
    private fun withViewportPreserved(photoView: PhotoView, action: () -> Unit) {
        val oldScale = photoView.scale
        val oldRect = photoView.displayRect
        var nx = 0.5f
        var ny = 0.5f
        if (oldRect != null && oldRect.width() > 0f && oldRect.height() > 0f) {
            nx = ((photoView.width / 2f) - oldRect.left) / oldRect.width()
            ny = ((photoView.height / 2f) - oldRect.top) / oldRect.height()
        }
        action()
        if (oldScale <= 1.01f) return
        restoreViewport(photoView, oldScale, nx, ny)
    }

    /**
     * 让图片上的归一化点 (nx, ny) 重新落在视图中心，且倍率不变。
     *
     * PhotoView 没有平移 API，只能反解捏合焦点：以焦点 F 缩放 s 后，点 P 落到 F + s(P − F)；
     * 令其等于视图中心 C，得 F = (C − sP) / (1 − s)。这样一次 setScale 就把倍率和位置都摆好。
     */
    private fun restoreViewport(photoView: PhotoView, targetScale: Float, nx: Float, ny: Float) {
        try {
            // 换图后 scale 已被重置为 1.0，displayRect 即适配矩形
            if (abs(photoView.scale - 1f) > 0.01f) return
            val target = targetScale.coerceIn(photoView.minimumScale, photoView.maximumScale)
            if (target <= photoView.minimumScale + 0.001f) return
            val fitRect = photoView.displayRect ?: return
            if (fitRect.width() <= 0f || fitRect.height() <= 0f) return
            val cx = photoView.width / 2f
            val cy = photoView.height / 2f
            val px = fitRect.left + nx * fitRect.width()
            val py = fitRect.top + ny * fitRect.height()
            val focusX = (cx - target * px) / (1f - target)
            val focusY = (cy - target * py) / (1f - target)
            photoView.setScale(target, focusX, focusY, false)
        } catch (e: Exception) {
            // setScale 对越界倍率直接抛 IllegalArgumentException：宁可回到适配，也不要崩
            android.util.Log.w("PhotoViewer", "restoreViewport failed: ${e.message}")
            try {
                photoView.setScale(1.0f, true)
            } catch (_: Exception) {
            }
        }
    }

    private fun swapBitmapKeepViewport(photoView: PhotoView, bitmap: Bitmap?) {
        // 视口保真已收进 setPhotoViewBitmap：能原地换就原地换（根本不重置矩阵），
        // 必须 setImageDrawable 时才锁尺寸 + 复位倍率。这里保留名字是为了调用点可读。
        setPhotoViewBitmap(photoView, bitmap)
    }

    /**
     * 进入超限放大区时补一次更深的解码。
     * 目标分辨率受 [DEEP_DECODE_MAX_BYTES] 护栏约束（按源图宽高 × 4 估算解码大小），
     * 超护栏的巨图不再追求原图，接受"先糙后清"。
     */
    private fun requestDeepDecode(photoView: PhotoView, meta: SourceMeta, force: Boolean) {
        // 用位图真实宽度判断：我们的 drawable 的 intrinsicWidth 是"尺寸锁"留下的旧值，
        // 拿它判断会导致同一张图被反复解码（每次解码都是一个新 Bitmap 对象，很容易漏判）。
        val drawable = photoView.drawable
        val currentWidth = (drawable as? FilterCrossfadeBitmapDrawable)?.bitmapWidth
            ?: drawable?.intrinsicWidth
            ?: 0
        if (!force && currentWidth > 0 && currentWidth >= (meta.width * 0.9f).toInt()) return
        if (!deepDecodeInFlight.add(photoView)) return
        android.util.Log.d("PhotoViewer", "Deep decode start: uri=${meta.uri} force=$force currentWidth=$currentWidth targetWidth=${meta.width}")

        ViewerDecodeQueue.submit(tokenFor(photoView), interactive = true, onResult = { bitmap: Bitmap? ->
            deepDecodeInFlight.remove(photoView)
            if (photoView.isAttachedToWindowCompat() && photoView.drawable != null && bitmap != null) {
                swapBitmapKeepViewport(photoView, bitmap)
                android.util.Log.d(
                    "PhotoViewer",
                    "Deep decode: ${bitmap.width}x${bitmap.height} for ${meta.width}x${meta.height}"
                )
            }
        }) {
            // 若是云图缩略图，尝试拿原图（放大超档 = 拉原图的时机）。拿不到就沿用缩略图。
            val sourceFile = cloudOriginalResolver?.invoke(meta.uri)
            val sourceUri: Uri = sourceFile?.let { Uri.fromFile(it) } ?: meta.uri
            // 以原图的真实尺寸重建 SourceMeta（缩略图 meta 尺寸偏小，会误判 sampleSize）
            val realW: Int
            val realH: Int
            if (sourceFile != null) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(sourceUri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                realW = if (bounds.outWidth > 0) bounds.outWidth else meta.width
                realH = if (bounds.outHeight > 0) bounds.outHeight else meta.height
            } else {
                realW = meta.width; realH = meta.height
            }
            val qualitySample = com.example.yumoflatimagemanager.feature.viewer.ViewerPolicy
                .deepDecodeSampleSize(realW, realH)
            // 叠加内存安全下限：这是四条整幅解码路径里唯一原先没有接 LargeImageGate 的一条，
            // 也是唯一可能真把进程 OOM 掉的路径（它允许解到 32MP，而安全预算是约 16MP）。
            // 超大图在这里退让成"放大后略糊"，而不是"解码失败/被杀"。
            val safeSample = LargeImageGate.sampleSizeFor(LargeImageGate.Size(realW, realH))
            val sampleSize = maxOf(qualitySample, safeSample)
            val options = BitmapFactory.Options().apply {
                inJustDecodeBounds = false
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inDither = true
                inScaled = !isPixelArt(minOf(realW, realH))
            }
            contentResolver.openInputStream(sourceUri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, options)
            }
        }
    }

    /**
     * 深解码令牌 = 该 PhotoView 所属 holder 的当前令牌（由 `setCurrentUri` 写入）。
     * 这样"翻页 → 新 bind 换令牌"会把深解码一起作废，不必维护第二套代际。
     * 查不到（理论上不会）时退化为一次性令牌。
     */
    private val viewerTokens = java.util.WeakHashMap<PhotoView, ViewerDecodeQueue.Token>()

    private fun tokenFor(photoView: PhotoView): ViewerDecodeQueue.Token =
        viewerTokens[photoView] ?: ViewerDecodeQueue.newToken(photoView)

    // ---------------------------------------------------------------------
    // 区域解码
    //
    // 放大到"一个源像素铺开成多个屏幕像素"时，整幅打底已经糊了，但整幅解原图又要几十 MB。
    // 这时只为**当前可见的那几块**按原分辨率解码，叠在打底之上。打底永远先画满，
    // 所以瓦片没到时看到的是"略糊的整图"，而不是白块或空洞。
    // ---------------------------------------------------------------------

    /** 每张图（每个 PhotoView）的瓦片请求状态。 */
    private class TileRequestState {
        /** 代际号：每次换页/换层/换窗口自增，用来丢弃过期回调。 */
        var generation: Int = 0
        var lastLevel: Int = -1
        var lastKeys: Set<TileKey> = emptySet()
    }

    private val tileStates = HashMap<PhotoView, TileRequestState>()

    /** 已解出、正在显示的瓦片位图，按 PhotoView 分组。 */
    private val tileBitmaps = HashMap<PhotoView, MutableMap<TileKey, Bitmap>>()

    /**
     * 按当前缩放/平移判定要不要上瓦片，以及上哪几块。
     *
     * 只在"跨块"或"换层"时真正投递解码：可见区域连续移动时不重算，
     * 避免拖动时每帧塞几十个任务把解码线程占满（这正是 ADR 0046 里滚动预取被删的同一个坑）。
     */
    private fun maybeLoadTiles(photoView: PhotoView) {
        val meta = sourceMeta[photoView] ?: return
        if (meta.width <= 0 || meta.height <= 0) return
        val drawable = photoView.drawable as? FilterCrossfadeBitmapDrawable ?: return
        // 像素画本就是最近邻放大，不需要"更清晰的局部"
        if (drawable.forceNearest) return

        val displayRect = photoView.displayRect ?: return
        if (displayRect.width() <= 0f || displayRect.height() <= 0f) return
        val viewWidth = photoView.width.toFloat()
        val viewHeight = photoView.height.toFloat()
        if (viewWidth <= 0f || viewHeight <= 0f) return

        val pixelRatio = displayRect.width() / meta.width
        if (!ViewerLevelPolicy.shouldPreferRegion(pixelRatio)) {
            dropTiles(photoView, drawable)
            return
        }

        val level = TileGeometry.levelFor(1f / pixelRatio)
        // 相邻粗层（同时准备当前层 + 一层更粗）。粗层块数只有精层的 1/4，
        // 解出来快得多，先铺上去让"这一块"不至于和周围观感不一致；0 表示已到最粗档。
        val coarseLevel = TileGeometry.coarseLevelOf(level)

        // 可见视口 → 源图坐标。displayRect 是图片在视图坐标系里的位置，
        // 所以 (视图坐标 − displayRect.left) / displayRect.width × 源宽 = 源坐标。
        val scaleX = meta.width / displayRect.width()
        val scaleY = meta.height / displayRect.height()
        val srcLeft = (-displayRect.left * scaleX)
        val srcTop = (-displayRect.top * scaleY)
        val srcRight = ((viewWidth - displayRect.left) * scaleX)
        val srcBottom = ((viewHeight - displayRect.top) * scaleY)

        val srcLeftI = kotlin.math.floor(srcLeft).toInt()
        val srcTopI = kotlin.math.floor(srcTop).toInt()
        val srcRightI = kotlin.math.ceil(srcRight).toInt()
        val srcBottomI = kotlin.math.ceil(srcBottom).toInt()

        val keys = TileGeometry.tilesCovering(
            level = level,
            sourceWidth = meta.width,
            sourceHeight = meta.height,
            srcLeft = srcLeftI,
            srcTop = srcTopI,
            srcRight = srcRightI,
            srcBottom = srcBottomI,
            marginTiles = 1,
        )
        if (keys.isEmpty()) return

        // 粗层同样覆盖可见区（外扩同量）。粗层方块边长是精层的 2 倍，块数约为 1/4。
        val coarseKeys = if (coarseLevel > 0) {
            TileGeometry.tilesCovering(
                level = coarseLevel,
                sourceWidth = meta.width,
                sourceHeight = meta.height,
                srcLeft = srcLeftI,
                srcTop = srcTopI,
                srcRight = srcRightI,
                srcBottom = srcBottomI,
                marginTiles = 1,
            )
        } else {
            emptyList()
        }

        val state = tileStates.getOrPut(photoView) { TileRequestState() }
        if (state.lastLevel == level && state.lastKeys == keys.toSet()) return

        state.lastLevel = level
        state.lastKeys = keys.toSet()
        val generation = ++state.generation

        val sourceKey = meta.uri.toString()
        android.util.Log.d(
            "PhotoViewer",
            "Tiles requested: level=$level coarse=$coarseLevel fine=${keys.size} coarseCount=${coarseKeys.size} ratio=$pixelRatio src=${meta.width}x${meta.height}"
        )
        val store = tileBitmaps.getOrPut(photoView) { HashMap() }
        // 丢掉已不在窗口里的瓦片，避免长期放大后越攒越多。
        // 保留条件是"精层或粗层任一在窗口内"——粗层块覆盖面积更大，不能按精层键清。
        val keep = (keys + coarseKeys).toSet()
        store.keys.retainAll(keep)
        drawable.setTiles(buildTileList(meta, store))

        // 先投粗层：它的块数只有精层的 1/4，几乎总能更早回来，先铺上避免该区域观感断层。
        submitTileRequests(photoView, drawable, meta, sourceKey, coarseKeys, store, generation)
        submitTileRequests(photoView, drawable, meta, sourceKey, keys, store, generation)
    }

    /**
     * 为一组瓦片键投递解码任务。已在 [store] 里的跳过；接回后按代际校验再刷 drawable。
     */
    private fun submitTileRequests(
        photoView: PhotoView,
        drawable: FilterCrossfadeBitmapDrawable,
        meta: SourceMeta,
        sourceKey: String,
        tileKeys: List<TileKey>,
        store: MutableMap<TileKey, Bitmap>,
        generation: Int,
    ) {
        tileKeys.forEach { key ->
            if (store.containsKey(key)) return@forEach
            ViewerDecodeQueue.submit(tokenFor(photoView), interactive = true, onResult = { bitmap: Bitmap? ->
                val current = tileStates[photoView]
                // 代际已变（换页/换层/换窗口）或已离开：结果作废
                if (current == null || current.generation != generation) return@submit
                if (bitmap != null && photoView.drawable === drawable) {
                    val target = tileBitmaps.getOrPut(photoView) { HashMap() }
                    target[key] = bitmap
                    drawable.setTiles(buildTileList(meta, target))
                }
            }) {
                val srcRect = TileGeometry
                    .tileSrcRect(key.level, key.row, key.col, meta.width, meta.height)
                    ?: return@submit null
                // 首次进入时打开解码器（内部幂等，已开过直接返回）。
                // 云端缩略图要换原图才有全分辨率可解，这里沿用深解码的解析逻辑。
                val opened = RegionTileLoader.openSource(sourceKey) {
                    openRegionDecoder(meta)
                }
                if (!opened) return@submit null
                RegionTileLoader.decodeTile(sourceKey, key, srcRect)
            }
        }
    }

    /** 打开一张源图的区域解码器。不支持区域解码的格式（HEIF 等）返回 null，调用方静默退回整幅。 */
    private fun openRegionDecoder(meta: SourceMeta): android.graphics.BitmapRegionDecoder? {
        val sourceFile = cloudOriginalResolver?.invoke(meta.uri)
        val sourceUri: Uri = sourceFile?.let { Uri.fromFile(it) } ?: meta.uri
        return contentResolver.openInputStream(sourceUri)?.use { stream ->
            android.graphics.BitmapRegionDecoder.newInstance(stream, false)
        }
    }

    private fun buildTileList(
        meta: SourceMeta,
        store: Map<TileKey, Bitmap>,
    ): List<FilterCrossfadeBitmapDrawable.Tile> {
        if (store.isEmpty()) return emptyList()
        val out = ArrayList<FilterCrossfadeBitmapDrawable.Tile>(store.size)
        // **粗层先画、精层后画**：drawable 按列表顺序叠绘，后画的盖住先画的。
        // 层级编号越大越粗，所以按 level 降序就是这个顺序。同一层内按行列稳定排序，
        // 避免 HashMap 迭代顺序变化引起无意义的 invalidate。
        store.entries
            .sortedWith(
                compareByDescending<Map.Entry<TileKey, Bitmap>> { it.key.level }
                    .thenBy { it.key.row }
                    .thenBy { it.key.col }
            )
            .forEach { (key, bitmap) ->
                val rect = TileGeometry
                    .tileSrcRect(key.level, key.row, key.col, meta.width, meta.height)
                    ?: return@forEach
                out.add(
                    FilterCrossfadeBitmapDrawable.Tile(
                        bitmap = bitmap,
                        srcRect = rect,
                        sourceWidth = meta.width,
                        sourceHeight = meta.height,
                    )
                )
            }
        return out
    }

    private fun dropTiles(photoView: PhotoView, drawable: FilterCrossfadeBitmapDrawable) {
        val state = tileStates.remove(photoView) ?: return
        state.generation++
        tileBitmaps.remove(photoView)
        drawable.clearTiles()
    }

    /**
     * 自定义页面变换器，实现挤压效果
     */
    /**
      * 自定义页面变换器，实现挤压效果并确保正确的层级关系
      */
    inner class PhotoPageTransformer : ViewPager2.PageTransformer {
        override fun transformPage(page: View, position: Float) {
            val pageWidth = page.width
            
            // 参考PictureSelector的页面变换策略
            when {
                position < -1 -> {
                    // 完全不可见的左侧页面
                    page.alpha = 0f
                    page.scaleX = 0.8f
                    page.scaleY = 0.8f
                    page.translationX = -pageWidth * 0.5f
                    page.z = 0f
                }
                position <= 0 -> {
                    // 当前页面或即将显示的页面
                    val alpha = 1f + position // 从1到0
                    val scale = 1f + position * 0.1f // 从1到0.9
                    
                    page.alpha = alpha.coerceIn(0f, 1f)
                    page.scaleX = scale.coerceIn(0.8f, 1f)
                    page.scaleY = scale.coerceIn(0.8f, 1f)
                    page.translationX = pageWidth * -position * 0.3f // 轻微平移
                    page.z = (1f + position) * 10f // 层级递减
                }
                position <= 1 -> {
                    // 即将显示的右侧页面
                    val alpha = 1f - position // 从1到0
                    val scale = 1f - position * 0.1f // 从1到0.9
                    
                    page.alpha = alpha.coerceIn(0f, 1f)
                    page.scaleX = scale.coerceIn(0.8f, 1f)
                    page.scaleY = scale.coerceIn(0.8f, 1f)
                    page.translationX = pageWidth * -position * 0.3f // 轻微平移
                    page.z = (1f - position) * 10f // 层级递减
                }
                else -> {
                    // 完全不可见的右侧页面
                    page.alpha = 0f
                    page.scaleX = 0.8f
                    page.scaleY = 0.8f
                    page.translationX = pageWidth * 0.5f
                    page.z = 0f
                }
            }
        }
    }

    /**
     * GIF播放ViewHolder
     */
    inner class GifViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val photoView: PhotoView = itemView.findViewById(R.id.gif_image_view)
        private var currentUri: Uri? = null
        private var isPlaying = false
        private var gifDrawable: GifDrawable? = null

        init {
            // 设置PhotoView的基本属性
            photoView.setZoomable(true)
            photoView.isEnabled = true
        }

        fun setCurrentUri(uri: Uri) {
            // 如果URI改变了，重置播放状态
            if (currentUri != uri) {
                gifDrawable?.stop()
                gifDrawable = null
                photoView.setImageDrawable(null) // 清空PhotoView中的图片
                isPlaying = false
                android.util.Log.d("GifViewHolder", "URI changed, cleared previous GIF: $currentUri -> $uri")
            }
            currentUri = uri
        }

        fun playGif(shouldPlay: Boolean) {
            currentUri?.let { uri ->
                if (shouldPlay) {
                    // 需要播放GIF
                    if (gifDrawable == null) {
                        // 如果还没有加载，先加载GIF
                        Glide.with(this@PhotoViewerActivity)
                            .asGif()
                            .load(uri)
                            .into(object : CustomTarget<GifDrawable>() {
                                override fun onResourceReady(resource: GifDrawable, transition: Transition<in GifDrawable>?) {
                                    photoView.setImageDrawable(resource)
                                    gifDrawable = resource
                                    resource.start() // 开始播放GIF动画
                                    isPlaying = true
                                    android.util.Log.d("GifViewHolder", "GIF动画开始播放: $uri")
                                }

                                override fun onLoadCleared(placeholder: android.graphics.drawable.Drawable?) {
                                    gifDrawable?.stop()
                                    gifDrawable = null
                                    isPlaying = false
                                }

                                override fun onLoadFailed(errorDrawable: android.graphics.drawable.Drawable?) {
                                    android.util.Log.e("GifViewHolder", "GIF加载失败: $uri")
                                    isPlaying = false
                                }
                            })
                    } else {
                        // 已经加载了，直接开始/继续播放
                        if (!isPlaying) {
                            gifDrawable?.start()
                            isPlaying = true
                            android.util.Log.d("GifViewHolder", "GIF动画继续播放: $uri")
                        }
                    }
                } else {
                    // 不需要播放，但要确保图片已加载（预加载场景）
                    if (gifDrawable == null && photoView.drawable == null) {
                        // 图片还没加载，加载第一帧
                        Glide.with(this@PhotoViewerActivity)
                            .asGif()
                            .load(uri)
                            .into(object : CustomTarget<GifDrawable>() {
                                override fun onResourceReady(resource: GifDrawable, transition: Transition<in GifDrawable>?) {
                                    photoView.setImageDrawable(resource)
                                    gifDrawable = resource
                                    // 不启动动画，保持第一帧
                                    resource.stop()
                                    isPlaying = false
                                    android.util.Log.d("GifViewHolder", "GIF已加载但不播放（预加载）: $uri")
                                }

                                override fun onLoadCleared(placeholder: android.graphics.drawable.Drawable?) {
                                    gifDrawable?.stop()
                                    gifDrawable = null
                                    isPlaying = false
                                }

                                override fun onLoadFailed(errorDrawable: android.graphics.drawable.Drawable?) {
                                    android.util.Log.e("GifViewHolder", "GIF加载失败: $uri")
                                }
                            })
                    } else if (isPlaying) {
                        // 已经在播放，停止动画但保留图片
                        gifDrawable?.stop()
                        isPlaying = false
                        android.util.Log.d("GifViewHolder", "GIF动画已暂停，保留显示")
                    }
                }
            }
        }

        fun release() {
            gifDrawable?.stop()
            photoView.setImageDrawable(null)
            gifDrawable = null
            isPlaying = false
        }
    }
}