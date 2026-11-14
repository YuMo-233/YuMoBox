package com.example.yumoflatimagemanager.media

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/**
 * 下载落盘后的时间校正（时间保真红线），Robolectric 走真实文件 IO + 真实 ExifInterface。
 *
 * 锁住两条真机踩到的坑：
 * 1. `ExifInterface.saveAttributes()` 会重写文件、把 mtime 顶回"现在"，所以 **EXIF 必须先写、mtime 后设**。
 * 2. **拍摄时间与修改时间各自独立对齐**：mtime 优先用云端 `lastModifiedDateTime`（上传回写的本地真
 *    mtime），不再被写成"拍摄时间的副本"，更不能停在"下载时刻"（按修改时间排序窜最前的根因）。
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

    private fun ms(iso: String) = java.time.Instant.parse(iso).toEpochMilli()

    private fun hint(
        taken: Long = 0, trusted: Boolean = false, modified: Long = 0, video: Boolean = false
    ) = TimeMetadataUpdater.CloudTimeHint(taken, trusted, modified, video)

    @Test
    fun `mtime 用云端修改时间而非拍摄时间`() = runBlocking {
        val f = tmpFile("a.png")
        val taken = ms("2019-06-15T08:30:00Z")
        val modified = ms("2020-02-02T02:02:02Z")
        val ok = TimeMetadataUpdater.finalizeDownloadedTime(
            context, f, hint(taken = taken, trusted = true, modified = modified)
        )
        assertThat(ok).isTrue()
        // 拍摄时间写进 EXIF（可信云端值）
        assertThat(TimeMetadataUpdater.readTakenTimeFromExif(f)).isEqualTo(taken)
        // mtime = 云端修改时间（不是拍摄时间，更不是下载时刻）
        assertThat(f.lastModified() / 1000).isEqualTo(modified / 1000)
    }

    @Test
    fun `云端不可信则不写EXIF但mtime仍用云端修改时间`() = runBlocking {
        val f = tmpFile("b.png")
        val bogus = ms("2027-01-01T00:00:00Z") // 上传时刻冒充，不可信
        val modified = ms("2020-03-03T03:03:03Z")
        TimeMetadataUpdater.finalizeDownloadedTime(
            context, f, hint(taken = bogus, trusted = false, modified = modified)
        )
        // 绝不拿上传时刻冒充拍摄时间
        assertThat(TimeMetadataUpdater.readTakenTimeFromExif(f)).isNull()
        // 修改时间仍保真
        assertThat(f.lastModified() / 1000).isEqualTo(modified / 1000)
    }

    @Test
    fun `文件自带EXIF时EXIF不动但mtime用云端修改时间`() = runBlocking {
        val f = tmpFile("c.png")
        val own = ms("2015-03-03T03:03:03Z")
        TimeMetadataUpdater.updateTakenTimeWithExif(context, Uri.fromFile(f), own)
        val readBack = TimeMetadataUpdater.readTakenTimeFromExif(f)
        assertThat(readBack).isNotNull()

        val cloudTaken = ms("2019-01-01T00:00:00Z")
        val modified = ms("2021-04-04T04:04:04Z")
        TimeMetadataUpdater.finalizeDownloadedTime(
            context, f, hint(taken = cloudTaken, trusted = true, modified = modified)
        )
        // 原图自带 EXIF 优先：不被云端拍摄时间覆盖
        assertThat(TimeMetadataUpdater.readTakenTimeFromExif(f)).isEqualTo(readBack)
        // mtime 用云端修改时间（独立于拍摄时间）
        assertThat(f.lastModified() / 1000).isEqualTo(modified / 1000)
    }

    @Test
    fun `视频只对齐mtime`() = runBlocking {
        // .mp4 不在 EXIF 白名单：写不了 EXIF，但 mtime 必须对齐
        val dir = File(storage.folder.root, "pics").apply { mkdirs() }
        val f = File(dir, "d.mp4").apply { writeBytes(byteArrayOf(0, 0, 0, 0x18)) }
        val modified = ms("2018-08-08T08:08:08Z")
        TimeMetadataUpdater.finalizeDownloadedTime(
            context, f, hint(taken = 0, trusted = false, modified = modified, video = true)
        )
        assertThat(f.lastModified() / 1000).isEqualTo(modified / 1000)
    }

    @Test
    fun `云端无修改时间时退可信拍摄时间`() = runBlocking {
        val f = tmpFile("e.png")
        val taken = ms("2017-05-05T05:05:05Z")
        TimeMetadataUpdater.finalizeDownloadedTime(
            context, f, hint(taken = taken, trusted = true, modified = 0)
        )
        // modified=0 → mtime 退到可信拍摄时间（不落下载时刻）
        assertThat(f.lastModified() / 1000).isEqualTo(taken / 1000)
    }

    @Test
    fun `三者都无则不动`() = runBlocking {
        val f = tmpFile("f.png")
        val before = f.lastModified()
        val ok = TimeMetadataUpdater.finalizeDownloadedTime(context, f, hint())
        assertThat(ok).isFalse()
        assertThat(f.lastModified()).isEqualTo(before)
    }
}
