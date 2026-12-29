package com.example.yumoflatimagemanager.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers
import java.io.File

/**
 * 媒体同步状态按账号分片（审查 P0-9）：各账号只读自己那片，切号不串号；
 * 旧扁平单份自动迁移成 legacy 片并在首次拿到真实账号时认领。
 *
 * 通过反射设置 MsalAuthManager.defaultAccountId 模拟"当前登录账号"。
 */
@RunWith(RobolectricTestRunner::class)
class ConfigManagerMediaSyncAccountTest {

    @get:Rule
    val storage = TempExternalStorageRule()

    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()

    @org.junit.Before
    fun ensureConfigDir() {
        ConfigManager.createConfigDirectory()
    }

    private fun setAccount(id: String?) {
        ReflectionHelpers.setStaticField(MsalAuthManager::class.java, "defaultAccountId", id)
    }

    private fun stateFile(): File =
        File(ConfigManager.getConfigRootDirectory(), "media_sync_state.json")

    private fun sample(album: String) = MediaSyncStateFile(
        albums = mutableMapOf("F1" to CachedCloudAlbum(cloudDriveId = "F1", name = album)),
        deltaLink = "link-$album"
    )

    @Test
    fun `不同账号各写各的片互不污染`() {
        setAccount("acctA")
        ConfigManager.writeMediaSyncState(sample("来自A"))
        setAccount("acctB")
        ConfigManager.writeMediaSyncState(sample("来自B"))

        // A 读回 A 的，B 读回 B 的
        setAccount("acctA")
        assertEquals("来自A", ConfigManager.readMediaSyncState().albums["F1"]!!.name)
        setAccount("acctB")
        assertEquals("来自B", ConfigManager.readMediaSyncState().albums["F1"]!!.name)
    }

    @Test
    fun `未登录回退到最后活动账号而不是串号`() {
        setAccount("acctA")
        ConfigManager.writeMediaSyncState(sample("来自A"))
        setAccount(null) // 登出（未登录）
        // 回退到最后活动账号 acctA，而不是空/别人的
        assertEquals("来自A", ConfigManager.readMediaSyncState().albums["F1"]!!.name)
    }

    @Test
    fun `旧扁平单份自动迁移成 legacy 片`() {
        // 直接写一份旧格式（扁平，无 accounts 键）
        val legacyJson = moshi.adapter(MediaSyncStateFile::class.java).toJson(sample("旧数据"))
        stateFile().parentFile?.mkdirs()
        stateFile().writeText(legacyJson)
        setAccount(null)

        // 未登录也能读到旧数据（legacy 片，回退最后活动账号）
        assertEquals("旧数据", ConfigManager.readMediaSyncState().albums["F1"]!!.name)
        // 迁移后文件已含 accounts 结构
        assertTrue(stateFile().readText().contains("\"accounts\""))
        assertTrue(stateFile().readText().contains("\"__legacy__\""))
    }

    @Test
    fun `首次拿到真实账号时认领 legacy 片`() {
        val legacyJson = moshi.adapter(MediaSyncStateFile::class.java).toJson(sample("旧数据"))
        stateFile().parentFile?.mkdirs()
        stateFile().writeText(legacyJson)

        setAccount("realUser")
        // 认领后真实账号读到的就是旧数据
        assertEquals("旧数据", ConfigManager.readMediaSyncState().albums["F1"]!!.name)
        val text = stateFile().readText()
        assertTrue("应写入真实账号片", text.contains("realUser"))
        assertFalse("认领后不应再有 legacy 哨兵", text.contains("__legacy__"))
    }

    @Test
    fun `未登录且无任何账号时不写入`() {
        setAccount(null)
        val ok = ConfigManager.writeMediaSyncState(sample("x"))
        assertFalse("无账号标识时不应写入（避免写进不确定的片）", ok)
    }
}
