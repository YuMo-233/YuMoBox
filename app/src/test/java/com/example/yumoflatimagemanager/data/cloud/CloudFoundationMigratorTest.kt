package com.example.yumoflatimagemanager.data.cloud

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.yumoflatimagemanager.auth.MsalAuthManager
import com.example.yumoflatimagemanager.data.Album
import com.example.yumoflatimagemanager.data.AlbumType
import com.example.yumoflatimagemanager.data.CachedCloudAlbum
import com.example.yumoflatimagemanager.data.ConfigManager
import com.example.yumoflatimagemanager.data.MediaSyncStateFile
import com.example.yumoflatimagemanager.data.MediaSyncStateRoot
import com.example.yumoflatimagemanager.data.PendingAttach
import com.example.yumoflatimagemanager.data.cloud.CloudFoundationMigrator
import com.example.yumoflatimagemanager.sync.media.MediaCloudActions
import com.example.yumoflatimagemanager.testutil.TempExternalStorageRule
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.util.ReflectionHelpers
import java.io.File

/**
 * ADR 0057 旧存档迁移：一次性、幂等、可重入；同步分片 key 裸 accountId → <provider>:<providerAccountId>；
 * 旧 Album.cloudDriveId → LogicalAlbum + AlbumLanding(PRIMARY/ACTIVE)；意图键相册名 → 相册 id。
 */
@RunWith(RobolectricTestRunner::class)
class CloudFoundationMigratorTest {

