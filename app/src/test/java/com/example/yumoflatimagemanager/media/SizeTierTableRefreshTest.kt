package com.example.yumoflatimagemanager.media

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 屏幕尺寸变化后档位重算（横竖屏切换、分屏、折叠屏展开）。
 *
 * 真实退化场景：档位只在启动时按竖屏宽算一次。横屏后网格从 4 列变 6 列，
 * 每格实际像素宽变大，但解码目标仍是竖屏推出来的小值 → 格子被放大显示，肉眼可见发糊。
 * 这类缺陷不崩不报错，只会让人觉得"横屏后图变糊了"，最难被发现。
 */
@RunWith(RobolectricTestRunner::class)
class SizeTierTableRefreshTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        SizeTierTable.resetForTest()
    }

    @After
    fun tearDown() {
        SizeTierTable.resetForTest()
    }

    @Test
    fun `切换屏幕宽度后档位跟着变大`() {
        setScreen(width = 1080, height = 2340)
        SizeTierTable.refresh(context)
        val portrait = SizeTierTable.gridPx(4)

        // 横屏：宽高互换
        setScreen(width = 2340, height = 1080)
        val changed = SizeTierTable.refresh(context)
        val landscape = SizeTierTable.gridPx(4)

        assertThat(changed).isTrue()
        // 横屏每列更宽，解码目标必须更大，否则放大后发糊
        assertThat(landscape).isGreaterThan(portrait)
    }

    @Test
    fun `屏幕尺寸没变时不重算`() {
        setScreen(width = 1080, height = 2340)
        SizeTierTable.refresh(context)
        val first = SizeTierTable.gridPx(4)

        // 同一尺寸再调一次：不该有任何写入，返回值表示"没重算"
        val changed = SizeTierTable.refresh(context)

        assertThat(changed).isFalse()
        assertThat(SizeTierTable.gridPx(4)).isEqualTo(first)
    }

    @Test
    fun `未初始化时 refresh 等价于 init`() {
        setScreen(width = 1080, height = 2340)
        assertThat(SizeTierTable.isInitialized()).isFalse()

        val changed = SizeTierTable.refresh(context)

        assertThat(changed).isTrue()
        assertThat(SizeTierTable.isInitialized()).isTrue()
        assertThat(SizeTierTable.gridPx(4)).isGreaterThan(0)
    }

    @Test
    fun `展开到更大屏后封面档也变大`() {
        setScreen(width = 1080, height = 2340)
        SizeTierTable.refresh(context)
        val coverPortrait = SizeTierTable.albumCoverPx()

        // 折叠屏展开：宽度接近翻倍
        setScreen(width = 2000, height = 2200)
        SizeTierTable.refresh(context)

        assertThat(SizeTierTable.albumCoverPx()).isGreaterThan(coverPortrait)
    }

    @Test
    fun `旋转后列数越多档位越小的单调性仍成立`() {
        setScreen(width = 2340, height = 1080)
        SizeTierTable.refresh(context)

        val sizes = listOf(2, 3, 4, 5, 6, 7, 8).map { SizeTierTable.gridPx(it) }
        sizes.zipWithNext().forEach { (a, b) ->
            assertThat(b).isAtMost(a)
        }
    }

    @Test
    fun `档位等于格宽乘余量系数`() {
        // 钉住 1.3 这个余量：它是"历史常数 4 列=338 反推出来的等价系数"。
        // 没有这条断言，把余量删掉（变成 1.0）上面那些"更大/更小"的相对断言全都察觉不到，
        // 而实际后果是每个格子解码分辨率降 23%，肉眼可辨。
        val width = 1080
        val density = context.resources.displayMetrics.density
        setScreen(width = width, height = 2340)
        SizeTierTable.refresh(context)

        val cols = 4
        val spacingPx = (4 * density).toInt()
        val cellPx = (width - (cols - 1) * spacingPx).toFloat() / cols
        val expected = (cellPx * 1.3f).toInt()

        // 允许 ±2px：spacing/取整的边界差异，但不能停在 cellPx 本身
        assertThat(SizeTierTable.gridPx(cols)).isWithin(2).of(expected)
        assertThat(SizeTierTable.gridPx(cols)).isGreaterThan(cellPx.toInt())
    }

    private fun setScreen(width: Int, height: Int) {
        val dm = context.resources.displayMetrics
        dm.widthPixels = width
        dm.heightPixels = height
    }
}
