package com.example.yumoflatimagemanager.feature.viewer

/**
 * 查看器的**顶/底栏显隐策略**（纯函数，便于单测/变异测试）。
 *
 * 存在理由（真机缺陷）：视频全屏后菜单没隐藏。原实现里底栏显隐由"图片缩放"独占
 * （`updateChromeVisibilityForZoom` 只响应缩放），视频页不触发缩放 → 底栏恒显；
 * 右上角信息钮更没有任何隐藏入口。全屏（横屏沉浸式）与"放大看细节"是**两个隐藏来源**，
 * 任一成立都应隐藏，这里把它们收敛成一条规则。
 */
object ViewerChromePolicy {

    /** 图片放大到该倍率以上算"用户在看细节"，隐藏顶/底栏（沿用小节原有字面量 1.02）。 */
    const val ZOOM_HIDE_THRESHOLD = 1.02f

    /**
     * 是否隐藏顶/底栏（右上角信息钮 + 底部分享/标签栏 + 底部计数器）。
     *
     * 两个来源任一成立即隐藏：① 视频全屏（沉浸式观看）；② 图片放大超过阈值（看细节，让位给图片）。
     * 注意右下角"退出全屏"按钮由视频 item 自身持有，不在此列——否则用户无法退出全屏。
     */
    fun shouldHideChrome(isFullscreen: Boolean, scale: Float): Boolean =
        isFullscreen || scale > ZOOM_HIDE_THRESHOLD

    /**
     * 是否隐藏右上角"详细信息"按钮（btn_info）。
     *
     * 只有视频全屏时才隐藏；纯图片放大时始终可见，方便用户在放大时查看图片信息。
     * （底部栏/计数器仍由 [shouldHideChrome] 统一控制，两者不同步。）
     */
    fun shouldHideInfoButton(isVideoFullscreen: Boolean): Boolean = isVideoFullscreen
}
