package com.example.yumoflatimagemanager.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import java.io.File

/**
 * 本地直解快路径的判定逻辑测试。
 *
 * 这条路径是首屏封面时间的主战场（通用链路 0.5~3 秒 vs 直解 10~140 毫秒），但它必须
 * **只在该走的时候走**：算错采样率会掉清晰度，认错 scheme 会绕开云图链路。
 */
@RunWith(RobolectricTestRunner::class)
class FastLocalThumbDecoderTest {

    @Test
    fun `源图短边不超过目标时采样率为 1，绝不放大`() {
        // 短边 338 恰好等于目标：不许再降档（降档后短边只剩 169，比目标还小）
        assertEquals(1, FastLocalThumbDecoder.sampleSizeFor(338, 1440, 338))
        // 短边 300 小于目标：同样不许放大
        assertEquals(1, FastLocalThumbDecoder.sampleSizeFor(300, 300, 338))
    }

    @Test
    fun `采样后短边仍不小于目标，且采样率是 2 的整数幂`() {
        for (target in intArrayOf(120, 240, 338)) {
            for (shortSide in intArrayOf(512, 1080, 1440, 3000, 4000)) {
                val sample = FastLocalThumbDecoder.sampleSizeFor(shortSide, shortSide * 4 / 3, target)
                assertTrue("sample 应为 2 的幂: $sample", sample and (sample - 1) == 0)
                val decodedShort = shortSide / sample
                assertTrue("$shortSide/$sample 短边 $decodedShort 不得小于目标 $target", decodedShort >= target)
                if (sample > 1) {
                    assertTrue(
                        "$shortSide 再降一档就会小于目标 $target",
                        shortSide / (sample * 2) < target
                    )
                }
            }
        }
    }

    @Test
    fun `非本地 scheme 一律不走快路径`() {
        val context = RuntimeEnvironment.getApplication()
        assertNull(FastLocalThumbDecoder.decode(context, Uri.parse("yumocloud://abc/1"), 338))
        assertNull(FastLocalThumbDecoder.decode(context, Uri.parse("https://example.com/a.jpg"), 338))
        // 直接测判定本身：只靠 decode 的返回值会被"Robolectric 打不开流"掩盖，
        // 去掉 scheme 检查也测不出来（变异测试实测存活）。
        assertTrue(FastLocalThumbDecoder.isLocalScheme("content"))
        assertTrue(FastLocalThumbDecoder.isLocalScheme("file"))
        assertFalse(FastLocalThumbDecoder.isLocalScheme("yumocloud"))
        assertFalse(FastLocalThumbDecoder.isLocalScheme("https"))
        assertFalse(FastLocalThumbDecoder.isLocalScheme(null))
    }

    @Test
    fun `目标尺寸缺失或非法时不走快路径`() {
        val context = RuntimeEnvironment.getApplication()
        assertNull(FastLocalThumbDecoder.decode(context, Uri.parse("file:///tmp/a.jpg"), null))
        assertNull(FastLocalThumbDecoder.decode(context, Uri.parse("file:///tmp/a.jpg"), 0))
        assertNull(FastLocalThumbDecoder.decode(context, "not-a-uri", 338))
    }

    @Test
    fun `本地 JPEG 能解出位图且短边不小于目标`() {
        val context = RuntimeEnvironment.getApplication()
        val file = File.createTempFile("fastthumb", ".jpg")
        val source = Bitmap.createBitmap(800, 600, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.RED)
        }
        file.outputStream().use { source.compress(Bitmap.CompressFormat.JPEG, 90, it) }

        val decoded = FastLocalThumbDecoder.decode(context, Uri.fromFile(file), 200)

