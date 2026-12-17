package com.example.yumoflatimagemanager.feature.viewer

/**
 * 区域解码（瓦片）的**唯一来源**。
 *
 * 硬约束：[width]/[height] 描述的那张图，必须与 [uri] 指向的可解码内容是同一张图。
 * 几何（切成哪几块、某块在源图的哪个矩形）按 [width]/[height] 算，像素从 [uri] 读。
 * 两者一旦指了不同的图，解出来的那块就是张冠李戴：云端缩略图升原图时几何按缩略图尺寸
 * 算、像素从解析后的原图读，(0,0,缩略图宽高) 落在原图上只是左上角一小块，却能铺满
 * 整幅画布 —— 线上「低清时完整、高清一到只剩左上角」就是这么来的。
 */
data class ViewerTileSource(
    val uri: String,
    val width: Int,
    val height: Int,
) {
    val usable: Boolean get() = uri.isNotEmpty() && width > 0 && height > 0

    /** 某块瓦片在本来源坐标系里的矩形 `[left, top, right, bottom]`；越界返回 null。 */
    fun tileRect(key: TileKey): IntArray? =
        TileGeometry.tileSrcRect(key.level, key.row, key.col, width, height)
}

/** 瓦片请求的几何决策（纯函数，无 Android 依赖，可单测）。 */
object ViewerTilePlanner {

    /** 视口外扩几块：滚动/拖动时提前解一点，避免每移一点就换一批块。 */
    const val MARGIN_TILES = 1

    /** 一次请求：一层精瓦片 + 一层相邻粗瓦片（粗层 `coarseLevel` 为 0 表示已到最粗档）。 */
    data class TilePlan(
        val level: Int,
        val coarseLevel: Int,
        val keys: List<TileKey>,
        val coarseKeys: List<TileKey>,
    )

    /**
     * 要不要上瓦片、上哪几块。
     *
     * 只要屏幕装不下那么多源像素（放大了）就该上：判定与切块全部只认 [source] 的尺寸，
     * 不再另找第二份「源图尺寸」。返回 null 表示「不需要区域瓦片」。
     */
    fun plan(
        source: ViewerTileSource,
        display: CanvasRect,
        viewWidth: Float,
        viewHeight: Float,
    ): TilePlan? {
        if (!source.usable) return null
        if (display.width <= 0f || display.height <= 0f) return null
        if (viewWidth <= 0f || viewHeight <= 0f) return null

        val pixelRatio = display.width / source.width
        if (!ViewerLevelPolicy.shouldPreferRegion(pixelRatio)) return null

        val level = TileGeometry.levelFor(1f / pixelRatio)
        val coarseLevel = TileGeometry.coarseLevelOf(level)

        // 可见视口 → 源图坐标。display 是图片在视图坐标系里的位置，
        // 所以 (视图坐标 − display.left) / display.width × 源宽 = 源坐标。
        val scaleX = source.width / display.width
        val scaleY = source.height / display.height
        val srcLeft = kotlin.math.floor(-display.left * scaleX).toInt()
        val srcTop = kotlin.math.floor(-display.top * scaleY).toInt()
        val srcRight = kotlin.math.ceil((viewWidth - display.left) * scaleX).toInt()
        val srcBottom = kotlin.math.ceil((viewHeight - display.top) * scaleY).toInt()

        val keys = TileGeometry.tilesCovering(
            level = level,
            sourceWidth = source.width,
            sourceHeight = source.height,
            srcLeft = srcLeft,
            srcTop = srcTop,
            srcRight = srcRight,
            srcBottom = srcBottom,
            marginTiles = MARGIN_TILES,
        )
        if (keys.isEmpty()) return null

        // 粗层同样覆盖可见区（外扩同量）。粗层方块边长是精层的 2 倍，块数约为 1/4。
        val coarseKeys = if (coarseLevel > 0) {
            TileGeometry.tilesCovering(
                level = coarseLevel,
                sourceWidth = source.width,
                sourceHeight = source.height,
                srcLeft = srcLeft,
                srcTop = srcTop,
                srcRight = srcRight,
                srcBottom = srcBottom,
                marginTiles = MARGIN_TILES,
            )
        } else {
            emptyList()
        }

        return TilePlan(level = level, coarseLevel = coarseLevel, keys = keys, coarseKeys = coarseKeys)
    }

    /**
     * 升格：云端原图解析出来后，瓦片该认哪一张图。
     *
     * @param current 当前来源（几何 + 地址都是缩略图）
     * @param original 解析出的原图来源（几何 + 地址都是原图）
     */
    fun upgrade(current: ViewerTileSource, original: ViewerTileSource?): ViewerTileSource =
        // 整份替换：几何（宽高）与地址一起换成原图的。只换地址 = 按缩略图切块、
        // 从原图读像素，解出来的那块是原图左上角，铺满画布就是「只剩左上角」（ADR 0058）。
        original ?: current
}
