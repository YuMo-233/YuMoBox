package com.example.yumoflatimagemanager.data.cloud

import android.net.Uri
import com.example.yumoflatimagemanager.data.CloudUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** ADR 0057：新 `yumocloud://<provider>/<accountShortId>/<remoteId>` 与旧单段只读兼容。 */
@RunWith(RobolectricTestRunner::class)
class CloudUriTest {

    @Test
    fun `新格式生成与解析往返一致`() {
        val ref = CloudRef(CloudProvider.ONEDRIVE, "od_default", "ABC!123")
        val s = CloudUri.format(ref)
        assertEquals("yumocloud://ONEDRIVE/od_default/ABC!123", s)
        assertEquals(ref, CloudUri.parse(s))
        assertEquals(ref, CloudUri.parse(Uri.parse(s)))
        assertEquals("ABC!123", CloudUri.remoteIdOf(Uri.parse(s)))
        // ImageItem.uri（Uri 走 Android 字符串化）与 TagData.cloudId（原样字符串）逐字一致
        assertEquals(s, CloudUri.of(ref).toString())
    }

    @Test
    fun `ALIYUN 新格式按 provider 解析`() {
        val ref = CloudRef(CloudProvider.ALIYUN, "ali_x9y8", "file-1")
        assertEquals("yumocloud://ALIYUN/ali_x9y8/file-1", CloudUri.format(ref))
        assertEquals(ref, CloudUri.parse(CloudUri.format(ref)))
        assertEquals("file-1", CloudUri.remoteIdOf(Uri.parse(CloudUri.format(ref))))
    }

    @Test
    fun `旧格式只读兼容解析到默认 OneDrive 账号`() {
        val legacy = "yumocloud://LEGACY_REMOTE_1"
        val expected = CloudRef(CloudProvider.ONEDRIVE, CloudUri.DEFAULT_ONEDRIVE_ACCOUNT_ID, "LEGACY_REMOTE_1")
        assertEquals(expected, CloudUri.parse(legacy))
        assertEquals("LEGACY_REMOTE_1", CloudUri.remoteIdOf(Uri.parse(legacy)))
        assertEquals("yumocloud://ONEDRIVE/od_default/LEGACY_REMOTE_1", CloudUri.canonical(legacy))
        // 同一个解析/生成函数：旧串规范化 == 新写侧（oneDriveRef + of/format）产出的字面
        assertEquals(
            CloudUri.format(CloudUri.oneDriveRef("LEGACY_REMOTE_1")),
            CloudUri.of(CloudUri.oneDriveRef("LEGACY_REMOTE_1")).toString()
        )
    }

    @Test
    fun `非云 scheme 与坏串解析为 null`() {
        assertNull(CloudUri.parse("content://media/external/images/media/1"))
        assertNull(CloudUri.parse("file:///sdcard/a.jpg"))
        assertNull(CloudUri.parse("yumocloud://"))
    }
}