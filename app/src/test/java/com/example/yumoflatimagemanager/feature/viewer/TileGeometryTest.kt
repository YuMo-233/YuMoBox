package com.example.yumoflatimagemanager.feature.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 瓦片几何的边界值钉死（§5.9 / §5.10）。
 *
 * 这些数字一旦被改动，最直接的后果是"瓦片错位"——画面里出现一块内容接不上的梯形。
 * 所以每个档位边界、每处 clamp 都要有明写的期望值，配合变异测试拦住误改。
 */
class TileGeometryTest {

    @Test
    fun `瓦片在源图中的跨度等于解码边长乘以层级`() {
        assertEquals(TileGeometry.TILE_PX, TileGeometry.tileSpanInSource(1))
        assertEquals(TileGeometry.TILE_PX * 2, TileGeometry.tileSpanInSource(2))
        assertEquals(TileGeometry.TILE_PX * 8, TileGeometry.tileSpanInSource(8))
    }

    @Test
    fun `层级超出上限按上限算`() {
        assertEquals(TileGeometry.TILE_PX * 8, TileGeometry.tileSpanInSource(64))
    }

    @Test
    fun `层级过低按 1 算`() {
        assertEquals(TileGeometry.TILE_PX, TileGeometry.tileSpanInSource(0))
        assertEquals(TileGeometry.TILE_PX, TileGeometry.tileSpanInSource(-4))
    }

    @Test
    fun `未放大时层级为 1`() {
        assertEquals(1, TileGeometry.levelFor(0.5f))
        assertEquals(1, TileGeometry.levelFor(1f))
    }

    @Test
    fun `所需采样倍数向上取到 2 的幂`() {
        assertEquals(2, TileGeometry.levelFor(1.5f))
        assertEquals(2, TileGeometry.levelFor(2f))
        assertEquals(4, TileGeometry.levelFor(3f))
        assertEquals(4, TileGeometry.levelFor(4f))
        assertEquals(8, TileGeometry.levelFor(5f))
    }

    @Test
    fun `层级不超过上限`() {
        assertEquals(TileGeometry.MAX_LEVEL, TileGeometry.levelFor(100f))
    }

    @Test
    fun `列数按跨度向上取整`() {
        // 1024 宽、跨度 512 → 正好 2 列
        assertEquals(2, TileGeometry.columns(1, 1024))
        // 1000 宽、跨度 512 → 2 列（第二列只占 488）
        assertEquals(2, TileGeometry.columns(1, 1000))
        // 513 → 2 列
        assertEquals(2, TileGeometry.columns(1, 513))
    }

    @Test
    fun `尺寸非法时行列数为零`() {
        assertEquals(0, TileGeometry.columns(1, 0))
        assertEquals(0, TileGeometry.rows(1, -10))
    }

    @Test
    fun `瓦片源矩形按行列偏移`() {
        val rect = TileGeometry.tileSrcRect(1, row = 1, col = 2, sourceWidth = 2000, sourceHeight = 2000)
        assertEquals(listOf(1024, 512, 1536, 1024), rect?.toList())
    }

    @Test
    fun `最后一行一列被裁剪到图内`() {
        // 1000×1000，跨度 512：第二列从 512 起，右边界被裁到 1000
        val rect = TileGeometry.tileSrcRect(1, row = 1, col = 1, sourceWidth = 1000, sourceHeight = 1000)
        assertEquals(listOf(512, 512, 1000, 1000), rect?.toList())
    }

    @Test
    fun `越界的瓦片返回 null`() {
        assertNull(TileGeometry.tileSrcRect(1, row = 5, col = 0, sourceWidth = 1000, sourceHeight = 1000))
        assertNull(TileGeometry.tileSrcRect(1, row = 0, col = 5, sourceWidth = 1000, sourceHeight = 1000))
        assertNull(TileGeometry.tileSrcRect(1, row = -1, col = 0, sourceWidth = 1000, sourceHeight = 1000))
    }

    @Test
    fun `图尺寸非法时瓦片源矩形为 null`() {
        assertNull(TileGeometry.tileSrcRect(1, 0, 0, 0, 1000))
        assertNull(TileGeometry.tileSrcRect(1, 0, 0, 1000, 0))
    }

