package com.example.yumoflatimagemanager.sync.media

import android.net.Uri
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CachedCloudImage
import com.example.yumoflatimagemanager.data.CloudAlbumBinding
import org.junit.Assert.assertFalse
import com.example.yumoflatimagemanager.data.CloudState
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.feature.mediaops.manager.localMoveSubset
import com.example.yumoflatimagemanager.feature.mediaops.manager.splitResolvableCloudItems
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 移动的云端侧纯逻辑：`CloudMediaMover.resolveCloudItems` / `uniqueName`，
 * 以及逐张收尾判定 `localMoveSubset` / `splitResolvableCloudItems`（只删本地搬成功的项、不按名字猜删）。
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

    private val source = CloudAlbumBinding("A", "src", "cloud_A_src", "local_src")
    private val target = CloudAlbumBinding("A", "dst", "cloud_A_dst", null)
    private val other = CloudAlbumBinding("B", "src", "cloud_B_src", "local_other")
    private val current = CachedCloudImage("same", "photo.jpg", 15, "v1")

    private fun planFor(destination: CloudAlbumBinding? = target) = CloudMediaMover.plan(
        listOf(cloudImage("same", current.name, source.cloudAlbumId)),
        destination?.albumId ?: "local_only", destination?.driveId, destination != null,
        listOfNotNull(source, other, destination).associateWith { binding ->
            CachedCloudAlbum(binding.driveId, "旅行", images = mutableListOf(current.copy()))
        }
    )

    @Test fun `相同文件名和远端编号仍须复核父目录和最新版本`() {
        val live = CloudDriveItem(current.remoteId, current.name, false, parentId = source.driveId,
            mimeType = "image/jpeg", eTag = current.eTag)
        fun matches(item: CloudDriveItem) = CloudMediaMover.sameRemoteVersion(current, source.driveId, item)
        assertTrue(matches(live))
        assertFalse(matches(live.copy(eTag = "v2")))
        assertFalse(matches(live.copy(parentId = "child")))
        assertFalse(matches(live.copy(isFolder = true)))
        assertFalse(matches(live.copy(deleted = true)))
        assertFalse(matches(live.copy(mimeType = "application/pdf")))
        assertFalse(matches(live.copy(id = "another")))
    }

    @Test fun `同名册同远端编号不能换账号换来源或换目标目录`() {
        val plan = planFor()
        assertTrue(CloudMediaMover.matchesPlan(plan, source, target, current))
        assertFalse(CloudMediaMover.matchesPlan(plan, other, target, current))
        assertFalse(CloudMediaMover.matchesPlan(plan, source.copy(accountId = "B"), target, current))
        assertFalse(CloudMediaMover.matchesPlan(plan, source.copy(localAlbumId = "new"), target, current))
        assertFalse(CloudMediaMover.matchesPlan(plan, source, target.copy(accountId = "B"), current))
        assertFalse(CloudMediaMover.matchesPlan(plan, source, target.copy(driveId = "other"), current))
        assertFalse(CloudMediaMover.matchesPlan(plan, source, null, current))
    }

    @Test fun `纯云首次绑定可继续但随后换目录或文件版本会暂停`() {
        val bound = target.copy(localAlbumId = "local_dest")
        assertTrue(CloudMediaMover.matchesPlan(planFor(), source, bound, current))
        assertFalse(CloudMediaMover.matchesPlan(planFor(bound), source, bound.copy(localAlbumId = "new"), current))
        assertFalse(CloudMediaMover.matchesPlan(planFor(), source, bound, current.copy(eTag = "v2")))
        assertFalse(CloudMediaMover.matchesPlan(planFor(), source, bound, current.copy(remoteId = "new")))
    }

    @Test fun `本地目标在途中接入云端不能继续按未接入删源`() {
        val plan = planFor(null)
        assertTrue(CloudMediaMover.matchesPlan(plan, source, null, current))
        assertFalse(CloudMediaMover.matchesPlan(plan, source, target, current))
    }

    // ── resolveCloudItems ────────────────────────────────────────────

    @Test
    fun `纯云项 直接用自带 remoteId`() {
        val img = cloudImage("R1")
        val out = CloudMediaMover.resolveCloudItems(listOf(img), { it }, emptyMap())
        assertEquals(listOf("R1"), out.map { it.second })
    }

    @Test
    fun `本地项 经落点表反查 remoteId`() {
        val img = localImage("/sdcard/a.jpg")
        val keyToRemote = mapOf("/sdcard/a.jpg" to "R9")
        val out = CloudMediaMover.resolveCloudItems(listOf(img), { it.removePrefix("file://") }, keyToRemote)
        assertEquals(listOf("R9"), out.map { it.second })
    }

    @Test
    fun `本地项 云端有同名项也不按文件名猜 remoteId`() {
        // remoteId 缺失 + 云端有同名文件：旧实现会命中 R7 并据此删源云端（猜着删错图）。
        val img = localImage("/sdcard/x/a.jpg", name = "a.jpg")
        val out = CloudMediaMover.resolveCloudItems(listOf(img), { it }, emptyMap())
        assertTrue(out.isEmpty())
    }

    @Test
    fun `云端完全定位不到（纯本地新增图）被跳过`() {
        val img = localImage("/sdcard/new.jpg", name = "new.jpg")
        val out = CloudMediaMover.resolveCloudItems(listOf(img), { it }, emptyMap())
        assertTrue(out.isEmpty())
    }

    @Test
    fun `remoteId 自带优先于落点表`() {
        val img = localImage("/sdcard/a.jpg", remoteId = "OWN")
        val out = CloudMediaMover.resolveCloudItems(
            listOf(img), { it }, mapOf("file:///sdcard/a.jpg" to "TBL")
        )
        assertEquals(listOf("OWN"), out.map { it.second })
    }

    @Test
    fun `空白 remoteId 不算命中 交回落点表`() {
        val img = localImage("/sdcard/a.jpg", remoteId = "")
        val out = CloudMediaMover.resolveCloudItems(
            listOf(img), { it.removePrefix("file://") }, mapOf("/sdcard/a.jpg" to "TBL")
        )
        assertEquals(listOf("TBL"), out.map { it.second })
    }

    @Test
    fun `混合列表 只保留可定位的项`() {
        val items = listOf(
            cloudImage("C1", name = "c1.jpg"),
            localImage("/sdcard/none.jpg", name = "none.jpg"),
            localImage("/sdcard/b.jpg", name = "b.jpg", remoteId = "C2")
        )
        val out = CloudMediaMover.resolveCloudItems(listOf(items[0], items[1], items[2]), { it }, emptyMap())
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

    // ── 逐张收尾（Item 335：只删本地搬成功的项 / 私密相册不带点 / 复制不碰云端） ──

    /** 私密相册的图：本地落点是 `.名` 目录，但 albumId 与云端相册名都是**不带点**的。 */
    private fun privateLocalImage(path: String, name: String = "a.jpg", remoteId: String? = null) = ImageItem(
        id = "local_$path",
        uri = Uri.parse("file://$path"),
        albumId = "私密册",
        name = name,
        cloudState = CloudState.LOCAL,
        remoteId = remoteId
    )

    @Test
    fun `私密相册 本地落在点目录 云端仍按不带点的相册名处理`() {
        // 本地落点目录是 `.私密册`，但云端身份仍是 albumId="私密册"（无点）——绝不拼 `album/.私密册`。
        val img = privateLocalImage("/sdcard/Pictures/.私密册/a.jpg")
        val keyToRemote = mapOf("/sdcard/Pictures/.私密册/a.jpg" to "R5")
        val out = CloudMediaMover.resolveCloudItems(listOf(img), { it.removePrefix("file://") }, keyToRemote)
        assertEquals(listOf("R5"), out.map { it.second })
        assertEquals("私密册", out.single().first.albumId)
        assertTrue(out.single().first.albumId?.startsWith(".") == false)
    }

    @Test
    fun `本地部分成功 只对成功子集收尾云端`() {
        // finalNames 只有真正搬成功的项：没进 finalNames 的那张，云端源必须保留（不许被删）。
        val a = localImage("/sdcard/源相册/a.jpg", name = "a.jpg", remoteId = "RA")
        val b = localImage("/sdcard/源相册/b.jpg", name = "b.jpg", remoteId = "RB")
        val subset = localMoveSubset(listOf(a, b), mapOf(a.id to "a.jpg"))
        val resolved = CloudMediaMover.resolveCloudItems(subset, { it }, emptyMap())
        assertEquals(listOf("RA"), resolved.map { it.second })
    }

    @Test
    fun `本地全部成功 收尾集合等于整批`() {
        val a = localImage("/sdcard/x/a.jpg", remoteId = "RA")
        val b = localImage("/sdcard/x/b.jpg", remoteId = "RB")
        val subset = localMoveSubset(listOf(a, b), mapOf(a.id to "a.jpg", b.id to "b (1).jpg"))
        assertEquals(listOf(a.id, b.id), subset.map { it.id })
    }
    @Test
    fun `本地全部失败 收尾集合为空 云端一张都不动`() {
        val a = localImage("/sdcard/x/a.jpg", remoteId = "RA")
        assertTrue(localMoveSubset(listOf(a), emptyMap()).isEmpty())
        assertTrue(CloudMediaMover.resolveCloudItems(localMoveSubset(listOf(a), emptyMap()), { it }, emptyMap()).isEmpty())
    }

    @Test
    fun `未定位项 单独计数 不混进已删或失败`() {
        val (resolvable, unresolved) = splitResolvableCloudItems(
            listOf(
                localImage("/sdcard/x/a.jpg", remoteId = "RA"),
                localImage("/sdcard/x/b.jpg"),
                localImage("/sdcard/x/c.jpg", remoteId = "  ")
            )
        )
        assertEquals(1, resolvable.size)
        assertEquals(2, unresolved.size)
    }

    @Test
    fun `云图落地后 id 变为 downloaded 仍按该 id 命中 且 remoteId 保留`() {
        // 移动端 ensureLocal 把云图替换成 id="downloaded_<hash>"、remoteId 保留的本地项，
        // 真正喂给 moveFilesToAlbum 的就是这份。收尾基数必须是这份（finalNames 的键是 downloaded_...），
        // 否则拿原来的云图 id 去比对会一张都命中不了 → 本地搬成功、云端源却不删（云端留重复）。
        val downloaded = ImageItem(
            id = "downloaded_123",
            uri = Uri.parse("file:///sdcard/源相册/a.jpg"),
            albumId = "源相册",
            name = "a.jpg",
            cloudState = CloudState.LOCAL,
            remoteId = "RD"
        )
        val original = cloudImage("RD")
        val subset = localMoveSubset(listOf(downloaded), mapOf(downloaded.id to "a.jpg"))
        assertEquals(listOf("downloaded_123"), subset.map { it.id })
        // 用原云图 id 去比对会漏掉（这正是要防的回归）。
        assertTrue(localMoveSubset(listOf(original), mapOf(downloaded.id to "a.jpg")).isEmpty())
        // 命中项仍保留 remoteId，云端可据此删除源。
        assertEquals(listOf("RD"), CloudMediaMover.resolveCloudItems(subset, { it }, emptyMap()).map { it.second })
    }
}