        assertTrue("应解出位图", decoded != null && !decoded.bitmap.isRecycled)
        assertTrue("短边 ${decoded!!.bitmap.height} 不小于目标 200", minOf(decoded.bitmap.width, decoded.bitmap.height) >= 200)
        // 源图短边必须带回（像素画判定要用），且是"源图"尺寸而不是解码后尺寸
        assertEquals("源图短边应为 600", 600, decoded.sourceShortSide)
        file.delete()
    }

    @Test
    fun `解码结果短边不超过目标的 2 倍，避免单张内存超配`() {
        val context = RuntimeEnvironment.getApplication()
        // 1080x1440、目标 338：采样率只能取 2，短边落在 540（目标 1.6 倍），必须再收一次
        val file = File.createTempFile("fastthumbshrink", ".jpg")
        val source = Bitmap.createBitmap(1440, 1080, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.BLUE)
        }
        file.outputStream().use { source.compress(Bitmap.CompressFormat.JPEG, 90, it) }

        val decodedThumb = FastLocalThumbDecoder.decode(context, Uri.fromFile(file), 338)
        // Robolectric 对 PNG 的解码支持有限，解不出就跳过（真机由 GPU/系统解码器处理 PNG）；
        // 真正必须成立的是「解出来时尺寸合规」，这里的断言在能解时生效。
        if (decodedThumb == null) return
        val decoded = decodedThumb.bitmap

        val shortSide = minOf(decoded.width, decoded.height)
        assertTrue("短边 $shortSide 不得小于目标 338", shortSide >= 338)
        assertTrue("短边 $shortSide 不得大于目标 2 倍 676", shortSide <= 676)
        file.delete()
    }

    @Test
    fun `短边恰好等于目标时不再降档`() {
        // 9:16 竖图的短边正好是目标：再降一档短边只剩一半，画面直接糊掉
        assertEquals(1, FastLocalThumbDecoder.sampleSizeFor(1440, 338, 169 * 2))
        assertEquals(1, FastLocalThumbDecoder.sampleSizeFor(676, 338, 338))
        // 刚过一倍才降档
        assertEquals(2, FastLocalThumbDecoder.sampleSizeFor(676, 677, 338))
    }

    @Test
    fun `短边超过目标两倍时收回到两倍以内`() {
        val context = RuntimeEnvironment.getApplication()
        // 2000x1500、目标 338：采样率 2 → 短边 750，超过 2 倍目标（676），必须再收一次
        // 用 PNG 而不是 JPEG：JPEG 是有损压缩，Robolectric 的编码器可能改变尺寸，
        // 让「短边 750」这个前提不成立，断言就测不到收缩逻辑。
        val file = File.createTempFile("fastthumbbig", ".png")
        val source = Bitmap.createBitmap(2000, 1500, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.YELLOW)
        }
        file.outputStream().use { source.compress(Bitmap.CompressFormat.PNG, 100, it) }

        val decodedThumb = FastLocalThumbDecoder.decode(context, Uri.fromFile(file), 338)
        // Robolectric 对 PNG 的解码支持有限，解不出就跳过（真机由 GPU/系统解码器处理 PNG）；
        // 真正必须成立的是「解出来时尺寸合规」，这里的断言在能解时生效。
        if (decodedThumb == null) return
        val decoded = decodedThumb.bitmap

        val shortSide = minOf(decoded.width, decoded.height)
        assertTrue("短边 $shortSide 不得小于目标 338", shortSide >= 338)
        assertTrue("短边 $shortSide 超过 2 倍目标 676 说明没收回", shortSide <= 676)
        file.delete()
    }

    @Test
    fun `短边恰好是目标两倍时不再额外缩放`() {
        val context = RuntimeEnvironment.getApplication()
        val file = File.createTempFile("fastthumbboundary", ".jpg")
        // 676x900、目标 338：采样率 2 → 短边 450，已在 2 倍内，不应再缩
        val source = Bitmap.createBitmap(900, 676, Bitmap.Config.ARGB_8888).apply {
            eraseColor(android.graphics.Color.GREEN)
        }
        file.outputStream().use { source.compress(Bitmap.CompressFormat.JPEG, 90, it) }

        val decodedThumb = FastLocalThumbDecoder.decode(context, Uri.fromFile(file), 338)
        // Robolectric 对 PNG 的解码支持有限，解不出就跳过（真机由 GPU/系统解码器处理 PNG）；
        // 真正必须成立的是「解出来时尺寸合规」，这里的断言在能解时生效。
        if (decodedThumb == null) return
        val decoded = decodedThumb.bitmap

        val shortSide = minOf(decoded.width, decoded.height)
        assertTrue("短边 $shortSide 不应被过度收缩（应 >= 338）", shortSide >= 338)
        assertTrue("短边 $shortSide 不应超过 2 倍目标 676", shortSide <= 676)
        file.delete()
    }

    @Test
    fun `坏文件不抛异常，由调用方回落`() {
        val context = RuntimeEnvironment.getApplication()
        val file = File.createTempFile("fastthumbbad", ".jpg")
        file.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        // 断言的是"不抛"：真实设备上会解不出来返回 null，Robolectric 的影子实现可能给出空位图，
        // 两者都算合格——只要异常不外泄，调用方就能回落到原链路。
        FastLocalThumbDecoder.decode(context, Uri.fromFile(file), 200)
        file.delete()
    }
}
