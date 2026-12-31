package com.example.yumoflatimagemanager.secure

import android.Manifest
import android.os.Looper
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.SecurityConfig
import com.example.yumoflatimagemanager.media.AlbumPathManager
import com.example.yumoflatimagemanager.media.MediaContentManager
import com.example.yumoflatimagemanager.media.MediaManager
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

@RunWith(RobolectricTestRunner::class)
class SecureModeToggleTest {
    @get:Rule val storage = TempExternalStorageRule()
    private val context get() = RuntimeEnvironment.getApplication()

    private fun toggle(target: Boolean) {
        var result: Boolean? = null
        SecureModeManager.toggleSecureModeAsync(context, target) { result = it }
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (result == null && System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (result == null) Thread.sleep(10)
        }
        assertEquals("开关回调 target=$target", true, result)
        assertFalse(SecureModeManager.isProcessing())
        assertEquals(target, SecureModeManager.isSecureModeEnabled(context))
    }

    @Test fun canRehidePicturesAlbumBeforeMediaStoreHasIndexedIt() {
        shadowOf(context).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        val parent = storage.folder.newFolder("Pictures")
        val hidden = File(parent, ".尚未收录").apply { mkdir() }
        val public = File(parent, "尚未收录")
        File(hidden, ".nomedia").createNewFile()
        File(hidden, "1.jpg").writeText("one")
        assertTrue(ConfigManager.writeSecurityConfig(SecurityConfig(true, listOf(public.name))))
        val previous = AlbumPathManager.queryRunner
        try {
            // 模拟系统图库仍未收录，两个方向都没有媒体库记录可查。
            AlbumPathManager.queryRunner = { _, _, _, _, _, _ -> null }
            assertEquals(false, DirectMediaBoundaryFixture.toggle(context, false))
            val review = SecureModeManager.pendingReviews.value.single()
            assertEquals(hidden, review.legacy)
            assertFalse(public.exists())
            assertFalse(SecureModeManager.resolvePrivateAlbumDir(context, public.name).isDirectory)
            assertTrue(kotlinx.coroutines.runBlocking { SecureModeManager.confirmReview(context, review) })
            assertTrue(File(public, "1.jpg").exists())
            toggle(true)
            assertTrue(public.isDirectory)
            assertFalse(File(public, "1.jpg").exists())
            assertTrue(File(hidden, ".nomedia").isFile)
            assertEquals("one", File(hidden, "1.jpg").readText())
            val media = MediaContentManager(context)
            media.loadPrivateContent(context, listOf(public.name))
            assertEquals("1.jpg", media.allPrivateImages.single().name)
            toggle(false)
        } finally {
            AlbumPathManager.queryRunner = previous
        }
    }

    @Test fun staleOffSettingStillRequiresConfirmationForOnlyHiddenCopy() {
        DirectMediaBoundaryFixture.grantMediaPermissions(context)
        val hidden = storage.folder.newFolder(".旧相册")
        val original = File(hidden.parentFile, "旧相册")
        File(hidden, ".nomedia").createNewFile()
        val photo = File(hidden, "one.jpg").apply { writeText("one") }
        val child = File(hidden, "child").apply { mkdir() }
        val nested = File(child, "two.jpg").apply { writeText("two") }
        assertTrue(ConfigManager.writeSecurityConfig(SecurityConfig(false, listOf(original.name))))

        assertEquals(false, DirectMediaBoundaryFixture.toggle(context, true))
        val pending = SecureModeManager.pendingReviews.value.single()
        assertEquals(hidden, pending.legacy)
        assertFalse(original.exists())
        assertNull(SecureLocations(context).registered(original))
        assertFalse(SecureModeManager.resolvePrivateAlbumDir(context, original.name).exists())
        assertTrue(kotlinx.coroutines.runBlocking { SecureModeManager.confirmReview(context, pending) })
        assertEquals("one", photo.readText())
        toggle(false)
        assertEquals("one", File(original, photo.name).readText())
        assertEquals("two", nested.readText())
        assertFalse(File(original, child.name).exists())
        assertTrue(File(hidden, ".nomedia").isFile)
    }

    @Test fun mergesBothSizesOfExistingPublicAlbumWithoutDroppingFiles() {
        shadowOf(context).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        val albums = listOf("morePrivate", "morePublic")
        for ((i, name) in albums.withIndex()) {
            val hidden = storage.folder.newFolder(".$name")
            val public = storage.folder.newFolder(name)
            File(hidden, ".nomedia").createNewFile()
            File(hidden, "1.jpg").writeText("one")
            File(public, "2.jpg").writeText("two")
            File(if (i == 0) hidden else public, "3.jpg").writeText("three")
        }
        assertTrue(ConfigManager.writeSecurityConfig(SecurityConfig(true, albums)))
        assertEquals(false, DirectMediaBoundaryFixture.toggle(context, false))
        assertEquals(2, SecureModeManager.pendingReviews.value.size)
        for (item in SecureModeManager.pendingReviews.value) {
            assertNotNull(item.legacy)
            assertTrue(kotlinx.coroutines.runBlocking { SecureModeManager.confirmReview(context, item) })
        }
        for (name in albums) {
            val public = File(storage.folder.root, name)
            assertFalse(File(storage.folder.root, ".$name").exists())
            assertFalse(File(public, ".nomedia").exists())
            assertEquals(listOf("one", "two", "three"), (1..3).map { File(public, "$it.jpg").readText() })
        }
    }

    @Test fun hidesAndRestoresOriginalFilesWithoutLosingTimestamps() {
        shadowOf(context).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        val folder = storage.folder.newFolder("旅行")
        // 整目录快切只适用于已确认由应用独占的相册。
        SecureModeManager.markManaged(context, folder)
        val hidden = File(folder.parentFile, ".旅行")
        val file = File(folder, "照片.jpg").apply { writeText("picture") }
        val timestamp = file.lastModified()
        assertTrue(ConfigManager.writeSecurityConfig(SecurityConfig(privateAlbumIds = listOf(folder.name))))
        toggle(true)
        assertFalse(folder.exists())
        assertTrue(File(hidden, ".nomedia").isFile)
        val photo = MediaManager.loadImagesFromPrivateFolder(context, hidden.path, folder.name).single()
        assertEquals(file.name, photo.name)
        assertEquals(timestamp, photo.modifyTime)
        toggle(false)
        assertFalse(hidden.exists())
        assertFalse(File(folder, ".nomedia").exists())
        assertEquals("picture", file.readText())
        assertEquals(timestamp, file.lastModified())
    }
}
