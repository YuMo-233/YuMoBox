package com.example.yumoflatimagemanager.media

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * 下载落盘后的时间校正（保序红线），Robolectric 走真实文件 IO + 真实 ExifInterface。
 *
 * 锁住一条真机踩到的坑：`ExifInterface.saveAttributes()` 会重写文件、把 mtime 顶回"现在"，
 * 所以 **EXIF 必须先写、mtime 后设**——顺序写反会让日期写不进去（mtime 停在下载时刻）。
 */
@RunWith(RobolectricTestRunner::class)
class FinalizeDownloadedTimeTest {

    @get:Rule
    val storage = TempExternalStorageRule()

    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    /** 最小可被 ExifInterface 打开的 PNG（1×1）。 */
    private fun tinyPng(): ByteArray {
        val bmp = android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888)
        val out = java.io.ByteArrayOutputStream()
        bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    private fun tmpFile(name: String): File {
        val dir = File(storage.folder.root, "pics").apply { mkdirs() }
        return File(dir, name).apply { writeBytes(tinyPng()) }
    }

    @Test
    fun `无EXIF且云端可信则写回拍摄时间`() {
        val f = tmpFile("a.png")
        val want = java.time.Instant.parse("2019-06-15T08:30:00Z").toEpochMilli()
        val ok = TimeMetadataUpdater.finalizeDownloadedTime(context, f, want, cloudTrusted = true)
        assertThat(ok).isTrue()
        // mtime 必须精确落在目标时刻（EXIF 后写会把它顶回"现在"，本用例就是防这个）
        assertThat(f.lastModified() / 1000).isEqualTo(want / 1000)
    }

    @Test
    fun `云端不可信则不写（绝不拿上传时刻冒充拍摄时间）`() {
        val f = tmpFile("b.png")
        val bogus = java.time.Instant.parse("2027-01-01T00:00:00Z").toEpochMilli()
        val before = f.lastModified()
        val ok = TimeMetadataUpdater.finalizeDownloadedTime(context, f, bogus, cloudTrusted = false)
        assertThat(ok).isFalse()
        assertThat(f.lastModified()).isEqualTo(before)
    }

    @Test
    fun `文件自带EXIF时只对齐mtime不动EXIF`() {
        val f = tmpFile("c.png")
        // 先写入一个"原图自带"的拍摄时间
        val own = java.time.Instant.parse("2015-03-03T03:03:03Z").toEpochMilli()
        TimeMetadataUpdater.updateTakenTimeWithExif(context, Uri.fromFile(f), own)
        val readBack = TimeMetadataUpdater.readTakenTimeFromExif(f)
        assertThat(readBack).isNotNull()

        // 云端给一个不同的（更晚）时间：应保留文件自带 EXIF 的拍摄时间，不覆盖
        val cloudLater = java.time.Instant.parse("2020-01-01T00:00:00Z").toEpochMilli()
        TimeMetadataUpdater.finalizeDownloadedTime(context, f, cloudLater, cloudTrusted = true)
        val after = TimeMetadataUpdater.readTakenTimeFromExif(f)
        assertThat(after).isEqualTo(readBack) // EXIF 未被改动
        // mtime 对齐到文件自带 EXIF 的拍摄时间（而非云端值）
        assertThat(kotlin.math.abs(f.lastModified() - own)).isLessThan(2000L)
    }

    @Test
    fun `非EXIF格式只对齐mtime`() {
        // .gif 不在 EXIF 白名单：写不了 EXIF，但 mtime 必须对齐（否则日期停在下载时刻）
        val dir = File(storage.folder.root, "pics").apply { mkdirs() }
        val f = File(dir, "d.gif").apply { writeBytes(byteArrayOf(0x47, 0x49, 0x46)) }
        val want = java.time.Instant.parse("2018-08-08T08:08:08Z").toEpochMilli()
        TimeMetadataUpdater.finalizeDownloadedTime(context, f, want, cloudTrusted = true)
        assertThat(f.lastModified() / 1000).isEqualTo(want / 1000)
    }
}
