package com.example.yumoflatimagemanager.media

import android.content.Context
import android.database.MatrixCursor
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ImageItem
import com.example.yumoflatimagemanager.data.SortConfig
import com.example.yumoflatimagemanager.data.SortType
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.google.common.truth.Truth.assertThat
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LocalAlbumKeyTest {
    @get:Rule val storage = TempExternalStorageRule()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun directory(path: String) = File(storage.folder.root, path)
    private fun id(path: String) = LocalAlbumKey.idFor(directory(path))
    private fun item(album: String, number: Int) = ImageItem(
        number.toString(), Uri.parse("content://test/$number"), albumId = album, name = "同名.jpg"
    )

    @Test
    fun `离线时仍可反解原目录且不会按同名目录重绑`() {
        val path = "卷二/旅行/北京 100% #2"
        val key = id(path)
        assertThat(key).isEqualTo(id("卷二/旅行/./北京 100% #2"))
        assertThat(key).doesNotContain("/")
        assertThat(LocalAlbumKey.directory(key)).isEqualTo(directory(path))
        assertThat(LocalAlbumKey.displayName(key)).isEqualTo("北京 100% #2")
        assertThat(LocalAlbumKey.directory("北京 100% #2")).isNull()
        assertThat(LocalAlbumKey.directory("cloud_123")).isNull()
        assertThat(LocalAlbumKey.directory("local_***")).isNull()
        directory("北京 100% #2").mkdirs()
        assertThat(AlbumPathManager.getAlbumRealPath(context, key)).isNull()
    }

    @Test
    fun `同相对路径不同卷分卡且重名位置足够区分`() {
        val cursor = MatrixCursor(arrayOf("volume_name", "relative_path", "_data"))
        cursor.addRow(arrayOf("external_primary", "旅行/北京/", null))
        cursor.addRow(arrayOf("fake_sd", "旅行/北京/", directory("SD卡/旅行/北京/a.jpg").path))
        cursor.addRow(arrayOf("fake_sd", "旅行/北京/", null))
        cursor.addRow(arrayOf("external_primary", ".旅行/北京/", null))
        cursor.addRow(arrayOf(null, null, directory("旅行/北京/b.jpg").path))
        cursor.addRow(arrayOf(null, "旅行/北京/", null))
        val rows = AlbumPathManager.MediaDirectories(context, cursor)
        val ids = buildList { while (cursor.moveToNext()) add(rows.publicAlbumId()) }
        cursor.close()
        val a = id("旅行/北京")
        val b = id("SD卡/旅行/北京")
        assertThat(ids).containsExactly(a, b, null, null, a, null).inOrder()
        val m = MediaContentManager(context)
        m.addImages(listOf(item(a, 1), item(b, 2), item(a, 3)))
        m.rescanAlbums()
        val cards = m.albums.filter { it.name == "北京" }
        assertThat(cards.map { it.id }).containsExactly(a, b)
        assertThat(cards.mapNotNull { it.locationLabel }.distinct()).hasSize(2)
        assertThat(cards.single { it.id == a }.count).isEqualTo(2)
        assertThat(m.getImagesByAlbumId(b, SortConfig()).single().id).isEqualTo("2")
        assertThat(m.getImagesByAlbumIds(listOf("北京"), SortConfig())).isEmpty()
        assertThat(m.getImagesByAlbumIds(listOf(a, b), SortConfig())).hasSize(3)
        assertThat(AlbumMembership.staysInAlbum(cards.first { it.id == a }, a, b, emptyList())).isFalse()
        m.removeAlbumsImmediately(cards.filter { it.id == a })
        assertThat(m.albums.single { it.name == "北京" }.locationLabel).isNull()
        assertThat(m.getImagesByAlbumIds(listOf("北京"), SortConfig()).single().id).isEqualTo("2")
    }

    @Test
    fun `明确绑定的私密目录只读本层且和同册公开成员合并`() {
        val parent = id("旅行")
        val child = id("旅行/北京")
        val m = MediaContentManager(context)
        val hidden = SecureModeManager.ensurePrivateAlbumDir(context, parent)
        File(hidden, "1.avif").writeText("a")
        File(hidden, "2.mkv").writeText("b")
        File(hidden, "说明.txt").writeText("c")
        File(hidden, "下级").mkdir()
        File(hidden, "下级/3.jpg").writeText("d")
        directory("旅行/北京").mkdirs()
        directory("旅行/同名.jpg").writeText("e")
        m.addImages(listOf(item(parent, 1), item(child, 2)))
        m.loadPrivateContent(context, listOf(parent))
        assertThat(m.privateAlbums.single().count).isEqualTo(3)
        assertThat(m.allPrivateImages.map { it.name }).containsExactly("1.avif", "2.mkv")
        assertThat(m.getImagesByAlbumId(parent, SortConfig())).hasSize(3)
        assertThat(m.getImagesByAlbumId(child, SortConfig()).single().id).isEqualTo("2")
        assertThat(m.albums.none { it.id == parent }).isTrue()
        assertThat(m.albums.single { it.id == "all" }.count).isEqualTo(4)
        assertThat(m.albums.single { it.id == "video" }.count).isEqualTo(1)
    }

    @Test
    fun `隐藏后旧索引去重而同名新公开文件保留`() {
        val album = id("旅行")
        directory("旅行").mkdir()
        val hidden = SecureModeManager.ensurePrivateAlbumDir(context, album)
        File(hidden, "同名.jpg").writeText("旧")
        val m = MediaContentManager(context)
        m.addImages(listOf(item(album, 1)))
        m.loadPrivateContent(context, listOf(album))
        assertThat(m.getImagesByAlbumId(album, SortConfig()).single().uri.scheme).isEqualTo("file")
        directory("旅行/同名.jpg").writeText("新")
        m.addImages(listOf(item(album, 2)))
        m.loadPrivateContent(context, listOf(album))
        assertThat(m.getImagesByAlbumId(album, SortConfig())).hasSize(2)
        assertThat(m.privateAlbums.single().count).isEqualTo(2)
    }

    @Test
    fun `不认领任意点目录且空壳不产生相册卡`() {
        directory(".旅行").mkdir()
        directory(".旅行/原件.jpg").writeText("原件")
        val m = MediaContentManager(context)
        SecureModeManager.ensurePrivateAlbumDir(context, id("空册"))
        m.loadPrivateContent(context, listOf(id("旅行"), id("空册")))
        assertThat(m.privateAlbums).isEmpty()
        assertThat(m.allPrivateImages).isEmpty()
    }

    @Test
    fun `系统分类使用原目录且改显示名保持卡片身份和排序`() {
        val camera = id("DCIM/Camera")
        LocalAlbumKey.setDisplayName(context, camera, "我的相机")
        val card = MediaManager.scanMediaFolders(context, listOf(item(camera, 1))).single()
        assertThat(card.id).isEqualTo(camera)
        assertThat(card.name).isEqualTo("我的相机")
        assertThat(card.sortConfig.type).isEqualTo(SortType.CAPTURE_TIME)
        assertThat(card.type).isEqualTo(AlbumType.MAIN)
        assertThat(AlbumProjection.isScreenshotFolder(id("Screenshots/旅行"))).isFalse()
        assertThat(AlbumProjection.isScreenshotFolder(id("Pictures/Screenshots"))).isTrue()
    }
}