    @get:Rule
    val storage = TempExternalStorageRule()

    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        ConfigManager.createConfigDirectory()
        ReflectionHelpers.setStaticField(MsalAuthManager::class.java, "defaultAccountId", null)
        mediaSyncStateFile().delete()
        File(ConfigManager.getConfigRootDirectory(), "cloud_migration.json").delete()
    }

    private fun mediaSyncStateFile(): File =
        File(ConfigManager.getConfigRootDirectory(), "media_sync_state.json")

    private fun writeRoot(root: MediaSyncStateRoot) {
        val f = mediaSyncStateFile()
        f.parentFile?.mkdirs()
        f.writeText(moshi.adapter(MediaSyncStateRoot::class.java).toJson(root))
    }

    private fun readRootText(): String = mediaSyncStateFile().readText()

    /** 旧档：裸 homeAccountId 分片 + 相册名意图键 + 删除墓碑 + 未完成接入。 */
    private fun legacyRoot() = MediaSyncStateRoot(
        currentAccountId = "home1",
        accounts = mutableMapOf(
            "home1" to MediaSyncStateFile(
                albums = mutableMapOf(
                    "D1" to CachedCloudAlbum(cloudDriveId = "D1", name = "旅行")
                ),
                localCloudState = mutableMapOf(
                    "旅行" to MediaCloudActions.STATE_PINNED,
                    "本地桶" to MediaCloudActions.STATE_RELEASED
                ),
                pendingAttach = mutableMapOf(
                    "本地桶" to PendingAttach(phase = PendingAttach.PHASE_PAUSED, total = 3, done = 1)
                ),
                deletedMedia = mutableMapOf("旅行/a.jpg" to 111L, "本地桶/b.jpg" to 222L)
            )
        )
    )

    @Test
    fun `迁移跑两遍结果一致 不重复建行`() {
        writeRoot(legacyRoot())
        CloudFoundationMigrator.migrate(context, now = 1000L, dbName = "cloud_mig_idem.db")
        val first = CloudStore(context, "cloud_mig_idem.db")
        val accounts1 = first.accounts()
        val albums1 = first.logicalAlbums()
        val landings1 = first.landings()
        first.close()

        CloudFoundationMigrator.migrate(context, now = 2000L, dbName = "cloud_mig_idem.db")
        val second = CloudStore(context, "cloud_mig_idem.db")
        try {
            assertEquals(1, second.accounts().size)
            assertEquals(1, second.logicalAlbums().size)
            assertEquals(1, second.landings().size)
            assertEquals(accounts1.map { it.id }, second.accounts().map { it.id })
            assertEquals(albums1.map { it.id }, second.logicalAlbums().map { it.id })
            assertEquals(landings1.map { it.id }, second.landings().map { it.id })

            val landing = second.landings().single()
            assertEquals("cloud_D1", landing.albumId)
            assertEquals("PRIMARY", landing.role)
            assertEquals("ACTIVE", landing.state)
            assertEquals("D1", landing.remoteDirId)
            assertEquals("旅行", landing.remoteName)
            val album = second.logicalAlbumById("cloud_D1")!!
            assertEquals("旅行", album.name)
            assertEquals("D1", album.legacyCloudDriveId)
            assertEquals("od_default", landing.accountId)
            // 旧登录账号 home1 的账号行也承接进来了（ProviderAccountId 保留原样）
            assertEquals("ONEDRIVE", second.accounts().single().provider.wire)
        } finally {
            second.close()
        }
        // 分片 key 迁成新 key，旧裸 key 不再留
        val text = readRootText()
        assertTrue(text.contains("\"ONEDRIVE:home1\""))
        assertFalse(text.contains("\"home1\":"))
    }

    @Test
    fun `意图键迁移后固定与释放读数一致`() {
        val root = legacyRoot()
        writeRoot(root)
        // 迁移前：按相册名读 → PINNED / RELEASED
        val before = ConfigManager.readMediaSyncStateRootForCloudMigration()
        val oldShard = before.accounts["home1"]!!
        assertEquals(MediaCloudActions.STATE_PINNED, oldShard.localCloudState["旅行"])
        assertEquals(MediaCloudActions.STATE_RELEASED, oldShard.localCloudState["本地桶"])

        CloudFoundationMigrator.migrate(context, now = 1000L, dbName = "cloud_mig_intent.db")

        // 迁移后：用界面/动作侧同一取键函数（CloudIntentKeys.intentKeyOf）读数不变
        val cloudCard = Album(id = "cloud_D1", name = "旅行", coverImage = 0, count = 0, type = AlbumType.CLOUD, cloudDriveId = "D1")
        val localAlbum = Album(id = "本地桶", name = "本地桶", coverImage = 0, count = 0, type = AlbumType.CUSTOM)
        val after = ConfigManager.readMediaSyncStateRootForCloudMigration().accounts["ONEDRIVE:home1"]!!
        assertEquals("cloud_D1", CloudIntentKeys.intentKeyOf(cloudCard))
        assertEquals(MediaCloudActions.STATE_PINNED, after.localCloudState[CloudIntentKeys.intentKeyOf(cloudCard)])
        assertEquals(MediaCloudActions.STATE_RELEASED, after.localCloudState[CloudIntentKeys.intentKeyOf(localAlbum)])
        assertFalse("旧相册名键应已迁走", after.localCloudState.containsKey("旅行"))
        // 未完成接入（键=本地相册 id，与旧名同字面）原样保留，不丢进度
        assertEquals(1, after.pendingAttach["本地桶"]!!.done)
        assertEquals(3, after.pendingAttach["本地桶"]!!.total)
        // 删除墓碑键的相册段同样迁成相册 id
        assertTrue(after.deletedMedia.containsKey("cloud_D1/a.jpg"))
        assertTrue(after.deletedMedia.containsKey("本地桶/b.jpg"))
        assertFalse(after.deletedMedia.containsKey("旅行/a.jpg"))
    }

    @Test
    fun `旧裸 accountId 分片兼容读 写入迁成新 key`() {
        writeRoot(
            MediaSyncStateRoot(
                currentAccountId = "home1",
                accounts = mutableMapOf(
                    "home1" to MediaSyncStateFile(
                        albums = mutableMapOf("D1" to CachedCloudAlbum(cloudDriveId = "D1", name = "旅行"))
                    )
                )
            )
        )
        // 未登录：回退最后活动账号的旧裸 key 片，能读
        assertEquals("旅行", ConfigManager.readMediaSyncState().albums["D1"]?.name)
        // 写入时迁成 ONEDRIVE:<providerAccountId>，旧裸 key 删除
        ReflectionHelpers.setStaticField(MsalAuthManager::class.java, "defaultAccountId", "home1")
        assertTrue(ConfigManager.updateMediaSyncState { it.localCloudState["cloud_D1"] = MediaCloudActions.STATE_PINNED })
        val text = readRootText()
        assertTrue(text.contains("\"ONEDRIVE:home1\""))
        assertFalse(text.contains("\"home1\":"))
        assertEquals(MediaCloudActions.STATE_PINNED, ConfigManager.readMediaSyncState().localCloudState["cloud_D1"])
    }
}