package com.example.yumoflatimagemanager.sync.media

import android.net.Uri
import com.example.yumoflatimagemanager.data.CloudState
import com.example.yumoflatimagemanager.data.ImageItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 「移动 = 源消失」的四条路径 + 复制对照 + 删源失败（Item 355）。
 *
 * 全部走可注入的假云端 [FakeGateway]，**不连真 Graph**：断言的是**调用次数与参数**
 * （删源恰好 1 次、删的是源 remoteId；复制 0 次），不是「调用过」——否则删源那步被注释掉，测试照样绿。
 */
@RunWith(RobolectricTestRunner::class)
class CloudMoveSemanticsTest {

    /** 假云端：记录每次 delete/move 的参数，可按 remoteId 注入失败。 */
    private class FakeGateway(
        private val token: String? = "T",
        private val folderId: String? = "FOLDER",
        private val failDelete: Set<String> = emptySet(),
        private val failMove: Set<String> = emptySet()
    ) : CloudMoveGateway {
        val deleted = mutableListOf<String>()
        val moved = mutableListOf<Triple<String, String, String?>>()
        var ensureFolderCalls = 0

        override suspend fun acquireToken(): String? = token

        override suspend fun ensureAlbumFolder(token: String, albumName: String): String? {
            ensureFolderCalls++
            return folderId
        }

        override suspend fun moveItem(
            token: String, remoteId: String, targetFolderId: String, newName: String?
        ): CloudCallResult {
            moved.add(Triple(remoteId, targetFolderId, newName))
            return if (remoteId in failMove) CloudCallResult(false, 500, "boom") else CloudCallResult(true)
        }

        override suspend fun deleteItem(token: String, remoteId: String): CloudCallResult {
            deleted.add(remoteId)
            return if (remoteId in failDelete) CloudCallResult(false, 503, "boom") else CloudCallResult(true)
        }
    }

    /** 云相册里的纯云项（本机无文件，uri 是合成协议）。 */
    private fun cloudImage(remoteId: String, name: String = "a.jpg", album: String = "云相册") = ImageItem(
        id = "cloud_$remoteId",
        uri = Uri.parse("yumocloud://$remoteId"),
        albumId = album,
        name = name,
        cloudState = CloudState.CLOUD_ONLY,
        remoteId = remoteId
    )

    /** ensureLocal 落地后的本地项：id 变 downloaded_*、remoteId 保留（真实链路喂给 moveFilesToAlbum 的就是它）。 */
    private fun landedImage(remoteId: String, name: String = "a.jpg", album: String = "云相册") = ImageItem(
        id = "downloaded_${remoteId.hashCode()}",
        uri = Uri.parse("file:///sdcard/Pictures/$album/$name"),
        albumId = album,
        name = name,
        cloudState = CloudState.LOCAL,
        remoteId = remoteId
    )

    private fun resolvedOf(images: List<ImageItem>) =
        CloudMediaMover.resolveCloudItems(images, { it }, emptyMap())

    // ── 路径 1：纯云 → 纯本地相册（真移动：源云端必须消失） ───────────────

    @Test
    fun `纯云图移动到纯本地相册 云端删源恰好一次`() = runBlocking {
        val gw = FakeGateway()
        val exec = executeCloudSide(
            resolved = resolvedOf(listOf(landedImage("R1"))),
            targetAlbumName = "普通相册",
            disposition = cloudSourceDispositionFor(isCopy = false, targetCloudLinked = false),
            targetFolderId = null,
            gateway = gw,
            token = "T"
        )
        // 断言语义：删源请求**恰好 1 次**，且删的是源相册那份的 remoteId。
        assertEquals(listOf("R1"), gw.deleted)
        assertEquals(0, gw.moved.size)
        assertEquals(1, exec.deleted)
        assertEquals(0, exec.failed)
        assertEquals(setOf("R1"), exec.doneIds)
    }

    // ── 路径 2：纯云 → 已接入云端的混合相册（云端 move，不删源） ──────────

    @Test
    fun `纯云图移动到已接入云的相册 云端move恰好一次且不删源`() = runBlocking {
        val gw = FakeGateway(folderId = "TARGET_FOLDER")
        val exec = executeCloudSide(
            resolved = resolvedOf(listOf(cloudImage("R2"))),
            targetAlbumName = "混合相册",
            disposition = cloudSourceDispositionFor(isCopy = false, targetCloudLinked = true),
            targetFolderId = "TARGET_FOLDER",
            gateway = gw,
            token = "T"
        )
        assertEquals(listOf(Triple("R2", "TARGET_FOLDER", null)), gw.moved)
        assertEquals(0, gw.deleted.size)
        assertEquals(1, exec.moved)
        assertEquals(setOf("R2"), exec.doneIds)
    }

    // ── 路径 3：本地图 → 已接入云的相册（云端那份 move 到目标，不删） ──────

