package com.example.yumoflatimagemanager.ui.components

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.media.SimpleImageEngine
import com.example.yumoflatimagemanager.media.SizeTierTable
import com.example.yumoflatimagemanager.media.VideoThumbnailCache
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * 守「转屏后按新屏宽重算解码目标尺寸」这条不变量（坑2）。
 *
 * ## 缺陷面
 * 解码边长写成 `remember(columnCount) { SimpleImageEngine.getGridImageSize(columnCount) }`。
 * 主界面声明了 `configChanges`，转屏时 Activity **不重建**；若横竖屏**同为该列数**，
 * `columnCount` 不变 → `remember` 永久返回转屏前（竖屏更小）的解码边长 → 格子仍按竖屏档
 * 解码再放大到横屏格宽，肉眼发糊。不崩不报错，最难发现。修法是让 `screenWidthDp` 也进 key。
 *
 * ## 关键前提（本用例成立的必要条件，别删）
 * `SimpleImageEngine.getGridImageSize()` → `SizeTierTable.gridPx()`，而 `SizeTierTable`
 * **只读 `context.resources.displayMetrics`，不读 `LocalConfiguration`**。因此只改
 * `LocalConfiguration.screenWidthDp` 时，remember 块即便重算也返回**同一个 Int**，外部零可观测
 * 差异 → 测不出来。所以本用例必须**同时**驱动两样，与真实转屏一致（转屏时两者都变）：
 *   1. `LocalConfiguration.screenWidthDp` —— remember 的 key；
 *   2. `SizeTierTable.refresh(app)` 的档位值 —— 让重算结果真的不同。
 *
 * ## 覆盖范围（如实标注）
 * - 锚点1 `SimplifiedImageCard.kt` `ImageContent`（`remember(columnCount, screenWidthDp)`）：**行为断言**；
 * - 锚点2 `SimplifiedImageCard.kt` `VideoContent`（`videoTargetSize` 同形）：**行为断言**；
 * - 锚点3 `GridLowResPreloader.kt`（`targetSize` 同形）：**源码守卫，非行为测试**。
 *   理由：要行为驱动它必须构造真实 `LazyGridState` 且有**视口外**格子（可视区内的格子由格子
 *   自己取图，预取器会 `continue` 跳过），成本高且易受布局时序影响；故按下述注释所述，仅守
 *   remember key 不被回退，不验证运行时行为。
 *
 * ## 探针
 * `cachedImageFor(model, targetSize)` 读的是 `PixelArtAsyncImage` 的已解码同步缓存
 * （生产真实写入点 `decodedBitmapCache.put("$model|$targetSize", ...)`），能反映「卡片到底按
 * 哪个 size 解了码」。解码走 `FastLocalThumbDecoder` 真解：**必须用 JPEG**（PNG 在 Robolectric
 * 下写出体积会超 `decode()` 的 8MB 整读上限而返回 null）。
 *
 * ## 变异判定
 * 三处 key 退回 `remember(columnCount)` 后，横屏 size 的缓存键永远不会出现 →
 * 本用例抛**断言失败**（不是 `ComposeTimeoutException`）。竖屏那段先单独验证「解码基建能跑通」，
 * 所以失败信息能自证「不是基建假红，而是 targetSize 未随屏宽重算」。
 */
@RunWith(RobolectricTestRunner::class)
class SimplifiedImageCardRotationTargetSizeTest {

    companion object {
        // 与 compat/MultiSdkCompatMatrixTest.kt 同款四锚点：夹住本项目 minSdk=26 到 target=36 的分叉区间。
        private const val SDK_O = Build.VERSION_CODES.O // API 26
        private const val SDK_Q = Build.VERSION_CODES.Q // API 29
        private const val SDK_T = Build.VERSION_CODES.TIRAMISU // API 33
        private const val SDK_BAKLAVA = Build.VERSION_CODES.BAKLAVA // API 36

        /**
         * 1080×2340、density=2.75 屏上的 2..8 列档位**固定基准值**。
         *
         * 由 `SizeTierTable.applyScreen` 的纯计算得出：spacingPx = round(4×2.75) = 11，
         * `cellPx = (1080 − (cols−1)×11) / cols`，`档位 = round(cellPx × 1.3)`。
         * 这是四条 SDK 用例共享的同一份期望——若某个 SDK 上算出不同值，说明档位计算被
         * 掺入了版本分支，对应的那一格必红。
         */
        private val EXPECTED_TIERS_1080P = listOf(695, 458, 340, 269, 222, 188, 163) // cols 2..8
    }

