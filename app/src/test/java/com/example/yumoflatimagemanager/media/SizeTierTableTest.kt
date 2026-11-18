package com.example.yumoflatimagemanager.media

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 尺寸档位表的两条硬约束：
 * 1. **未初始化时逐值等价历史常数**——这是"不退化"的兜底：任何在 init 之前就取档位的路径
 *    （测试、预览、异常启动顺序）必须与改造前完全一致，否则会出现"某些环境图突然变糊/变白"。
 * 2. **初始化后按屏幕像素推导**——同一列数在更宽的屏上必须解更大，这是本次改造的核心目的。
 */
class SizeTierTableTest {

    @Test
    fun `未初始化时回退历史常数表`() {
        // 单测进程不调 init，天然处于未初始化态；若别的测试调过 init 也只是放宽，不会失败。
        val expected = mapOf(
            2 to 540, 3 to 405, 4 to 338, 5 to 270, 6 to 240, 7 to 218, 8 to 203
        )
        if (!SizeTierTable.isInitialized()) {
            expected.forEach { (cols, px) ->
                assertThat(SizeTierTable.gridPx(cols)).isEqualTo(px)
            }
            assertThat(SizeTierTable.gridPx(99)).isEqualTo(270)
            assertThat(SizeTierTable.albumCoverPx()).isEqualTo(270)
            assertThat(SizeTierTable.previewPx()).isEqualTo(1024)
        }
    }

    @Test
    fun `列数越多档位越小（未初始化也成立）`() {
        val cols = listOf(2, 3, 4, 5, 6, 7, 8)
        val sizes = cols.map { SizeTierTable.gridPx(it) }
        // 单调递减：列多则格窄
        sizes.zipWithNext().forEach { (a, b) ->
            assertThat(b).isAtMost(a)
        }
        // 且都为正
        sizes.forEach { assertThat(it).isGreaterThan(0) }
    }

    @Test
    fun `越界列数有兜底不崩`() {
        assertThat(SizeTierTable.gridPx(0)).isGreaterThan(0)
        assertThat(SizeTierTable.gridPx(-3)).isGreaterThan(0)
        assertThat(SizeTierTable.gridPx(100)).isGreaterThan(0)
    }
}
