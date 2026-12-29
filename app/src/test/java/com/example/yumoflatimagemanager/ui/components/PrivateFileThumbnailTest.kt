package com.example.yumoflatimagemanager.ui.components

import android.graphics.Bitmap
import android.net.Uri
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class PrivateFileThumbnailTest {
    @get:Rule val tmp = TemporaryFolder()
    private val context get() = RuntimeEnvironment.getApplication()

    private fun photo(): File {
        val dir = tmp.newFolder(".旅行 相册")
        File(dir, ".nomedia").createNewFile()
        return File(dir, "照片 +#1.JPG").also { file ->
            val bitmap = Bitmap.createBitmap(960, 640, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.BLUE)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            bitmap.recycle()
        }
    }

    @Test fun prefetchMakesPrivatePhotoAvailableBeforeComposition() = runBlocking {
        val file = photo()
        val uri = Uri.fromFile(file)
        assertNull(cachedImageFor(uri, 240))
        preloadLowResThumbnailThrottled(context, uri, 240)
        val first = checkNotNull(cachedImageFor(uri, 240))
        assertTrue(first.width in 1..480 && first.height in 1..480)
        preloadLowResThumbnailThrottled(context, uri, 240)
        assertSame(first, cachedImageFor(uri, 240))
        assertEquals(setOf(".nomedia", file.name), file.parentFile!!.list()!!.toSet())
        invalidateImageCachesFor(uri)
        assertNull(cachedImageFor(uri, 240))
    }

    @Test fun largeFileUsesSampledFileDecodeInsteadOfWholeFileBuffer() {
        val file = photo()
        RandomAccessFile(file, "rw").use { it.setLength(9L * 1024 * 1024) }
        val thumb = checkNotNull(FastLocalThumbDecoder.decode(context, Uri.fromFile(file), 200))
        assertEquals(640, thumb.sourceShortSide)
        assertTrue(minOf(thumb.bitmap.width, thumb.bitmap.height) in 200..400)
    }

    @Test fun exifOrientationAppliesToBothPreviewAndSharpPhoto() = runBlocking {
        val file = photo()
        androidx.exifinterface.media.ExifInterface(file).apply {
            setAttribute("Orientation", "6") // 顺时针旋转 90 度
            saveAttributes()
        }
        val uri = Uri.fromFile(file)
        preloadLowResThumbnailThrottled(context, uri, 240, visible = true)
        val preview = checkNotNull(cachedImageFor(uri, 240))
        assertTrue(preview.height > preview.width)
        val sharp = checkNotNull(FastLocalThumbDecoder.decode(context, uri, 240))
        assertTrue(sharp.bitmap.height > sharp.bitmap.width)
        invalidateImageCachesFor(uri)
    }

    @Test fun ignoresVideosAndNonImageFiles() {
        for (ext in listOf("mp4", "mkv", "txt")) {
            val uri = Uri.fromFile(tmp.newFile("clip.$ext"))
            preloadLowResThumbnail(context, uri, 240)
            assertNull(cachedImageFor(uri, 240))
        }
    }
}
