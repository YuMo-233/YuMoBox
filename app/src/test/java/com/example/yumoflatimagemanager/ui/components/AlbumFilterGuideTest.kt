package com.example.yumoflatimagemanager.ui.components

import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.ui.screens.AlbumsGridScrollAnchor
import com.example.yumoflatimagemanager.ui.screens.CustomAlbumFilter
import com.example.yumoflatimagemanager.ui.screens.filterCustomAlbums
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 筛选态底部引导条 + 回位闪光的纯逻辑单测（纯 JVM，不依赖 Compose / Robolectric）。
 *
 * 覆盖 Item 354 的验收判据：
 *  - 显隐判据（ALL 不显示 / LOCAL、CLOUD 显示）；
 *  - 文案与隐藏数量；
 *  - 闪光时序落在规范区间（单次 80~150ms、总时长 <1s、减少动效退化）；
 *  - 闪光/回位不改变相册数据（数据一致性回归）。
 */
class AlbumFilterGuideTest {

    private fun album(id: String, type: AlbumType, cloudDriveId: String? = null) = Album(
        id = id,
        name = "相册$id",
        coverImage = 0,
        count = 0,
        type = type,
        cloudDriveId = cloudDriveId,
    )

    private val isCloud: (Album) -> Boolean = { it.type == AlbumType.CLOUD || it.cloudDriveId != null }

    private val localA = album("a", AlbumType.CUSTOM)
    private val localB = album("b", AlbumType.CUSTOM)
    private val linkedMixed = album("m", AlbumType.CUSTOM, cloudDriveId = "drive-m")
    private val cloudOnly = album("c", AlbumType.CLOUD, cloudDriveId = "drive-c")
    private val all = listOf(localA, linkedMixed, cloudOnly, localB)

    // ---- 显隐判据：这是变异测试的主目标 ----

    @Test
    fun all态引导条不显示() {
        assertFalse(AlbumFilterGuide.isVisible(CustomAlbumFilter.ALL))
    }

    @Test
    fun 仅本地与仅云端都显示引导条() {
        assertTrue(AlbumFilterGuide.isVisible(CustomAlbumFilter.LOCAL))
        assertTrue(AlbumFilterGuide.isVisible(CustomAlbumFilter.CLOUD))
    }

    // ---- 模式名与文案 ----

    @Test
    fun 模式名随筛选态变化且all没有模式名() {
        assertNull(AlbumFilterGuide.modeLabel(CustomAlbumFilter.ALL))
        assertEquals("本地相册", AlbumFilterGuide.modeLabel(CustomAlbumFilter.LOCAL))
        assertEquals("云端相册", AlbumFilterGuide.modeLabel(CustomAlbumFilter.CLOUD))
    }

    @Test
    fun 仅本地文案带隐藏数量() {
        assertEquals(
            "当前仅显示 本地相册 · 有 3 个相册被隐藏",
            AlbumFilterGuide.message(CustomAlbumFilter.LOCAL, 3),
        )
    }

    @Test
    fun 仅云端文案带隐藏数量() {
        assertEquals(
            "当前仅显示 云端相册 · 有 2 个相册被隐藏",
            AlbumFilterGuide.message(CustomAlbumFilter.CLOUD, 2),
        )
    }

    @Test
    fun 没有隐藏相册时不提隐藏数量() {
        assertEquals(
            "当前仅显示 云端相册",
            AlbumFilterGuide.message(CustomAlbumFilter.CLOUD, 0),
        )
    }

    @Test
    fun all态文案为空串() {
        assertEquals("", AlbumFilterGuide.message(CustomAlbumFilter.ALL, 9))
    }

    // ---- 隐藏数量 ----

    @Test
    fun 隐藏数量等于总数减可见数() {
        assertEquals(2, AlbumFilterGuide.hiddenCount(5, 3))
        assertEquals(0, AlbumFilterGuide.hiddenCount(3, 3))
    }