    @Test
    fun `可见矩形落在单块内时只给一块并带外扩`() {
        // 2000×2000、跨度 512：左上小块外扩 1 块已被 clamp
        val keys = TileGeometry.tilesCovering(
            level = 1, sourceWidth = 2000, sourceHeight = 2000,
            srcLeft = 10, srcTop = 10, srcRight = 100, srcBottom = 100,
            marginTiles = 1,
        )
        // 应覆盖 (0,0)(0,1)(1,0)(1,1)
        assertEquals(4, keys.size)
        assertTrue(keys.contains(TileKey(1, 0, 0)))
        assertTrue(keys.contains(TileKey(1, 1, 1)))
    }

    @Test
    fun `外扩为零时只给相交的块`() {
        val keys = TileGeometry.tilesCovering(
            level = 1, sourceWidth = 2000, sourceHeight = 2000,
            srcLeft = 10, srcTop = 10, srcRight = 100, srcBottom = 100,
            marginTiles = 0,
        )
        assertEquals(listOf(TileKey(1, 0, 0)), keys)
    }

    @Test
    fun `可见矩形跨越四块时全部给出`() {
        val keys = TileGeometry.tilesCovering(
            level = 1, sourceWidth = 2000, sourceHeight = 2000,
            srcLeft = 500, srcTop = 500, srcRight = 600, srcBottom = 600,
            marginTiles = 0,
        )
        // 500 属于第 0 块、600 属于第 1 块（跨度 512）
        assertEquals(4, keys.size)
        assertTrue(keys.containsAll(listOf(
            TileKey(1, 0, 0), TileKey(1, 0, 1), TileKey(1, 1, 0), TileKey(1, 1, 1)
        )))
    }

    @Test
    fun `外扩不会越出图片边界`() {
        val keys = TileGeometry.tilesCovering(
            level = 1, sourceWidth = 1000, sourceHeight = 1000,
            srcLeft = 900, srcTop = 900, srcRight = 1000, srcBottom = 1000,
            marginTiles = 3,
        )
        // 1000/512 → 2×2 共 4 块，外扩也超不过 4
        assertEquals(4, keys.size)
        assertTrue(keys.all { it.row in 0..1 && it.col in 0..1 })
    }

    @Test
    fun `可见矩形越界时被 clamp 到图内`() {
        val keys = TileGeometry.tilesCovering(
            level = 1, sourceWidth = 1000, sourceHeight = 1000,
            srcLeft = -500, srcTop = -500, srcRight = 2000, srcBottom = 2000,
            marginTiles = 0,
        )
        assertEquals(4, keys.size)
    }

    @Test
    fun `图尺寸非法时没有瓦片`() {
        assertTrue(
            TileGeometry.tilesCovering(1, 0, 1000, 0, 0, 100, 100, 1).isEmpty()
        )
    }

    @Test
    fun `同层同一位置的瓦片身份相等`() {
        assertEquals(TileKey(2, 3, 4), TileKey(2, 3, 4))
        assertTrue(TileKey(2, 3, 4) != TileKey(2, 3, 5))
        assertTrue(TileKey(2, 3, 4) != TileKey(1, 3, 4))
    }

    // ==================== coarseLevelOf ====================

    @Test
    fun `粗层是层级翻倍 保持 2 的幂`() {
        assertEquals(2, TileGeometry.coarseLevelOf(1))
        assertEquals(4, TileGeometry.coarseLevelOf(2))
        assertEquals(8, TileGeometry.coarseLevelOf(4))
    }

    @Test
    fun `最粗档没有更粗的层`() {
        // MAX_LEVEL = 8，再往上就是整幅原图，没有"粗层"这回事
        assertEquals(0, TileGeometry.coarseLevelOf(8))
    }

    @Test
    fun `层级越界先夹再翻倍`() {
        // 0 与负数夹到 1，翻倍得 2
        assertEquals(2, TileGeometry.coarseLevelOf(0))
        assertEquals(2, TileGeometry.coarseLevelOf(-5))
        // 超过 MAX_LEVEL 夹到 8，结果为 0
        assertEquals(0, TileGeometry.coarseLevelOf(99))
    }

    @Test
    fun `粗层块数少于精层`() {
        // 同一张图上，粗一层（采样翻倍）的块数必须严格少于精层
        val fine = TileGeometry.tilesCovering(2, 4000, 3000, 0, 0, 4000, 3000, marginTiles = 0)
        val coarse = TileGeometry.tilesCovering(
            TileGeometry.coarseLevelOf(2), 4000, 3000, 0, 0, 4000, 3000, marginTiles = 0
        )
        assertTrue("粗层 ${coarse.size} 应少于精层 ${fine.size}", coarse.size < fine.size)
    }
}
