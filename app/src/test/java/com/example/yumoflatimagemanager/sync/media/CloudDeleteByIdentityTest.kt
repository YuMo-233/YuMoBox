package com.example.yumoflatimagemanager.sync.media

import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.CachedCloudImage
import com.example.yumoflatimagemanager.data.CloudAlbumBinding
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.Test

class CloudDeleteByIdentityTest {
    private val owner = CloudAlbumBinding("one", "drive", "cloud_first", "local_first")
    private val other = CloudAlbumBinding("two", "drive", "cloud_second", "local_second")
    private val first = CachedCloudImage("r1", "a.jpg", 42L, "v1")
    private val second = CachedCloudImage("r2", "b.jpg", 43L, "v2")
    private val cache = CachedCloudAlbum("drive", "旅行", 2, mutableListOf(first, second))
    private val live = CloudDriveItem("r1", "a.jpg", false, 42L, eTag = "v1", parentId = "drive", mimeType = "image/jpeg")
    private val live2 = live.copy(id = "r2", name = "b.jpg", eTag = "v2")
    private val snapshots = mapOf(owner to cache, other to cache.copy(name = "旅行"))
    private val scope = checkNotNull(CloudMemberScope.capture("local_first", "drive", snapshots))

    @Test fun `同名相册和同一目录字符串不能跨账号授权`() {
        assertThat(CloudMemberScope.capture("旅行", "drive", snapshots)).isNull()
        assertThat(CloudMemberScope.capture("local_first", "other", snapshots)).isNull()
        assertThat(scope.binding).isEqualTo(owner)
        assertThat(CloudMemberScope.capture("cloud_second", "drive", snapshots)?.binding).isEqualTo(other)
        val ambiguous = snapshots + (other.copy(localAlbumId = "local_first") to cache)
        assertThat(CloudMemberScope.capture("local_first", snapshots = ambiguous)).isNull()
    }

    @Test fun `同名同大小和版本变更都不能替代已确认身份`() {
        assertThat(scope.accepts(live.copy(id = "later"))).isFalse()
        assertThat(scope.accepts(live.copy(eTag = "changed"))).isFalse()
        assertThat(scope.accepts(live.copy(eTag = null))).isFalse()
        assertThat(scope.accepts(live.copy(parentId = "sub"))).isFalse()
        assertThat(scope.accepts(live.copy(parentId = null))).isFalse()
        assertThat(scope.accepts(live.copy(isFolder = true))).isFalse()
        assertThat(scope.accepts(live.copy(mimeType = "application/pdf"))).isFalse()
        assertThat(scope.accepts(live.copy(deleted = true))).isFalse()
        assertThat(scope.accepts(live.copy(name = "renamed.jpg"))).isTrue()
    }

    @Test fun `确认清单深拷贝且不准加入后来的同名新图`() = runBlocking<Unit> {
        first.eTag = "new"
        cache.images.add(first.copy(remoteId = "r3"))
        val later = live.copy(id = "r3")
        assertThat(scope.accepts(later)).isFalse()
        assertThat(scope.accepts(live)).isTrue()
        val removed = mutableListOf<String>()
        val ok = removeConfirmedMembers(scope, listOf(live, later, live2,
            live.copy(id = "doc", name = "行程.pdf", mimeType = "application/pdf"),
            live.copy(id = "child", isFolder = true), live.copy(id = "nested", parentId = "child")),
            null, { true }, { removed.add(it.remoteId) })
        assertThat(ok).isTrue()
        assertThat(removed).containsExactly("r1", "r2")
    }

    @Test fun `取消接入如有缺页新增或版本变更一项也不删`() = runBlocking {
        val removed = mutableListOf<String>()
        for (liveSet in listOf(listOf(live), listOf(live, live2, live.copy(id = "later")),
            listOf(live, live2.copy(eTag = "changed")), listOf(live, live, live2))) {
            val ok = removeConfirmedMembers(scope, liveSet, { true }, { true }, { removed.add(it.remoteId) })
            assertThat(ok).isFalse()
        }
        assertThat(removed).isEmpty()
    }

    @Test fun `第二项无法补齐或已变更时不能删第一项`() = runBlocking {
        val removed = mutableListOf<String>()
        val liveSet = listOf(live, live2)
        assertThat(removeConfirmedMembers(scope, liveSet, { it.remoteId == "r1" }, { true },
            { removed.add(it.remoteId) })).isFalse()
        assertThat(removeConfirmedMembers(scope, liveSet, { true }, { it.remoteId == "r1" },
            { removed.add(it.remoteId) })).isFalse()
        assertThat(removed).isEmpty()
    }

    @Test fun `先补齐再删除且一端失败不能报完成`() = runBlocking {
        val log = mutableListOf<String>()
        val ok = removeConfirmedMembers(scope, listOf(live, live2), { log.add("补齐 ${it.remoteId}") },
            { true }, { log.add("删除 ${it.remoteId}"); it.remoteId == "r1" })
        assertThat(ok).isFalse()
        assertThat(log).containsExactly("补齐 r1", "补齐 r2", "删除 r1", "删除 r2").inOrder()
    }
}
