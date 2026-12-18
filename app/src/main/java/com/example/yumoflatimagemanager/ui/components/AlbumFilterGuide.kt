package com.example.yumoflatimagemanager.ui.components

import com.example.yumoflatimagemanager.ui.screens.CustomAlbumFilter

/**
 * 「仅本地 / 仅云端」筛选态下，主页相册列表**末尾**引导条（AlbumFilterGuideBar）的纯逻辑。
 * 刻意不放进 Composable：单测不依赖 Compose / Robolectric 环境。
 *
 * 状态源仍是 [com.example.yumoflatimagemanager.ui.screens.CustomAlbumFilter]——不新建第二份筛选状态，
 * 避免出现两套真相。这里只做「态 → 文案 / 是否显示 / 隐藏数量」的纯换算。
 */
object AlbumFilterGuide {

    const val MODE_LOCAL = "本地相册"
    const val MODE_CLOUD = "云端相册"
    const val SHOW_ALL_LABEL = "显示全部"

    /** 引导条进场淡入时长，落在 D5 的 80~150ms 区间。 */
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

    /** 引导条主文案（单行完整句，供语义播报 / stateDescription，也保持旧文案不变）。 */
    fun message(state: CustomAlbumFilter, hidden: Int): String {
        val label = modeLabel(state) ?: return ""
        return if (hidden <= 0) "当前仅显示 $label" else "当前仅显示 $label · 有 $hidden 个相册被隐藏"
    }

    /**
     * 主标题（两行版式的上层）：只讲模式，不讲数量，字号较大、权重较高。
     * 空态返回 ""，与 [message] 的口径一致（ALL 无模式可说）。
     */
    fun title(state: CustomAlbumFilter): String {
        val label = modeLabel(state) ?: return ""
        return "当前仅显示 $label"
    }

    /**
     * 次行（两行版式的下层）：讲被藏的数量或找回的入口，用次级色承载，不与标题抢层级（A2 角色化、B5 对比分级）。
     * hidden <= 0 时不提数量，给一句行动指引，避免「有 0 个相册被隐藏」这种像 bug 的文案。
     */
    fun supporting(state: CustomAlbumFilter, hidden: Int): String =
        if (hidden <= 0) "被筛掉的相册还能一键找回" else "有 $hidden 个相册被隐藏"
}

/**
 * 点击「显示全部」后的提示条退场时序：**先闪一下（强调脉冲），再慢慢变淡**（Item 385 要求 4）。
 *
 * 为什么拆两段而不是一次淡出：原实现 ANIM_MILLIS=120ms 整体淡掉，用户刚看清就没了；
 * 这里先给一次强调脉冲把注意拉过来（峰值明显高于常态），再单独慢淡出，节奏分明。
 *
 * 时长取舍（见 PR 正文）：
 *  - 脉冲单次 120ms × 2 次 = 240ms，落在 D5 的 80~150ms / 总时长 <1s 区间内；
 *  - 淡出取 400ms，是主人明确要求的「慢慢变淡」，刻意长于 D5 的单次上限，属于显式例外而非遗漏。
 *
 * 「减少动效」时 [durationMillis] 为 0、[staticAlpha] 为常量：不闪不抖，直接消失（D5 回退）。
 */
object AlbumFilterGuideDismiss {

    /** 强调脉冲次数：2 次够醒目又不吵。 */
    const val FLASH_PULSE_COUNT = 2

    /** 单次脉冲时长，落在 D5 的 80~150ms 区间。 */
    const val FLASH_PULSE_MILLIS = 120L

    /** 脉冲总时长；2 × 120 = 240ms < 1s。 */
    const val FLASH_MILLIS = FLASH_PULSE_COUNT * FLASH_PULSE_MILLIS

    /** 慢淡出时长。 */
    const val FADE_MILLIS = 400L

    /** 整段退场时长。 */
    const val TOTAL_MILLIS = FLASH_MILLIS + FADE_MILLIS

    /** 常态不透明度：脉冲在这一档之上起跳，因此峰值必然高于淡出起始值（要求 4 的判据）。 */
    const val BASE_ALPHA = 0.72f

    /** 强调脉冲峰值。 */
    const val PEAK_ALPHA = 1f

    /** 淡出起始值：等于常态，低于脉冲峰值。 */
    const val FADE_START_ALPHA = BASE_ALPHA

    /** 强调脉冲的强调强度（0..1，用于边框/光晕的强调脉冲，独立于整体不透明度）。 */
    enum class Phase {
        /** 强调脉冲阶段：先闪。 */
        FLASH,
        /** 慢淡出阶段。 */
        FADE,
        /** 已结束。 */
        GONE,
    }

    /** 已进行时长 → 所处的阶段。闪一定在淡之前（分界点就是 [FLASH_MILLIS]）。 */
    fun phaseAt(elapsedMillis: Long): Phase = when {
        elapsedMillis < FLASH_MILLIS -> Phase.FLASH
        elapsedMillis < TOTAL_MILLIS -> Phase.FADE
        else -> Phase.GONE
    }

    /** 脉冲阶段内已进行的时长（不越界）。 */
    private fun flashElapsed(elapsedMillis: Long): Long =
        elapsedMillis.coerceIn(0L, FLASH_MILLIS - 1)

    /**
     * 三角波强调脉冲：0 → 峰值 → 0 走 [FLASH_PULSE_COUNT] 次，首尾回到 [BASE_ALPHA]。
     * 减少动效时不用本函数（那走 [staticAlpha]，不闪）。
     */
    fun flashAlpha(elapsedMillis: Long): Float {
        if (FLASH_PULSE_COUNT <= 0) return BASE_ALPHA
        val x = flashElapsed(elapsedMillis).toFloat() / FLASH_MILLIS * FLASH_PULSE_COUNT
        val frac = x - kotlin.math.floor(x)
        val triangle = if (frac < 0.5f) frac * 2f else (1f - frac) * 2f
        return BASE_ALPHA + (PEAK_ALPHA - BASE_ALPHA) * triangle
    }

