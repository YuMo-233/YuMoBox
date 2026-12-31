package com.example.yumoflatimagemanager.media

import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.SecurityConfig
import com.example.yumoflatimagemanager.secure.SecureModeManager
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class AlbumFileAccessTest {
    @get:Rule val storage = TempExternalStorageRule()
    private val context get() = RuntimeEnvironment.getApplication()

    private fun target(dir: File, marked: Boolean = false): AlbumFileAccess {
        val album = Album(LocalAlbumKey.idFor(dir), "同一显示名", 0, count = 1,
            type = AlbumType.CUSTOM, isPrivate = marked)
        assertEquals(album.id, AlbumFileAccess.projectedId(context, album))
        return AlbumFileAccess.target(context, album)
    }

    @Test fun `相同显示名和目录名仍按原目录独立落位且不使用旧标记`() {
        val left = storage.folder.newFolder("a", "trip")
        val right = storage.folder.newFolder("b", "trip")
        val child = File(left, "city").apply { mkdir() }
        val nested = File(child, "photo.jpg").apply { writeText("nested") }
        val first = target(left)
        val second = target(right, marked = true)
        assertTrue(ConfigManager.writeSecurityConfig(SecurityConfig(true, listOf(first.id))))
        val hidden = first.writeLocation(context)
        assertTrue(hidden.hidden)
        assertEquals(File(left.parentFile, ".trip"), hidden.directory)
        assertEquals(right, second.writeLocation(context).directory)
        assertFalse(first.owns(context, nested))
        assertTrue(target(child).owns(context, nested))
        assertFalse(File(left, ".nomedia").exists())
        assertEquals("nested", nested.readText())
        assertTrue(ConfigManager.writeSecurityConfig(SecurityConfig(false, listOf(first.id))))
        assertEquals(left, first.writeLocation(context).directory)
    }

    @Test fun `旧名等待确认时暂停公开写入且不碰外部点目录`() {
        val dir = storage.folder.newFolder("trip")
        val external = storage.folder.newFolder(".trip")
        val outside = File(external, "a.jpg").apply { writeText("external") }
        val access = target(dir)
        assertTrue(ConfigManager.writeSecurityConfig(SecurityConfig(true, listOf(dir.name))))
        assertThrows(IOException::class.java) { access.writeLocation(context) }
        assertTrue(ConfigManager.writeSecurityConfig(SecurityConfig(true, listOf(access.id))))
        val hidden = access.writeLocation(context)
        assertTrue(hidden.hidden)
        assertNotEquals(external, hidden.directory)
        assertFalse(access.owns(context, outside))
        assertEquals("external", outside.readText())
        assertFalse(File(external, ".nomedia").exists())
    }

    @Test fun `父册改显示名仍保留原目录与下级原路径`() {
        val dir = storage.folder.newFolder("trip")
        val child = File(dir, "city").apply { mkdir() }
        val photo = File(child, "1.jpg").apply { writeText("nested") }
        val id = LocalAlbumKey.idFor(dir)
        assertTrue(FileRenameManager.renameFolder(context, dir.path, "旅行"))
        assertEquals("旅行", LocalAlbumKey.title(context, id))
        assertEquals(id, LocalAlbumKey.idFor(dir))
        assertFalse(File(dir.parentFile, "旅行").exists())
        assertEquals("nested", photo.readText())
    }
}
