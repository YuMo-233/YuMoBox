package com.example.yumoflatimagemanager.secure

import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.SecurityConfig
import com.example.yumoflatimagemanager.media.LocalAlbumKey
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.example.yumoflatimagemanager.utils.SyncRoot
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * [ADR 0061 安全模式只保护相册本层媒体](../../../../../../../../../docs/adr/0061-secure-mode-direct-media.md) 的边界用例。
 *
 * 只覆盖本层边界：本层媒体的移动与归位、外部写入的同化、同名照片、非媒体文件、下级相册、
 * 反复开关和「不许丢文件」。云侧交错时序见 ADR 0062，不在这里重复。
 *
 * 约定：
 * - 相册 ID 用 [LocalAlbumKey.idFor] 从真实目录生成，不靠名字猜。
 * - 私密落点一律问 [SecureModeManager.resolvePrivateAlbumDir]，不写死命名。
 * - 名单标记（[SecureModeManager.isAlbumPrivate]）和当下目标（[SecureModeManager.shouldHide]）分开断言：
 *   开关只改后者，前者是持久记录。
 */
@RunWith(RobolectricTestRunner::class)
class DirectMediaBoundaryTest {
    @get:Rule val storage = TempExternalStorageRule()

    private val context get() = RuntimeEnvironment.getApplication()
    private val root get() = storage.folder.root

    /** 应用自己的配置目录，清点整棵存储时要排掉。 */
    private val appDataDir get() = File(root, SyncRoot.ROOT_NAME)

    private fun newAlbum(name: String): File = storage.folder.newFolder(name)

    private fun markPrivate(vararg dirs: File) {
        val ids = dirs.map { LocalAlbumKey.idFor(it) }
        assertTrue("私密名单应写入配置", ConfigManager.writeSecurityConfig(SecurityConfig(privateAlbumIds = ids)))
    }

    private fun privateDirOf(albumId: String): File = SecureModeManager.resolvePrivateAlbumDir(context, albumId)

    private fun toggleTo(target: Boolean): Boolean? {
        val result = DirectMediaBoundaryFixture.toggle(context, target)
        assertNotNull("开关回调必须返回", result)
        return result
    }

    @Test fun legacyNameNeedsExplicitSelectionAndDoesNotTouchTheOtherDirectory() {
        DirectMediaBoundaryFixture.grantMediaPermissions(context)
        val first = storage.folder.newFolder("Pictures", "北京")
        val second = storage.folder.newFolder("DCIM", "北京")
        File(first, "a.jpg").writeText("first")
        val other = File(second, "a.jpg").apply { writeText("second") }
        assertTrue(ConfigManager.writeSecurityConfig(SecurityConfig(false, listOf("北京"))))
        assertEquals(false, toggleTo(true))
        val question = SecureModeManager.pendingReviews.value.single()
        assertEquals(setOf(first, second), question.choices.toSet())
        assertFalse(runBlocking { SecureModeManager.confirmReview(context, question) })
        assertTrue(runBlocking { SecureModeManager.confirmReview(context, question, first) })
        assertEquals("first", File(privateDirOf(LocalAlbumKey.idFor(first)), "a.jpg").readText())
        assertEquals("second", other.readText())
        assertEquals(true, toggleTo(false))
    }

    @Test fun independentlyProtectFirstAndThirdLevelWithoutRenamingAnyParent() {
        DirectMediaBoundaryFixture.grantMediaPermissions(context)
        val parent = newAlbum("旅行")
        val middle = File(parent, "北京").apply { mkdir() }
        val leaf = File(middle, "夜景").apply { mkdir() }
        val sameName = storage.folder.newFolder("资料", "夜景")
        val positions = listOf(parent, middle, leaf, sameName).mapIndexed { i, dir ->
            File(dir, "1.jpg").apply { writeText(i.toString()) }
        }
        markPrivate(parent, leaf)
        assertEquals(true, toggleTo(true))
        assertTrue(parent.isDirectory && middle.isDirectory && leaf.isDirectory)
        assertFalse(positions[0].exists())
        assertFalse(positions[2].exists())
        assertEquals("1", positions[1].readText())
        assertEquals("3", positions[3].readText())
        assertEquals(true, toggleTo(false))
        assertEquals(listOf("0", "1", "2", "3"), positions.map(File::readText))
    }