    @Test
    fun 脏数据下隐藏数量不为负() {
        assertEquals(0, AlbumFilterGuide.hiddenCount(2, 5))
    }

    // ---- 动效时长（D5：单次 80~150ms，总时长 <1s）----

    @Test
    fun 引导条进出场时长落在规范区间() {
        assertTrue(AlbumFilterGuide.ANIM_MILLIS in 80..150)
    }

    @Test
    fun 单次脉冲落在80到150毫秒且总时长小于1秒() {
        assertTrue(AlbumFilterFlashTiming.PULSE_MILLIS in 80L..150L)
        assertEquals(
            AlbumFilterFlashTiming.PULSE_COUNT * AlbumFilterFlashTiming.PULSE_MILLIS,
            AlbumFilterFlashTiming.TOTAL_MILLIS,
        )
        assertTrue(AlbumFilterFlashTiming.TOTAL_MILLIS < 1000L)
        assertTrue(AlbumFilterFlashTiming.PULSE_COUNT in 2..3)
    }

    // ---- 描边脉冲形状 ----

    @Test
    fun 脉冲首尾都归零() {
        assertEquals(0f, AlbumFilterFlashTiming.pulseAlpha(0L), 1e-6f)
        assertEquals(0f, AlbumFilterFlashTiming.pulseAlpha(AlbumFilterFlashTiming.TOTAL_MILLIS), 1e-6f)
        assertEquals(0f, AlbumFilterFlashTiming.pulseAlpha(AlbumFilterFlashTiming.TOTAL_MILLIS * 5), 1e-6f)
    }

    @Test
    fun 脉冲每个半周期到达峰值() {
        val quarter = AlbumFilterFlashTiming.TOTAL_MILLIS / 4
        val threeQuarters = quarter * 3
        assertEquals(AlbumFilterFlashTiming.PEAK_ALPHA, AlbumFilterFlashTiming.pulseAlpha(quarter), 1e-6f)
        assertEquals(AlbumFilterFlashTiming.PEAK_ALPHA, AlbumFilterFlashTiming.pulseAlpha(threeQuarters), 1e-6f)
    }

    @Test
    fun 脉冲在两次之间回落到零() {
        assertEquals(
            0f,
            AlbumFilterFlashTiming.pulseAlpha(AlbumFilterFlashTiming.TOTAL_MILLIS / 2),
            1e-6f,
        )
    }

    @Test
    fun 脉冲前半程上行后半程对称地走三角波() {
        val eighth = AlbumFilterFlashTiming.TOTAL_MILLIS / 8
        val up = AlbumFilterFlashTiming.pulseAlpha(eighth)
        // 三角波：1/8 处是峰值的一半
        assertEquals(AlbumFilterFlashTiming.PEAK_ALPHA / 2f, up, 1e-6f)
    }

    @Test
    fun 进度越界被钳制() {
        assertEquals(0f, AlbumFilterFlashTiming.progress(-50L), 1e-6f)
        assertEquals(1f, AlbumFilterFlashTiming.progress(AlbumFilterFlashTiming.TOTAL_MILLIS * 3), 1e-6f)
    }

    @Test
    fun 减少动效时用常量描边不闪() {
        // 静态透明度低于峰值（不抢眼），且与时长无关：同一函数调两次必须相等
        assertTrue(AlbumFilterFlashTiming.staticAlpha() > 0f)
        assertTrue(AlbumFilterFlashTiming.staticAlpha() < AlbumFilterFlashTiming.PEAK_ALPHA)
        assertEquals(AlbumFilterFlashTiming.staticAlpha(), AlbumFilterFlashTiming.staticAlpha(), 0f)
        assertTrue(AlbumFilterFlashTiming.STATIC_MILLIS > 0L)
    }

    // ---- 回位目标下标 ----

