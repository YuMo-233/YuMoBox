/*
This Source Code Form is subject to the terms of the Apache Public License,
ver. 2.0. If a copy of the Apache 2.0 was not distributed with this file, You can
obtain one at

                    https://www.apache.org/licenses/LICENSE-2.0

Copyright (c) 2025 YuMo
*/
package com.example.yumoflatimagemanager.ui.components

import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material3.*
import com.example.yumoflatimagemanager.ui.components.progress.CircularProgressIndeterminate
import com.example.yumoflatimagemanager.ui.components.progress.ProgressColors
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.request.CachePolicy
import com.example.yumoflatimagemanager.ui.theme.Spacing
import com.example.yumoflatimagemanager.ui.theme.StatusColors
import com.example.yumoflatimagemanager.data.ImageItem
import android.net.Uri
import com.example.yumoflatimagemanager.media.SimpleImageEngine
import com.example.yumoflatimagemanager.media.TemporaryUriIndex
import com.example.yumoflatimagemanager.media.VideoDurationIndex
import com.example.yumoflatimagemanager.media.VideoThumbnailCache
import com.example.yumoflatimagemanager.media.VideoThumbnailHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import android.graphics.Bitmap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import kotlin.math.roundToInt
import kotlin.math.sqrt
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import com.example.yumoflatimagemanager.utils.VibrationHelper
import com.example.yumoflatimagemanager.ui.performance.ScrollLoadMode
import com.example.yumoflatimagemanager.utils.TagFlashTiming

// 从极快档(HOLD)恢复 LOAD 时的交错铺满参数：格子按(窗口内序号×步长)延迟启动，避免整屏同时弹出
private const val HOLD_RELEASE_WINDOW = 32
private const val HOLD_RELEASE_STEP_MS = 6L

// 标签闪光动画总长 = 整格收束(500ms) + 边框慢淡(10000ms)。收束段把整格染色擦干净、
// 收束成现有那圈 3dp 边框；慢淡段沿用原逻辑。拆开写是为了让「什么时候不再是整格色」一目了然。
private val FLASH_TOTAL_MILLIS: Long = TagFlashTiming.SWEEP_MILLIS + TagFlashTiming.DISPLAY_MILLIS

// 全局记录"曾成功加载过的图片 URI"（跨格子生命周期，滚回秒显、不闪空白）。
// 用 SnapshotStateMap：composition 按 key 读取只会订阅该 key，不会整表失效。
// 方向预取器成功解进内存缓存后也会标记到这里——于是 HOLD/DEFERRED 档的格子若已被预取，
// 也能立即出图（内存直读），这正是"滚动时直接看到图"的实现基础。
private val everLoadedImageUris = mutableStateMapOf<String, Boolean>()

internal fun isImageEverLoaded(uriKey: String): Boolean = everLoadedImageUris.containsKey(uriKey)

internal fun markImageLoaded(uriKey: String) {
    if (!everLoadedImageUris.containsKey(uriKey)) everLoadedImageUris[uriKey] = true
}

/**
 * 交错铺满延迟：根据网格 item 序号生成确定性的交错量。
 * 刻意不依赖滚动状态/可视行号，避免每个 cell 订阅滚动位置导致每帧重组。
 */
fun gridReleaseStaggerMs(index: Int): Int = (index % HOLD_RELEASE_WINDOW) * HOLD_RELEASE_STEP_MS.toInt()

/**
 * 计算两点之间的距离
 */
private fun Offset.getDistance(): Float {
    return sqrt(x * x + y * y)
}

/**
 * 简化的图片卡片组件
 * 保持原有UI和动画效果，但简化图片加载逻辑
 * 参考PictureSelector的简洁实现
 */
