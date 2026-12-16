package com.example.yumoflatimagemanager.compat

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.os.Vibrator
import android.os.VibratorManager
import android.view.View
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.example.yumoflatimagemanager.data.local.MediaStoreQueries
import com.example.yumoflatimagemanager.permissions.PartialMediaAccessHelper
import com.example.yumoflatimagemanager.ui.components.PhotoViewerActivity
import com.example.yumoflatimagemanager.utils.StoragePathCompat
import com.example.yumoflatimagemanager.utils.VibrationHelper
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * Android 8→16（API 26→36）兼容改造的「多 SDK 矩阵」回归测试。
 *
 * 为什么要做：
 * 这批改动把裸 Android API 换成 AndroidX Compat、补了清单声明、修了前台服务。
 * 单点单测只在自己的 SDK 上绿，换一个 SDK 就可能踩到版本分支。
 * 这里用 @Config(sdk=[...]) 把同一批兼容行为在矩阵上逐格跑一遍，
 * 每条断言都能被一个反例证伪（不是同义反复）：
 * 若有人把行为分支改回旧写法、把 Compat 换回裸 API、或把版本分界写错，对应格必红。
 *
 * 四个锚点（@Config 在方法上标注，同一条用例在四档各跑一遍）：
 *  - API 26（Android 8.0，minSdk）：低版本兼容分支、非粘性 IMMERSIVE、无部分授权语义
 *  - API 29（Android 10，Q）：分区存储分界——恰在此档起 selection 走 RELATIVE_PATH
 *  - API 33（Android 13，T）：细粒度媒体权限档、部分授权语义尚未引入
 *  - API 36（Android 16）：R+/S+ 新路径——TransientBarsBySwipe、VibratorManager、部分授权判定
 * 四档恰好夹住本批改动的所有分叉版本界（Q=29、R=30、S=31、34 部分授权），
 * 中间档 29/33 各自钉住一条分界的「恰好这一侧」，只测两端无法证明中间行为正确。
 *
 * 首次运行时若本机缓存缺 API 29/33 的 android-all jar，
 * Robolectric 会按 app/build.gradle.kts 里配置的阿里云镜像自动下载（一次性）。
 *
 * 不带 Roborazzi 截图：本矩阵只验逻辑与 API 行为，不做视觉/像素比对。
 */
@RunWith(RobolectricTestRunner::class)
class MultiSdkCompatMatrixTest {

    companion object {
        private const val SDK_O = Build.VERSION_CODES.O // API 26
        private const val SDK_Q = Build.VERSION_CODES.Q // API 29
        private const val SDK_T = Build.VERSION_CODES.TIRAMISU // API 33
        private const val SDK_BAKLAVA = Build.VERSION_CODES.BAKLAVA // API 36

        /** 矩阵四锚点：每个 @Test 都在这一组 SDK 上各跑一遍。 */
        private val MATRIX = intArrayOf(SDK_O, SDK_Q, SDK_T, SDK_BAKLAVA)
    }

    // ---------------------------------------------------------------------
    // 1. StoragePathCompat.getPublicDirectory：各 SDK 都返回非空且落在期望目录
    //    （改造点：FileOperationManager「相机/截图/视频」系统相册路径改走它）
    //    反例：若把 DCIM/PICTURES 映射写反、或返回空，断言即红。
    // ---------------------------------------------------------------------

    @Test
    @Config(sdk = [SDK_O, SDK_Q, SDK_T, SDK_BAKLAVA])
    fun `公共目录解析到期望目录`() {
        val ctx = RuntimeEnvironment.getApplication()
        val dcim = StoragePathCompat.getPublicDirectory(ctx, Environment.DIRECTORY_DCIM)
        assertThat(dcim.absolutePath).isNotEmpty()
        assertThat(dcim.absolutePath).endsWith("DCIM")

        val pictures = StoragePathCompat.getPublicDirectory(ctx, Environment.DIRECTORY_PICTURES)
        assertThat(pictures.absolutePath).isNotEmpty()
        assertThat(pictures.absolutePath).endsWith("Pictures")
    }

