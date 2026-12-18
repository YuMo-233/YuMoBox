package com.example.yumoflatimagemanager.ui.components

import com.example.yumoflatimagemanager.ui.screens.CustomAlbumFilter
import com.example.yumoflatimagemanager.ui.screens.AlbumsGridScrollAnchor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumFilterGuideTest {

    @Test
    fun 筛选态不为ALL时引导条显示() {
        assertTrue(AlbumFilterGuide.isVisible(CustomAlbumFilter.LOCAL))
        assertTrue(AlbumFilterGuide.isVisible(CustomAlbumFilter.CLOUD))
        assertFalse(AlbumFilterGuide.isVisible(CustomAlbumFilter.ALL))
    }

    @Test
    fun 各筛选态可读名字() {
        assertEquals(AlbumFilterGuide.MODE_LOCAL, AlbumFilterGuide.modeLabel(CustomAlbumFilter.LOCAL))
        assertEquals(AlbumFilterGuide.MODE_CLOUD, AlbumFilterGuide.modeLabel(CustomAlbumFilter.CLOUD))
        assertEquals(null, AlbumFilterGuide.modeLabel(CustomAlbumFilter.ALL))
    }

    @Test
    fun 隐藏数量用coerceAtLeast兜住脏数据() {
        assertEquals(2, AlbumFilterGuide.hiddenCount(5, 3))
        assertEquals(0, AlbumFilterGuide.hiddenCount(3, 5)) // visible > total，不得为负
        assertEquals(0, AlbumFilterGuide.hiddenCount(4, 4))
    }

    @Test
    fun 引导条文案保持原有单行句不变() {
        assertEquals("当前仅显示 本地相册", AlbumFilterGuide.message(CustomAlbumFilter.LOCAL, 0))
        assertEquals(
            "当前仅显示 云端相册 · 有 3 个相册被隐藏",
            AlbumFilterGuide.message(CustomAlbumFilter.CLOUD, 3),
        )
        assertEquals("", AlbumFilterGuide.message(CustomAlbumFilter.ALL, 5))
    }

    @Test
    fun 标题只讲模式次行讲数量() {
        assertEquals("当前仅显示 本地相册", AlbumFilterGuide.title(CustomAlbumFilter.LOCAL))
        assertEquals("当前仅显示 云端相册", AlbumFilterGuide.title(CustomAlbumFilter.CLOUD))
        assertEquals("", AlbumFilterGuide.title(CustomAlbumFilter.ALL))
        // 次行按隐藏数量分两种口径，都不出现「0 个」这种像 bug 的措辞。
        assertEquals("有 3 个相册被隐藏", AlbumFilterGuide.supporting(CustomAlbumFilter.CLOUD, 3))
        assertEquals("被筛掉的相册还能一键找回", AlbumFilterGuide.supporting(CustomAlbumFilter.CLOUD, 0))
    }

    @Test
    fun 进场时长落在规范区间() {
        assertTrue(AlbumFilterGuide.ANIM_MILLIS in 80..150)
    }

    // ---- Item 385 要求 4：先闪后淡的相位 ----

    @Test
    fun 退场整段时长先闪后淡且小于1秒() {
        assertEquals(240L, AlbumFilterGuideDismiss.FLASH_MILLIS) // 2 × 120
        assertEquals(400L, AlbumFilterGuideDismiss.FADE_MILLIS)
        assertEquals(640L, AlbumFilterGuideDismiss.TOTAL_MILLIS)
        assertTrue(AlbumFilterGuideDismiss.TOTAL_MILLIS < 1000)
    }

    @Test
    fun 闪在淡之前分界清晰() {
        assertEquals(AlbumFilterGuideDismiss.Phase.FLASH, AlbumFilterGuideDismiss.phaseAt(AlbumFilterGuideDismiss.FLASH_MILLIS - 1))
        assertEquals(AlbumFilterGuideDismiss.Phase.FADE, AlbumFilterGuideDismiss.phaseAt(AlbumFilterGuideDismiss.FLASH_MILLIS))
        assertEquals(AlbumFilterGuideDismiss.Phase.FADE, AlbumFilterGuideDismiss.phaseAt(AlbumFilterGuideDismiss.TOTAL_MILLIS - 1))
        assertEquals(AlbumFilterGuideDismiss.Phase.GONE, AlbumFilterGuideDismiss.phaseAt(AlbumFilterGuideDismiss.TOTAL_MILLIS))
    }

    @Test
    fun 脉冲峰值两次且高于淡出起始值() {
        // 三角波强调脉冲：两次峰值分别落在 60ms / 180ms（单次脉冲 120ms，峰在每段中点）。
        assertEquals(AlbumFilterGuideDismiss.PEAK_ALPHA, AlbumFilterGuideDismiss.alphaAt(60), 0.0001f)
        assertEquals(AlbumFilterGuideDismiss.PEAK_ALPHA, AlbumFilterGuideDismiss.alphaAt(180), 0.0001f)
        // 脉冲谷回到常态：脉冲起点 0ms、两段之间 120ms。
        assertEquals(AlbumFilterGuideDismiss.BASE_ALPHA, AlbumFilterGuideDismiss.alphaAt(0), 0.0001f)
        assertEquals(AlbumFilterGuideDismiss.BASE_ALPHA, AlbumFilterGuideDismiss.alphaAt(120), 0.0001f)
        // 淡出起始值 = 常态，严格低于脉冲峰值（要求 4 的判据）。
        assertTrue(AlbumFilterGuideDismiss.PEAK_ALPHA > AlbumFilterGuideDismiss.FADE_START_ALPHA)
        assertEquals(AlbumFilterGuideDismiss.FADE_START_ALPHA, AlbumFilterGuideDismiss.alphaAt(AlbumFilterGuideDismiss.FLASH_MILLIS), 0.0001f)
    }

    @Test
    fun 淡出阶段单调递减到零() {
        val fadeStart = AlbumFilterGuideDismiss.FLASH_MILLIS
        val step = 50L
        var prev = AlbumFilterGuideDismiss.alphaAt(fadeStart)
        var t = fadeStart + step
        while (t < AlbumFilterGuideDismiss.TOTAL_MILLIS) {
            val cur = AlbumFilterGuideDismiss.alphaAt(t)
            assertTrue("淡出应单调递减 ($prev -> $cur at $t)", cur < prev)
            prev = cur
            t += step
        }
        assertEquals(0f, AlbumFilterGuideDismiss.alphaAt(AlbumFilterGuideDismiss.TOTAL_MILLIS), 0.0001f)
    }

    @Test
    fun 减少动效时退场时长为0不透明度恒定() {
        assertEquals(0L, AlbumFilterGuideDismiss.durationMillis(reduceMotion = true))
        assertEquals(AlbumFilterGuideDismiss.TOTAL_MILLIS, AlbumFilterGuideDismiss.durationMillis(reduceMotion = false))
        // 减少动效：不透明度是常量，不随时间（相位）变化。
        assertEquals(1f, AlbumFilterGuideDismiss.staticAlpha(), 0.0001f)
    }

    // ---- Item 385 要求 2/5：滚动落点规则 ----

    @Test
    fun 落点判定完整可见且留呼吸位且在阅读带内() {
        val viewport = 800f
        val guide = 72f
        val bottomInset = 0f
        // 落到最佳阅读位：下沿 = viewport - 0 - 24 = 776，上沿 = 704，中心 = 740 / 800 = 0.925（在带内）。
        val top = AlbumFilterGuideLanding.targetTopDp(viewport, guide, bottomInset)
        assertEquals(704f, top, 0.001f)
        assertTrue(AlbumFilterGuideLanding.isBestReadingPosition(top, guide, viewport, bottomInset))
    }

    @Test
    fun 露出一半不算最佳阅读位() {
        // 旧规则「只要看得见就停」会接受这种：只露出一半。
        assertFalse(AlbumFilterGuideLanding.isBestReadingPosition(780f, 72f, 800f, 0f)) // 下沿 852 > 视口
    }

    @Test
    fun 贴死底部按钮被遮挡不算最佳阅读位() {
        // 下沿贴到视口底（底部没有留呼吸位）。
        assertFalse(AlbumFilterGuideLanding.isBestReadingPosition(728f, 72f, 800f, 0f)) // 下沿 800，等于视口，没留 gap
        // 被底部按钮区吃掉（bottom inset 40 + gap 24）。
        assertFalse(AlbumFilterGuideLanding.isBestReadingPosition(700f, 72f, 800f, 40f)) // 下沿 772 > 800-40-24=736
    }

    @Test
    fun 被顶栏挤住中心过高不算最佳阅读位() {
        // 上沿很小，中心低于视口 40%（不是最佳阅读位）。
        assertFalse(AlbumFilterGuideLanding.isBestReadingPosition(8f, 72f, 800f, 0f)) // 中心 = 44/800 = 0.055
    }

    @Test
    fun 末尾滚动余量为呼吸位() {
        assertEquals(24f, AlbumFilterGuideLanding.trailingRoomDp(), 0.001f)
    }

    // ---- 引导条作为列表最后一项的下标 ----

    @Test
    fun 引导条下标为网格末尾() {
        // 主要相册 2 张 + 自定义可见 3 张 + 有创建卡：0(标题)+2(主要)+1(我的标题)+3(自定义)+1(创建)+1(引导)=8
        assertEquals(8, AlbumsGridScrollAnchor.filterGuideIndex(2, 3, hasCreateCard = true))
        // 没有创建卡（多选态）时少一格。
        assertEquals(7, AlbumsGridScrollAnchor.filterGuideIndex(2, 3, hasCreateCard = false))
        // 列表为空也只有一个标题 + 引导条。
        assertEquals(2, AlbumsGridScrollAnchor.filterGuideIndex(0, 0, hasCreateCard = false))
    }

    // ---- Item 385 要求 3/4：回位闪光时序（写死字面量，不用生产常量自证） ----

    @Test
    fun 单次脉冲时长与次数在约定区间() {
        // 单次脉冲 80~150ms、次数 2~3、总时长 <1s（D5 动效阶梯）。
        assertTrue("单次脉冲应在 80~150ms", AlbumFilterFlashTiming.PULSE_MILLIS in 80L..150L)
        assertTrue("脉冲次数应在 2~3 次", AlbumFilterFlashTiming.PULSE_COUNT in 2..3)
        assertTrue("脉冲总时长应小于 1 秒", AlbumFilterFlashTiming.TOTAL_MILLIS < 1000L)
    }

    @Test
    fun 减少动效静态描边为常量且不闪() {
        // 静态描边是常量，且必须严格低于脉冲峰值，否则退化成闪。
        assertEquals(0.60f, AlbumFilterFlashTiming.STATIC_ALPHA, 0.0001f)
        assertEquals(0.60f, AlbumFilterFlashTiming.staticAlpha(), 0.0001f)
        assertTrue(AlbumFilterFlashTiming.staticAlpha() < AlbumFilterFlashTiming.PEAK_ALPHA)
    }

    @Test
    fun 脉冲进度越界被钳制在0到1() {
        assertEquals(0f, AlbumFilterFlashTiming.progress(0), 0.0001f)
        assertEquals(1f, AlbumFilterFlashTiming.progress(AlbumFilterFlashTiming.TOTAL_MILLIS), 0.0001f)
        // 超时后仍封顶在 1，上界放宽到 2 的变异体在这里露馅。
        assertEquals(1f, AlbumFilterFlashTiming.progress(AlbumFilterFlashTiming.TOTAL_MILLIS * 2), 0.0001f)
    }

    @Test
    fun 筛选行下标等于主要相册数加一() {
        assertEquals(1, AlbumsGridScrollAnchor.filterRowIndex(0))
        assertEquals(6, AlbumsGridScrollAnchor.filterRowIndex(5))
        assertEquals(11, AlbumsGridScrollAnchor.filterRowIndex(10))
    }
}
