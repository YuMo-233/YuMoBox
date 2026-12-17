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

    /** 引导条进出场时长（进场/退场统一用这个）；「先闪后淡」见 [AlbumFilterGuideExitTiming]。 */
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
 * 点击「显示全部」后提示条的「先闪一下（强调脉冲）→ 再慢慢变淡」退出时序（纯逻辑，可纯 JVM 测）。
 *
 * 规范：D5 动效 80~150ms/次、上限 200ms；每段时长都落在区间内，两段相加 = 一次完整退出。
 * 强调脉冲（FLASH）与整体淡出（FADE）顺序固定：**闪在淡之前**；闪的峰值 alpha 大于淡出起始 alpha，
 * 闪才看得清（不是「消失太快」）。
 * 减少动效（reduceMotion）时退化为静态：不闪不抖，只亮一次静态描边后收回。
 */
object AlbumFilterGuideExitTiming {

    /** 强调脉冲时长，落在 D5 的 80~150ms 区间。 */
    const val FLASH_MILLIS = 120L

    /** 慢淡出时长，取 D5 的上限 200ms（比原来的 120ms 明显更「慢」）。 */
    const val FADE_MILLIS = 200L

    /** 先闪后淡总时长 = 120 + 200 = 320ms。 */
    const val TOTAL_MILLIS = FLASH_MILLIS + FADE_MILLIS

    /** 强调脉冲的峰值透明度。 */
    const val FLASH_PEAK_ALPHA = 0.9f

    /** 淡出起始时的整体透明度；必须 < [FLASH_PEAK_ALPHA]，闪才比淡更醒目。 */
    const val FADE_START_ALPHA = 0.65f

    /** 淡出结束时的整体透明度。 */
    const val FADE_END_ALPHA = 0f

    /** 减少动效下静态强调描边的停留时长。 */
    const val STATIC_MILLIS = 240L

    /** 减少动效下静态强调描边的透明度（< 峰值，不闪不抖）。 */
    const val STATIC_ALPHA = 0.6f

    /** 强调描边宽度（dp）。 */
    const val FLASH_WIDTH_DP = 2.5f

    /** 减少动效下静态描边宽度（dp）。 */
    const val STATIC_WIDTH_DP = 2.0f

    /** 退出两相。 */
    enum class Phase { FLASH, FADE, DONE }

    /** 已进行时长 → 当前相位；负值按 FLASH 处理，越界为 DONE。 */
    fun phase(elapsedMillis: Long): Phase = when {
        elapsedMillis < 0 -> Phase.FLASH
        elapsedMillis < FLASH_MILLIS -> Phase.FLASH
        elapsedMillis < TOTAL_MILLIS -> Phase.FADE
        else -> Phase.DONE
    }

    /** 强调描边脉冲的 alpha：FLASH 相三角波，其余相 0。 */
    fun flashAlpha(elapsedMillis: Long): Float {
        if (phase(elapsedMillis) != Phase.FLASH) return 0f
        val x = (elapsedMillis.toFloat() / FLASH_MILLIS.toFloat()).coerceIn(0f, 1f)
        val triangle = if (x < 0.5f) x * 2f else (1f - x) * 2f
        return triangle * FLASH_PEAK_ALPHA
    }

    /**
     * 整体淡出的 alpha：FLASH 相仍完整可见（1f）；FADE 相由 [FADE_START_ALPHA] 缓出到 0；DONE 为 0。
     */
    fun fadeAlpha(elapsedMillis: Long): Float {
        return when (phase(elapsedMillis)) {
            Phase.FLASH -> 1f
            Phase.FADE -> {
                val p = ((elapsedMillis - FLASH_MILLIS).toFloat() / FADE_MILLIS.toFloat()).coerceIn(0f, 1f)
                FADE_START_ALPHA * (1f - easeOut(p))
            }
            Phase.DONE -> FADE_END_ALPHA
        }
    }

    /** 减少动效下的静态强调描边 alpha：窗口内恒为 [STATIC_ALPHA]，窗口外 0（不闪不抖）。 */
    fun staticAlpha(elapsedMillis: Long): Float =
        if (elapsedMillis >= 0L && elapsedMillis <= STATIC_MILLIS) STATIC_ALPHA else 0f

    private fun easeOut(t: Float): Float = 1f - (1f - t) * (1f - t)
}

/**
 * 引导条作为「相册列表最后一项」的滚动落点规则（纯逻辑，可纯 JVM 测）。
 *
 * 需求：提示条是相册列表的最后一项，翻到列表末尾才看得到；切到筛选态时把列表滚到提示条处，
 * 落点取「屏幕最佳阅读位」——提示条中心停在视口高度的 [READING_CENTER_FRACTION] 处（偏下、视线舒适），
 * 而不是「刚露出一半」就停。
 */
object AlbumFilterGuideScrollTarget {

    /** 提示条中心停在视口高度的这一比例处（0.8 = 偏下的舒适阅读区，不贴底）。 */
    const val READING_CENTER_FRACTION = 0.8f

    /** 舒适阅读区的中心比例下限（防止落到贴底、只露半截）。 */
    const val MIN_CENTER_FRACTION = 0.7f

    /** 舒适阅读区的中心比例上限（防止跳到太靠上）。 */
    const val MAX_CENTER_FRACTION = 0.9f

    /**
     * 把提示条中心停在 [READING_CENTER_FRACTION] 时，列表要滚动的量（提示条顶边距视口顶的距离）。
     * 负值表示提示条需要滚到视口顶之上（内容够长时可达）。
     */
    fun targetScrollOffset(viewportHeightDp: Float, itemHeightDp: Float): Float =
        (READING_CENTER_FRACTION * viewportHeightDp - itemHeightDp / 2f)

    /** 中心比例是否落在舒适阅读区。 */
    fun isInComfortZone(centerFraction: Float): Boolean =
        centerFraction >= MIN_CENTER_FRACTION && centerFraction <= MAX_CENTER_FRACTION

    /** 该落点下提示条是否完整可见（顶边不高于视口顶、底边不越过视口底）。 */
    fun isFullyVisible(offsetDp: Float, viewportHeightDp: Float, itemHeightDp: Float): Boolean =
        offsetDp >= 0f && offsetDp + itemHeightDp <= viewportHeightDp

    /**
     * 落点是否「只露一半」（底边刚进视口）——这是要避免的停法。
     * 当可滚动范围不足（列表太短）时，实际落点会被钳到列表末尾，此时底边越过视口底即为「只露一半」。
     */
    fun isHalfRevealed(offsetDp: Float, viewportHeightDp: Float, itemHeightDp: Float): Boolean =
        offsetDp + itemHeightDp > viewportHeightDp + 1e-3f
}

/**
 * 提示条作为列表最后一项时，列表底部额外让出的滚动余量（dp）。
 * 在 `outerBottomInset` / 底部操作条之上再加这一档，保证提示条能完整滚进视野、
 * 不被底部按钮（导航栏 / 底部操作条 / 创建相册卡）挡住。
 */
const val AlbumFilterGuideScrollMarginDp = 128

/**
 * 提示条作为「列表最后一项」时的固定高度（dp）。网格在末尾渲染它，contentPadding 额外让出滚动余量。
 */
const val AlbumFilterGuideBarHeightDp = 64

/** 提示条圆角（dp），走 ui-design-system E 档的卡片圆角档。 */
const val AlbumFilterGuideBarCornerRadiusDp = 12
