package com.example.yumoflatimagemanager.sync.media

import android.net.Uri
import com.example.yumoflatimagemanager.data.CloudState
import com.example.yumoflatimagemanager.data.ImageItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 移动的云端侧纯逻辑：`CloudMediaMover.resolveCloudItems` / `uniqueName`。
 * 真移动语义：源相册（含云端）移完变少；这两个函数决定"哪些图能在云端被定位/移动"与"目标重名怎么落位"。
 */
@RunWith(RobolectricTestRunner::class)
class CloudMediaMoverTest {

    private fun cloudImage(remoteId: String, name: String = "a.jpg", album: String = "源相册") = ImageItem(
        id = "cloud_$remoteId",
        uri = Uri.parse("yumocloud://$remoteId"),
        albumId = album,
        name = name,
        cloudState = CloudState.CLOUD_ONLY,
        remoteId = remoteId
    )

    private fun localImage(path: String, name: String = "a.jpg", remoteId: String? = null) = ImageItem(
        id = "local_$path",
        uri = Uri.parse("file://$path"),
        albumId = "源相册",
        name = name,
        cloudState = CloudState.LOCAL,
        remoteId = remoteId
    )

    // ── resolveCloudItems ────────────────────────────────────────────

    @Test
    fun `纯云项 直接用自带 remoteId`() {
        val img = cloudImage("R1")
        val out = CloudMediaMover.resolveCloudItems(listOf(img), { it }, emptyMap(), emptyMap())
        assertEquals(listOf("R1"), out.map { it.second })
    }

    @Test
    fun `本地项 经落点表反查 remoteId`() {
        val img = localImage("/sdcard/a.jpg")
        val keyToRemote = mapOf("/sdcard/a.jpg" to "R9")
        val out = CloudMediaMover.resolveCloudItems(listOf(img), { it.removePrefix("file://") }, keyToRemote, emptyMap())
        assertEquals(listOf("R9"), out.map { it.second })
    }

    @Test
    fun `本地项 落点表未命中时回退按文件名查云端清单`() {
        val img = localImage("/sdcard/x/a.jpg", name = "a.jpg")
        val out = CloudMediaMover.resolveCloudItems(listOf(img), { it }, emptyMap(), mapOf("a.jpg" to "R7"))
        assertEquals(listOf("R7"), out.map { it.second })
    }

    @Test
    fun `云端完全定位不到（纯本地新增图）被跳过`() {
        val img = localImage("/sdcard/new.jpg", name = "new.jpg")
        val out = CloudMediaMover.resolveCloudItems(listOf(img), { it }, emptyMap(), emptyMap())
        assertTrue(out.isEmpty())
    }

    @Test
    fun `remoteId 自带优先于落点表与文件名`() {
        val img = localImage("/sdcard/a.jpg", remoteId = "OWN")
        val out = CloudMediaMover.resolveCloudItems(
            listOf(img), { it }, mapOf("file:///sdcard/a.jpg" to "TBL"), mapOf("a.jpg" to "NAME")
        )
        assertEquals(listOf("OWN"), out.map { it.second })
    }

    @Test
    fun `混合列表 只保留可定位的项`() {
        val items = listOf(
            cloudImage("C1", name = "c1.jpg"),
            localImage("/sdcard/none.jpg", name = "none.jpg"),
            localImage("/sdcard/b.jpg", name = "b.jpg", remoteId = "C2")
        )
        val out = CloudMediaMover.resolveCloudItems(listOf(items[0], items[1], items[2]), { it }, emptyMap(), emptyMap())
        assertEquals(listOf("C1", "C2"), out.map { it.second })
    }

    // ── uniqueName ───────────────────────────────────────────────────

    @Test
    fun `无重名时保持原名`() {
        val taken = mutableSetOf("other.jpg")
        assertEquals("a.jpg", CloudMediaMover.uniqueName("a.jpg", taken))
    }

    @Test
    fun `重名时在扩展名前加序号`() {
        val taken = mutableSetOf("a.jpg")
        assertEquals("a (1).jpg", CloudMediaMover.uniqueName("a.jpg", taken))
    }

    @Test
    fun `连续重名递增到空位`() {
        val taken = mutableSetOf("a.jpg", "a (1).jpg", "a (2).jpg")
        assertEquals("a (3).jpg", CloudMediaMover.uniqueName("a.jpg", taken))
    }

    @Test
    fun `无扩展名文件重名加序号`() {
        val taken = mutableSetOf("noext")
        assertEquals("noext (1)", CloudMediaMover.uniqueName("noext", taken))
    }
}
