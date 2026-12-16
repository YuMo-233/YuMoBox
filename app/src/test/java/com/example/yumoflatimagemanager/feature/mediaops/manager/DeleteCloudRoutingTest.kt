package com.example.yumoflatimagemanager.feature.mediaops.manager

import android.net.Uri
import com.example.yumoflatimagemanager.data.CloudState
import com.example.yumoflatimagemanager.data.CloudUri
import com.example.yumoflatimagemanager.data.ImageItem
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 删除分流（审查 P0-4）：删除 = 两端都删。
 * - 纯云图（本机无文件）→ 只走云端删除；
 * - 本地图（含已下载云图）→ 本地删 + 云端删。
 *
 * 分流纯函数由 DeleteOperations.splitForDelete 提供（internal 可见供测试）。
 */
@RunWith(RobolectricTestRunner::class)
class DeleteCloudRoutingTest {

    private fun local(id: String) = ImageItem(
        id = id, uri = Uri.parse("file:///sdcard/Pictures/a/$id.jpg"),
        albumId = "旅行", name = "$id.jpg"
    )

    private fun cloud(id: String, remoteId: String) = ImageItem(
        id = "cloud_$remoteId", uri = CloudUri.of(remoteId),
        albumId = "旅行", name = "$id.jpg", remoteId = remoteId,
        cloudState = CloudState.CLOUD_ONLY
    )

    @Test
    fun `纯云图与本地图被正确分流`() {
        val (cloudOnly, locals) = DeleteOperations.splitForDelete(
            listOf(local("a"), cloud("b", "R2"), local("c"))
        )
        assertEquals(1, cloudOnly.size)
        assertEquals("R2", cloudOnly[0].remoteId)
        assertEquals(listOf("a", "c"), locals.map { it.id })
    }

    @Test
    fun `全本地图时云端分流为空`() {
        val (cloudOnly, locals) = DeleteOperations.splitForDelete(listOf(local("a"), local("b")))
        assertEquals(0, cloudOnly.size)
        assertEquals(2, locals.size)
    }

    @Test
    fun `全纯云图时本地分流为空`() {
        val (cloudOnly, locals) = DeleteOperations.splitForDelete(
            listOf(cloud("a", "R1"), cloud("b", "R2"))
        )
        assertEquals(2, cloudOnly.size)
        assertEquals(0, locals.size)
    }
}
