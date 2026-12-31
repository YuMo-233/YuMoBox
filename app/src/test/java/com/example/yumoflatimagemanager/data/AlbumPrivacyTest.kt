package com.example.yumoflatimagemanager.data

import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.migration.AlbumSwitchRequest
import com.example.yumoflatimagemanager.data.cloud.migration.MigrationItem
import com.example.yumoflatimagemanager.data.cloud.migration.moveAlbumCache
import org.junit.Assert.*
import org.junit.Test

class AlbumPrivacyTest {
    private val first = CloudAlbumKey(CloudProvider.ONEDRIVE, "one", "dir").id
    private val other = CloudAlbumKey(CloudProvider.ONEDRIVE, "two", "dir").id
    private val local = "local_saved"
    private val initial = DevicePrivacy().policy()

    @Test fun `服务商账号与目录各自参与标记且分隔符不会串位`() {
        val key = CloudAlbumKey(CloudProvider.ONEDRIVE, "a:/中", "b.c")
        assertEquals(key, CloudAlbumKey.parse(key.id))
        assertFalse(key.id.contains('/'))
        assertNotEquals(key.id, key.copy(provider = CloudProvider.ALIYUN).id)
        assertNotEquals(key.id, key.copy(home = "a", driveId = ":/中b.c").id)
        assertNotEquals(first, other)
        assertNull(CloudAlbumKey.parse("cloud_dir"))
        assertNull(CloudAlbumKey.parse("cloud_v2.ONEDRIVE..."))
        assertNull(CloudAlbumKey.parse("local_name"))
    }

    @Test fun `纯云标记绑定后立即用本机身份并且不会影响同目录号的另一账号`() {
        val chosen = initial.edit(SecurityConfig(true, listOf(first)), 1)
        val bound = chosen.bind(first, local, 2)!!
        assertEquals(listOf(local), bound.view().privateAlbumIds)
        assertEquals(chosen.shared, bound.shared)
        assertEquals(bound, bound.bind(first, local, 3))
        assertNull(bound.bind(first, "a-different-path", 4))
        assertNull(bound.bind(other, local, 4))
        val detached = bound.bind(first, null, 5)!!
        assertEquals(listOf(local), detached.view().privateAlbumIds)
        assertNull(detached.bind(first, local, 6))
        assertTrue(detached.bind(other, local, 6)!!.shared.marks.getValue(other).isPrivate)
    }

    @Test fun `本机开关和未接入选择只改变本机状态`() {
        val chosen = initial.edit(SecurityConfig(true, listOf(local, "旧名单", "cloud_旧编号")), 1)
        assertTrue(chosen.shared.marks.isEmpty())
        val bound = chosen.bind(first, local, 2)!!
        assertEquals(setOf(first), bound.shared.marks.keys)
        assertEquals(listOf("旧名单", "cloud_旧编号"), bound.local.privateAlbumIds)
        assertEquals(bound.shared, bound.edit(bound.view().copy(isSecureModeEnabled = false), 3).shared)
    }

    @Test fun `远端取消本机已绑定的标记要等待确认且切换开关不复活云标记`() {
        val bound = initial.bind(first, local, 1)!!.edit(SecurityConfig(true, listOf(local, "纯本机")), 3)
        val incoming = SharedAlbumPrivacy(mapOf(first to PrivacyMark(false, 4), other to PrivacyMark(true, 5)))
        val merged = bound.merge(incoming)
        assertEquals(setOf(local, "纯本机", other), merged.view().privateAlbumIds.toSet())
        assertEquals(listOf(local), merged.view().pendingPublicAlbumIds)
        val disabled = merged.edit(merged.view().copy(isSecureModeEnabled = false), 6)
        assertEquals(incoming, disabled.shared)
        assertEquals(listOf(local), disabled.view().pendingPublicAlbumIds)
        assertEquals(disabled, disabled.merge(bound.shared))
        val confirmed = disabled.edit(SecurityConfig(false, listOf("纯本机", other)), 7)
        assertTrue(confirmed.view().pendingPublicAlbumIds.isEmpty())
        assertFalse(local in confirmed.view().privateAlbumIds)
        assertEquals(incoming, confirmed.shared)
    }

    @Test fun `冲突按相册分别解决同一时刻保留私密`() {
        val left = initial.edit(SecurityConfig(false, listOf(first)), 10)
        val incoming = SharedAlbumPrivacy(mapOf(first to PrivacyMark(false, 10), other to PrivacyMark(true, 9)))
        val merged = left.merge(incoming)
        assertEquals(setOf(first, other), merged.view().privateAlbumIds.toSet())
        assertEquals(merged, merged.merge(incoming))
        val cleared = merged.edit(SecurityConfig(), 2)
        assertEquals(PrivacyMark(false, 11), cleared.shared.marks[first])
        assertEquals(PrivacyMark(false, 10), cleared.shared.marks[other])
        assertTrue(cleared.merge(incoming).view().privateAlbumIds.isEmpty())
    }

    @Test fun `切主保留本机目录私密标记和固定选择且不迁移同名相册`() {
        val before = initial.bind(first, local, 1)!!.edit(SecurityConfig(true, listOf(local)), 2)
        val after = before.transfer(first, other, 3)!!
        assertEquals(mapOf(other to local), after.bindings.localIds)
        assertEquals(listOf(local), after.view().privateAlbumIds)
        assertFalse(after.shared.marks.getValue(first).isPrivate)
        assertTrue(after.shared.marks.getValue(other).isPrivate)
        assertNull(after.bind(first, local, 4))
        val old = MediaSyncStateFile(
            albums = mutableMapOf(
                "dir" to CachedCloudAlbum("dir", "同名", 1, mutableListOf(CachedCloudImage("p", "x", 3, "v1"))),
                "keep" to CachedCloudAlbum("keep", "同名")
            ),
            localCloudState = mutableMapOf(first to "PINNED"),
            downloadedIds = mutableSetOf("p"), downloadedLocations = mutableMapOf("p" to "uri")
        )
        val root = MediaSyncStateRoot(accounts = mutableMapOf("ONEDRIVE:one" to old))
        val request = AlbumSwitchRequest("id", CloudProvider.ONEDRIVE, "同名", "a", "b", "from", "dir",
            "to", "dir", listOf(MigrationItem("x", 3, "p", "q", true, "v1", "v2")), 3)
        assertTrue(moveAlbumCache(root, request, "one", "two"))
        assertEquals(setOf("keep"), old.albums.keys)
        assertFalse("p" in old.downloadedIds)
        val next = root.accounts.getValue("ONEDRIVE:two")
        assertEquals("PINNED", next.localCloudState[other])
        assertEquals("uri", next.downloadedLocations["q"])
        assertEquals("v2", next.albums.getValue("dir").images.single().eTag)
        assertFalse(moveAlbumCache(root, request, "one", "two"))
    }
}
