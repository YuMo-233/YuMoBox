package com.example.yumoflatimagemanager.feature.viewer

/**
 * 瓦片几何（纯函数，无 Android 依赖）。
 *
 * 对应 §5.10「瓦片金字塔」与 §5.9「双轨区域解码」里**能跨平台复用**的那部分：
 * 层级怎么选、可见区域盖住哪几块、每块在源图里是哪个矩形。
 *
 * 与文档的差异（有意为之）：
 * - 文档的层级是"一整张金字塔"，每层全图切块、上一级 4 块合成下一级 1 块。本项目不预建金字塔，
 *   而是**按需只解可见区域**——同一套 level/tile 坐标语义，但只解用到的那几块。
 * - 层级一律取 **2 的整数次幂**（文档 §5.9 同款要求）：`BitmapRegionDecoder` 的 `inSampleSize`
 *   只接受 2 的幂，且移位换算坐标无余数误差。
 */
object TileGeometry {

    /** 单块瓦片的解码边长（像素）。越小越省内存、块数越多；512 是常见大图浏览器的折中值。 */
    const val TILE_PX = 512

    /** 最大降采样档。超过这个倍数的图（约 4096 短边以上）按最大档处理，再粗就没有意义了。 */
    const val MAX_LEVEL = 8

    /** 一块瓦片在源图坐标系里覆盖的边长（源像素）= 解码边长 × 降采样倍数。 */
    fun tileSpanInSource(level: Int): Int = TILE_PX * level.coerceIn(1, MAX_LEVEL)

    /**
     * 按"需要多精细"选层级。
     *
     * @param requiredSample 渲染这段源像素需要多大的降采样倍数：`可见源宽度 / 屏幕像素宽度`。
     *        值 ≤1 表示屏幕装不下这么多源像素（放大了），必须按原分辨率解 → 层级 1。
     * @return 2 的整数次幂，范围 `[1, MAX_LEVEL]`。
     */
    fun levelFor(requiredSample: Float): Int {
        if (!(requiredSample > 1f)) return 1
        var level = 1
        while (level < requiredSample && level < MAX_LEVEL) level *= 2
        return level
    }

    /**
     * 相邻的**更粗一层**的层级编号；已是最粗档时返回 0（表示没有粗层可用）。
     *
     * 用来实现规范 §5.10「每帧同时只准备当前层 + 一层更粗」：精瓦片还没解出来时，
     * 先把粗层的对应区域放大铺上，视觉上是"略糊"而不是"这一块和周围不一样"。
     * 粗层块数只有精层的 1/4，解出来快得多，几乎总能先到。
     *
     * 取 `level * 2` 而不是 `level + 1`：采样倍数必须是 2 的幂，见 [levelFor]。
     */
    fun coarseLevelOf(level: Int): Int {
        val safe = level.coerceIn(1, MAX_LEVEL)
        if (safe >= MAX_LEVEL) return 0
        return safe * 2
    }

    /** 该层级下横向分几列。 */
    fun columns(level: Int, sourceWidth: Int): Int {
        if (sourceWidth <= 0) return 0
        return (sourceWidth + tileSpanInSource(level) - 1) / tileSpanInSource(level)
    }

    /** 该层级下纵向分几行。 */
    fun rows(level: Int, sourceHeight: Int): Int {
        if (sourceHeight <= 0) return 0
        return (sourceHeight + tileSpanInSource(level) - 1) / tileSpanInSource(level)
    }

    /**
     * 某块瓦片在**源图坐标系**里的矩形，自动裁剪到图内。
     * @return `intArrayOf(left, top, right, bottom)`；越界或图尺寸非法时返回 null。
     */
    fun tileSrcRect(level: Int, row: Int, col: Int, sourceWidth: Int, sourceHeight: Int): IntArray? {
        if (sourceWidth <= 0 || sourceHeight <= 0 || row < 0 || col < 0) return null
        val span = tileSpanInSource(level)
        val left = col * span
        val top = row * span
        if (left >= sourceWidth || top >= sourceHeight) return null
        val right = minOf(left + span, sourceWidth)
        val bottom = minOf(top + span, sourceHeight)
        return intArrayOf(left, top, right, bottom)
    }

    /**
     * 与给定源图矩形相交（再各外扩 [marginTiles] 块）的所有瓦片。
     *
     * 外扩是为滚动/拖动时**提前解一点**，避免每移动一像素就换一批块。文档 §5.5 的活跃/预载窗口
     * 也是这个意思，这里用"块数"而不是"行数"表达，因为详情页只跟可见矩形走。
     */
    fun tilesCovering(
        level: Int,
        sourceWidth: Int,
        sourceHeight: Int,
        srcLeft: Int,
        srcTop: Int,
        srcRight: Int,
        srcBottom: Int,
        marginTiles: Int = 1,
    ): List<TileKey> {
        if (sourceWidth <= 0 || sourceHeight <= 0) return emptyList()
        val span = tileSpanInSource(level)
        val maxCol = columns(level, sourceWidth) - 1
        val maxRow = rows(level, sourceHeight) - 1
        if (maxCol < 0 || maxRow < 0) return emptyList()

        val clampLeft = srcLeft.coerceIn(0, sourceWidth - 1)
        val clampTop = srcTop.coerceIn(0, sourceHeight - 1)
        val clampRight = srcRight.coerceIn(1, sourceWidth)
        val clampBottom = srcBottom.coerceIn(1, sourceHeight)

        val margin = marginTiles.coerceAtLeast(0)
        val firstCol = (clampLeft / span - margin).coerceIn(0, maxCol)
        val lastCol = ((clampRight - 1) / span + margin).coerceIn(0, maxCol)
        val firstRow = (clampTop / span - margin).coerceIn(0, maxRow)
        val lastRow = ((clampBottom - 1) / span + margin).coerceIn(0, maxRow)

        if (firstCol > lastCol || firstRow > lastRow) return emptyList()

        val out = ArrayList<TileKey>((lastCol - firstCol + 1) * (lastRow - firstRow + 1))
        for (row in firstRow..lastRow) {
            for (col in firstCol..lastCol) {
                out.add(TileKey(level, row, col))
            }
        }
        return out
    }
}

/** 一块瓦片的身份：层级 + 行 + 列。同一张图内唯一。 */
data class TileKey(val level: Int, val row: Int, val col: Int)
