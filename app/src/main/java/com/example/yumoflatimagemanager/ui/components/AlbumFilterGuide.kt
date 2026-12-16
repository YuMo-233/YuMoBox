package com.example.yumoflatimagemanager.ui.components

import com.example.yumoflatimagemanager.ui.screens.CustomAlbumFilter

/**
 * 「仅本地 / 仅云端」筛选态下，主页底部引导条（AlbumFilterGuideBar）的纯逻辑。
 * 刻意不放进 Composable：单测不依赖 Compose / Robolectric 环境。
 *
 * 状态源仍是 [com.example.yumoflatimagemanager.ui.screens.CustomAlbumFilter]——不新建第二份筛选状态，
 * 避免出现两套真相。这里只做「态 → 文案 / 是否显示 / 隐藏数量」的纯换算。
 */
object AlbumFilterGuide {

    const val MODE_LOCAL = "本地相册"
    const val MODE_CLOUD = "云端相册"
    const val SHOW_ALL_LABEL = "显示全部"

    /** 引导条进出场时长，落在 D5 的 80~150ms 区间。 */
    const val ANIM_MILLIS = 120

    /** 只在筛选态 != ALL 时出现；未筛选时引导条完全消失（不留占位、不改密度）。 */
    fun isVisible(state: CustomAlbumFilter): Boolean = state != CustomAlbumFilter.ALL

    /** 当前筛选态的可读名字；ALL 时返回 null（没有模式可说）。 */
    fun modeLabel(state: CustomAlbumFilter): String? = when (state) {
        CustomAlbumFilter.ALL -> null
        CustomAlbumFilter.LOCAL -> MODE_LOCAL
        CustomAlbumFilter.CLOUD -> MODE_CLOUD
    }

    /** 被藏起来的相册数。用 coerceAtLeast(0) 兜住脏数据（visible > total）。 */
    fun hiddenCount(total: Int, visible: Int): Int = (total - visible).coerceAtLeast(0)

    /** 引导条主文案。hidden<=0 时不提隐藏数量（否则「有 0 个相册被隐藏」像 bug）。 */
    fun message(state: CustomAlbumFilter, hidden: Int): String {
        val label = modeLabel(state) ?: return ""
        return if (hidden <= 0) "当前仅显示 $label" else "当前仅显示 $label · 有 $hidden 个相册被隐藏"
    }
}

/**
 * 退出筛选后回位 + 闪光提示的时序与形状（纯逻辑，可纯 JVM 测）。
 * 规范：动效 80~150ms/次、总时长 <1s（D5）；「减少动效」时退化为静态描边（不闪不抖）。
 */
object AlbumFilterFlashTiming {
    /** 强调色描边脉冲次数：2~3 次之间取 2（够醒目又不吵）。 */
    const val PULSE_COUNT = 2
    /** 单次脉冲时长，落在 D5 的 80~150ms 区间。 */
    const val PULSE_MILLIS = 120L
    /** 脉冲总时长；2 × 120 = 240ms < 1000ms。 */
    const val TOTAL_MILLIS = PULSE_COUNT * PULSE_MILLIS
    /** 「减少动效」时描边停留时长（静态、不闪），与脉冲总时长同量级。 */
    const val STATIC_MILLIS = TOTAL_MILLIS

    const val PEAK_ALPHA = 0.85f
    const val STATIC_ALPHA = 0.60f
    const val PULSE_WIDTH_DP = 2.5f
    const val STATIC_WIDTH_DP = 2.0f

    /** 已进行时长 → 0..1 进度；越界钳制。 */
    fun progress(elapsedMillis: Long): Float =
        (elapsedMillis.toFloat() / TOTAL_MILLIS.toFloat()).coerceIn(0f, 1f)

    /**
     * 三角波脉冲：progress 0→1 之间起落 PULSE_COUNT 次，峰值 1.0、首尾都为 0（描边收干净）。
     * 减少动效时不用本函数——那走 [staticAlpha]，不闪。
     */
    fun pulseAlpha(elapsedMillis: Long): Float {
        if (PULSE_COUNT <= 0) return 0f
        val x = progress(elapsedMillis) * PULSE_COUNT
        val frac = x - kotlin.math.floor(x)
        val triangle = if (frac < 0.5f) frac * 2f else (1f - frac) * 2f
        return triangle * PEAK_ALPHA
    }

    /** 减少动效时的描边透明度：常量，不随时间变化。 */
    fun staticAlpha(): Float = STATIC_ALPHA
}

/**
 * 主页底部引导条的固定高度（dp）。网格 contentPadding 在引导条显示时额外让出它，
 * 保证最后一格内容不被贴底的引导条盖住。
 */
const val AlbumFilterGuideBarHeightDp = 52

const val AlbumFilterGuideBarCornerRadiusDp = 14