    @Test
    fun 筛选行下标等于主要相册数加一() {
        assertEquals(1, AlbumsGridScrollAnchor.filterRowIndex(0))
        assertEquals(4, AlbumsGridScrollAnchor.filterRowIndex(3))
        // 与 id↔下标换算自洽：筛选行的下一格才是第一个自定义相册
        val mainIds = listOf("a", "b", "c")
        val customIds = listOf("x")
        assertEquals(
            AlbumsGridScrollAnchor.filterRowIndex(mainIds.size) + 1,
            AlbumsGridScrollAnchor.indexOfAlbum("x", mainIds, customIds),
        )
    }

    // ---- 点击反馈：先闪一下再慢慢淡出（D5：闪在淡之前，闪峰值 > 淡出起始值） ----

    @Test
    fun 先闪后淡的相位顺序固定且总时长落在规范区间() {
        assertEquals(AlbumFilterGuideExitTiming.FLASH_MILLIS + AlbumFilterGuideExitTiming.FADE_MILLIS, AlbumFilterGuideExitTiming.TOTAL_MILLIS)
        assertTrue(AlbumFilterGuideExitTiming.FLASH_MILLIS in 80..150) // 闪一次，落在 D5 区间
        assertTrue(AlbumFilterGuideExitTiming.FADE_MILLIS in 150..250) // 慢淡，比原 120ms 明显更慢
        assertEquals(AlbumFilterGuideExitTiming.Phase.FLASH, AlbumFilterGuideExitTiming.phase(0L))
        assertEquals(AlbumFilterGuideExitTiming.Phase.FLASH, AlbumFilterGuideExitTiming.phase(AlbumFilterGuideExitTiming.FLASH_MILLIS - 1))
        assertEquals(AlbumFilterGuideExitTiming.Phase.FADE, AlbumFilterGuideExitTiming.phase(AlbumFilterGuideExitTiming.FLASH_MILLIS))
        assertEquals(AlbumFilterGuideExitTiming.Phase.DONE, AlbumFilterGuideExitTiming.phase(AlbumFilterGuideExitTiming.TOTAL_MILLIS))
    }

    @Test
    fun 强调脉冲在淡出之前结束且首尾都归零() {
        // 淡出相位开始时，闪已经归零（闪在淡之前，互不重叠）
        assertEquals(0f, AlbumFilterGuideExitTiming.flashAlpha(AlbumFilterGuideExitTiming.FLASH_MILLIS), 1e-6f)
        assertEquals(0f, AlbumFilterGuideExitTiming.flashAlpha(AlbumFilterGuideExitTiming.TOTAL_MILLIS), 1e-6f)
        // 脉冲中途到达峰值
        assertEquals(AlbumFilterGuideExitTiming.FLASH_PEAK_ALPHA, AlbumFilterGuideExitTiming.flashAlpha(AlbumFilterGuideExitTiming.FLASH_MILLIS / 2), 1e-6f)
    }

    @Test
    fun 闪的峰值大于淡出起始值() {
        assertTrue(AlbumFilterGuideExitTiming.FLASH_PEAK_ALPHA > AlbumFilterGuideExitTiming.FADE_START_ALPHA)
        // 淡出起始值 < 1（不是「先完整显示」），说明淡出是从一个已经减弱的透明度开始
        assertTrue(AlbumFilterGuideExitTiming.FADE_START_ALPHA < 1f)
    }

    @Test
    fun 慢淡从起始值缓出到零() {
        assertEquals(1f, AlbumFilterGuideExitTiming.fadeAlpha(0L), 1e-6f) // 闪相仍完整可见
        val mid = AlbumFilterGuideExitTiming.FLASH_MILLIS + AlbumFilterGuideExitTiming.FADE_MILLIS / 2
        val midAlpha = AlbumFilterGuideExitTiming.fadeAlpha(mid)
        assertTrue(midAlpha < AlbumFilterGuideExitTiming.FADE_START_ALPHA)
        assertTrue(midAlpha > 0f)
        assertEquals(0f, AlbumFilterGuideExitTiming.fadeAlpha(AlbumFilterGuideExitTiming.TOTAL_MILLIS), 1e-6f)
    }

