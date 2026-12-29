package com.example.yumoflatimagemanager.ui.components

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.exifinterface.media.ExifInterface
import com.example.yumoflatimagemanager.feature.viewer.CanvasRect
import com.example.yumoflatimagemanager.feature.viewer.HdCanvasTransition
import com.example.yumoflatimagemanager.feature.viewer.RegionTileLoader
import com.example.yumoflatimagemanager.feature.viewer.TileKey
import com.example.yumoflatimagemanager.feature.viewer.ViewerOrientation
import com.example.yumoflatimagemanager.feature.viewer.ViewerTilePlanner
import com.example.yumoflatimagemanager.feature.viewer.ViewerTileSource
import com.github.chrisbanes.photoview.PhotoView
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 云端大图「缩略图升原图」后区域瓦片（局部高清）的**渲染**回归判据。
 *
 * 线上症状：云端相册点开的是缩略图（如 400×300），慢慢完整；原图（4000×3000）解析出来后
 * 画面反而只剩左上角一块，退出详情页重进照旧。
 *
 * 病根：瓦片路径对「源图」有两份真相——切块的几何按缩略图尺寸算，像素从解析出的原图读。
 * 于是 (0,0,缩略图宽,缩略图高) 在原图上只是左上角的一小块，被归一化后铺满整幅画布。
 *
 * 判据走生产同一条链路：真 PhotoView + 真 FilterCrossfadeBitmapDrawable + 生产同款瓦片规划
 * （ViewerTilePlanner），最后 photoView.draw(Canvas) 真栅格化到 1080×1920 位图，采样四象限
 * 中心 60×60 的平均色——四个象限各是各的颜色，才算整幅铺对。
 * 比例一致（4:3 预览 → 4:3 原图）与比例不一致（1:1 预览 → 4:3 原图）各一条。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CloudHdTileRenderTest {

    private val viewW = 1080
    private val viewH = 1920

    private val RED = Color.rgb(255, 0, 0)
    private val GREEN = Color.rgb(0, 255, 0)
    private val BLUE = Color.rgb(0, 0, 255)
    private val YELLOW = Color.rgb(255, 255, 0)

    private val originalW = 4000
    private val originalH = 3000

    private fun res() = RuntimeEnvironment.getApplication().resources

    /** 四象限测试位图：TL 红、TR 绿、BL 蓝、BR 黄。 */
    private fun quadBitmap(w: Int, h: Int): Bitmap {
        val hw = w / 2
        val hh = h / 2
        val px = IntArray(w * h)
        for (y in 0 until h) {
            for (x in 0 until w) {
                px[y * w + x] = when {
                    x < hw && y < hh -> RED
                    x >= hw && y < hh -> GREEN
                    x < hw && y >= hh -> BLUE
                    else -> YELLOW
                }
            }
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(px, 0, w, 0, 0, w, h)
        return bmp
    }

    @Test
    fun `竖拍照片转正后四角和局部解码方向一致`() {
        val file = java.io.File.createTempFile("portrait", ".jpg", RuntimeEnvironment.getApplication().cacheDir)
        val key = file.absolutePath
        try {
            file.outputStream().use { quadBitmap(640, 320).compress(Bitmap.CompressFormat.JPEG, 98, it) }
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            val orientation = checkNotNull(ViewerOrientation.read(file, 640, 320))
            val photo = orientation.orient(android.graphics.BitmapFactory.decodeFile(key))
            assertTrue(photo.width == 320 && photo.height == 640)
            assertTrue(RegionTileLoader.openSource(key) { android.graphics.BitmapRegionDecoder.newInstance(key, false) })
            for ((i, color) in listOf(BLUE, RED, YELLOW, GREEN).withIndex()) {
                val x = (i % 2) * 160
                val y = (i / 2) * 320
                val tile = checkNotNull(RegionTileLoader.decodeTile(key, TileKey(1, i / 2, i % 2),
                    intArrayOf(x, y, x + 160, y + 320), orientation))
                assertTrue(tile.width == 160 && tile.height == 320)
                assertColor(avgArgb(photo, x + 80, y + 160), color, 12, "整图第 $i 角")
                assertColor(avgArgb(tile, 80, 160), color, 12, "局部第 $i 角")
            }
        } finally {
            RegionTileLoader.release(key)
            file.delete()
        }
    }

    private fun laidOutPhotoView(): PhotoView {
        val pv = PhotoView(RuntimeEnvironment.getApplication())
        pv.minimumScale = 1f
        pv.mediumScale = 1.75f
        pv.maximumScale = 10f
        pv.measure(
            View.MeasureSpec.makeMeasureSpec(viewW, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(viewH, View.MeasureSpec.EXACTLY)
        )
        pv.layout(0, 0, viewW, viewH)
        return pv
    }

    private fun render(pv: PhotoView): Bitmap {
        val out = Bitmap.createBitmap(viewW, viewH, Bitmap.Config.ARGB_8888)
        pv.draw(Canvas(out))
        return out
    }

    private fun avgArgb(bmp: Bitmap, cx: Int, cy: Int, side: Int = 60): IntArray {
        val half = side / 2
        val x0 = (cx - half).coerceIn(0, bmp.width - side)
        val y0 = (cy - half).coerceIn(0, bmp.height - side)
        val arr = IntArray(side * side)
        bmp.getPixels(arr, 0, side, x0, y0, side, side)
        var r = 0L
        var g = 0L
        var b = 0L
        var a = 0L
        for (p in arr) {
            a += (p ushr 24) and 0xff
            r += (p ushr 16) and 0xff
            g += (p ushr 8) and 0xff
            b += p and 0xff
        }
        val n = arr.size.toLong()
        return intArrayOf((r / n).toInt(), (g / n).toInt(), (b / n).toInt(), (a / n).toInt())
    }

    private fun quadCenters(rc: CanvasRect): List<IntArray> = listOf(
        intArrayOf((rc.left + rc.width * 0.25f).toInt(), (rc.top + rc.height * 0.25f).toInt()),
        intArrayOf((rc.left + rc.width * 0.75f).toInt(), (rc.top + rc.height * 0.25f).toInt()),
        intArrayOf((rc.left + rc.width * 0.25f).toInt(), (rc.top + rc.height * 0.75f).toInt()),
        intArrayOf((rc.left + rc.width * 0.75f).toInt(), (rc.top + rc.height * 0.75f).toInt()),
    )

    private fun fmt(c: IntArray) =
        "rgba(" + c[0] + "," + c[1] + "," + c[2] + ",a=" + c[3] + ")"

    private fun assertColor(actual: IntArray, expected: Int, tol: Int, msg: String) {
        val er = Color.red(expected)
        val eg = Color.green(expected)
        val eb = Color.blue(expected)
        val ok = kotlin.math.abs(actual[0] - er) <= tol &&
            kotlin.math.abs(actual[1] - eg) <= tol &&
            kotlin.math.abs(actual[2] - eb) <= tol &&
            actual[3] >= 200
        assertTrue(
            msg + "（实际=" + fmt(actual) + "，期望=rgba(" + er + "," + eg + "," + eb + ",a=255)）",
            ok
        )
    }

    private fun assertQuadrants(bmp: Bitmap, rc: CanvasRect, tag: String) {
        val q = quadCenters(rc).map { avgArgb(bmp, it[0], it[1]) }
        println("[" + tag + "] rect=" + rc + " quad=" + q.joinToString { fmt(it) })
        assertColor(q[0], RED, 70, tag + " 左上象限应红")
        assertColor(q[1], GREEN, 70, tag + " 右上象限应绿")
        assertColor(q[2], BLUE, 70, tag + " 左下象限应蓝")
        assertColor(q[3], YELLOW, 70, tag + " 右下象限应黄")
    }

    /** 从原图位图裁出 rect：等价于生产里 BitmapRegionDecoder.decodeRegion(srcRect) 的取像素语义。 */
    private fun crop(original: Bitmap, rect: IntArray): Bitmap =
        Bitmap.createBitmap(original, rect[0], rect[1], rect[2] - rect[0], rect[3] - rect[1])

    /**
     * 按生产同款规则造瓦片：每块的矩形取自 source（几何），像素从解码器读到的图（云图即原图）。
     * 两者是不是同一张图，就是这份测试要钉死的东西。
     */
    private fun tilesFor(
        source: ViewerTileSource,
        plan: ViewerTilePlanner.TilePlan,
        decoded: Bitmap,
    ): List<FilterCrossfadeBitmapDrawable.Tile> =
        (plan.keys + plan.coarseKeys).map { key ->
            val rect = source.tileRect(key)!!
            FilterCrossfadeBitmapDrawable.Tile(crop(decoded, rect), rect, source.width, source.height)
        }

    private fun displayRectOf(pv: PhotoView): CanvasRect {
        val r = pv.displayRect!!
        return CanvasRect(left = r.left, top = r.top, width = r.width(), height = r.height())
    }

    private fun thumbSource(w: Int, h: Int) =
        ViewerTileSource(uri = "thumb://cloud/1", width = w, height = h)

    private fun originalSource() =
        ViewerTileSource(uri = "file:///cache/cloud_view/full_1.img", width = originalW, height = originalH)

    /** 预览(缩略图) → 原图整幅到位 → 来源升格 → 生产同款瓦片规划 → 渲染断言。 */
    private fun runUpgradeCase(thumbW: Int, thumbH: Int, tag: String) {
        val pv = laidOutPhotoView()

        // 低清：云端缩略图（画布锁在缩略图尺寸上）
        val thumb = FilterCrossfadeBitmapDrawable(res(), quadBitmap(thumbW, thumbH))
        thumb.lockIntrinsicSize(thumbW, thumbH)
        pv.setImageDrawable(thumb)
        assertQuadrants(render(pv), displayRectOf(pv), tag + " 低清")

        // 高清整幅到位：画布换成原图 4000×3000（生产走 startCanvasSwap 的 setImageDrawable）
        val original = quadBitmap(originalW, originalH)
        val hd = FilterCrossfadeBitmapDrawable(res(), original)
        hd.setIntrinsicSize(originalW, originalH)
        pv.setImageDrawable(hd)

        // fit-center 尺寸正确：4:3 原图在 1080×1920 里应铺成 1080×810 且垂直居中
        val fit = HdCanvasTransition.fitRect(originalW, originalH, viewW, viewH)!!
        val shown = displayRectOf(pv)
        assertTrue(
            tag + " fit 尺寸应为 1080×810，实际=" + shown,
            kotlin.math.abs(shown.width - fit.width) <= 1.5f &&
                kotlin.math.abs(shown.height - fit.height) <= 1.5f &&
                kotlin.math.abs(shown.left - fit.left) <= 1.5f &&
                kotlin.math.abs(shown.top - fit.top) <= 1.5f
        )

        // 生产：来源从缩略图升格成解析出的原图（几何尺寸与解码地址一起换）
        val source = ViewerTilePlanner.upgrade(thumbSource(thumbW, thumbH), originalSource())
        assertTrue(
            tag + " 升格后来源必须指向原图尺寸（几何与解码同一张图），实际=" + source,
            source.width == originalW && source.height == originalH
        )

        val plan = ViewerTilePlanner.plan(source, displayRectOf(pv), viewW.toFloat(), viewH.toFloat())
        if (plan != null) hd.setTiles(tilesFor(source, plan, original))

        assertQuadrants(render(pv), fit, tag + " 升原图后")
    }

    /** 比例一致：4:3 缩略图 400×300 → 4:3 原图 4000×3000。 */
    @Test
    fun `云图升原图_比例一致_四象限完整`() {
        runUpgradeCase(400, 300, "比例一致")
    }

    /** 比例不一致：1:1 缩略图 400×400 → 4:3 原图 4000×3000（画布也要换）。 */
    @Test
    fun `云图升原图_比例不一致_四象限完整`() {
        runUpgradeCase(400, 400, "比例不一致")
    }

    /**
     * 放大态看细节时瓦片确实在画：屏幕上的像素必须与「原图直出、同倍率同焦点」的参照一致。
     * 这条把「瓦片把整幅画成左上角」直接钉死——参照就是同一张原图、同一个矩阵。
     */
    @Test
    fun `云图升原图后放大_瓦片像素与原图直出参照一致`() {
        val original = quadBitmap(originalW, originalH)
        val zoom = 5f
        val focusX = viewW / 2f
        val focusY = viewH / 2f

        // 参照：直接拿原图当整幅，同倍率同焦点
        val refPv = laidOutPhotoView()
        val refDrawable = FilterCrossfadeBitmapDrawable(res(), original)
        refDrawable.setIntrinsicSize(originalW, originalH)
        refPv.setImageDrawable(refDrawable)
        refPv.setScale(zoom, focusX, focusY, false)
        val ref = render(refPv)

        // 被测：缩略图 → 原图整幅（深解码降采样到 1000×750 的打底）→ 升格来源 → 瓦片
        val pv = laidOutPhotoView()
        val thumb = FilterCrossfadeBitmapDrawable(res(), quadBitmap(400, 300))
        thumb.lockIntrinsicSize(400, 300)
        pv.setImageDrawable(thumb)
        val hd = FilterCrossfadeBitmapDrawable(res(), quadBitmap(1000, 750))
        hd.setIntrinsicSize(1000, 750)
        pv.setImageDrawable(hd)
        pv.setScale(zoom, focusX, focusY, false)

        val source = ViewerTilePlanner.upgrade(thumbSource(400, 300), originalSource())
        val plan = ViewerTilePlanner.plan(source, displayRectOf(pv), viewW.toFloat(), viewH.toFloat())
        assertTrue("放大 5 倍后必须请求区域瓦片（实际没有请求）", plan != null)
        hd.setTiles(tilesFor(source, plan!!, original))

        val tiled = render(pv)
        println("[zoom] refRect=" + displayRectOf(refPv) + " tiledRect=" + displayRectOf(pv))
        val samples = listOf(
            220 to 380,
            860 to 380,
            220 to 1540,
            860 to 1540,
        )
        for ((x, y) in samples) {
            val e = avgArgb(ref, x, y)
            val a = avgArgb(tiled, x, y)
            println("[zoom] at(" + x + "," + y + ") ref=" + fmt(e) + " tiled=" + fmt(a))
            val near = kotlin.math.abs(a[0] - e[0]) <= 70 &&
                kotlin.math.abs(a[1] - e[1]) <= 70 &&
                kotlin.math.abs(a[2] - e[2]) <= 70
            assertTrue(
                "放大后瓦片像素应与原图直出参照一致：at(" + x + "," + y + ") 实际=" + fmt(a) + " 参照=" + fmt(e),
                near
            )
        }
    }
}
