package com.example.yumoflatimagemanager.sync.media

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * 忙态按相册/按目标隔离的纯逻辑回归（真机缺陷：全局单值污染所有相册的按钮）。
 */
class CloudBusyStateTest {

    // ==================== 接入 ====================

    @Test
    fun `接入 A 时选中 B 不忙 按钮可点`() {
        val progress = mapOf("A" to AttachProgress(done = 3, total = 10))
        val ui = attachUiFor(progress, selectedKeys = listOf("B"))
        assertThat(ui.busy).isFalse()
        assertThat(ui.enabled).isTrue()
        assertThat(ui.total).isEqualTo(0)
    }

    @Test
    fun `接入 A 时选中 A 忙 显示 A 的进度且可点取消`() {
        val progress = mapOf("A" to AttachProgress(done = 3, total = 10))
        val ui = attachUiFor(progress, selectedKeys = listOf("A"))
        assertThat(ui.busy).isTrue()
        // 接入中按钮可点，且是"取消"语义（不再是禁用）。
        assertThat(ui.enabled).isTrue()
        assertThat(ui.cancelMode).isTrue()
        assertThat(ui.done).isEqualTo(3)
        assertThat(ui.total).isEqualTo(10)
    }

    @Test
    fun `选中 A 和 B 只有 A 在接入 A 忙 进度只算 A 且可取消`() {
        val progress = mapOf("A" to AttachProgress(done = 1, total = 5))
        val ui = attachUiFor(progress, selectedKeys = listOf("A", "B"))
        assertThat(ui.busy).isTrue()
        assertThat(ui.enabled).isTrue()
        assertThat(ui.cancelMode).isTrue()
        assertThat(ui.total).isEqualTo(5)
    }

    @Test
    fun `未完成接入显示继续接入进度`() {
        val pending = mapOf(
            "A" to com.example.yumoflatimagemanager.data.PendingAttach(
                phase = com.example.yumoflatimagemanager.data.PendingAttach.PHASE_PAUSED,
                total = 20, done = 7
            )
        )
        val ui = pendingAttachUiFor(pending, listOf("A"))
        assertThat(ui).isNotNull()
        assertThat(ui!!.busy).isFalse()
        assertThat(ui.done).isEqualTo(7)
        assertThat(ui.total).isEqualTo(20)
        assertThat(pendingAttachUiFor(pending, listOf("B"))).isNull()
    }

    @Test
    fun `相册 key 统一用相册 id（带 driveId 也一样）`() {
        val a = com.example.yumoflatimagemanager.data.Album(
            id = "x", name = "xp", coverImage = 0, count = 0,
            type = com.example.yumoflatimagemanager.data.AlbumType.CLOUD,
            cloudDriveId = "drive_123"
        )
        assertThat(albumKeyOf(a)).isEqualTo("x")
    }

    @Test
    fun `禁用的相册里 xp 云相册不受影响`() {
        // 真机复现的具体场景：选中 xp（无关云相册），另一个相册在上传 → xp 不忙。
        val ui = attachUiFor(mapOf("DebugAlbum" to AttachProgress(26, 50)), listOf("xp"))
        assertThat(ui.busy).isFalse()
        assertThat(ui.enabled).isTrue()
    }

    // ==================== 下载 ====================

    @Test
    fun `DL2 下载中 选中 xp 的图不忙`() {
        // 真机复现场景：DL2 正在下载 20 张，xp 的选中图不是目标 → 不显示进度、可点。
        val batches = listOf(DownloadBatch(targets = setOf("d2a", "d2b"), done = 16, total = 20))
        val ui = downloadUiFor(batches, selectedRemoteIds = listOf("xp1", "xp2"))
        assertThat(ui.busy).isFalse()
        assertThat(ui.enabled).isTrue()
    }

    @Test
    fun `选中的都是当前下载目标 忙且禁用`() {
        val batches = listOf(DownloadBatch(targets = setOf("a", "b"), done = 1, total = 2))
        val ui = downloadUiFor(batches, selectedRemoteIds = listOf("a", "b"))
        assertThat(ui.busy).isTrue()
        assertThat(ui.enabled).isFalse()
        assertThat(ui.done).isEqualTo(1)
        assertThat(ui.total).isEqualTo(2)
    }

    @Test
    fun `部分选中在下载中 仍有新目标可追加 允许点击`() {
        val batches = listOf(DownloadBatch(targets = setOf("a"), done = 0, total = 1))
        val ui = downloadUiFor(batches, selectedRemoteIds = listOf("a", "new"))
        assertThat(ui.busy).isTrue()
        assertThat(ui.enabled).isTrue()
    }

    @Test
    fun `空选中不忙`() {
        val ui = downloadUiFor(emptyList(), emptyList())
        assertThat(ui.busy).isFalse()
        assertThat(ui.enabled).isTrue()
    }

    // ==================== 派生工具 ====================

    @Test
    fun `downloadingIdsOf 合并所有批次目标`() {
        val batches = listOf(
            DownloadBatch(setOf("a", "b"), 0, 2),
            DownloadBatch(setOf("c"), 0, 1)
        )
        assertThat(downloadingIdsOf(batches)).containsExactly("a", "b", "c")
        assertThat(downloadingIdsOf(emptyList())).isEmpty()
    }

    @Test
    fun `freshDownloadTargets 剔除已在下载中的目标`() {
        assertThat(freshDownloadTargets(listOf("a", "b", "c"), setOf("b"))).containsExactly("a", "c").inOrder()
    }
}
