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

    /** 提示条下沿与底部按钮区之间的呼吸位（dp）。 */
    const val BOTTOM_GAP_DP = 24f

    /** 中心位置下限：低于视口 40% 说明被顶部区域挤住，不是最佳阅读位。 */
    const val MIN_CENTER_FRACTION = 0.40f

    /** 中心位置上限：高于视口 95% 说明贴死底缘、没有留余量。 */
    const val MAX_CENTER_FRACTION = 0.95f

    /**
     * 列表末尾需要给提示条额外留出的滚动余量（dp）：Item 453 要求提示条能完整滚进/滚出视野，
     * 只留 [BOTTOM_GAP_DP] 的呼吸位不够——末尾余量至少要容下提示条自身高度，才能保证它不被
     * 底部按钮区裁切、且能完整滚动让位。
     */
    fun trailingRoomDp(): Float = AlbumFilterGuideBarHeightDp + BOTTOM_GAP_DP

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