    @Test
    fun 减少动效时退化为静态不闪不抖() {
        // 静态描边透明度窗口内恒定、低于脉冲峰值，窗口外为 0（不随时间抖动）
        val inside = AlbumFilterGuideExitTiming.staticAlpha(AlbumFilterGuideExitTiming.STATIC_MILLIS / 2)
        assertEquals(AlbumFilterGuideExitTiming.STATIC_ALPHA, inside, 1e-6f)
        assertEquals(inside, AlbumFilterGuideExitTiming.staticAlpha(AlbumFilterGuideExitTiming.STATIC_MILLIS / 2), 0f)
        assertEquals(AlbumFilterGuideExitTiming.STATIC_ALPHA, AlbumFilterGuideExitTiming.staticAlpha(0L), 1e-6f)
        assertEquals(AlbumFilterGuideExitTiming.STATIC_ALPHA, AlbumFilterGuideExitTiming.staticAlpha(AlbumFilterGuideExitTiming.STATIC_MILLIS), 1e-6f)
        assertEquals(0f, AlbumFilterGuideExitTiming.staticAlpha(AlbumFilterGuideExitTiming.STATIC_MILLIS + 1), 1e-6f)
        assertTrue(AlbumFilterGuideExitTiming.STATIC_ALPHA < AlbumFilterGuideExitTiming.FLASH_PEAK_ALPHA)
    }

    @Test
    fun 列表底部滚动余量足够大避免被底部按钮挡住() {
        // 余量明显大于一条提示条高度，保证能完整滚进视野
        assertTrue(AlbumFilterGuideScrollMarginDp >= AlbumFilterGuideBarHeightDp)
        assertTrue(AlbumFilterGuideScrollMarginDp >= 96)
    }

    // ---- 滚动落点：停在屏幕最佳阅读位，而不是刚露出一半就停 ----

    @Test
    fun 滚动落点停在偏下舒适阅读区() {
        val viewportHeight = 1000f
        val offset = AlbumFilterGuideScrollTarget.targetScrollOffset(viewportHeight, AlbumFilterGuideBarHeightDp.toFloat())
        val centerFraction = (offset + AlbumFilterGuideBarHeightDp.toFloat() / 2f) / viewportHeight
        assertTrue(AlbumFilterGuideScrollTarget.isInComfortZone(centerFraction))
    }

    @Test
    fun 落点下提示条完整可见而非只露一半() {
        val viewportHeight = 891f
        val offset = AlbumFilterGuideScrollTarget.targetScrollOffset(viewportHeight, AlbumFilterGuideBarHeightDp.toFloat())
        assertTrue(AlbumFilterGuideScrollTarget.isFullyVisible(offset, viewportHeight, AlbumFilterGuideBarHeightDp.toFloat()))
        assertFalse(AlbumFilterGuideScrollTarget.isHalfRevealed(offset, viewportHeight, AlbumFilterGuideBarHeightDp.toFloat()))
    }

    // ---- 数据一致性回归：闪光/回位不改相册数据 ----

    @Test
    fun 退出筛选后相册集合与原始数据完全一致() {
        val before = all.toList()
        // 依次走一遍 LOCAL → CLOUD → ALL（等价于点击「显示全部」后清筛选）
        val local = filterCustomAlbums(all, CustomAlbumFilter.LOCAL, isCloud)
        val cloud = filterCustomAlbums(all, CustomAlbumFilter.CLOUD, isCloud)
        val backToAll = filterCustomAlbums(all, CustomAlbumFilter.ALL, isCloud)
        assertEquals(before, backToAll)
        assertEquals(all, backToAll)
        // 过滤只读不写：源列表顺序与内容原样
        assertEquals(listOf("a", "m", "c", "b"), all.map { it.id })
        assertEquals(2, local.size)
        assertEquals(2, cloud.size)
        // 隐藏数量与实际被滤掉的条数一致
        assertEquals(local.size, all.size - AlbumFilterGuide.hiddenCount(all.size, local.size))
    }
}
