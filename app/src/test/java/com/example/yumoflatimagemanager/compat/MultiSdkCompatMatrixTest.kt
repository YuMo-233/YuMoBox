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
 * 单点单测只在自己的 SDK 上绿，换一个 SDK 就可能踩到版本分支
 * （R 以下沉浸式 behavior 分支、Q 以下 _DATA selection、S 以下 VibratorManager 路径）。
 * 这里用 @Config(sdk=[...]) 把同一批兼容行为在矩阵上逐格跑一遍，
 * 每条断言都能被一个反例证伪（不是同义反复）：
 * 若有人把行为分支改回旧写法、把 Compat 换回裸 API、或把版本分界写错，对应格必红。
 *
 * SDK 列表依据：
 * Robolectric 4.17 的 DefaultSdkProvider 声明支持 23~37（含 12.1=API32）。
 * 本机 Gradle/Maven 缓存目前只落了「API 36」那份 android-all 框架 jar
 * （其余 SDK 首次运行需联网到阿里云镜像按格下载），因此矩阵固定取两个锚点：
 *  - API 36（缓存命中，覆盖 Q/R/S 以上新路径）
 *  - API 26（minSdk，覆盖各改动「低版本兼容分支」）
 * 两者恰好夹住本批改动所有分叉版本界（Q=29、R=30、S=31）。
 *
 * 不带 Roborazzi 截图：本矩阵只验逻辑与 API 行为，不做视觉/像素比对。
 */
@RunWith(RobolectricTestRunner::class)
class MultiSdkCompatMatrixTest {

    companion object {
        // 缓存里真实存在的那份框架 jar 对应 API 36（Build.VERSION_CODES.BAKLAVA）
        private const val CACHED_SDK = Build.VERSION_CODES.BAKLAVA // API 36
        private const val MIN_SDK = Build.VERSION_CODES.O // API 26
    }

    // ---------------------------------------------------------------------
    // 1. StoragePathCompat.getPublicDirectory：各 SDK 返回非空且落在期望目录
    //    （改造点：FileOperationManager「相机/截图/视频」系统相册路径改走它）
    //    反例：若把 DCIM/PICTURES 映射写反、或返回空，断言即红。
    // ---------------------------------------------------------------------

    @Test
    @Config(sdk = [CACHED_SDK])
    fun `API36 公共目录解析到DCIM`() {
        val ctx = RuntimeEnvironment.getApplication()
        val dir = StoragePathCompat.getPublicDirectory(ctx, Environment.DIRECTORY_DCIM)
        assertThat(dir.absolutePath).isNotEmpty()
        assertThat(dir.absolutePath).endsWith("DCIM")
    }

    @Test
    @Config(sdk = [MIN_SDK])
    fun `API26 公共目录解析到Pictures`() {
        val ctx = RuntimeEnvironment.getApplication()
        val dir = StoragePathCompat.getPublicDirectory(ctx, Environment.DIRECTORY_PICTURES)
        assertThat(dir.absolutePath).isNotEmpty()
        assertThat(dir.absolutePath).endsWith("Pictures")
    }