@Composable
fun SimplifiedImageCard(
    image: ImageItem,
    onImageClick: (ImageItem) -> Unit,
    onImageLongClick: (ImageItem) -> Unit,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    columnCount: Int = 4, // 支持动态列数
    loadMode: ScrollLoadMode = ScrollLoadMode.LOAD, // 滚动加载档位：LOAD 正常 / DEFERRED 驻留后才加载 / HOLD 不加载
    releaseStaggerMs: Int = 0, // 从 HOLD 恢复时的交错延迟(ms)，让铺满渐次出现
    onPreviewClick: ((ImageItem) -> Unit)? = null, // 预览按钮点击回调
    showMovedBadge: Boolean = false, // 显示移动角标
    showMovingSpinner: Boolean = false, // 显示"移动中"旋转圈（原地移动期间）
    cloudBadge: MediaCloudBadge? = null, // 云状态角标（阶段二）：仅联机/本地可用/固定
    flashColor: Color? = null, // 边框闪烁颜色（绿=新增，红=已存在）
    // item334：本格所属批次的批次号。**重播的钥匙是它，不是 flashColor**——
    // 同一张图同色连打两次标签时颜色不变，只有批次号会变，所以动画必须认批次号才重播。
    flashBatchId: Long? = null, // 本格当前所属批次号（不在本批的格子为 null，不闪）
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    // 极快滚动(HOLD)期间格子在高速掠过，不需要点击/长按交互：
    // 跳过 pointerInput 手势监听的注册与驻留协程，显著降低每帧进出几十格时的组合成本。
    val interactive = loadMode != ScrollLoadMode.HOLD

    // **不要再做「HOLD 档整格降级」**（原 ADR 0049 的做法，已废弃）。
    // 曾经 HOLD 期间把整格换成 `ReducedHoldCell`（只画缓存图或中性色块），
    // 以为能降低每格组装成本。但实测（vivo V2203A，一次极速甩动）：
    //   有整格降级 → 帧序列 0..715ms 顺畅，随后 **1946ms 无任何帧**，再瞬间跳到终点；
    //   强制关掉降级（恒 LOAD）→ 349ms 内 12 帧画完，最大帧间隔 100ms。
    // 换成系统默认惯性后现象不变，证明**不是惯性代码的问题**。
    // 根因：HOLD↔LOAD 切换时整棵子树类型不同（ReducedHoldCell vs 完整卡片），
    // Compose 视为「旧组件全部销毁 + 新组件全部新建」，一屏几十格同一瞬间重建，
    // 每格重新发起源尺寸查询/Coil 解码/系统缩略图，后台忙 1~2 秒而画面无帧。
    // 惯性按真实时间推进 → 画面恢复时已跑过几屏 = 用户看到的「瞬移」。
    // 现在的做法：**结构恒定**，只用参数（interactive / allowNewDecode / snap 动画）削减不可见开销。

    if (image.isVideo && !image.isCloudOnly) {
        // 索引未命中时补一次（后台，不阻塞组合）；同时确保批量预热只跑一次。
        // 云视频没有本地文件，取不到时长，直接跳过。
        VideoDurationIndex.request(context, image.uri)
    }

    // 检测是否为临时展示图片：走进程级预查询索引(O(1))，避免每格入场时在主线程同步 query MediaStore
    val isTemporary = remember(image.uri) {
        TemporaryUriIndex.isTemporaryUri(image.uri)
    }
    
    val coroutineScope = rememberCoroutineScope()
    
    // 简化的状态管理 - 只保留必要的状态
    var imageLoadError by remember { mutableStateOf(false) }
    // 时长：组合期先从索引同步命中（批量预热/已读过的都在），没有就显示"--:--"
    // 并挂一次后台读取——绝不再把"还不知道"画成 0:00（那是合法时长，会误导）。
    var videoDuration by remember(image.uri) {
        mutableStateOf(
            if (image.isVideo) {
                VideoDurationIndex.get(image.uri)?.let { VideoDurationIndex.format(it) } ?: "--:--"
            } else "--:--"
        )
    }
    
    // 预览按钮点击标志，用于防止事件冒泡到父级
    var isPreviewButtonClicked by remember { mutableStateOf(false) }
    
    // 按下反馈：裸 pointerInput 没有涟漪，这里自绘"按下即轻微缩小"（下方手势内更新 isPressed）
    var isPressed by remember { mutableStateOf(false) }

    // 自定义手势检测，支持长按后立即拖动
    val pointerModifier = modifier
        .fillMaxWidth()
        .forceSquare() // 使用强制正方形 Modifier，确保容器在测量时就是 1:1

        .pointerInput(isSelectionMode) { // 根据选择模式改变行为
            awaitPointerEventScope {
                while (true) {
                    // 等待按下事件（不消费事件，让其他处理器也能接收）
                    val down = awaitFirstDown(requireUnconsumed = false)
                    isPressed = true
                    val downTime = System.currentTimeMillis()
                    var isLongPressTriggered = false
                    var wasMoved = false
                    
                    // 启动长按检测协程
                    val longPressJob = coroutineScope.launch {
                        delay(400L) // 长按阈值400ms，更快响应
                        if (!wasMoved) {
                            isLongPressTriggered = true
                            println("🔔 SimplifiedImageCard - 长按触发，触发震动反馈")
                            // 保留自研 VibrationHelper 而不用 Compose LocalHapticFeedback：
                            // 本卡片是裸 pointerInput 手势（非可点击控件），拿不到 Compose 的
                            // HapticFeedback 实例；且需要精确 50ms 时长（见 feedback-instant 议题）。
                            VibrationHelper.performLongPressVibration(context)
                            // 长按触发 - 在这里触发长按回调
                            onImageLongClick(image)
                        }
                    }
                    
                    // 监听后续事件
                    var isUp = false
                    while (!isUp) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: break
                        
                        if (change.pressed) {
                            // 检测是否移动
                            val moveDistance = (change.position - down.position).getDistance()
                            if (moveDistance > 10f) { // 移动超过10px
                                wasMoved = true
                                if (isLongPressTriggered) {
                                    // 已经触发了长按，进入了拖动选择模式
                                    // 不消费事件，让 detectSlideSelection 处理
                                    println("🎯 SimplifiedImageCard - 长按后移动，不消费事件")
                                } else {
                                    // 移动太快，取消长按
                                    longPressJob.cancel()
                                }
                            }
                        } else {
                            // 手指抬起
                            isUp = true
                            isPressed = false
                            longPressJob.cancel()
                            
                            // 如果没有移动且没有触发长按，则是点击
                            val pressDuration = System.currentTimeMillis() - downTime
                            if (!wasMoved && !isLongPressTriggered && pressDuration < 400) {
                                // 检查是否是预览按钮点击，避免误触发图片选中
                                if (!isPreviewButtonClicked) {
                                    // 只有点击才消费事件
                                    change.consume()
                                    onImageClick(image)
                                }
                            }
                        }
                    }
                    isPressed = false
                }
            }
        }
    
    // 选中状态的动画效果 - 保持原有动画。
    // **极速滚动档(HOLD)改用 snap（瞬时）规格**：一屏几十格各自持有 animateFloatAsState，
    // 滚动时每帧都要对所有格子求值动画，是 UI 线程主要开销之一（实测 Slow UI thread）。
    // HOLD 期间格子高速掠过、不可能被选中/按下，瞬时取值观感无差别。
    // 注意：不能在此分支式调用（会改变 Composable 调用结构、导致状态错乱），
    // 只切换 animationSpec。
    val selAnimSpec = if (interactive) {
        androidx.compose.animation.core.spring<Float>()
    } else {
        androidx.compose.animation.core.snap<Float>()
    }
    val animatedAlpha by animateFloatAsState(
        targetValue = if (isSelected) 0.25f else 0f,
        animationSpec = selAnimSpec,
        label = "selAlpha"
    )
    val animatedScale by animateFloatAsState(
        targetValue = if (isSelected) 0.96f else 1f,
        animationSpec = selAnimSpec,
        label = "selScale"
    )

    // 标签闪光动画：0~500ms 把整格半透明闪光色擦干净（中心一个软边圆向外扩），
    // 收束成与旧版一致的 3dp 边框；之后边框再按原逻辑 alpha 1→0 慢淡 10 秒。
    // 时间轴只推一条线性时钟，半径/染色 alpha/边框 alpha 全部由 TagFlashOverlay 的纯函数算出来——
    // 于是「某一刻应该长什么样」能被单测逐个采样钉住，不必起 Compose 测试。
    val flashClock = remember { Animatable(0f) }
    // item334：动画的启动键是**批次号**，不是颜色。
    // 旧实现以 flashColor 为键，而颜色只有 null/绿/红三种，同一张图同色连打两次标签时
    // 键不变 -> 协程不重启 -> 时钟仍停在第一次的时间轴上 -> 0.5 秒整格染色层整层不画，
    // 观感就是「这次没闪」。换成批次号后，每打一次标签都是一个新号，必定从头重播。
    LaunchedEffect(flashBatchId) {
        if (flashBatchId != null) {
            // 从头播：打新一批、滑回/复用同一格时 flashBatchId 由空变非空或换号，时钟归零重来。
            flashClock.snapTo(0f)
            flashClock.animateTo(
                targetValue = FLASH_TOTAL_MILLIS.toFloat(),
                animationSpec = tween(FLASH_TOTAL_MILLIS.toInt(), easing = LinearEasing)
            )
        } else {
            flashClock.snapTo(0f)
        }
    }
    val flashElapsed = flashClock.value.toLong()
    val flashSweep = TagFlashOverlay.sweepFraction(flashElapsed)
    val flashBorderColor = flashColor?.copy(alpha = TagFlashOverlay.borderAlpha(flashElapsed))

    Box(
        modifier = (if (interactive) pointerModifier else modifier.fillMaxWidth().forceSquare())
            .scale(animatedScale * if (isPressed) 0.97f else 1f)
            // 无障碍：多选模式下播报"已选中/未选中"
            .semantics {
                selected = isSelected
                stateDescription = if (isSelected) "已选中" else "未选中"
            }
            .clipToBounds()
            .then(if (flashBorderColor != null) Modifier.border(3.dp, flashBorderColor, RoundedCornerShape(4.dp)) else Modifier)
    ) {
        // 简化的图片加载逻辑
        if (image.isVideo) {
            // 视频处理 - 保持原有功能
            VideoContent(
                image = image,
                columnCount = columnCount,
                loadMode = loadMode,
                videoDuration = videoDuration,
                onDurationUpdate = { real ->
                    // 抽帧读到的时长也回填索引（下次滚回该格首帧即真实时长）
                    if (real.isNotBlank() && real != "--:--") videoDuration = real
                },
                onError = { imageLoadError = true }
            )
        } else {
            // 图片处理 - 使用简化的加载逻辑
            ImageContent(
                image = image,
                columnCount = columnCount,
                // 极速滚动档不发起新解码（已缓存的图照常直出）；停稳后自动恢复。
                allowNewDecode = interactive,
                decodeMode = loadMode
            )
        }
        
        // 标签闪光染色层：整格盖一层半透明闪光色（图仍看得见），中心一个软边圆向外扩，
        // 圆内是「没有闪光色的原图」，圆外仍是整格闪光色；0.5 秒时圆扩满，整格色完全消失。
        // 软边用径向渐变画（见 TagFlashOverlay），不用 Modifier.blur/RenderEffect：minSdk 26 下
        // 真模糊在 API<31 是空实现，只有渐变能保证全版本观感一致。
        //
        // **图层顺序硬约束**：图片 → 本层 → 选中遮罩(primary alpha) → 勾选角标。
        // 染色不许盖住勾选角标，所以角标必须画在它之后；这里只有绘制、没有 pointerInput，不拦触摸。
        if (flashColor != null && flashSweep < 1f) {
            val stainColor = flashColor
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(4.dp))
                    .drawBehind {
                        if (size.width <= 0f || size.height <= 0f) return@drawBehind
                        val maxRadius = TagFlashOverlay.halfDiagonal(size.width, size.height)
                        val softEdge = TagFlashOverlay.softEdgeWidth(size.width, size.height)
                        val circle = TagFlashOverlay.circleRadius(flashSweep, maxRadius, softEdge)
                        val stops = TagFlashOverlay.stainGradientStops(circle, maxRadius, softEdge)
                        val colorStops = Array(stops.size / 2) { i ->
                            stops[i * 2] to stainColor.copy(alpha = stops[i * 2 + 1])
                        }
                        drawRect(
                            brush = Brush.radialGradient(
                                *colorStops,
                                center = center,
                                radius = maxRadius,
                                tileMode = TileMode.Clamp
                            )
                        )
                    }
            )
        }

        // 选中高亮遮罩 - 保持原有UI效果
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.primary.copy(alpha = animatedAlpha))
        )
        
        // 选中状态指示器 - 保持原有UI。
        // **必须同时要求 isSelectionMode**：非多选态一律不画勾，即便 selectedImages 有残留
        // （退出/切后台时若清理有缝隙，也不会把"勾"带回界面——角标残留的兜底防线）。
        if (isSelectionMode && isSelected) {
            Icon(
                Icons.Filled.Check,
                contentDescription = "已选择",
                tint = Color.Blue,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(4.dp)
                    .size(20.dp)
                    .background(Color.White, shape = CircleShape)
            )
        }
        
        // 视频时长 - 不再用黑色底块托时间，改为"底部黑→透明渐变 + 白字贴左下角"。
        //
        // 为什么改：黑底块在缩略图上是一块突兀的矩形，且四条边都硬，和方形裁切的封面
        // 叠在一起很像"贴纸"。改成一整条自下而上的渐变，渐变顶端恰好越过文字上沿，
        // 既保证白字在浅色画面上仍然可辨，又不会在封面上留下可见的块边界。
        //
        // 渐变高度按文字行高推算（不写死像素），字号/行高变化时自动跟随；
        // 时间未知时显示 "--:--"，绝不显示 0:00（那会被当成真实时长）。
        if (image.isVideo && !imageLoadError && !image.isCloudOnly) {
            val labelStyle = TextStyle(
                color = Color.White,
                fontSize = MaterialTheme.typography.labelSmall.fontSize,
                fontWeight = FontWeight.Bold
            )
            // 渐变覆盖范围 = 文字高度 + 上下留白，略高于数字本身即可，不做整屏压暗。
            val gradientHeight = with(LocalDensity.current) {
                (labelStyle.fontSize.toDp() * 2.2f).coerceAtLeast(28.dp)
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(gradientHeight)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f))
                        )
                    )
            )
            Text(
                text = videoDuration,
                style = labelStyle,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 6.dp, bottom = 4.dp)
            )
        }
        
        // 视频图标 - 保持原有UI
        if (image.isVideo) {
            Icon(
                Icons.Filled.Menu, // 使用临时图标替代视频图标
                contentDescription = "视频",
                tint = Color.Red,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(16.dp)
            )
        }
        
        // 移动中旋转圈 - 与移动角标同位置；二者互斥（移动完成后才显示角标）
        if (showMovingSpinner && !showMovedBadge) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(20.dp)
                    .background(
                        color = Color.Black.copy(alpha = 0.6f),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndeterminate(
                    size = 12.dp,
                    strokeWidth = 1.5.dp,
                    colors = ProgressColors.monochrome(Color.White, trackAlpha = 0.25f)
                )
            }
        }

        // 云状态角标 - 左下角（避开右上"已移动"，右下"预览"）
        if (cloudBadge != null) {
            CloudStatusBadge(
                badge = cloudBadge,
                sizeDp = 16,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(4.dp)
            )
        }

        // 移动标记角标 - 右上角，回车箭头图标
        if (showMovedBadge) {
            // 原先这里是 animateFloatAsState(targetValue = 1f)：初值即 1f、永不变化，
            // 只会多挂一个动画和一次重组，视觉零变化，直接去掉、写死 alpha(1f)。
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(20.dp)
                    .alpha(1f)
                    .background(
                        color = Color.Black.copy(alpha = 0.6f),
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Reply,
                    contentDescription = "已移动",
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        
        // 多选模式下的预览按钮 - 显示在右下角，使用方块形状
        if (isSelectionMode && onPreviewClick != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .size(24.dp)
                    .background(
                        color = Color.Black.copy(alpha = 0.7f),
                        shape = RoundedCornerShape(4.dp) // 方块形状，圆角4dp
                    )
                    .pointerInput(Unit) {
                        // 使用 detectTapGestures 来完全拦截点击事件
                        detectTapGestures(
                            onPress = {
                                // 立即设置标志，防止父级响应点击
                                isPreviewButtonClicked = true
                                
                                // 尝试等待释放或取消
                                val success = tryAwaitRelease()
                                if (success) {
                                    // 点击成功，触发预览
                                    onPreviewClick(image)
                                }
                                
                                // 延迟重置标志，确保父级已完成事件处理
                                coroutineScope.launch {
                                    delay(100L)
                                    isPreviewButtonClicked = false
                                }
                            }
                        )
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = CustomIcons.Preview,
                    contentDescription = "预览",
                    tint = Color.White,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        // 临时展示图片：灰色流动虚线边框。
        // HOLD 档（快速甩动时）不驱动逐帧动画——无限动画在 HOLD 下仍每帧重绘 border，白白拖慢滚动。
        // 交互不变：HOLD 时只是虚线暂时不流动（dashPhase 固定 0f，仍画同样颜色/宽度/间隔的静态虚线）。
        if (isTemporary) {
            val animateBorder = loadMode != ScrollLoadMode.HOLD
            val dashPhase: Float = if (animateBorder) {
                val infiniteTransition = rememberInfiniteTransition(label = "tempBorder")
                val phase by infiniteTransition.animateFloat(
                    initialValue = 0f,
                    targetValue = 24f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(durationMillis = 800, easing = LinearEasing),
                        repeatMode = RepeatMode.Restart
                    ),
                    label = "dashPhase"
                )
                phase
            } else {
                0f
            }
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .drawBehind {
                        drawRoundRect(
                            color = StatusColors.Placeholder,
                            style = Stroke(
                                width = 3.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(
                                    floatArrayOf(8.dp.toPx(), 4.dp.toPx()),
                                    dashPhase
                                )
                            ),
                            cornerRadius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx())
                        )
                    }
            )
        }
    }
}

