package com.example.yumoflatimagemanager.media

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * EXIF 日期串解析（下载保序红线的地基）：纯函数，锁住时区/占位值/非法串的边界。
 * 对应 bug："下载后日期变成上传时间" 里"读文件自带拍摄时间"的一环。
 */
class ExifDateParseTest {

    private val utc = ZoneId.of("UTC")
    private val shanghai = ZoneId.of("Asia/Shanghai")

    @Test
    fun `带偏移按偏移解析`() {
        // 2020-01-01 08:00:00 +08:00 == 2020-01-01 00:00:00 UTC
        val ms = TimeMetadataUpdater.parseExifDateToMillis("2020:01:01 08:00:00", "+08:00", utc)
        assertThat(ms).isEqualTo(java.time.Instant.parse("2020-01-01T00:00:00Z").toEpochMilli())
    }

    @Test
    fun `无偏移用传入时区`() {
        val ms = TimeMetadataUpdater.parseExifDateToMillis("2020:01:01 08:00:00", null, shanghai)
        assertThat(ms).isEqualTo(java.time.Instant.parse("2020-01-01T00:00:00Z").toEpochMilli())
    }

    @Test
    fun `负偏移解析`() {
        val ms = TimeMetadataUpdater.parseExifDateToMillis("2020:01:01 00:00:00", "-05:00", utc)
        assertThat(ms).isEqualTo(java.time.Instant.parse("2020-01-01T05:00:00Z").toEpochMilli())
    }

    @Test
    fun `占位值返回null`() {
        assertThat(TimeMetadataUpdater.parseExifDateToMillis("0000:00:00 00:00:00", null, utc)).isNull()
    }

    @Test
    fun `空串与非法串返回null`() {
        assertThat(TimeMetadataUpdater.parseExifDateToMillis(null, null, utc)).isNull()
        assertThat(TimeMetadataUpdater.parseExifDateToMillis("", null, utc)).isNull()
        assertThat(TimeMetadataUpdater.parseExifDateToMillis("not-a-date", null, utc)).isNull()
    }

    @Test
    fun `早于1970返回null`() {
        assertThat(TimeMetadataUpdater.parseExifDateToMillis("1969:12:31 23:59:59", null, utc)).isNull()
    }

    @Test
    fun `非法偏移串回退到时区`() {
        // 偏移不匹配 ±HH:mm → 用传入时区，不抛异常
        val ms = TimeMetadataUpdater.parseExifDateToMillis("2020:01:01 00:00:00", "bogus", utc)
        assertThat(ms).isEqualTo(java.time.Instant.parse("2020-01-01T00:00:00Z").toEpochMilli())
    }

    @Test
    fun `ZoneOffset 与 ZoneId 等价于同刻`() {
        val a = TimeMetadataUpdater.parseExifDateToMillis("2021:06:15 12:30:45", "+00:00", shanghai)
        val b = TimeMetadataUpdater.parseExifDateToMillis("2021:06:15 12:30:45", null, ZoneOffset.UTC)
        assertThat(a).isEqualTo(b)
    }
}
