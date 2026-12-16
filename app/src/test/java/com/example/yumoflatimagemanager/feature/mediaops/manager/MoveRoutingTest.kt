package com.example.yumoflatimagemanager.feature.mediaops.manager

import android.net.Uri
import com.example.yumoflatimagemanager.data.CloudState
import com.example.yumoflatimagemanager.data.ImageItem
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 移动路由纯逻辑：`routeMoveItem` / `splitMoveSnapshot`。
 *
 * 核心不变量：**只有纯云图 + 目标是云相册**才走云端直连（不下载不落本地）；
 * 本地图永远走本地搬（误走云端会丢本地副本）；纯云图 + 纯本地目标走下载（目标没有云端目录）。
 */
@RunWith(RobolectricTestRunner::class)
class MoveRoutingTest {

    private fun cloudImage(remoteId: String, name: String = "c.jpg", album: String = "源云") = ImageItem(
        id = "cloud_$remoteId",
        uri = Uri.parse("yumocloud://$remoteId"),
        albumId = album,
        name = name,
        cloudState = CloudState.CLOUD_ONLY,
        remoteId = remoteId
    )

    private fun localImage(name: String = "l.jpg", album: String = "源本地") = ImageItem(
        id = "local_$name",
        uri = Uri.parse("file:///sdcard/Pictures/$album/$name"),
        albumId = album,
        name = name,
        cloudState = CloudState.LOCAL
    )

    // ── routeMoveItem ────────────────────────────────────────────────

    @Test
    fun `纯云图 目标云相册 走云端直连`() {
        assertThat(routeMoveItem(isCloudOnly = true, targetCloudLinked = true))
            .isEqualTo(MoveRoute.CLOUD_ONLY_VIA_CLOUD)
    }

    @Test
    fun `纯云图 目标纯本地相册 走下载再搬`() {
        assertThat(routeMoveItem(isCloudOnly = true, targetCloudLinked = false))
            .isEqualTo(MoveRoute.DOWNLOAD_THEN_LOCAL)
    }

    @Test
    fun `本地图 永远走本地搬（目标是否云都不影响）`() {
        assertThat(routeMoveItem(isCloudOnly = false, targetCloudLinked = true))
            .isEqualTo(MoveRoute.LOCAL_MOVE)
        assertThat(routeMoveItem(isCloudOnly = false, targetCloudLinked = false))
            .isEqualTo(MoveRoute.LOCAL_MOVE)
    }

    // ── splitMoveSnapshot ────────────────────────────────────────────

    @Test
    fun `拆分 纯云图与本地图`() {
        val c1 = cloudImage("C1")
        val c2 = cloudImage("C2", name = "c2.jpg")
        val l1 = localImage("l1.jpg")
        val (cloud, local) = splitMoveSnapshot(listOf(c1, l1, c2))
        assertThat(cloud.map { it.id }).containsExactly("cloud_C1", "cloud_C2").inOrder()
        assertThat(local.map { it.id }).containsExactly("local_l1.jpg")
    }

    @Test
    fun `拆分 全本地`() {
        val (cloud, local) = splitMoveSnapshot(listOf(localImage("a.jpg"), localImage("b.jpg")))
        assertThat(cloud).isEmpty()
        assertThat(local).hasSize(2)
    }

    @Test
    fun `拆分 全纯云`() {
        val (cloud, local) = splitMoveSnapshot(listOf(cloudImage("C1"), cloudImage("C2")))
        assertThat(cloud).hasSize(2)
        assertThat(local).isEmpty()
    }

    @Test
    fun `拆分 空列表`() {
        val (cloud, local) = splitMoveSnapshot(emptyList())
        assertThat(cloud).isEmpty()
        assertThat(local).isEmpty()
    }
}
