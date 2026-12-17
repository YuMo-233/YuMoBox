package com.example.yumoflatimagemanager.ui.components.progress

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.yumoflatimagemanager.ui.theme.StatusColors
import kotlin.math.pow

/**
 * 进度条高度阶梯。
 *
 * 取值不是拍脑袋，是三家放一起取交集（详见报告 token 表）：
 * - 细 3dp：WeUI 微信编译产物 `.weui-progress__bar{height:3px}`、Arco(字节) `small: 3`
 * - 标准 4dp：Material 3 `active-indicator.thickness 4dp`、Fluent 2 `large: 4px`、Arco `default: 4`
 * - 大 8dp：Arco `large: 8`、Ant Design Mobile(蚂蚁) 默认 `--track-width: 8px`、M3 粗档 `8dp`
 */
enum class ProgressHeight(val value: Dp) {
    Thin(3.dp),
    Standard(4.dp),
    Large(8.dp);

    /** 全圆端点：圆角恒等于高度的一半（M3 `shape = full`、AntD Mobile `radius = track-width`）。 */
    val cornerRadius: Dp get() = value / 2
}

/** 圆形进度档位。 */
object ProgressSizes {
    /** 卡片角标（列表缩略图右上角的"移动中/下载中"）。 */
    val CircularSmall: Dp = 16.dp

    /** 行内指示（列表条目、状态行前的转圈）。 */
    val CircularMedium: Dp = 24.dp

    /** 对话框主视觉。 */
    val CircularLarge: Dp = 56.dp

    val CircularStrokeSmall: Dp = 2.dp
    val CircularStrokeMedium: Dp = 3.dp
    val CircularStrokeLarge: Dp = 5.dp
}

/**
 * 动效令牌。
 *
 * 时长常量放在 [ProgressMetrics]（纯层，可单测），这里只放曲线：
 * Material 3 标准缓动 `cubic-bezier(0.2, 0, 0, 1)` —— 起步快、收尾缓，**不是弹簧**。
 */
object ProgressMotion {
    val Easing: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
}

/**
 * 一条进度组件用到的全部颜色。
 *
 * 单独成类而不是散在参数里，是为了让「深色浮层上的进度条」（提示条白线）也能复用同一套绘制代码。
 */
data class ProgressColors(
    val track: Color,
    val fill: Color,
    val fillEnd: Color,
    val label: Color,
    val paused: Color,
    val failed: Color,
    val completed: Color,
) {
    /** 单色版本（深色提示条上的白线、图片上的角标转圈）：轨道与填充同色不同透明度。 */
    companion object {
        fun monochrome(base: Color, trackAlpha: Float = 0.24f): ProgressColors = ProgressColors(
            track = base.copy(alpha = trackAlpha),
            fill = base.copy(alpha = 0.55f),
            fillEnd = base.copy(alpha = 0.75f),
            label = base,
            paused = base.copy(alpha = 0.45f),
            failed = StatusColors.Danger,
            completed = base,
        )
    }
}

/**
 * WCAG 对比度工具（非文本对比 3:1 判定用）。
 *
 * 只做两件事：算相对亮度/对比度、把一个颜色往黑或白推到达标为止。
 * 不引入任何第三方库，Compose 原生。
 */
object ProgressContrast {

    /** 填充相对轨道的对比度目标（WCAG 2.1 1.4.11 非文本对比 3:1）。 */
    const val NonTextContrastMinimum: Float = 3f

    /** 填充相对页面背景的对比度目标：进度条本身要能压住背景，4.5:1 是正文级，这里取它当上限值。 */
    const val FillAgainstSurfaceTarget: Float = 4.5f

    /** 轨道相对背景的可见性下限（见报告：轨道再做高会吃掉填充的可辨识度，故单列此值）。 */
    const val TrackVisibilityMinimum: Float = 1.15f

    /** 轨道在背景上叠的墨色透明度。 */
    const val TrackInkAlpha: Float = 0.10f

    private fun linear(channel: Float): Float =
        if (channel <= 0.04045f) channel / 12.92f
        else ((channel + 0.055f) / 1.055f).pow(2.4f)

    /** WCAG 相对亮度。 */
    fun relativeLuminance(color: Color): Float =
        0.2126f * linear(color.red) + 0.7152f * linear(color.green) + 0.0722f * linear(color.blue)

    /** WCAG 对比度，返回值范围 1.0 ~ 21.0。 */
    fun contrastRatio(a: Color, b: Color): Float {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        val hi = maxOf(la, lb)
        val lo = minOf(la, lb)
        return (hi + 0.05f) / (lo + 0.05f)
    }

    /**
     * 把 [color] 朝「远离 [against]」的方向推，直到对比度 ≥ [target]。
     *
     * 用途：品牌色里薄荷绿 `#2ECC71` 在白底上只有 2.10:1，直接当进度填充是"看不清"的，
     * 必须压深成同色相的 ink（与项目设计规范「浅底上承载信息的前景一律用压深 ink」一致）。
     * 深色底同理往白推。已经是达标颜色就原样返回，不改品牌观感。
     */
    fun ensureContrast(color: Color, against: Color, target: Float): Color {
        if (contrastRatio(color, against) >= target) return color
        val toward = if (relativeLuminance(against) < 0.5f) Color.White else Color.Black
        var step = 0.02f
        while (step <= 1f) {
            val candidate = lerp(color, toward, step)
            if (contrastRatio(candidate, against) >= target) return candidate
            step += 0.01f
        }
        return toward
    }
}

/**
 * 当前主题下、当前状态的一整套进度颜色。
 *
 * 派生规则（不写死色值，换肤自动跟随）：
 * 1. 轨道 = 背景叠 10% 墨色（WeUI/Fluent 的 `colorNeutralBackground6` 同思路），
 *    实测相对背景 1.19:1（浅）/ 1.30:1（深）；
 * 2. 填充 = 品牌主色按 WCAG 压到相对背景 ≥ 4.5:1（浅色下薄荷绿等浅色会被压深），
 *    压完后相对轨道 ≥ 3.77:1，满足非文本对比；
 * 3. 浅色渐变端点只往白推 10%~18%，克制，不搞花哨；
 * 4. 暂停 = 辅助文字色，失败 = 项目固定危险红（带图标，不只变色），完成 = 成功绿。
 */
@Composable
@ReadOnlyComposable
fun progressColorsFor(status: ProgressStatus): ProgressColors {
    val scheme = MaterialTheme.colorScheme
    val surface = scheme.surface
    val dark = ProgressContrast.relativeLuminance(surface) < 0.5f
    val track = lerp(surface, scheme.onSurface, ProgressContrast.TrackInkAlpha)
    val accent = scheme.primary
    val fillBase = ProgressContrast.ensureContrast(accent, surface, ProgressContrast.FillAgainstSurfaceTarget)
    val fill = when (status) {
        ProgressStatus.Active, ProgressStatus.Completed -> fillBase
        ProgressStatus.Paused -> lerp(scheme.onSurface, surface, 0.35f)
        ProgressStatus.Failed -> StatusColors.Danger
    }
    return ProgressColors(
        track = track,
        fill = fill,
        fillEnd = lerp(fill, Color.White, if (dark) 0.18f else 0.10f),
        label = scheme.onSurfaceVariant,
        paused = lerp(scheme.onSurface, surface, 0.35f),
        failed = StatusColors.Danger,
        completed = StatusColors.Success,
    )
}
