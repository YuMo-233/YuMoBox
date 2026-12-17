package com.example.yumoflatimagemanager.ui.components.progress

import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext

/**
 * 动效开关的**测试/宿主覆盖点**。
 *
 * `null` = 跟随系统；`true` = 强制开；`false` = 强制关（Roborazzi 基线、单测截图时钉死观感）。
 * 用 static 版本：它不会引起订阅级重组，只在宿主主动切换时整体重建。
 */
val LocalProgressMotionOverride = staticCompositionLocalOf<Boolean?> { null }

/**
 * 当前是否允许播放进度动效。
 *
 * 真机路径读系统「动画程序时长缩放」：设为 0（开发者选项里关掉动画，无障碍里的「移除动画」同样落到这里）
 * 即视为要求减少动效，进度条退化为静态表达（determinate 直接跳变、indeterminate 变静态条纹）。
 */
@Composable
fun progressMotionEnabled(): Boolean {
    val override = LocalProgressMotionOverride.current
    if (override != null) return override
    val context = LocalContext.current
    return remember(context) {
        val scale = Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE,
            1f
        )
        !ProgressMetrics.isReducedMotion(scale)
    }
}