    // ---------------------------------------------------------------------
    // 2. VibrationHelper：低/高 SDK 都真的震了（不是「不抛异常」了事）
    //    （改造点：删掉 >=O 判断——minSdk 26 恒可用 VibrationEffect；
    //      S+ 走 VibratorManager.defaultVibrator，S 以下走 VIBRATOR_SERVICE）
    //    断言方式：用与生产代码完全相同的取值路径拿到 Vibrator，
    //    再用 Robolectric ShadowVibrator 记录的真实调用（是否震动 + 毫秒数）断言。
    //    反例：①把 VibratorManager 路径放到 S 以下 → API26 上
    //    VIBRATOR_MANAGER_SERVICE 返回 null → 完全没震 → isVibrating 为 false → 红；
    //    ②把时长/振幅接错（如长按 20ms、选 50ms）→ 毫秒数不符 → 红；
    //    ③震动被 try/catch 之外的条件提前 return → 没震 → 红。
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
    @Config(sdk = [CACHED_SDK])
    fun `API36 长按与选中震动时长正确`() {
        val ctx = RuntimeEnvironment.getApplication()
        val vibrator = vibratorWithSameBranchAsProduction(ctx)
        // 高版本必须先能经 VibratorManager 拿到 vibrator——拿不到就等于震动反馈整个丢了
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

    @Test
    @Config(sdk = [MIN_SDK])
    fun `API26 长按与选中震动时长正确`() {
        val ctx = RuntimeEnvironment.getApplication()
        val vibrator = vibratorWithSameBranchAsProduction(ctx)
        // 低版本走 VIBRATOR_SERVICE，同样必须拿得到
        assertThat(vibrator).isNotNull()
        val shadow = Shadows.shadowOf(vibrator!!)
        assertThat(shadow.isVibrating()).isFalse()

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
    //      R+ 用 SHOW_TRANSIENT_BARS_BY_SWIPE，R 以下用 BEHAVIOR_DEFAULT）
    //    反例：若改回「一律 BY_SWIPE」或分流条件写错，API26 格
    //    读到的 behavior 会是 BY_SWIPE 而非 DEFAULT → 红。
    //    说明：Activity 用空 Intent 拉起（无待看图片列表，onCreate 走空列表早退，
    //    不会触碰真实解码），仅验窗口沉浸式设置本身。
    // ---------------------------------------------------------------------

    @Test
    @Config(sdk = [CACHED_SDK])
    fun `API36 沉浸式behavior为TransientBarsBySwipe`() {
        val activity = Robolectric.buildActivity(
            PhotoViewerActivity::class.java,
            Intent(RuntimeEnvironment.getApplication(), PhotoViewerActivity::class.java)
        ).setup().get()
        activity.javaClass.getDeclaredMethod("hideSystemUI")
            .apply { isAccessible = true }.invoke(activity)
        val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        assertThat(controller.systemBarsBehavior)
            .isEqualTo(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE)
    }

    @Test
    @Config(sdk = [MIN_SDK])
    fun `API26 沉浸式保持非粘性IMMERSIVE`() {
        val activity = Robolectric.buildActivity(
            PhotoViewerActivity::class.java,
            Intent(RuntimeEnvironment.getApplication(), PhotoViewerActivity::class.java)
        ).setup().get()
        activity.javaClass.getDeclaredMethod("hideSystemUI")
            .apply { isAccessible = true }.invoke(activity)
        ShadowLooper.idleMainLooper()
        // 注意：Compat 的 Impl20.getSystemBarsBehavior() 是死值（恒返回 0），
        // R 以下读不回来真实 behavior，必须直接验它在 View 上落的 systemUiVisibility 标志。
        // 原实现（API<30 非粘性影院）：IMMERSIVE(2048) + HIDE_NAVIGATION + FULLSCREEN。
        // 反例：若有人改回「一律 SHOW_TRANSIENT_BARS_BY_SWIPE」，Impl20 会落
        // IMMERSIVE_STICKY(4096) 并清掉 2048 —— 下面两条断言立刻红。
        @Suppress("DEPRECATION")
        val flags = activity.window.decorView.systemUiVisibility
        assertThat(flags and View.SYSTEM_UI_FLAG_IMMERSIVE).isNotEqualTo(0)
        assertThat(flags and View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY).isEqualTo(0)
        assertThat(flags and View.SYSTEM_UI_FLAG_HIDE_NAVIGATION).isNotEqualTo(0)
        assertThat(flags and View.SYSTEM_UI_FLAG_FULLSCREEN).isNotEqualTo(0)
    }

    // ---------------------------------------------------------------------
    // 4. MediaStoreQueries.selectionFor：Q+ 用 RELATIVE_PATH，Q 以下用 _DATA
    //    反例：若把 Q 分界改成别的版本，低/高版本格会返回另一种列名 → 红。
    // ---------------------------------------------------------------------

    @Test
    fun `Q以上selection走RELATIVE_PATH`() {
        val (selection, args) = MediaStoreQueries.selectionFor(
            sdkInt = CACHED_SDK,
            path = "/storage/emulated/0/DCIM/Camera/a.jpg",
            displayName = "a.jpg"
        )
        assertThat(selection).contains("relative_path")
        assertThat(args).asList().containsExactly("DCIM/Camera/", "a.jpg")
    }

    @Test
    fun `Q以下selection走DATA`() {
        val (selection, args) = MediaStoreQueries.selectionFor(
            sdkInt = MIN_SDK,
            path = "/storage/emulated/0/DCIM/Camera/a.jpg",
            displayName = "a.jpg"
        )
        // Q 以下使用 MediaColumns.DATA（其列字符串大小写随 SDK 版本定义，可能是 _data 或 _DATA），
        // 且 selectionArg 就是完整文件绝对路径
        assertThat(selection.lowercase()).contains("_data")
        assertThat(args).asList().containsExactly("/storage/emulated/0/DCIM/Camera/a.jpg")
    }

    // ---------------------------------------------------------------------
    // 5. PartialMediaAccessHelper：跨 SDK 部分授权判定
    //    （改造点：新增 helper，SDK<34 必须恒 false 的硬边界）
    //    反例：若把 34 分界挪错，API26 格会判 true → 红。
    // ---------------------------------------------------------------------

    @Test
    @Config(sdk = [CACHED_SDK])
    fun `API36 仅选照片授权判为部分授权`() {
        assertThat(
            PartialMediaAccessHelper.isPartialAccess(
                sdkInt = CACHED_SDK,
                fullImagesGranted = false,
                fullVideoGranted = false,
                visualUserSelectedGranted = true
            )
        ).isTrue()
    }

    @Test
    @Config(sdk = [MIN_SDK])
    fun `API26 不存在部分授权语义`() {
        assertThat(
            PartialMediaAccessHelper.isPartialAccess(
                sdkInt = MIN_SDK,
                fullImagesGranted = false,
                fullVideoGranted = false,
                visualUserSelectedGranted = true
            )
        ).isFalse()
    }

    // ---------------------------------------------------------------------
    // 6. 精确分界（纯函数，钉死「恰好等于分界值」两边各一格）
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