    @get:Rule
    val compose = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        SizeTierTable.resetForTest()
        // 视频低清探针依赖这个单例（内存+磁盘缓存跨用例共享），先清空避免串味
        runCatching { VideoThumbnailCache.getInstance(app).clearCache() }
    }

    @After
    fun tearDown() {
        SizeTierTable.resetForTest()
        runCatching { VideoThumbnailCache.getInstance(app).clearCache() }
    }

    /** 改屏幕像素并重算档位表——与真实转屏时 MainActivity.onConfigurationChanged 里做的事一致。 */
    private fun setScreenAndRefresh(widthPx: Int, heightPx: Int) {
        val dm = app.resources.displayMetrics
        dm.widthPixels = widthPx
        dm.heightPixels = heightPx
        SizeTierTable.refresh(app)
    }

    /** 按像素宽换算出 dp 屏宽，构造一份只用于驱动 remember key 的 Configuration。 */
    private fun configFor(widthPx: Int, heightPx: Int): Configuration {
        val density = app.resources.displayMetrics.density
        return Configuration().apply {
            screenWidthDp = (widthPx / density).toInt()
            screenHeightDp = (heightPx / density).toInt()
        }
    }

    /** 造一张真能解码的 JPEG 临时文件（PNG 在 Robolectric 下不可靠，见类注释）。 */
    private fun tempJpeg(prefix: String): File {
        val file = File.createTempFile(prefix, ".jpg")
        val src = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888).apply {
            eraseColor(Color.RED)
        }
        file.outputStream().use { out -> src.compress(Bitmap.CompressFormat.JPEG, 90, out) }
        return file
    }

    /** 轮询等某 (uri,size) 的解码结果进同步缓存；**超时返回 false，绝不外抛超时异常**。 */
    private fun awaitCached(uri: Uri, size: Int, timeoutMs: Long): Boolean =
        try {
            compose.waitUntil(timeoutMs) { cachedImageFor(uri, size) != null }
            true
        } catch (e: ComposeTimeoutException) {
            false
        }

    // ==================== 锚点1：ImageContent ====================

    @Test
    fun `图片格转屏后按新屏宽重算解码目标尺寸`() {
        val file = tempJpeg("gridrotate")
        try {
            val uri = Uri.fromFile(file)
            val image = ImageItem(id = "img-1", uri = uri, albumId = "album-1")

            // —— 竖屏 ——
            setScreenAndRefresh(1080, 2340)
            val portraitSize = SimpleImageEngine.getGridImageSize(4)
            var cfg by mutableStateOf(configFor(1080, 2340))

            compose.setContent {
                CompositionLocalProvider(LocalConfiguration provides cfg) {
                    Box(modifier = Modifier.width(200.dp)) {
                        SimplifiedImageCard(
                            image = image,
                            onImageClick = {},
                            onImageLongClick = {},
                            isSelected = false,
                            isSelectionMode = false,
                            columnCount = 4,
                        )
                    }
                }
            }
            compose.waitForIdle()

            // 第一步：证明「解码基建在 Robolectric 下真的能跑通」（否则后面的红是基建假红）
            if (!awaitCached(uri, portraitSize, 20_000)) {
                fail(
                    "基线失败：竖屏 size=$portraitSize 的解码结果 20s 内未进入同步缓存。"
                        + "说明 Robolectric 解码基建没跑通，本用例无法判定 remember key 问题（非被测缺陷）。"
                )
            }

            // —— 转屏（横屏）：同时改屏宽 key 与档位值 ——
            setScreenAndRefresh(2340, 1080)
            val landscapeSize = SimpleImageEngine.getGridImageSize(4)
            // 前提校验：两种屏宽下 4 列档位确实不同，否则本用例根本没有可观测差异
            assertThat(landscapeSize).isNotEqualTo(portraitSize)
            compose.runOnIdle { cfg = configFor(2340, 1080) }
            compose.waitForIdle()

            // 第二步：横屏 size 必须出现 = imageSize 按新屏宽重算了。
            // 不写 waitUntil 裸调用：超时要变成**断言失败**并自证不是基建问题。
            if (!awaitCached(uri, landscapeSize, 20_000)) {
                fail(
                    "竖屏 size=$portraitSize 已解出（说明解码基建正常），但横屏 size=$landscapeSize 的解码结果"
                        + "从未出现。两种可能：①横屏未被重组/未解码（检查 runOnIdle 改 cfg 后是否少了 waitForIdle）；"
                        + "②ImageContent 的 remember key 未包含 screenWidthDp（被回退成 remember(columnCount)），"
                        + "转屏后 imageSize 未重算，targetSize 仍停在竖屏档。"
                )
            }
        } finally {
            file.delete()
        }
    }

    // ==================== 锚点2：VideoContent ====================

    @Test
    fun `视频格转屏后按新屏宽重算视频低清目标尺寸`() {
        val file = tempJpeg("videorotate")
        try {
            val uri = Uri.fromFile(file)
            // isVideo=true 且非云 → MediaThumbPolicy 落 LOCAL_VIDEO_FRAME，走 VideoContent 的非云分支，
            // 该分支才有 videoTargetSize 这处 remember。
            val image = ImageItem(id = "vid-1", uri = uri, isVideo = true, albumId = "album-1")

            // 预灌视频缩略图：VideoContent 的 LaunchedEffect 会走
            // VideoThumbnailCache.getInstance(ctx).getThumbnail(uri) → 命中后
            // putLowResThumbnailCache(uri, videoTargetSize) 写入低清缓存（key = "$uri|$size"）。
            val thumb = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.BLUE)
            }
            VideoThumbnailCache.getInstance(app).putThumbnail(uri, thumb)

            // —— 竖屏 ——
            setScreenAndRefresh(1080, 2340)
            val portraitSize = SimpleImageEngine.getGridImageSize(4)
            var cfg by mutableStateOf(configFor(1080, 2340))

            compose.setContent {
                CompositionLocalProvider(LocalConfiguration provides cfg) {
                    Box(modifier = Modifier.width(200.dp)) {
                        SimplifiedImageCard(
                            image = image,
                            onImageClick = {},
                            onImageLongClick = {},
                            isSelected = false,
                            isSelectionMode = false,
                            columnCount = 4,
                        )
                    }
                }
            }

            if (!awaitCached(uri, portraitSize, 20_000)) {
                fail(
                    "基线失败：竖屏视频低清 size=$portraitSize 20s 内未进入低清缓存。"
                        + "说明预先灌入的缩略图没走到 VideoContent 的低清通路，本用例无法判定 key 问题（非被测缺陷）。"
                )
            }

            // —— 转屏（横屏） ——
            setScreenAndRefresh(2340, 1080)
            val landscapeSize = SimpleImageEngine.getGridImageSize(4)
            assertThat(landscapeSize).isNotEqualTo(portraitSize)
            compose.runOnIdle { cfg = configFor(2340, 1080) }
            compose.waitForIdle()

            if (!awaitCached(uri, landscapeSize, 20_000)) {
                fail(
                    "竖屏视频 size=$portraitSize 已写入低清缓存（说明取图通路正常），但横屏 size=$landscapeSize"
                        + " 从未出现。两种可能：①横屏未被重组/未解码（检查 runOnIdle 改 cfg 后是否少了 waitForIdle）；"
                        + "②VideoContent 的 videoTargetSize 的 remember key 未包含 screenWidthDp"
                        + "（被回退成 remember(columnCount)），转屏后 videoTargetSize 未重算，低清仍写进竖屏尺寸键。"
                )
            }
        } finally {
            file.delete()
        }
    }

    // ==================== 锚点4：档位计算与 SDK 版本无关（SDK 矩阵·纯计算） ====================

    /**
     * **SDK 矩阵·纯算术守卫**：同一块屏在 API 26/29/33/36 上算出的解码目标档位必须逐值相等。
     *
     * 为什么是一条**纯计算**用例而不是给上面两个真解码 `@Test` 挂 `@Config`：
     *  - `SimpleImageEngine.getGridImageSize` → `SizeTierTable.gridPx`，其计算路径
     *    (`SizeTierTable`/`SimpleImageEngine`/`FastLocalThumbDecoder`/`VideoThumbnailCache`)
     *    **全程无 `Build.VERSION.SDK_INT` 分支**（已核），故四档恒同；
     *  - 给真解码用例挂 `@Config` 会让 Robolectric 在 26/29/33 上真解 JPEG，而 JPEG `BitmapFactory`
     *    shadow 的跨 SDK 行为未证明（目前仅 SDK36 跑通）→ 引入 J7 的脆弱性、把一条逻辑回归
     *    误报成"低版本解码器坏"。此处只跑算术，规避该噪声。
     *
     * 反例：若将来有人把某个档位计算塞进 `if (SDK_INT >= X)`，对应 SDK 那一格就会算出不同值 → 红。
     */
    @Test
    @Config(sdk = [SDK_O, SDK_Q, SDK_T, SDK_BAKLAVA])
    fun `解码目标档位计算在各 SDK 上逐值一致`() {
        val dm = app.resources.displayMetrics
        dm.widthPixels = 1080
        dm.heightPixels = 2340
        dm.density = 2.75f
        SizeTierTable.resetForTest()
        SizeTierTable.refresh(app)

        val actual = (2..8).map { SimpleImageEngine.getGridImageSize(it) }
        assertThat(actual).isEqualTo(EXPECTED_TIERS_1080P)
    }

    // ==================== 锚点3：GridLowResPreloader（源码守卫） ====================

    /**
     * **源码守卫，非行为测试**。
     *
     * 此处受「需要真实 LazyGridState 且有视口外格子」的驱动成本限制，仅守 `remember` key
     * 不被回退，**不验证运行时行为**。行为层面的等价不变量已由锚点1/2 在 SimplifiedImageCard
     * 上以真实解码+缓存探针覆盖。
     */
    @Test
    fun `源码守卫_低清预取器的 remember key 不得退回只按列数`() {
        val src = readSource("app/src/main/java/com/example/yumoflatimagemanager/ui/components/GridLowResPreloader.kt")

        assertThat(src).contains("remember(columnCount, screenWidthDp)")
        // 反向断言：不允许出现裸 remember(columnCount)（不带屏宽 key）的回退形态
        val bareRemember = Regex("""remember\(\s*columnCount\s*\)""")
        assertThat(bareRemember.containsMatchIn(src)).isFalse()
        // screenWidthDp 必须真的被读取（不能只是 key 里写了个未赋值的名字）
        assertThat(src).contains("LocalConfiguration.current.screenWidthDp")
    }

    /**
     * 读源码文本。
     *
     * Robolectric 测试进程的 cwd 可能是**模块目录**（`app`）也可能是**仓库根**，不同环境不同，
     * 故两种相对路径都试；找不到就抛 `AssertionError` 并打印 cwd 自证——**不静默跳过**
     * （静默跳过等于假绿）。
     */
    private fun readSource(repoRelative: String): String {
        val candidates = listOf(
            // cwd = app 模块目录
            File(repoRelative.removePrefix("app/")),
            // cwd = 仓库根
            File(repoRelative),
        )
        val hit = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError(
                "找不到源码 $repoRelative。cwd=${File("").absolutePath}，"
                    + "已试：${candidates.joinToString { it.path }}"
            )
        return hit.readText()
    }
}
