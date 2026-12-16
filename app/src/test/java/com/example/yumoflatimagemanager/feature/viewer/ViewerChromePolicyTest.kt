package com.example.yumoflatimagemanager.feature.viewer

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 查看器顶/底栏显隐策略（真机缺陷回归：视频全屏后菜单没隐藏）。
 *
 * 两个隐藏来源：① 视频全屏；② 图片放大看细节。任一成立应隐藏。
 */
class ViewerChromePolicyTest {

    @Test
    fun `视频全屏时隐藏 即使未放大`() {
        assertTrue(ViewerChromePolicy.shouldHideChrome(isFullscreen = true, scale = 1f))
    }

    @Test
    fun `未全屏且等于阈值时不隐藏`() {
        // 阈值含"严格大于"语义：恰好 1.02 不算看细节
        assertFalse(
            ViewerChromePolicy.shouldHideChrome(
                isFullscreen = false,
                scale = ViewerChromePolicy.ZOOM_HIDE_THRESHOLD,
            )
        )
    }

    @Test
    fun `未全屏但放大超过阈值时隐藏`() {
        assertTrue(ViewerChromePolicy.shouldHideChrome(isFullscreen = false, scale = 1.03f))
    }

    @Test
    fun `全屏优先 缩放小于一时仍隐藏`() {
        assertTrue(ViewerChromePolicy.shouldHideChrome(isFullscreen = true, scale = 0.9f))
    }

    @Test
    fun `未全屏且未放大时不隐藏`() {
        assertFalse(ViewerChromePolicy.shouldHideChrome(isFullscreen = false, scale = 1f))
    }

    @Test
    fun `图片放大时信息钮不隐藏`() {
        assertFalse(ViewerChromePolicy.shouldHideInfoButton(isVideoFullscreen = false))
    }

    @Test
    fun `视频全屏时信息钮隐藏`() {
        assertTrue(ViewerChromePolicy.shouldHideInfoButton(isVideoFullscreen = true))
    }

    @Test
    fun `图片未放大时信息钮不隐藏`() {
        assertFalse(ViewerChromePolicy.shouldHideInfoButton(isVideoFullscreen = false))
    }
}