    // ---------------------------------------------------------------------
    // 2. VibrationHelper：各 SDK 都真的震了（不是「不抛异常」了事）
    //    （改造点：删掉 >=O 判断——minSdk 26 恒可用 VibrationEffect；
    //      S+ 走 VibratorManager.defaultVibrator，S 以下走 VIBRATOR_SERVICE）
    //    断言方式：用与生产代码完全相同的取值路径拿到 Vibrator，
    //    再用 Robolectric ShadowVibrator 记录的真实调用（是否震动 + 毫秒数）断言。
    //    反例：①把 VibratorManager 路径放到 S 以下 → API26/29 上
    //    VIBRATOR_MANAGER_SERVICE 返回 null → 完全没震 → 红；
    //    ②把时长/振幅接错（如长按 20ms、选 50ms）→ 毫秒数不符 → 红。
    // ---------------------------------------------------------------------

    /** 与 VibrationHelper.getVibrator 同一条版本分流路径取值，用于断言「生产代码拿到的那个 vibrator」。 */
    private fun vibratorWithSameBranchAsProduction(ctx: Context): Vibrator? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }

    @Test
    @Config(sdk = [SDK_O, SDK_Q, SDK_T, SDK_BAKLAVA])
    fun `震动时长正确`() {
        val ctx = RuntimeEnvironment.getApplication()
        val vibrator = vibratorWithSameBranchAsProduction(ctx)
        // 无论哪个 SDK，都必须能经生产同款路径拿到 vibrator——拿不到就等于震动反馈整个丢了
        assertThat(vibrator).isNotNull()
        val shadow = Shadows.shadowOf(vibrator!!)

        VibrationHelper.performLongPressVibration(ctx)
        assertThat(shadow.isVibrating()).isTrue()
        assertThat(shadow.getMilliseconds()).isEqualTo(50L)

        VibrationHelper.performSelectionVibration(ctx)
        assertThat(shadow.isVibrating()).isTrue()
        assertThat(shadow.getMilliseconds()).isEqualTo(20L)

        ShadowLooper.idleMainLooper()
    }

    // ---------------------------------------------------------------------
    // 3. PhotoViewerActivity 沉浸式 behavior 版本分流（P0 修复项）
    //    （改造点：hideSystemUI 里 systemBarsBehavior 按版本分流——
    //      R=30+ 用 SHOW_TRANSIENT_BARS_BY_SWIPE，R 以下用 BEHAVIOR_DEFAULT）
    //    反例：若改回「一律 BY_SWIPE」或分流条件写错，
    //    API26/API29 格读到的会是 BY_SWIPE 而非 DEFAULT → 红。
    //    说明：Activity 用空 Intent 拉起（无待看图片列表，onCreate 走空列表早退，
    //    不会触碰真实解码），仅验窗口沉浸式设置本身。
    // ---------------------------------------------------------------------

    @Test
    @Config(sdk = [SDK_O, SDK_Q, SDK_T, SDK_BAKLAVA])
    fun `沉浸式behavior按版本分界`() {
        val activity = Robolectric.buildActivity(
            PhotoViewerActivity::class.java,
            Intent(RuntimeEnvironment.getApplication(), PhotoViewerActivity::class.java)
        ).setup().get()
        activity.javaClass.getDeclaredMethod("hideSystemUI")
            .apply { isAccessible = true }.invoke(activity)
        ShadowLooper.idleMainLooper()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // R(30)+：Impl30 能读回真实 behavior，应为 TransientBarsBySwipe
            val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            assertThat(controller.systemBarsBehavior)
                .isEqualTo(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE)
        } else {
            // R 以下：Impl20 的 getSystemBarsBehavior() 是死值（恒返回 0），
            // 读不回来真实 behavior，必须直接验它在 View 上落的 systemUiVisibility 标志。
            // 原实现（非粘性影院）：IMMERSIVE(2048) + HIDE_NAVIGATION + FULLSCREEN。
            // 反例：若有人改回「一律 SHOW_TRANSIENT_BARS_BY_SWIPE」，
            // Impl20 会落 IMMERSIVE_STICKY(4096) 并清掉 2048 —— 下面断言立刻红。
            @Suppress("DEPRECATION")
            val flags = activity.window.decorView.systemUiVisibility
            assertThat(flags and View.SYSTEM_UI_FLAG_IMMERSIVE).isNotEqualTo(0)
            assertThat(flags and View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY).isEqualTo(0)
            assertThat(flags and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION).isNotEqualTo(0)
            assertThat(flags and View.SYSTEM_UI_FLAG_FULLSCREEN).isNotEqualTo(0)
        }
    }

    // ---------------------------------------------------------------------
    // 4. MediaStoreQueries.selectionFor：Q(29)+ 用 RELATIVE_PATH，Q 以下用 _DATA
    //    这里用真实锚点 26/29/33/36 各跑一遍，覆盖 Q 分界两侧的活体行为
    //    （29 正是「恰好走 RELATIVE_PATH」的第一档）。
    //    反例：若把 Q 分界改成别的版本，29 格会返回 _data 而非 relative_path → 红。
    // ---------------------------------------------------------------------

    @Test
    @Config(sdk = [SDK_O, SDK_Q, SDK_T, SDK_BAKLAVA])
    fun `media selection按Q分界`() {
        val (selection, args) = MediaStoreQueries.selectionFor(
            sdkInt = Build.VERSION.SDK_INT,
            path = "/storage/emulated/0/DCIM/Camera/a.jpg",
            displayName = "a.jpg"
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            assertThat(selection).contains("relative_path")
            assertThat(args).asList().containsExactly("DCIM/Camera/", "a.jpg")
        } else {
            // Q 以下使用 MediaColumns.DATA（其列字符串大小写随 SDK 版本定义，可能是 _data 或 _DATA），
            // 且 selectionArg 就是完整文件绝对路径
            assertThat(selection.lowercase()).contains("_data")
            assertThat(args).asList().containsExactly("/storage/emulated/0/DCIM/Camera/a.jpg")
        }
    }

    // ---------------------------------------------------------------------
    // 5. PartialMediaAccessHelper：跨 SDK 部分授权判定
    //    （改造点：新增 helper，SDK<34 必须恒 false 的硬边界）
    //    在 26/29/33 三档都应 false，仅 36 为 true。
    //    反例：若把 34 分界挪错（写成 33 或 30），33 格会判 true → 红。
    // ---------------------------------------------------------------------

    @Test
    @Config(sdk = [SDK_O, SDK_Q, SDK_T, SDK_BAKLAVA])
    fun `部分授权判定按34分界`() {
        val expected = Build.VERSION.SDK_INT >= 34
        assertThat(
            PartialMediaAccessHelper.isPartialAccess(
                sdkInt = Build.VERSION.SDK_INT,
                fullImagesGranted = false,
                fullVideoGranted = false,
                visualUserSelectedGranted = true
            )
        ).isEqualTo(expected)
    }

    // ---------------------------------------------------------------------
    // 6. 精确边界（纯函数，钉死「恰好等于分界值」两侧各一格，与活体 SDK 无关）
    //    Q 分界：28 走 _DATA / 29 走 RELATIVE_PATH；34 分界：33 非部分 / 34 部分。
    //    反例：把 >= 写成 > 或分界常数写错，恰好这两格会红。
    // ---------------------------------------------------------------------

    @Test
    fun `Q分界两侧各走对应列`() {
        val q = MediaStoreQueries.selectionFor(29, "/storage/emulated/0/DCIM/Camera/a.jpg", "a.jpg")
        val p = MediaStoreQueries.selectionFor(28, "/storage/emulated/0/DCIM/Camera/a.jpg", "a.jpg")
        assertThat(q.first).contains("relative_path")
        assertThat(p.first.lowercase()).contains("_data")
    }

    @Test
    fun `34分界两侧部分授权判定`() {
        val at34 = PartialMediaAccessHelper.isPartialAccess(34, false, false, true)
        val at33 = PartialMediaAccessHelper.isPartialAccess(33, false, false, true)
        assertThat(at34).isTrue()
        assertThat(at33).isFalse()
    }
}