    @Test
    fun `本地图移动到云端相册 云端move恰好一次且不删源`() = runBlocking {
        val gw = FakeGateway(folderId = "TARGET_FOLDER")
        val exec = executeCloudSide(
            resolved = resolvedOf(listOf(landedImage("R3"))),
            targetAlbumName = "混合相册",
            disposition = cloudSourceDispositionFor(isCopy = false, targetCloudLinked = true),
            targetFolderId = "TARGET_FOLDER",
            gateway = gw,
            token = "T"
        )
        assertEquals(listOf(Triple("R3", "TARGET_FOLDER", null)), gw.moved)
        assertEquals(0, gw.deleted.size)
        assertEquals(1, exec.moved)
    }

    // ── 路径 4：云相册 → 云相册（同账号内 Graph move） ──────────────────

    @Test
    fun `云相册到云相册 云端move恰好一次且不删源`() = runBlocking {
        val gw = FakeGateway(folderId = "OTHER_CLOUD")
        val exec = executeCloudSide(
            resolved = resolvedOf(listOf(cloudImage("R4", name = "p.jpg", album = "相册A"))),
            targetAlbumName = "相册B",
            disposition = cloudSourceDispositionFor(isCopy = false, targetCloudLinked = true),
            targetFolderId = "OTHER_CLOUD",
            gateway = gw,
            token = "T"
        )
        assertEquals(listOf(Triple("R4", "OTHER_CLOUD", null)), gw.moved)
        assertEquals(0, gw.deleted.size)
        assertEquals(1, exec.moved)
    }

    // ── 复制对照：两边都在，云端零删除 ─────────────────────────────────

    @Test
    fun `复制到纯本地相册 云端删源零次`() = runBlocking {
        // 复制对源云端的处置恒为 KEEP（复制路径从不调用云端收尾）。
        assertEquals(CloudSourceDisposition.KEEP, cloudSourceDispositionFor(isCopy = true, targetCloudLinked = false))
        assertEquals(CloudSourceDisposition.KEEP, cloudSourceDispositionFor(isCopy = true, targetCloudLinked = true))
        val gw = FakeGateway()
        val exec = executeCloudSide(
            resolved = resolvedOf(listOf(landedImage("R5"))),
            targetAlbumName = "普通相册",
            disposition = cloudSourceDispositionFor(isCopy = true, targetCloudLinked = false),
            targetFolderId = null,
            gateway = gw,
            token = "T"
        )
        assertEquals(0, gw.deleted.size)
        assertEquals(0, gw.moved.size)
        assertEquals(0, gw.ensureFolderCalls)
        assertEquals(0, exec.deleted)
        assertTrue(exec.doneIds.isEmpty())
    }

    // ── 删源失败：部分失败，不许静默成功 ─────────────────────────────

    @Test
    fun `删源失败 结果为部分失败且只尝试一次`() = runBlocking {
        val gw = FakeGateway(failDelete = setOf("R6"))
        val exec = executeCloudSide(
            resolved = resolvedOf(listOf(landedImage("R6"))),
            targetAlbumName = "普通相册",
            disposition = cloudSourceDispositionFor(isCopy = false, targetCloudLinked = false),
            targetFolderId = null,
            gateway = gw,
            token = "T"
        )
        assertEquals(listOf("R6"), gw.deleted) // 只试一次，不无限重试
        assertEquals(0, exec.deleted)
        assertEquals(1, exec.failed)          // 部分失败：调用方据此给出「云端原件没删掉」
        assertTrue(exec.doneIds.isEmpty())     // 失败项不写进已处理集合，不摘占位
    }

    @Test
    fun `目标云端目录解析失败 整批记失败且不动任何项`() = runBlocking {
        val gw = FakeGateway(folderId = null)
        val exec = executeCloudSide(
            resolved = resolvedOf(listOf(cloudImage("R7"))),
            targetAlbumName = "混合相册",
            disposition = cloudSourceDispositionFor(isCopy = false, targetCloudLinked = true),
            targetFolderId = null,
            gateway = gw,
            token = "T"
        )
        assertEquals(0, gw.moved.size)
        assertEquals(0, gw.deleted.size)
        assertEquals(1, exec.failed)
    }

    @Test
    fun `移动时重名项云端改名落位 源仍不删`() = runBlocking {
        val gw = FakeGateway(folderId = "F")
        val taken = mutableSetOf("a.jpg")
        executeCloudSide(
            resolved = resolvedOf(listOf(cloudImage("R8"))),
            targetAlbumName = "相册B",
            disposition = cloudSourceDispositionFor(isCopy = false, targetCloudLinked = true),
            targetFolderId = "F",
            gateway = gw,
            token = "T",
            taken = taken
        )
        assertEquals(listOf(Triple("R8", "F", "a (1).jpg")), gw.moved)
        assertEquals(0, gw.deleted.size)
    }
}