    /**
     * 退场中整条提示条的不透明度：
     *  - 脉冲阶段：在 [BASE_ALPHA] 与 [PEAK_ALPHA] 之间起落（闪）；
     *  - 淡出阶段：从 [FADE_START_ALPHA] 线性降到 0（淡）；
     *  - 结束后：0。
     */
    fun alphaAt(elapsedMillis: Long): Float = when (val phase = phaseAt(elapsedMillis)) {
        Phase.FLASH -> flashAlpha(elapsedMillis)
        Phase.FADE -> {
            val t = (elapsedMillis - FLASH_MILLIS).toFloat() / FADE_MILLIS.toFloat()
            FADE_START_ALPHA * (1f - t.coerceIn(0f, 1f))
        }
        Phase.GONE -> 0f
    }

    /** 强调脉冲的强度（0..1），只在 FLASH 阶段非零，用于边框/光晕的强调效果。 */
    fun emphasisAt(elapsedMillis: Long): Float = when {
        elapsedMillis < 0L -> 0f
        elapsedMillis < FLASH_MILLIS -> (flashAlpha(elapsedMillis) - BASE_ALPHA) / (PEAK_ALPHA - BASE_ALPHA)
        else -> 0f
    }

    /** 「减少动效」时的不透明度：常量，不随时间变化。 */
    fun staticAlpha(): Float = 1f

    /** 「减少动效」时退场时长为 0：不闪不抖，直接消失。 */
    fun durationMillis(reduceMotion: Boolean): Long = if (reduceMotion) 0L else TOTAL_MILLIS
}

/**
 * 提示条在相册列表末尾的滚动落点规则（Item 385 要求 2、要求 5）。
 *
 * 提示条是列表**最后一项**（不是贴屏浮层），所以滚到底时它停在列表内容末尾；
 * 旧规则「只要滚到屏幕上能看到提示条就直接停」在这里会被 [isBestReadingPosition] 判不合格：
 * 露出一半、或贴死屏幕底缘被底部按钮遮住，都不算好的阅读位。
 *
 * 落点判据（三条全满足才算合格）：
 *  1. 完整可见：上下边都在视口内，不裁切；
 *  2. 与底部按钮留呼吸位：下沿至少 [BOTTOM_GAP_DP] 离底部按钮区，不被遮挡；
 *  3. 中心落在阅读带内：不低于视口 [MIN_CENTER_FRACTION]（别被顶栏挤住），不高于
 *     [MAX_CENTER_FRACTION]（别贴死底缘）。
 *
 * 纯 JVM 逻辑：单位统一用 dp 的浮点值，不碰密度，便于单测直接写死字面量。
 */
object AlbumFilterGuideLanding {

    /** 提示条下沿与底部按钮区之间的呼吸位（dp），同时也是列表末尾额外留出的滚动余量。 */
    const val BOTTOM_GAP_DP = 24f

    /** 中心位置下限：低于视口 40% 说明被顶部区域挤住，不是最佳阅读位。 */
    const val MIN_CENTER_FRACTION = 0.40f

    /** 中心位置上限：高于视口 95% 说明贴死底缘、没有留余量。 */
    const val MAX_CENTER_FRACTION = 0.95f

    /** 列表末尾需要给提示条额外留出的滚动余量（dp）：保证它能完整滚进视野、不被底部按钮挡住。 */
    fun trailingRoomDp(): Float = BOTTOM_GAP_DP

    /** 落到最佳阅读位时，提示条**下沿**应在的位置（dp）：贴底但留呼吸位。 */
    fun targetBottomDp(viewportHeightDp: Float, bottomButtonInsetDp: Float): Float =
        (viewportHeightDp - bottomButtonInsetDp - BOTTOM_GAP_DP).coerceAtLeast(0f)

    /** 落到最佳阅读位时，提示条**上沿**应在的位置（dp）。 */
    fun targetTopDp(
        viewportHeightDp: Float,
        guideHeightDp: Float,
        bottomButtonInsetDp: Float,
    ): Float = (targetBottomDp(viewportHeightDp, bottomButtonInsetDp) - guideHeightDp).coerceAtLeast(0f)

    /** 落点是否为最佳阅读位：完整可见 + 与底部按钮留呼吸位 + 中心落在阅读带内。 */
    fun isBestReadingPosition(
        guideTopDp: Float,
        guideHeightDp: Float,
        viewportHeightDp: Float,
        bottomButtonInsetDp: Float,
    ): Boolean {
        if (viewportHeightDp <= 0f || guideHeightDp <= 0f) return false
        if (guideTopDp < 0f) return false
        val bottom = guideTopDp + guideHeightDp
        if (bottom > viewportHeightDp) return false // 没完整可见：被裁切
        if (bottom > viewportHeightDp - bottomButtonInsetDp - BOTTOM_GAP_DP) return false // 被底部按钮区吃掉/贴死
        val center = (guideTopDp + guideHeightDp / 2f) / viewportHeightDp
        return center in MIN_CENTER_FRACTION..MAX_CENTER_FRACTION
    }
}

/**
 * 提示条卡片的固有尺寸（dp）。仅作为尺寸档，排版一律走 [com.example.yumoflatimagemanager.ui.theme.Dimens]。
 */
const val AlbumFilterGuideBarHeightDp = 72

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