/**
 * 图片内容组件
 * 使用简化的加载逻辑
 */
@Composable
private fun ImageContent(
    image: ImageItem,
    columnCount: Int,
    allowNewDecode: Boolean = true,
    decodeMode: ScrollLoadMode = ScrollLoadMode.LOAD
) {
    val uriKey = image.uri.toString()

    // 图片格子：**始终立即加载**，不再按滚动速度闸门（HOLD/DEFERRED 不加载）。
    // 为什么改：按速度闸门在快滚时会整屏都是占位图标，用户观感就是"卡顿/加载感"。
    // 可见格子数量有界（一屏约 20 个），Coil 会在格子滑出时自动 cancel——不会像"滚动预取"那样堵队列。
    // （视频格子仍走各自的 loadMode 闸门：抽帧重，见 VideoContent。）
    //
    // **screenWidthDp 必须进 remember key**：解码边长由 SizeTierTable 按屏宽推导（见 SizeTierTable.applyScreen）。
    // 主界面声明了 configChanges，转屏后 Activity 不重建、`columnCount` 也可能不变（横竖屏同为该列数），
    // 若只以 columnCount 为 key，这里的旧尺寸会被永久记住 → 转屏后仍用竖屏档解码 → 放大发糊。
    // 带上屏宽后，转屏时 key 变化重算，与 MainActivity.onConfigurationChanged 里的 refresh 形成双保险
    // （后者可能在同一帧的 composition 之后才生效，这里保证组合期就拿对）。
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val imageSize = remember(columnCount, screenWidthDp) {
        SimpleImageEngine.getGridImageSize(columnCount)
    }

    // **单一调用点**：同一张图只有一个 PixelArtAsyncImage 实例。
    // 关键修复（双加载闪白）：此前用「if(everLoaded){ 画图; return } + if(started||everLoaded){ 画图 }」
    // 两处不同位置的调用点——图加载完 onLoaded 置 everLoaded=true 触发重组后，会切到**另一个**调用点，
    // Compose 视为新实例 → 内部 bitmap remember 归零 → 又变占位（白）→ 重新加载一遍，观感"清晰→白→再清晰"。
    // 现在只有一个调用点，状态不会被分支切换重置。
    Box(modifier = Modifier.fillMaxSize()) {
        PixelArtAsyncImage(
            model = image.uri,
            contentDescription = image.name ?: "图片",
            modifier = Modifier.fillMaxSize(),
            contentScale = if (image.isCloudOnly) ContentScale.Fit else ContentScale.Crop,
            targetSize = imageSize,
            // 小图只读不写磁盘（decode/本地IO本来就快，写盘只是放大I/O）；超大原图才写缓存
            diskCachePolicy = SimpleImageEngine.gridDiskCachePolicy(image.size),
            onLoaded = { markImageLoaded(uriKey) },
            // 极速滚动档不发起新解码；已缓存(同步缓存命中)的图仍首帧直出。
            allowNewDecode = allowNewDecode,
            // 解码并发配额：中/极速档只放 1 路，停稳回落时防止十几格同时解抢占帧时间。
            decodeMode = decodeMode
        )
    }
}

