package com.example.yumoflatimagemanager.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.data.cloud.CloudAccount
import com.example.yumoflatimagemanager.data.cloud.CloudProvider
import com.example.yumoflatimagemanager.data.cloud.CloudStore
import com.example.yumoflatimagemanager.media.LocalAlbumKey
import com.example.yumoflatimagemanager.sync.UploadTargets
import com.example.yumoflatimagemanager.sync.engine.LocalScanner
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CloudAlbumBindingsTest {
    @get:Rule val storage = TempExternalStorageRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val local by lazy { LocalAlbumKey.idFor(storage.folder.newFolder("不应同步的本机目录")) }
    private val cloud by lazy { CloudAlbumBindings.cloudId("on", "D")!! }

    @Before fun prepare() {
        ConfigManager.clearCache()
        ConfigManager.createConfigDirectory()
        CloudStore(context).use { store ->
            assertTrue(store.insertAccount(CloudAccount("on", CloudProvider.ONEDRIVE, "home")))
            assertTrue(store.insertAccount(CloudAccount("ali", CloudProvider.ALIYUN, "home")))
        }
    }

    @After fun reset() {
        ConfigManager.clearCache()
    }

    private fun sample(name: String = "同名") = MediaSyncStateFile(
        albums = mutableMapOf("D" to CachedCloudAlbum("D", name)),
        localCloudState = mutableMapOf("cloud_D" to "PINNED")
    )

    @Test fun `旧混合配置保留本机开关且只投递唯一可归属的云标记`() {
        assertTrue(ConfigManager.writeMediaSyncState(sample(), "on"))
        val old = ConfigManager.getConfigFile("security.json")
        old.writeText("""{"isSecureModeEnabled":true,"privateAlbumIds":["同名","cloud_D","cloud_missing"]}""")
        ConfigManager.clearCache()
        val state = ConfigManager.readSecurityConfig()
        assertTrue(state.isSecureModeEnabled)
        assertEquals(setOf("同名", "cloud_missing", cloud), state.privateAlbumIds.toSet())
        assertNull(UploadTargets.localFileFor("config/security.json"))
        assertNull(UploadTargets.localFileFor("config/../security.json"))
        assertEquals(setOf(UploadTargets.SHARED_PRIVACY_PATH), LocalScanner.scan().keys.filter {
            it.startsWith("config/")
        }.toSet())
        val payload = ConfigManager.getConfigFile(ConfigManager.FILE_NAME_SHARED_PRIVACY).readText()
        assertTrue(payload.contains(cloud))
        for (excluded in listOf("同名", "cloud_missing", "isSecureModeEnabled", "privateAlbumIds", "PINNED")) {
            assertFalse(payload.contains(excluded))
        }
        assertNull(ConfigManager.mergeSharedPrivacy(old))
        assertEquals(state, ConfigManager.readSecurityConfig())
    }

    @Test fun `同名同目录号跨服务商时不推断旧编号且明确绑定直到取消前保持稳定`() {
        assertTrue(ConfigManager.writeMediaSyncState(sample(), "on"))
        assertTrue(ConfigManager.writeMediaSyncState(sample(), "ali"))
        assertTrue(ConfigManager.writeSecurityConfig(SecurityConfig(true, listOf("cloud_D"))))
        ConfigManager.clearCache()
        assertEquals(listOf("cloud_D"), ConfigManager.readSecurityConfig().privateAlbumIds)
        assertNull(CloudAlbumBindings.lookup(null, "D"))
        assertNull(CloudAlbumBindings.find("同名"))
        assertNull(CloudAlbumBindings.find("cloud_D"))
        assertEquals(2, CloudAlbumBindings.snapshots().size)
        assertFalse(CloudAlbumBindings.bind("on", "D", local))
        assertTrue(ConfigManager.writeSecurityConfig(SecurityConfig(true, listOf(cloud))))
        assertTrue(CloudAlbumBindings.bind("on", "D", local))
        assertFalse(CloudAlbumBindings.bind("ali", "D", local))
        assertTrue(ConfigManager.writeMediaSyncState(sample("云端改名"), "on"))
        val binding = CloudAlbumBindings.find(cloud)!!
        assertEquals(binding, CloudAlbumBindings.find(local))
        assertEquals(local, binding.albumId)
        assertNull(CloudAlbumBindings.lookup("ali", "D")!!.localAlbumId)
        assertTrue(CloudAlbumBindings.detach("on", "D"))
        ConfigManager.clearCache()
        assertTrue(CloudAlbumBindings.isDetached("on", "D"))
        assertFalse(CloudAlbumBindings.isDetached("ali", "D"))
        assertNull(CloudAlbumBindings.find(cloud))
        assertNull(CloudAlbumBindings.find(local))
        assertFalse(CloudAlbumBindings.bind("on", "D", local))
    }

    @Test fun `旧裸分片只供微软账号使用且固定意图不串号`() {
        assertTrue(ConfigManager.writeMediaSyncStateRootForCloudMigration(
            MediaSyncStateRoot(accounts = mutableMapOf("home" to sample()))
        ))
        assertTrue(ConfigManager.readMediaSyncState("ali").albums.isEmpty())
        assertTrue(ConfigManager.updateMediaSyncState("ali") { it.deltaLink = "ali-only" })
        assertEquals("PINNED", ConfigManager.readMediaSyncState("on").localCloudState[cloud])
        assertTrue(ConfigManager.readMediaSyncState("ali").localCloudState.isEmpty())
        assertEquals("on", CloudAlbumBindings.lookup(null, "D")!!.accountId)
    }

    @Test fun `远端标记可先于绑定到达且取消后等待确认并跨重启保留`() {
        val download = storage.folder.newFile("download.json")
        download.writeText("""{"marks":{"$cloud":{"isPrivate":true,"changedAt":1}}}""")
        assertNotNull(ConfigManager.mergeSharedPrivacy(download))
        assertEquals(SecurityConfig(false, listOf(cloud)), ConfigManager.readSecurityConfig())
        assertTrue(CloudAlbumBindings.bind("on", "D", local))
        assertEquals(listOf(local), ConfigManager.readSecurityConfig().privateAlbumIds)
        assertTrue(ConfigManager.updateSecurityConfig { it.copy(isSecureModeEnabled = true) })
        download.writeText("""{"marks":{"$cloud":{"isPrivate":false,"changedAt":2}}}""")
        assertNotNull(ConfigManager.mergeSharedPrivacy(download))
        ConfigManager.clearCache()
        assertEquals(SecurityConfig(true, listOf(local), listOf(local)), ConfigManager.readSecurityConfig())
        val payload = ConfigManager.privacyExportBytes()!!.toString(Charsets.UTF_8)
        assertFalse(payload.contains(local))
        assertFalse(payload.contains("pendingPublicAlbumIds"))
        assertTrue(ConfigManager.writeSecurityConfig(SecurityConfig()))
        ConfigManager.clearCache()
        assertEquals(SecurityConfig(), ConfigManager.readSecurityConfig())
    }

    @Test fun `拒绝远端本机字段和未限定账号的标记`() {
        assertTrue(ConfigManager.writeSecurityConfig(SecurityConfig(true, listOf(local))))
        assertNull(ConfigManager.privacyExportBytes())
        val incoming = storage.folder.newFile()
        for (invalid in listOf(
            """{"isSecureModeEnabled":false,"privateAlbumIds":[]}""",
            """{"marks":{"cloud_legacy":{"isPrivate":true,"changedAt":1}}}""",
            """{"marks":{"$local":{"isPrivate":false,"changedAt":3}}}"""
        )) {
            incoming.writeText(invalid)
            assertNull(ConfigManager.mergeSharedPrivacy(incoming))
            assertEquals(SecurityConfig(true, listOf(local)), ConfigManager.readSecurityConfig())
        }
    }

    @Test fun `切主写库失败回滚绑定与私密状态`() {
        assertTrue(CloudAlbumBindings.bind("on", "D", local))
        assertTrue(ConfigManager.writeSecurityConfig(SecurityConfig(true, listOf(local))))
        val target = CloudAlbumKey(CloudProvider.ONEDRIVE, "target", "new").id
        val export = ConfigManager.privacyExportBytes()
        assertFalse(ConfigManager.transferAlbumBinding(cloud, target, 4, cloud) { true })
        var attempted = false
        assertFalse(ConfigManager.transferAlbumBinding(cloud, target, 4, local) { attempted = true; false })
        assertTrue(attempted)
        ConfigManager.clearCache()
        assertEquals(cloud, CloudAlbumBindings.find(local)!!.cloudAlbumId)
        assertArrayEquals(export, ConfigManager.privacyExportBytes())
        assertEquals(SecurityConfig(true, listOf(local)), ConfigManager.readSecurityConfig())
    }

    @Test fun `损坏的本机名单不能覆盖或用于批准公开`() {
        val old = ConfigManager.getConfigFile("security.json")
        old.writeText("{broken")
        ConfigManager.clearCache()
        assertFalse(ConfigManager.isSecurityConfigReadable())
        assertFalse(ConfigManager.updateSecurityConfig { SecurityConfig(false) })
        assertFalse(CloudAlbumBindings.bind("on", "D", local))
        assertEquals("{broken", old.readText())
    }

    @Test fun `普通相册偏好也不外带目录标识且下载不会清除本机值`() {
        val settings = AlbumConfig(
            gridColumns = mutableMapOf(local to OrientationGridColumns(5, 7)),
            gridScrollPositions = mutableMapOf("all" to ScrollPosition(1, 0, local)),
            tagCoverUris = mutableMapOf("tag_3" to "yumocloud://remote"),
            groupedAlbumChildIds = mutableListOf(local, cloud)
        )
        assertTrue(ConfigManager.writeAlbumConfig(settings))
        val export = ConfigManager.albumExportBytes()!!.toString(Charsets.UTF_8)
        assertTrue(export.contains(cloud))
        assertFalse(export.contains(local))
        assertTrue(export.contains("yumocloud://remote"))
        val download = storage.folder.newFile()
        download.writeText("""{"groupedAlbumChildIds":["local_other","remote"],"pixelArtThreshold":400}""")
        assertNotNull(ConfigManager.importAlbumSettings(download, 0))
        ConfigManager.clearCache()
        val read = ConfigManager.readAlbumConfig()
        assertEquals(400, read.pixelArtThreshold)
        assertEquals(settings.gridColumns, read.gridColumns)
        assertEquals(settings.gridScrollPositions, read.gridScrollPositions)
        assertEquals(listOf("remote", local), read.groupedAlbumChildIds)
    }
}
