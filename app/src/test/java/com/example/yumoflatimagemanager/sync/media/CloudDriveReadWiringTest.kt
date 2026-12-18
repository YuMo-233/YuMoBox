package com.example.yumoflatimagemanager.sync.media

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CachedCloudImage
import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudAccountRouting
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Item 377 阶段 4b：多服务商账号路由与 CloudDriveItem delta 应用。 */
@RunWith(RobolectricTestRunner::class)
class CloudDriveReadWiringTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun `providerOf 区分账号服务商且默认账号仍只兜底 OneDrive`() {
        val db = "cloud_drive_read_routing_test.db"
        context.deleteDatabase(db)
        val store = CloudStore(context, db)
        try {
            assertTrue(store.insertAccount(CloudAccount(id = "od_1", provider = CloudProvider.ONEDRIVE, providerAccountId = "home1")))
            assertTrue(store.insertAccount(CloudAccount(id = "ali_1", provider = CloudProvider.ALIYUN, providerAccountId = "ali1")))
            assertEquals(CloudProvider.ONEDRIVE, CloudAccountRouting.providerOf("od_1", context))
            assertEquals(CloudProvider.ALIYUN, CloudAccountRouting.providerOf("ali_1", context))
            assertEquals("od_1", CloudAccountRouting.defaultOneDriveAccountId(context))
        } finally {
            store.close()
            context.deleteDatabase(db)
        }
    }

    @Test
    fun `applyDriveDeltaDetailed 保留改名并把文件归到新父`() {
        val existing = mapOf(
            "folder1" to CachedCloudAlbum(
                cloudDriveId = "folder1", name = "Trip", childCount = 1,
                images = mutableListOf(
                    CachedCloudImage(
                        remoteId = "img1", name = "a.jpg", size = 10, eTag = "e1",
                        captureMillis = 100, captureTrusted = true, lastModifiedMillis = 200
                    )
                )
            )
        )
        val delta = listOf(
            CloudDriveItem(id = "folder1", name = "Trip2", isFolder = true, childCount = 1),
            CloudDriveItem(
                id = "img2", name = "b.mp4", isFolder = false, sizeBytes = 20, eTag = "e2",
                parentId = "folder1", mimeType = "video/mp4", createdMillis = 500,
                modifiedMillis = 600, captureTrusted = true
            ),
            CloudDriveItem(id = "img1", name = "a.jpg", isFolder = false, deleted = true, parentId = "folder1")
        )
        val result = MediaCloudScanner.applyDriveDeltaDetailed(existing, delta)
        val album = result.albums["folder1"]!!
        assertEquals("Trip2", album.name)
        assertEquals("Trip", result.renamed["folder1"])
        assertEquals(listOf("img2"), album.images.map { it.remoteId })
        assertTrue(album.images[0].isVideo)
        assertTrue(album.images[0].captureTrusted)
        assertFalse(album.images[0].remoteId == "img1")
    }
}