/**
 * 视频内容组件
 * 保持原有的视频处理功能
 */
@Composable
private fun VideoContent(
    image: ImageItem,
    columnCount: Int,
    loadMode: ScrollLoadMode,
    videoDuration: String,
    onDurationUpdate: (String) -> Unit,
    onError: () -> Unit
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    // 视频缩略图解码较重：只有 LOAD（停稳/慢速）才真正发起；DEFERRED/HOLD 不发起，等回到 LOAD 再补
    val decodeAllowed = loadMode == ScrollLoadMode.LOAD

    // 云端视频：本机无文件，MediaMetadataRetriever 解 yumocloud:// 必失败 → 必空白。
    // 改走 Coil 的 CloudImageFetcher（Graph /thumbnails 出服务端缩略图），并保留 decodeAllowed 门控，
    // 避免快滚时对每个云视频发 Graph 请求。
    if (MediaThumbPolicy.of(image) == ThumbSource.CLOUD_THUMB) {
        Box(modifier = Modifier.fillMaxSize()) {
            MediaPlaceholder(modifier = Modifier.fillMaxSize(), loading = false)
            if (decodeAllowed) {
                PixelArtAsyncImage(
                    model = image.uri,
                    contentDescription = image.name ?: "视频",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    diskCachePolicy = CachePolicy.READ_ONLY,
                )
            }
        }
        return
    }

    var fallbackThumbnail by remember { mutableStateOf<Bitmap?>(null) }
    var isLoading by remember(image.uri) { mutableStateOf(decodeAllowed) }

    // ---------------- 视频的低清一级（五级视觉降级管线） ----------------
    // 抽帧（MediaMetadataRetriever）单次几十到上百毫秒，且只在停稳档发起；此前滚动中
    // 一格视频既不抽帧也不取低清，整格就一直是「未加载占位」（色度模式下即洋红），
    // 慢速滚动也会整屏洋红。
    //
    // 现在把视频接进和图片同一条低清通路：系统 MediaStore 已经为视频生成过缩略图，
    // loadThumbnail 只需一次跨进程读（十几毫秒），代价远低于抽帧，因此**任何滚动档都取**。
    // 取到的低清按 (uri, 格宽) 存进与图片共用的低清缓存，网格预取器也会预先填好这一层。
    // 同 ImageContent：解码边长随屏宽变化，转屏（configChanges 下不重建 Activity）必须靠 key 触发重算。
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val videoTargetSize = remember(columnCount, screenWidthDp) { SimpleImageEngine.getGridImageSize(columnCount) }
    // 组合期同步命中：滚回/重进同一格时首帧直接是模糊真图，不再先闪一帧占位。
    var lowResThumb by remember(image.uri, videoTargetSize) {
        mutableStateOf(cachedImageFor(image.uri, videoTargetSize))
    }
    LaunchedEffect(image.uri, videoTargetSize) {
        if (lowResThumb != null) return@LaunchedEffect
        val got = withContext(Dispatchers.IO) {
            // 先查抽帧产出的磁盘缩略图：一次 PNG 解码（几毫秒），不跨进程、不抽帧。
            // 相册浏览过一次后这张表就填满了，重进/滚回都能秒出，这是首帧不再是整屏占位的关键。
            val disk = VideoThumbnailCache.getInstance(context).getThumbnail(image.uri)
            if (disk != null && !disk.isRecycled) {
                putLowResThumbnailCache(image.uri, videoTargetSize, disk)
                true
            } else {
                // 没有现成缩略图才走系统缩略图（MediaStore 要为视频现场抽帧，较重），
                // 且必须限流：整屏几十格同时抽帧会把单次耗时从十毫秒级推到上百毫秒。
                preloadLowResThumbnailThrottled(context, image.uri, videoTargetSize)
                false
            }
        }
        lowResThumb = cachedImageFor(image.uri, videoTargetSize)
        if (lowResThumb != null && got) isLoading = false
    }

    // 视频缩略图加载
    LaunchedEffect(image.uri, decodeAllowed) {
        if (!decodeAllowed) {
            isLoading = false
            return@LaunchedEffect
        }

        if (fallbackThumbnail != null) {
            isLoading = false
            return@LaunchedEffect
        }
        isLoading = true

        coroutineScope.launch(Dispatchers.IO) {
            try {
                val durationMs = VideoThumbnailHelper.getVideoDuration(context, image.uri)
                val bitmap = VideoThumbnailHelper.getVideoThumbnail(context, image.uri)

                withContext(Dispatchers.Main) {
                    onDurationUpdate(VideoThumbnailHelper.formatDuration(durationMs))
                    if (bitmap != null && !bitmap.isRecycled) {
                        fallbackThumbnail = bitmap
                        isLoading = false
                    } else {
                        onError()
                        isLoading = false
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onError()
                    isLoading = false
                }
            }
        }
    }

    // 色度验收：视频格与图片格用同一套口径（洋红=未加载占位，内容=缩略图已上屏）。
    // 视频走 MediaMetadataRetriever 独立路径、不经过 PixelArtAsyncImage，不在这里补点
    // 就完全不在探针统计里（整页视频相册会报"没有格子"）。
    if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
        // 有清晰帧或低清帧都算"已有内容"：低清是真实画面（模糊），不是未加载占位。
        val hasContent = (fallbackThumbnail != null && !fallbackThumbnail!!.isRecycled) ||
            lowResThumb != null
        com.example.yumoflatimagemanager.ui.performance.ChromaProbe
            .onCellDraw(image.uri, "video", !hasContent)
        DisposableEffect(image.uri) {
            onDispose {
                com.example.yumoflatimagemanager.ui.performance.ChromaProbe.onCellGone(image.uri)
            }
        }
    }

    val chromaBounds = if (com.example.yumoflatimagemanager.BuildConfig.CHROMA) {
        Modifier.onGloballyPositioned {
            val b = it.boundsInWindow()
            com.example.yumoflatimagemanager.ui.performance.ChromaProbe.onCellBounds(
                image.uri, b.left.toInt(), b.top.toInt(), b.right.toInt(), b.bottom.toInt()
            )
        }
    } else {
        Modifier
    }

    Box(modifier = Modifier.fillMaxSize().then(chromaBounds)) {
        when {
            fallbackThumbnail != null && !fallbackThumbnail!!.isRecycled -> {
                Image(
                    bitmap = fallbackThumbnail!!.asImageBitmap(),
                    contentDescription = image.name ?: "视频",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            }
            // 低清帧：已能从系统缩略图拿到真图，就不再算"未加载"。
            lowResThumb != null -> {
                Image(
                    bitmap = lowResThumb!!,
                    contentDescription = image.name ?: "视频",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                    // 低清放大到格宽，用平滑过滤，避免像素块边界
                    filterQuality = FilterQuality.Low
                )
            }
            decodeAllowed && isLoading -> {
                LoadingPlaceholder()
            }
            else -> {
                PlaceholderContent()
            }
        }
    }
}

/**
 * 占位符内容
 * 未加载格子的"空白"：完全透明、不加图标/底色，避免看起来像专门的占位符设计
 */
@Composable
private fun PlaceholderContent() {
    // 内容已确定没有图时也画静态占位，避免纯透明"空洞"看起来像渲染失败
    MediaPlaceholder(loading = false)
}

/**
 * 加载中占位符
 */
@Composable
private fun LoadingPlaceholder() {
    // 统一占位组件：中性底 + 呼吸动画，替代原先的 VideoFile 单体图标
    MediaPlaceholder(loading = true)
}

