package com.example.yumoflatimagemanager.sync.media

import android.net.Uri
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ImageItem
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 释放空间的数据安全红线 + 接入按钮可点性。
 *
 * 释放：只删"确认已上云"的图，本机有但没上传（接入传一半/单张失败）的**必须保留**，
 * 否则本地云端都没有 = 永久丢失（真机风险）。
 * 接入：主相册/纯云/系统虚拟相册不可接入 → 按钮置灰。
 *
 * 用 Robolectric：需构造 `Uri`（纯 JVM 下 android.net.Uri 未实现）。
 */
@RunWith(RobolectricTestRunner::class)
class ReleaseAndAttachGuardTest {

    private fun img(name: String, remoteId: String? = null, album: String = "A") = ImageItem(
        id = "id-$name",
        uri = Uri.parse("file:///sdcard/Pictures/$album/$name"),
        albumId = album,
        name = name,
        remoteId = remoteId
    )

    // ==================== partitionReleasable ====================

    @Test
    fun `名字命中云端清单才可释放`() {
        val locals = listOf(img("a.jpg"), img("b.jpg"))
        val part = MediaCloudActions.partitionReleasable(
            locals,
            remoteByName = setOf("a.jpg"), // 只有 a 上云了
            keyToRemote = emptyMap(),
            pathKeyOf = { it }
        )
        assertThat(part.releasable.map { it.name }).containsExactly("a.jpg")
        assertThat(part.notUploaded.map { it.name }).containsExactly("b.jpg")
    }

    @Test
    fun `未上传的图绝不可释放（保命）`() {
        val locals = listOf(img("only_local.jpg"))
        val part = MediaCloudActions.partitionReleasable(
            locals, remoteByName = emptySet(), keyToRemote = emptyMap(), pathKeyOf = { it }
        )
        assertThat(part.releasable).isEmpty()
        assertThat(part.notUploaded.map { it.name }).containsExactly("only_local.jpg")
    }

    @Test
    fun `自带remoteId的视为已在云端`() {
        val locals = listOf(img("x.jpg", remoteId = "rid1"))
        val part = MediaCloudActions.partitionReleasable(
            locals, remoteByName = emptySet(), keyToRemote = emptyMap(), pathKeyOf = { it }
        )
        assertThat(part.releasable.map { it.name }).containsExactly("x.jpg")
    }

    @Test
    fun `命中落点表的视为已在云端`() {
        val local = img("y.jpg")
        val part = MediaCloudActions.partitionReleasable(
            listOf(local),
            remoteByName = emptySet(),
            keyToRemote = mapOf("/sdcard/Pictures/A/y.jpg" to "rid2"),
            pathKeyOf = { u -> u.removePrefix("file://") }
        )
        assertThat(part.releasable.map { it.name }).containsExactly("y.jpg")
    }

    @Test
    fun `半接入混合场景只删已传的`() {
        // 接入传了一半：a、b 上云，c、d 没上云
        val locals = listOf(img("a.jpg"), img("b.jpg"), img("c.jpg"), img("d.jpg"))
        val part = MediaCloudActions.partitionReleasable(
            locals, remoteByName = setOf("a.jpg", "b.jpg"), keyToRemote = emptyMap(), pathKeyOf = { it }
        )
        assertThat(part.releasable.map { it.name }).containsExactly("a.jpg", "b.jpg")
        assertThat(part.notUploaded.map { it.name }).containsExactly("c.jpg", "d.jpg")
    }

    // ==================== partitionsAfterUpload（先上传再释放） ====================

    @Test
    fun `上传成功的图并入可释放`() {
        val already = img("a.jpg", remoteId = "r-a")
        val pending = img("b.jpg")
        val part = MediaCloudActions.partitionsAfterUpload(
            alreadyReleasable = listOf(already),
            notUploaded = listOf(pending),
            uploadedOkIds = setOf(pending.id)
        )
        assertThat(part.releasable.map { it.name }).containsExactly("a.jpg", "b.jpg").inOrder()
        assertThat(part.notUploaded).isEmpty()
    }

    @Test
    fun `上传失败的图必须保留（保命）`() {
        val pending = img("b.jpg")
        val part = MediaCloudActions.partitionsAfterUpload(
            alreadyReleasable = emptyList(),
            notUploaded = listOf(pending),
            uploadedOkIds = emptySet() // 上传失败：id 不在成功集合里
        )
        assertThat(part.releasable).isEmpty()
        assertThat(part.notUploaded.map { it.name }).containsExactly("b.jpg")
    }

    @Test
    fun `部分成功 只并入成功的`() {
        val ok = img("ok.jpg")
        val fail = img("fail.jpg")
        val part = MediaCloudActions.partitionsAfterUpload(
            alreadyReleasable = emptyList(),
            notUploaded = listOf(ok, fail),
            uploadedOkIds = setOf(ok.id)
        )
        assertThat(part.releasable.map { it.name }).containsExactly("ok.jpg")
        assertThat(part.notUploaded.map { it.name }).containsExactly("fail.jpg")
    }

    @Test
    fun `无待上传时 原样返回可释放集`() {
        val a = img("a.jpg", remoteId = "r")
        val part = MediaCloudActions.partitionsAfterUpload(
            alreadyReleasable = listOf(a),
            notUploaded = emptyList(),
            uploadedOkIds = emptySet()
        )
        assertThat(part.releasable.map { it.name }).containsExactly("a.jpg")
        assertThat(part.notUploaded).isEmpty()
    }

    // ==================== isAttachable / hasAttachable ====================
    private fun album(name: String, type: AlbumType = AlbumType.CUSTOM, cloudDriveId: String? = null) =
        Album(id = "id-$name", name = name, coverImage = 0, count = 0, type = type, cloudDriveId = cloudDriveId)

    @Test
    fun `自定义相册可接入`() {
        assertThat(isAttachable(album("我的相册"))).isTrue()
    }

    @Test
    fun `主相册不可接入`() {
        assertThat(isAttachable(album("所有", AlbumType.MAIN))).isFalse()
        assertThat(isAttachable(album("视频", AlbumType.MAIN))).isFalse()
    }

    @Test
    fun `系统虚拟相册不可接入`() {
        assertThat(isAttachable(album("相机"))).isFalse()
        assertThat(isAttachable(album("Screenshots"))).isFalse()
        assertThat(isAttachable(album("屏幕录制"))).isFalse()
    }

    @Test
    fun `纯云相册不可接入`() {
        assertThat(isAttachable(album("云端相册", AlbumType.CLOUD, cloudDriveId = "d1"))).isFalse()
    }

    @Test
    fun `混选时有一个可接入就可点`() {
        val mix = listOf(album("所有", AlbumType.MAIN), album("我的相册"))
        assertThat(hasAttachable(mix)).isTrue()
    }

    @Test
    fun `全是不可接入的则按钮置灰`() {
        val all = listOf(album("所有", AlbumType.MAIN), album("相机"))
        assertThat(hasAttachable(all)).isFalse()
        assertThat(hasAttachable(emptyList())).isFalse()
    }
}