    @Test fun switchingBackBeforeCompletionFollowsLastIntent() {
        DirectMediaBoundaryFixture.grantMediaPermissions(context)
        val album = newAlbum("大相册")
        val expected = List(270) { File(album, "$it.jpg").apply { writeText("photo $it") } }
        markPrivate(album)
        val callbacks = java.util.concurrent.atomic.AtomicInteger()
        for (i in 0 until 9) SecureModeManager.toggleSecureModeAsync(context, i % 2 == 0) { callbacks.incrementAndGet() }
        assertEquals(true, toggleTo(false))
        val end = System.nanoTime() + 5_000_000_000L
        while (callbacks.get() < 9 && System.nanoTime() < end) {
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
        assertEquals(9, callbacks.get())
        assertFalse(SecureModeManager.isProcessing())
        assertFalse(SecureModeManager.isSecureModeEnabled(context))
        expected.forEachIndexed { index, file -> assertEquals("photo $index", file.readText()) }
    }

    @Test
    fun hidesOwnLevelMediaAndRestoresEveryFileWhenToggledBack() {
        DirectMediaBoundaryFixture.grantMediaPermissions(context)
        val album = newAlbum("旅行")
        DirectMediaBoundaryFixture.write(album, "a.jpg", "A")
        DirectMediaBoundaryFixture.write(album, "b.jpg", "B")
        val albumId = LocalAlbumKey.idFor(album)
        markPrivate(album)

        assertTrue("私密名单是持久标记", SecureModeManager.isAlbumPrivate(context, albumId))

        assertEquals("开启应成功", true, toggleTo(true))
        assertEquals("开启后当下目标是隐藏", true, SecureModeManager.shouldHide(context, albumId))

        val hidden = privateDirOf(albumId)
        assertTrue("应给出可核对的私密落点", hidden.isDirectory)
        assertEquals(listOf("A", "B"), DirectMediaBoundaryFixture.contentsOf(hidden).sorted())

        assertTrue("原目录本身要保留", album.isDirectory)
        assertEquals("原目录本层媒体应已移走", emptyList<String>(), DirectMediaBoundaryFixture.contentsOf(album))

        assertEquals("关闭应成功", true, toggleTo(false))
        assertEquals("关闭后当下目标是公开", false, SecureModeManager.shouldHide(context, albumId))
        assertTrue("名单标记不随开关消失", SecureModeManager.isAlbumPrivate(context, albumId))
        assertEquals(listOf("A", "B"), DirectMediaBoundaryFixture.contentsOf(album).sorted())
        assertEquals(
            "整棵存储里不应丢文件或多出副本",
            listOf("A", "B"),
            DirectMediaBoundaryFixture.mediaContentsUnder(root, appDataDir)
        )
        assertFalse("结束后不应仍在切换中", SecureModeManager.isTransitioning(albumId))
    }

    @Test
    fun assimilatesExternalWriteIntoPrivateLocationAndOffsTheOriginalPath() {
        DirectMediaBoundaryFixture.grantMediaPermissions(context)
        val album = newAlbum("旅行")
        DirectMediaBoundaryFixture.write(album, "a.jpg", "old")
        val albumId = LocalAlbumKey.idFor(album)
        markPrivate(album)
        assertEquals(true, toggleTo(true))
        val hidden = privateDirOf(albumId)
        assertEquals(listOf("old"), DirectMediaBoundaryFixture.contentsOf(hidden))

        // 外部应用在原位置写完一张新照片：应收进私密落点，而不是留在公开路径。
        DirectMediaBoundaryFixture.write(album, "new.jpg", "new")
        runBlocking { SecureModeManager.assimilateNow(context) }

        assertEquals(listOf("new", "old"), DirectMediaBoundaryFixture.contentsOf(hidden).sorted())
        assertEquals("原位置不应再留着已同化的媒体", emptyList<String>(), DirectMediaBoundaryFixture.contentsOf(album))

        assertEquals(true, toggleTo(false))
        assertEquals(listOf("new", "old"), DirectMediaBoundaryFixture.contentsOf(album).sorted())
        assertEquals(
            listOf("new", "old"),
            DirectMediaBoundaryFixture.mediaContentsUnder(root, appDataDir)
        )
    }

    @Test
    fun keepsBothCopiesWhenAssimilatedPhotoSharesTheOldName() {
        DirectMediaBoundaryFixture.grantMediaPermissions(context)
        val album = newAlbum("旅行")
        DirectMediaBoundaryFixture.write(album, "a.jpg", "old")
        val albumId = LocalAlbumKey.idFor(album)
        markPrivate(album)
        assertEquals(true, toggleTo(true))
        val hidden = privateDirOf(albumId)

        // 同名的新照片：老照片占原名，新照片加不冲突的序号，两份都保留。
        DirectMediaBoundaryFixture.write(album, "a.jpg", "new")
        runBlocking { SecureModeManager.assimilateNow(context) }

        assertEquals(listOf("new", "old"), DirectMediaBoundaryFixture.contentsOf(hidden).sorted())
        assertEquals("私密落点应恰好有两份媒体", 2, DirectMediaBoundaryFixture.mediaFiles(hidden).size)
        assertTrue("老照片应保住原名", File(hidden, "a.jpg").exists())
        assertEquals("原位置不应再留着同名文件", emptyList<String>(), DirectMediaBoundaryFixture.contentsOf(album))
        assertEquals(
            listOf("new", "old"),
            DirectMediaBoundaryFixture.mediaContentsUnder(root, appDataDir)
        )
    }

    @Test
    fun leavesNonMediaFilesAndSubdirectoriesInTheirOriginalPlace() {
        DirectMediaBoundaryFixture.grantMediaPermissions(context)
        val album = newAlbum("旅行")
        DirectMediaBoundaryFixture.write(album, "a.jpg", "A")
        DirectMediaBoundaryFixture.write(album, "notes.txt", "note")
        val child = File(album, "北京").apply { mkdir() }
        DirectMediaBoundaryFixture.write(child, "b.jpg", "B")
        val albumId = LocalAlbumKey.idFor(album)
        markPrivate(album)

        assertEquals(true, toggleTo(true))

        val hidden = privateDirOf(albumId)
        assertEquals(listOf("A"), DirectMediaBoundaryFixture.contentsOf(hidden))
        assertEquals("非媒体文件不应被移动或改写", "note", File(album, "notes.txt").readText())
        assertEquals("子目录里的媒体不属于本层", listOf("B"), DirectMediaBoundaryFixture.contentsOf(child))

        assertEquals(true, toggleTo(false))
        assertEquals(listOf("A", "B"), DirectMediaBoundaryFixture.contentsOf(album).sorted())
        assertEquals("归位后非媒体文件仍在原处", "note", File(album, "notes.txt").readText())
    }

    @Test
    fun hidesOnlyTheSelectedAlbumAndLeavesNestedAlbumsPublic() {
        DirectMediaBoundaryFixture.grantMediaPermissions(context)
        val parent = newAlbum("旅行")
        DirectMediaBoundaryFixture.write(parent, "a.jpg", "A")
        val beijing = File(parent, "北京").apply { mkdir() }
        DirectMediaBoundaryFixture.write(beijing, "b.jpg", "B")
        val night = File(beijing, "夜景").apply { mkdir() }
        DirectMediaBoundaryFixture.write(night, "c.jpg", "C")
        val beijingId = LocalAlbumKey.idFor(beijing)
        markPrivate(parent)

        assertEquals(true, toggleTo(true))

        val hidden = privateDirOf(LocalAlbumKey.idFor(parent))
        assertEquals(listOf("A"), DirectMediaBoundaryFixture.contentsOf(hidden))
        assertTrue("父目录要保留", parent.isDirectory)
        assertEquals("中间相册仍在原位", "B", File(beijing, "b.jpg").readText())
        assertEquals("只选父相册不替任何下级作决定", listOf("B", "C"), DirectMediaBoundaryFixture.contentsOf(beijing))
        assertEquals("更深层同样不受影响", listOf("C"), DirectMediaBoundaryFixture.contentsOf(night))
        assertFalse("未标记的下级相册不应被隐藏", SecureModeManager.shouldHide(context, beijingId))
        assertFalse("未标记的下级相册不应进名单", SecureModeManager.isAlbumPrivate(context, beijingId))

        assertEquals(true, toggleTo(false))
        assertEquals(listOf("A", "B", "C"), DirectMediaBoundaryFixture.contentsOf(parent).sorted())
        assertEquals(
            listOf("A", "B", "C"),
            DirectMediaBoundaryFixture.mediaContentsUnder(root, appDataDir)
        )
    }

    @Test
    fun survivesRepeatedTogglesWithoutLosingOrDuplicatingMedia() {
        DirectMediaBoundaryFixture.grantMediaPermissions(context)
        val album = newAlbum("旅行")
        DirectMediaBoundaryFixture.write(album, "a.jpg", "A")
        DirectMediaBoundaryFixture.write(album, "b.jpg", "B")
        val albumId = LocalAlbumKey.idFor(album)
        markPrivate(album)

        val expected = mutableListOf("A", "B")
        repeat(3) { cycle ->
            assertEquals("第 $cycle 次开启应成功", true, toggleTo(true))
            val hidden = privateDirOf(albumId)
            assertTrue(hidden.isDirectory)
            assertEquals("第 $cycle 次开启后私密落点应包含全部媒体", expected.sorted(), DirectMediaBoundaryFixture.contentsOf(hidden).sorted())

            // 开启期间外部又写入一张：关闭时同样不能丢。
            DirectMediaBoundaryFixture.write(album, "extra$cycle.jpg", "X$cycle")
            expected += "X$cycle"

            assertEquals("第 $cycle 次关闭应成功", true, toggleTo(false))
            assertFalse(SecureModeManager.isTransitioning(albumId))
            assertEquals("第 $cycle 次关闭后全部媒体应回到原目录", expected.sorted(), DirectMediaBoundaryFixture.contentsOf(album).sorted())
            assertEquals("第 $cycle 次关闭后整棵存储不应丢文件或多副本", expected.sorted(), DirectMediaBoundaryFixture.mediaContentsUnder(root, appDataDir))
        }
        assertEquals(false, SecureModeManager.shouldHide(context, albumId))
    }

    @Test
    fun keepsBothCopiesWhenAnUnmanagedFileOccupiesTheOriginalAddress() {
        DirectMediaBoundaryFixture.grantMediaPermissions(context)
        val album = newAlbum("旅行")
        DirectMediaBoundaryFixture.write(album, "a.jpg", "old")
        val albumId = LocalAlbumKey.idFor(album)
        markPrivate(album)
        assertEquals(true, toggleTo(true))
        assertEquals(listOf("old"), DirectMediaBoundaryFixture.contentsOf(privateDirOf(albumId)))

        // 原地址被未纳管文件占住：关闭时既不覆盖它，也不把旧照片弄丢。
        DirectMediaBoundaryFixture.write(album, "a.jpg", "intruder")
        assertEquals(false, toggleTo(false))
        assertEquals("intruder", File(album, "a.jpg").readText())
        assertEquals("old", File(privateDirOf(albumId), "a.jpg").readText())

        assertEquals(
            "两份都要留下，且不应有第三份",
            listOf("intruder", "old"),
            DirectMediaBoundaryFixture.mediaContentsUnder(root, appDataDir)
        )
        assertFalse(SecureModeManager.isTransitioning(albumId))
    }
}
